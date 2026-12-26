package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

public final class StoryImportValidationService {

    private static final int MAX_ZIP_ENTRIES = 200;
    private static final int MAX_XML_ENTRY_BYTES = 10 * 1024 * 1024;
    private static final int MAX_XLSX_COLS = 256;
    private static final int MAX_XLSX_ROWS = 10_000;
    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private StoryImportValidationService() {
    }

    public record ValidationCheck(String name, String status, String detail) {
    }

    public record ImportedStoryRow(
            int rowNumber,
            String storyId,
            String title,
            String targetUrl,
            String capability,
            String stage,
            String acceptanceCriteria,
            String sourceStatus,
            String validationStatus,
            List<String> issues) {
    }

    public record ImportValidationReport(
            String sourceType,
            String sourceLabel,
            long fileSizeBytes,
            String checksumShort,
            boolean uploadComplete,
            String overallStatus,
            String validatedAt,
            List<ValidationCheck> checks,
            int totalRows,
            int validCount,
            int warningCount,
            int invalidCount,
            List<ImportedStoryRow> stories) {
    }

    public static Map<String, Object> jiraEnvironmentStatus() {
        String envUrl = System.getenv().getOrDefault("JIRA_BASE_URL", "").trim();
        String envEmail = System.getenv().getOrDefault("JIRA_EMAIL", "").trim();
        String envToken = System.getenv().getOrDefault("JIRA_API_TOKEN", "").trim();
        boolean configured = !envUrl.isBlank() && !envEmail.isBlank() && !envToken.isBlank();
        return Map.of(
                "envConfigured", configured,
                "envBaseUrl", envUrl,
                "envEmail", envEmail
        );
    }

    // ==================== 1. EXCEL (.XLSX) & CSV VALIDATION ====================

    public static ImportValidationReport parseAndValidateSpreadsheet(
            String filename, String contentBase64, String contentText) {
        String safeName = (filename == null || filename.isBlank()) ? "uploaded_stories.csv" : filename.trim();
        String lower = safeName.toLowerCase(Locale.ROOT);
        byte[] rawBytes;
        try {
            if (contentBase64 != null && !contentBase64.isBlank()) {
                String cleanB64 = contentBase64.contains(",")
                        ? contentBase64.substring(contentBase64.indexOf(',') + 1) : contentBase64;
                rawBytes = Base64.getDecoder().decode(cleanB64.trim());
            } else if (contentText != null && !contentText.isBlank()) {
                rawBytes = contentText.getBytes(StandardCharsets.UTF_8);
            } else {
                return failedReport("SPREADSHEET", safeName, 0,
                        "Uploaded file is empty. Select a non-empty .xlsx or .csv file.");
            }
        } catch (IllegalArgumentException e) {
            return failedReport("SPREADSHEET", safeName, 0,
                    "File upload payload could not be decoded (corrupt Base64).");
        }

        if (rawBytes.length == 0) {
            return failedReport("SPREADSHEET", safeName, 0, "Uploaded file has 0 bytes.");
        }

        String checksum = shortSha256(rawBytes);
        boolean isXlsx = lower.endsWith(".xlsx")
                || (rawBytes.length >= 2 && rawBytes[0] == 'P' && rawBytes[1] == 'K');
        String sourceType = isXlsx ? "EXCEL_XLSX" : "CSV";

        List<List<String>> table;
        try {
            table = isXlsx ? parseXlsxBytes(rawBytes)
                    : parseCsvText(new String(rawBytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            return failedReport(sourceType, safeName, rawBytes.length,
                    "Could not parse " + (isXlsx ? "Excel .xlsx workbook" : "CSV file")
                            + ": " + (e.getMessage() == null ? "invalid structure" : e.getMessage()));
        }

        List<ValidationCheck> checks = new ArrayList<>();
        checks.add(new ValidationCheck(
                "Upload Completion & File Integrity",
                "PASS",
                "Received " + rawBytes.length + " bytes (SHA-256: " + checksum + ") — valid "
                        + (isXlsx ? "Excel .xlsx" : "CSV") + " structure."));

        if (table.size() < 2) {
            checks.add(new ValidationCheck(
                    "Row Completeness",
                    "FAIL",
                    "Spreadsheet must include a header row plus at least 1 story row (found "
                            + table.size() + " row(s))."));
            return new ImportValidationReport(
                    sourceType, safeName, rawBytes.length, checksum, true, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }

        Map<String, Integer> colMap = mapHeaders(table.get(0));
        boolean hasId = colMap.containsKey("storyId");
        boolean hasAc = colMap.containsKey("acceptanceCriteria");
        boolean hasTitle = colMap.containsKey("title");
        if (!hasAc && !hasTitle) {
            checks.add(new ValidationCheck(
                    "Required Columns",
                    "FAIL",
                    "Missing required columns. Expected headers like: Story ID, Summary/Title, "
                            + "Acceptance Criteria, Target URL, Capability, Sprint Stage."));
            return new ImportValidationReport(
                    sourceType, safeName, rawBytes.length, checksum, true, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        checks.add(new ValidationCheck(
                "Required Columns",
                (hasId && hasAc) ? "PASS" : "WARN",
                "Detected columns: " + String.join(", ", colMap.keySet())
                        + (!hasId ? " (Story ID column missing — auto-generating IDs)" : "")
                        + (!hasAc ? " (Acceptance Criteria column missing — falling back to Summary)" : "")));

        List<ImportedStoryRow> rows = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        int valid = 0;
        int warn = 0;
        int invalid = 0;

        for (int i = 1; i < table.size(); i++) {
            List<String> rawRow = table.get(i);
            boolean allBlank = rawRow.stream().allMatch(c -> c == null || c.isBlank());
            if (allBlank) {
                continue;
            }
            int excelRow = i + 1;
            String storyId = cell(rawRow, colMap.get("storyId"));
            String title = cell(rawRow, colMap.get("title"));
            String ac = cell(rawRow, colMap.get("acceptanceCriteria"));
            String targetUrl = cell(rawRow, colMap.get("targetUrl"));
            String capability = cell(rawRow, colMap.get("capability"));
            String rawStage = cell(rawRow, colMap.get("stage"));

            ImportedStoryRow validated = validateStoryRow(
                    excelRow, storyId, title, targetUrl, capability, rawStage, ac, "Spreadsheet Row", seenIds);
            rows.add(validated);
            switch (validated.validationStatus()) {
                case "VALID" -> valid++;
                case "WARNING" -> warn++;
                default -> invalid++;
            }
        }

        checks.add(new ValidationCheck(
                "Row-by-Row Story Quality",
                invalid > 0 ? "FAIL" : (warn > 0 ? "WARN" : "PASS"),
                valid + " valid, " + warn + " warning(s), " + invalid + " invalid out of "
                        + rows.size() + " story row(s)."));

        String overall = rows.isEmpty() ? "FAILED"
                : (invalid == rows.size() ? "FAILED" : ((invalid > 0 || warn > 0) ? "PARTIAL" : "PASSED"));
        return new ImportValidationReport(
                sourceType, safeName, rawBytes.length, checksum, true, overall,
                Instant.now().toString(), checks, rows.size(), valid, warn, invalid, rows);
    }

    // ==================== 2. JIRA CONNECTOR & VALIDATION ====================

    private static boolean canUseEnvJiraCredentials(String requestedBaseUrl, String resolvedUrl) {
        if (requestedBaseUrl == null || requestedBaseUrl.isBlank()) {
            return true;
        }
        String envBase = normalizeBaseUrl(System.getenv("JIRA_BASE_URL"));
        return !envBase.isBlank() && envBase.equalsIgnoreCase(resolvedUrl);
    }

    public static ImportValidationReport testJiraConnection(String baseUrl, String email, String apiToken) {
        String url = normalizeBaseUrl(firstNonBlank(baseUrl, System.getenv("JIRA_BASE_URL")));
        boolean allowEnvCreds = canUseEnvJiraCredentials(baseUrl, url);
        String user = allowEnvCreds ? firstNonBlank(email, System.getenv("JIRA_EMAIL"))
                : (email == null ? "" : email.trim());
        String token = allowEnvCreds ? firstNonBlank(apiToken, System.getenv("JIRA_API_TOKEN"))
                : (apiToken == null ? "" : apiToken.trim());
        List<ValidationCheck> checks = new ArrayList<>();

        if (url.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) {
            checks.add(new ValidationCheck("Jira Base URL", "FAIL",
                    "Enter a valid Jira URL starting with https:// (e.g. https://your-team.atlassian.net)."));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        try {
            LivePageInspector.validateUrl(url);
        } catch (IllegalArgumentException ex) {
            checks.add(new ValidationCheck("Jira Base URL", "FAIL", ex.getMessage()));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        checks.add(new ValidationCheck("Jira Base URL",
                url.startsWith("https://") ? "PASS" : "WARN",
                url.startsWith("https://") ? "HTTPS verified: " + url : "Non-HTTPS URL (local/test server): " + url));

        if (user.isBlank() || token.isBlank()) {
            checks.add(new ValidationCheck("Jira Credentials", "FAIL",
                    "Email and API Token are required (or export JIRA_EMAIL & JIRA_API_TOKEN)."));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }

        try {
            HttpResponse<String> res = jiraGet(url + "/rest/api/3/myself", user, token);
            if (res.statusCode() >= 200 && res.statusCode() < 300) {
                JsonObject obj = parseJsonObj(res.body());
                String displayName = obj != null && obj.has("displayName")
                        ? obj.get("displayName").getAsString() : user;
                checks.add(new ValidationCheck("Authentication & Permissions", "PASS",
                        "HTTP " + res.statusCode() + " — Authenticated as " + displayName + "."));
                return new ImportValidationReport("JIRA", url, res.body().length(),
                        shortSha256(res.body().getBytes(StandardCharsets.UTF_8)), true, "PASSED",
                        Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
            }
            checks.add(new ValidationCheck("Authentication & Permissions", "FAIL",
                    describeJiraHttpError(res.statusCode(), "myself")));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        } catch (Exception e) {
            checks.add(new ValidationCheck("Network Reachability", "FAIL",
                    "Could not reach Jira server: " + e.getMessage()));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
    }

    public static ImportValidationReport fetchAndValidateJiraTickets(
            String baseUrl,
            String email,
            String apiToken,
            String mode,
            String query,
            boolean demoMode) {
        if (demoMode) {
            return buildDemoJiraReport();
        }
        String url = normalizeBaseUrl(firstNonBlank(baseUrl, System.getenv("JIRA_BASE_URL")));
        boolean allowEnvCreds = canUseEnvJiraCredentials(baseUrl, url);
        String user = allowEnvCreds ? firstNonBlank(email, System.getenv("JIRA_EMAIL"))
                : (email == null ? "" : email.trim());
        String token = allowEnvCreds ? firstNonBlank(apiToken, System.getenv("JIRA_API_TOKEN"))
                : (apiToken == null ? "" : apiToken.trim());
        String cleanQuery = query == null ? "" : query.trim();
        boolean isJql = "jql".equalsIgnoreCase(mode);

        List<ValidationCheck> checks = new ArrayList<>();
        if (url.isBlank() || (!url.startsWith("https://") && !url.startsWith("http://"))) {
            checks.add(new ValidationCheck("Jira Base URL", "FAIL",
                    "Enter a valid Jira URL starting with https://."));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        try {
            LivePageInspector.validateUrl(url);
        } catch (IllegalArgumentException ex) {
            checks.add(new ValidationCheck("Jira Base URL Safety", "FAIL", ex.getMessage()));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        if (user.isBlank() || token.isBlank()) {
            checks.add(new ValidationCheck("Jira Credentials", "FAIL",
                    "Provide Jira Email + API Token (or enable Demo Jira Sandbox to test)."));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }
        if (cleanQuery.isBlank()) {
            checks.add(new ValidationCheck("Ticket Query", "FAIL",
                    isJql ? "Enter a JQL query (e.g. project = QA ORDER BY updated DESC)."
                            : "Enter a Jira Issue Key (e.g. PROJ-123)."));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }

        checks.add(new ValidationCheck("Jira Base URL",
                url.startsWith("https://") ? "PASS" : "WARN",
                "Target Jira instance: " + url));

        List<JsonObject> rawIssues = new ArrayList<>();
        long bytesReceived = 0;
        String checksum = "";
        try {
            if (isJql) {
                String encoded = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8);
                String fields = "summary,description,status,priority,labels,issuetype";
                HttpResponse<String> res = jiraGet(
                        url + "/rest/api/3/search/jql?jql=" + encoded + "&maxResults=20&fields=" + fields,
                        user, token);
                if (res.statusCode() == 404 || res.statusCode() == 410) {
                    res = jiraGet(
                            url + "/rest/api/3/search?jql=" + encoded + "&maxResults=20&fields=" + fields,
                            user, token);
                }
                if (res.statusCode() < 200 || res.statusCode() >= 300) {
                    checks.add(new ValidationCheck("Jira JQL Fetch", "FAIL",
                            describeJiraHttpError(res.statusCode(), cleanQuery)));
                    return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                            Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
                }
                bytesReceived = res.body().length();
                checksum = shortSha256(res.body().getBytes(StandardCharsets.UTF_8));
                JsonObject root = parseJsonObj(res.body());
                if (root != null && root.has("issues") && root.get("issues").isJsonArray()) {
                    for (JsonElement el : root.getAsJsonArray("issues")) {
                        if (el.isJsonObject()) {
                            rawIssues.add(el.getAsJsonObject());
                        }
                    }
                }
                checks.add(new ValidationCheck("Jira JQL Fetch",
                        rawIssues.isEmpty() ? "WARN" : "PASS",
                        "HTTP " + res.statusCode() + " — Returned " + rawIssues.size()
                                + " ticket(s) for JQL: " + cleanQuery));
            } else {
                String encodedKey = URLEncoder.encode(cleanQuery, StandardCharsets.UTF_8);
                HttpResponse<String> res = jiraGet(
                        url + "/rest/api/3/issue/" + encodedKey
                                + "?fields=summary,description,status,priority,labels,issuetype",
                        user, token);
                if (res.statusCode() < 200 || res.statusCode() >= 300) {
                    checks.add(new ValidationCheck("Jira Issue Fetch", "FAIL",
                            describeJiraHttpError(res.statusCode(), cleanQuery)));
                    return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                            Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
                }
                bytesReceived = res.body().length();
                checksum = shortSha256(res.body().getBytes(StandardCharsets.UTF_8));
                JsonObject issueObj = parseJsonObj(res.body());
                if (issueObj != null) {
                    rawIssues.add(issueObj);
                }
                checks.add(new ValidationCheck("Jira Issue Fetch", "PASS",
                        "HTTP " + res.statusCode() + " — Verified ticket " + cleanQuery + " payload."));
            }
        } catch (Exception e) {
            checks.add(new ValidationCheck("Jira Network Request", "FAIL",
                    "Failed to contact Jira: " + e.getMessage()));
            return new ImportValidationReport("JIRA", url, 0, "", false, "FAILED",
                    Instant.now().toString(), checks, 0, 0, 0, 0, List.of());
        }

        List<ImportedStoryRow> stories = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        int valid = 0;
        int warn = 0;
        int invalid = 0;
        int idx = 1;
        for (JsonObject issue : rawIssues) {
            String key = str(issue, "key");
            JsonObject fields = issue.has("fields") && issue.get("fields").isJsonObject()
                    ? issue.getAsJsonObject("fields") : new JsonObject();
            String summary = str(fields, "summary");
            String description = extractJiraDescription(fields.get("description"));
            String jiraStatus = fields.has("status") && fields.get("status").isJsonObject()
                    ? str(fields.getAsJsonObject("status"), "name") : "Open";
            String stage = mapJiraStatusToStage(jiraStatus);
            String capability = inferCapabilityFromLabels(fields.get("labels"));
            String detectedUrl = extractFirstHttpUrl(description);

            ImportedStoryRow row = validateStoryRow(
                    idx++, key, summary, detectedUrl, capability, stage, description, jiraStatus, seenIds);
            stories.add(row);
            switch (row.validationStatus()) {
                case "VALID" -> valid++;
                case "WARNING" -> warn++;
                default -> invalid++;
            }
        }

        checks.add(new ValidationCheck("Ticket Information & AC Quality",
                invalid > 0 ? "FAIL" : (warn > 0 ? "WARN" : "PASS"),
                valid + " ready, " + warn + " warning(s), " + invalid + " incomplete ticket(s)."));

        String overall = stories.isEmpty() ? "FAILED"
                : (invalid == stories.size() ? "FAILED" : ((invalid > 0 || warn > 0) ? "PARTIAL" : "PASSED"));
        return new ImportValidationReport(
                "JIRA", url, bytesReceived, checksum, true, overall,
                Instant.now().toString(), checks, stories.size(), valid, warn, invalid, stories);
    }

    // ==================== 3. SAMPLE TEMPLATE GENERATORS ====================

    public static String generateSampleCsvTemplate() {
        return String.join("\n",
                "Story ID,Summary,Target URL,Capability,Sprint Stage,Acceptance Criteria",
                "BOOK-401,Browse Travel and Mystery categories,https://books.toscrape.com,shopping,ready-for-qa,"
                        + "\"1. Browse Travel books\n"
                        + "* Given I open \"\"https://books.toscrape.com/\"\"\n"
                        + "* When I click \"\"Travel\"\"\n"
                        + "* Then the URL should contain \"\"travel\"\"\n"
                        + "* And I should see \"\"Travel\"\"\n\n"
                        + "2. Browse Mystery books\n"
                        + "* Given I open \"\"https://books.toscrape.com/\"\"\n"
                        + "* When I click \"\"Mystery\"\"\n"
                        + "* Then the URL should contain \"\"mystery\"\"\n"
                        + "* And I should see \"\"Mystery\"\"\"",
                "PORTAL-502,Student Portal authentication,https://practicetestautomation.com,"
                        + "authentication,ready-for-qa,"
                        + "\"1. Valid student logs in\n"
                        + "* Given I open \"\"https://practicetestautomation.com/practice-test-login/\"\"\n"
                        + "* When I enter \"\"student\"\" into \"\"Username\"\"\n"
                        + "* And I enter \"\"Password123\"\" into \"\"Password\"\"\n"
                        + "* And I click \"\"Submit\"\"\n"
                        + "* Then I should see \"\"Logged In Successfully\"\"\"",
                "POKE-601,Pokemon REST API health check,https://pokeapi.co,api,ready-for-qa,"
                        + "\"1. Fetch Pikachu returns HTTP 200\n"
                        + "* When the API client sends a GET request to \"\"/api/v2/pokemon/pikachu\"\"\n"
                        + "* Then the API should respond with HTTP 200 within 2000 ms\n"
                        + "* And the response should contain \"\"pikachu\"\"\""
        ) + "\n";
    }

    public static byte[] generateSampleXlsxTemplate() throws IOException {
        List<List<String>> rows = parseCsvText(generateSampleCsvTemplate());
        return buildMinimalXlsx(rows);
    }

    /**
     * Generates a comprehensive 18-story Multi-Sprint Showcase Excel workbook targeting
     * the live built-in QA Training Playground (Cycle 1 Ready in QA, Cycle 2 In Dev,
     * Single &amp; Chained Self-Healing, Real HTTP 500/401/JS Failure Evidence, and
     * Deterministic Flaky / 7-Day Quarantine SLA scenarios).
     */
    public static byte[] generateMultiSprintShowcaseXlsx(String originBaseUrl) throws IOException {
        String base = (originBaseUrl == null || originBaseUrl.isBlank())
                ? "http://localhost:8080" : originBaseUrl.replaceAll("/+$", "");
        String pg = base + "/playground";
        String api = base + "/api/playground/products";
        List<List<String>> rows = List.of(
                List.of("Story ID", "Summary", "Target URL", "Capability", "Sprint Stage", "Acceptance Criteria"),
                List.of("S1C1-101", "Valid trainee login opens store dashboard", pg, "authentication", "ready-for-qa",
                        "1. Valid trainee login opens store dashboard\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* Then I should see \"Welcome, trainee\""),
                List.of("S1C1-102", "Invalid trainee password displays error banner", pg,
                        "authentication", "ready-for-qa",
                        "1. Invalid password shows error alert\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"wrongpass\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* Then I should see \"Invalid credentials\""),
                List.of("S1C1-103", "Single-item instant checkout for Mechanical Keyboard", pg,
                        "shopping", "ready-for-qa",
                        "1. Checkout Mechanical Keyboard calculates exact total\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $99.00\""),
                List.of("S1C1-104", "Playground REST API products catalog returns HTTP 200", api,
                        "api", "ready-for-qa",
                        "1. GET Playground products catalog returns HTTP 200\n"
                                + "* When the API client sends a GET request to \"" + api + "\"\n"
                                + "* Then the API should respond with HTTP 200 within 3000 ms\n"
                                + "* And the response should contain \"Aegis Mechanical Keyboard\""),
                List.of("S1C1-105", "Playground REST API unknown product returns HTTP 404", api + "/9999",
                        "api", "ready-for-qa",
                        "1. GET unknown product returns HTTP 404\n"
                                + "* When the API client sends a GET request to \"" + api + "/9999\"\n"
                                + "* Then the API should respond with HTTP 404 within 3000 ms"),
                List.of("S1C2-201", "Multi-item bundle checkout calculates exact $134.00 total", pg,
                        "shopping", "in-dev",
                        "1. Two-item bundle checkout calculates exact total\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Add QA Automation Handbook\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $134.00\""),
                List.of("S1C2-202", "Three-item checkout calculates exact $283.00 total", pg,
                        "shopping", "in-dev",
                        "1. Three-item checkout calculates exact $283.00 total\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Add QA Automation Handbook\"\n"
                                + "* And I click \"Add Noise-Canceling Headset\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $283.00\""),
                List.of("S1C2-203", "Sign out returns trainee safely to login screen", pg,
                        "authentication", "in-dev",
                        "1. Sign out clears session and returns to login\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Sign Out\"\n"
                                + "* Then I should see \"Sign In\""),
                List.of("S1C2-204", "Playground REST API product lookup by ID returns HTTP 200", api + "/1",
                        "api", "in-dev",
                        "1. GET product by ID returns HTTP 200\n"
                                + "* When the API client sends a GET request to \"" + api + "/1\"\n"
                                + "* Then the API should respond with HTTP 200 within 3000 ms\n"
                                + "* And the response should contain \"Aegis Mechanical Keyboard\""),
                List.of("HEAL-301", "Self-heal drifted Sign In button locator", pg,
                        "self_healing", "ready-for-qa",
                        "1. Self-heal legacy Sign In button locator\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In button\" using locator \"[data-test='legacy-sign-in-v1']\"\n"
                                + "* Then I should see \"Welcome, trainee\""),
                List.of("HEAL-302", "Self-heal drifted Username input locator", pg,
                        "self_healing", "ready-for-qa",
                        "1. Self-heal legacy Username input locator\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\" using locator \"#legacy-username-v1\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* Then I should see \"Welcome, trainee\""),
                List.of("HEAL-303", "Self-heal drifted Checkout button locator", pg,
                        "self_healing", "ready-for-qa",
                        "1. Self-heal legacy Checkout button locator\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\" using locator "
                                + "\"[data-test='legacy-checkout-v1']\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $99.00\""),
                List.of("HEAL-304", "Chained self-heal with 2 broken locators in one scenario", pg,
                        "self_healing", "ready-for-qa",
                        "1. Chained self-heal fixes Username then Sign In button\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\" using locator "
                                + "\"#legacy-user-chain-v1\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In button\" using locator "
                                + "\"[data-test='legacy-signin-chain-v1']\"\n"
                                + "* Then I should see \"Welcome, trainee\""),
                List.of("BUG-401", "Checkout payment gateway returns HTTP 500 backend failure", pg + "?fault=api500",
                        "failure_evidence", "ready-for-qa",
                        "1. Checkout catches HTTP 500 payment gateway error\n"
                                + "* Given I open \"" + pg + "?fault=api500\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\""),
                List.of("BUG-402", "Expired checkout session returns HTTP 401 unauthorized", pg + "?fault=auth401",
                        "failure_evidence", "ready-for-qa",
                        "1. Checkout catches HTTP 401 expired session\n"
                                + "* Given I open \"" + pg + "?fault=auth401\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\""),
                List.of("BUG-403", "Checkout client triggers uncaught JavaScript TypeError", pg + "?fault=jserror",
                        "failure_evidence", "ready-for-qa",
                        "1. Checkout catches frontend uncaught JS crash\n"
                                + "* Given I open \"" + pg + "?fault=jserror\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\""),
                List.of("FLAKY-501", "Intermittent checkout gateway flake for Quarantine SLA testing",
                        pg + "?fault=flaky&case=sprint1-checkout", "flaky_triage", "ready-for-qa",
                        "1. Intermittent checkout gateway stability probe\n"
                                + "* Given I open \"" + pg + "?fault=flaky&case=sprint1-checkout\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\""),
                List.of("FLAKY-502", "Intermittent handbook order flake for Quarantine SLA testing",
                        pg + "?fault=flaky&case=sprint1-order", "flaky_triage", "ready-for-qa",
                        "1. Intermittent handbook order stability probe\n"
                                + "* Given I open \"" + pg + "?fault=flaky&case=sprint1-order\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add QA Automation Handbook\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\"")
        );
        return buildMinimalXlsx(rows);
    }

    static byte[] buildMinimalXlsx(List<List<String>> rows) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos, StandardCharsets.UTF_8)) {
            putZipEntry(zos, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
                      <Default Extension="xml" ContentType="application/xml"/>
                      <Override PartName="/xl/workbook.xml"
                        ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
                      <Override PartName="/xl/worksheets/sheet1.xml"
                        ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
                    </Types>
                    """);
            putZipEntry(zos, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1"
                        Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument"
                        Target="xl/workbook.xml"/>
                    </Relationships>
                    """);
            putZipEntry(zos, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                              xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                      <sheets><sheet name="Stories" sheetId="1" r:id="rId1"/></sheets>
                    </workbook>
                    """);
            putZipEntry(zos, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                      <Relationship Id="rId1"
                        Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet"
                        Target="worksheets/sheet1.xml"/>
                    </Relationships>
                    """);

            StringBuilder sheet = new StringBuilder();
            sheet.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
            sheet.append("<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
            sheet.append("<sheetData>");
            for (int r = 0; r < rows.size(); r++) {
                sheet.append("<row r=\"").append(r + 1).append("\">");
                List<String> row = rows.get(r);
                for (int c = 0; c < row.size(); c++) {
                    String ref = colRef(c) + (r + 1);
                    sheet.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            .append(xmlEsc(row.get(c))).append("</t></is></c>");
                }
                sheet.append("</row>");
            }
            sheet.append("</sheetData></worksheet>");
            putZipEntry(zos, "xl/worksheets/sheet1.xml", sheet.toString());
        }
        return baos.toByteArray();
    }

    // ==================== INTERNAL PARSING & VALIDATION ====================

    private static ImportedStoryRow validateStoryRow(
            int rowNumber,
            String rawStoryId,
            String rawTitle,
            String rawTargetUrl,
            String rawCapability,
            String rawStage,
            String rawAc,
            String sourceStatus,
            Set<String> seenIds) {
        String storyId = rawStoryId == null ? "" : rawStoryId.trim();
        String title = rawTitle == null ? "" : rawTitle.trim();
        String targetUrl = rawTargetUrl == null ? "" : rawTargetUrl.trim();
        String capability = (rawCapability == null || rawCapability.isBlank())
                ? "shopping" : rawCapability.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_");
        String stage = normalizeStage(rawStage);
        String ac = rawAc == null ? "" : rawAc.trim();

        List<String> issues = new ArrayList<>();
        boolean hasError = false;
        boolean hasWarning = false;

        if (storyId.isBlank()) {
            storyId = "ROW-" + rowNumber;
            issues.add("Row " + rowNumber + ": Missing Story ID (assigned " + storyId + ").");
            hasWarning = true;
        } else if (!seenIds.add(storyId.toUpperCase(Locale.ROOT))) {
            issues.add("Duplicate Story ID '" + storyId + "' detected.");
            hasWarning = true;
        }

        if (ac.isBlank() && title.isBlank()) {
            issues.add("Row " + rowNumber + ": Both Summary and Acceptance Criteria are empty.");
            hasError = true;
        } else if (ac.isBlank()) {
            issues.add("Row " + rowNumber + ": Missing Acceptance Criteria — cannot generate runnable tests.");
            hasError = true;
        } else if (ac.length() < 20) {
            issues.add("Acceptance Criteria is very brief (< 20 chars) — consider adding Given/When/Then steps.");
            hasWarning = true;
        } else {
            String lowAc = ac.toLowerCase(Locale.ROOT);
            if (!lowAc.contains("given") && !lowAc.contains("when") && !lowAc.contains("then")) {
                issues.add("No explicit Given/When/Then keywords detected — AI/local analyst will infer steps.");
                hasWarning = true;
            }
        }

        if (!targetUrl.isBlank() && !targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
            issues.add("Invalid Target URL '" + targetUrl + "' (must start with http:// or https://).");
            hasError = true;
        } else if (targetUrl.isBlank()) {
            issues.add("No Target URL specified (will default to active environment URL).");
            hasWarning = true;
        }

        String status = hasError ? "INVALID" : (hasWarning ? "WARNING" : "VALID");
        String combinedStory = title.isBlank() ? ac
                : (ac.toLowerCase(Locale.ROOT).contains(title.toLowerCase(Locale.ROOT)) ? ac : title + "\n" + ac);
        return new ImportedStoryRow(
                rowNumber, storyId, title.isBlank() ? storyId : title,
                targetUrl, capability, stage, combinedStory, sourceStatus, status, issues);
    }

    private static byte[] readLimitedZipEntry(ZipInputStream zis) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int total = 0;
        int n;
        while ((n = zis.read(buf)) != -1) {
            total += n;
            if (total > MAX_XML_ENTRY_BYTES) {
                throw new IllegalArgumentException("Spreadsheet XML entry exceeds 10 MB decompressed limit.");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static List<List<String>> parseXlsxBytes(byte[] bytes) throws Exception {
        byte[] sharedStringsXml = null;
        byte[] firstSheetXml = null;
        int entryCount = 0;
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (++entryCount > MAX_ZIP_ENTRIES) {
                    throw new IllegalArgumentException("Spreadsheet archive contains too many zip entries.");
                }
                String name = entry.getName().toLowerCase(Locale.ROOT);
                if ("xl/sharedstrings.xml".equals(name)) {
                    sharedStringsXml = readLimitedZipEntry(zis);
                } else if (name.equals("xl/worksheets/sheet1.xml")
                        || (firstSheetXml == null && name.startsWith("xl/worksheets/sheet") && name.endsWith(".xml"))) {
                    firstSheetXml = readLimitedZipEntry(zis);
                }
            }
        }
        if (firstSheetXml == null) {
            throw new IllegalArgumentException("No worksheet (xl/worksheets/sheet1.xml) found inside .xlsx archive.");
        }

        List<String> sharedStrings = sharedStringsXml == null ? List.of() : parseSharedStrings(sharedStringsXml);
        Document doc = parseXmlSecure(firstSheetXml);
        NodeList rowNodes = doc.getElementsByTagNameNS("*", "row");
        List<List<String>> rows = new ArrayList<>();
        int rowLimit = Math.min(rowNodes.getLength(), MAX_XLSX_ROWS);
        for (int i = 0; i < rowLimit; i++) {
            Element rowEl = (Element) rowNodes.item(i);
            NodeList cells = rowEl.getElementsByTagNameNS("*", "c");
            Map<Integer, String> indexed = new LinkedHashMap<>();
            int maxCol = -1;
            int fallbackCol = 0;
            for (int c = 0; c < cells.getLength(); c++) {
                Element cellEl = (Element) cells.item(c);
                String ref = cellEl.getAttribute("r");
                int colIdx = ref.isBlank() ? fallbackCol : colIndexFromRef(ref);
                if (colIdx < 0 || colIdx >= MAX_XLSX_COLS) {
                    continue;
                }
                fallbackCol = colIdx + 1;
                maxCol = Math.max(maxCol, colIdx);
                indexed.put(colIdx, readCellValue(cellEl, sharedStrings));
            }
            if (maxCol >= 0) {
                List<String> rowList = new ArrayList<>();
                for (int col = 0; col <= maxCol; col++) {
                    rowList.add(indexed.getOrDefault(col, ""));
                }
                rows.add(rowList);
            }
        }
        return rows;
    }

    private static List<String> parseSharedStrings(byte[] xmlBytes) throws Exception {
        Document doc = parseXmlSecure(xmlBytes);
        NodeList siNodes = doc.getElementsByTagNameNS("*", "si");
        List<String> out = new ArrayList<>();
        for (int i = 0; i < siNodes.getLength(); i++) {
            Element si = (Element) siNodes.item(i);
            NodeList tNodes = si.getElementsByTagNameNS("*", "t");
            StringBuilder sb = new StringBuilder();
            for (int t = 0; t < tNodes.getLength(); t++) {
                sb.append(tNodes.item(t).getTextContent());
            }
            out.add(sb.toString());
        }
        return out;
    }

    private static String readCellValue(Element cellEl, List<String> sharedStrings) {
        String type = cellEl.getAttribute("t");
        if ("inlineStr".equals(type)) {
            NodeList tNodes = cellEl.getElementsByTagNameNS("*", "t");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tNodes.getLength(); i++) {
                sb.append(tNodes.item(i).getTextContent());
            }
            return sb.toString();
        }
        NodeList vNodes = cellEl.getElementsByTagNameNS("*", "v");
        if (vNodes.getLength() == 0) {
            return "";
        }
        String raw = vNodes.item(0).getTextContent();
        if ("s".equals(type)) {
            try {
                int idx = Integer.parseInt(raw.trim());
                return (idx >= 0 && idx < sharedStrings.size()) ? sharedStrings.get(idx) : "";
            } catch (NumberFormatException ignored) {
                return "";
            }
        }
        return raw;
    }

    private static Document parseXmlSecure(byte[] bytes) throws Exception {
        DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
        dbf.setNamespaceAware(true);
        dbf.setFeature(javax.xml.XMLConstants.FEATURE_SECURE_PROCESSING, true);
        dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        dbf.setFeature("http://xml.org/sax/features/external-general-entities", false);
        dbf.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        dbf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        dbf.setXIncludeAware(false);
        dbf.setExpandEntityReferences(false);
        try {
            dbf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_DTD, "");
            dbf.setAttribute(javax.xml.XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        } catch (IllegalArgumentException ignored) {
            // Parser implementation does not support these JAXP attributes
        }
        DocumentBuilder builder = dbf.newDocumentBuilder();
        return builder.parse(new ByteArrayInputStream(bytes));
    }

    static List<List<String>> parseCsvText(String raw) {
        String text = raw == null ? "" : raw.replace("\uFEFF", "");
        List<List<String>> rows = new ArrayList<>();
        List<String> currentRow = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean inQuotes = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    field.append(ch);
                }
            } else {
                if (ch == '"') {
                    inQuotes = true;
                } else if (ch == ',') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                } else if (ch == '\r') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                        i++;
                    }
                    currentRow.add(field.toString());
                    field.setLength(0);
                    rows.add(currentRow);
                    currentRow = new ArrayList<>();
                } else if (ch == '\n') {
                    currentRow.add(field.toString());
                    field.setLength(0);
                    rows.add(currentRow);
                    currentRow = new ArrayList<>();
                } else {
                    field.append(ch);
                }
            }
        }
        if (field.length() > 0 || !currentRow.isEmpty()) {
            currentRow.add(field.toString());
            rows.add(currentRow);
        }
        return rows;
    }

    private static Map<String, Integer> mapHeaders(List<String> headerRow) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (int i = 0; i < headerRow.size(); i++) {
            String h = headerRow.get(i) == null ? ""
                    : headerRow.get(i).toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
            if (h.equals("story id") || h.equals("id") || h.equals("key") || h.equals("ticket")
                    || h.equals("jira key") || h.equals("issue key")) {
                map.putIfAbsent("storyId", i);
            } else if (h.contains("acceptance") || h.equals("ac") || h.equals("acs")
                    || h.contains("criteria") || h.equals("gherkin") || h.equals("steps")) {
                map.putIfAbsent("acceptanceCriteria", i);
            } else if (h.contains("summary") || h.contains("title") || h.equals("story")
                    || h.equals("user story") || h.equals("name")) {
                map.putIfAbsent("title", i);
            } else if (h.contains("url") || h.contains("endpoint") || h.contains("environment")) {
                map.putIfAbsent("targetUrl", i);
            } else if (h.contains("capability") || h.contains("module") || h.contains("feature")
                    || h.contains("epic") || h.contains("folder")) {
                map.putIfAbsent("capability", i);
            } else if (h.contains("stage") || h.contains("status") || h.contains("workflow")) {
                map.putIfAbsent("stage", i);
            }
        }
        return map;
    }

    private static ImportValidationReport buildDemoJiraReport() {
        List<ValidationCheck> checks = List.of(
                new ValidationCheck("Jira Sandbox Connection", "PASS",
                        "Connected to Built-in Demo Jira Sprint (no external credentials required)."),
                new ValidationCheck("Ticket Schema & ADF Parsing", "PASS",
                        "Retrieved 3 sprint tickets (BOOK-401, PORTAL-502, QA-999) with full field validation."),
                new ValidationCheck("Ticket Quality Gate", "WARN",
                        "2 ready for automation, 1 warning (QA-999 has brief ACs — review before running).")
        );
        Set<String> seen = new LinkedHashSet<>();
        List<ImportedStoryRow> stories = List.of(
                validateStoryRow(1, "BOOK-401", "Browse Travel & Mystery Book Categories",
                        "https://books.toscrape.com", "shopping", "ready-for-qa",
                        "1. Browse Travel category\n* Given I open \"https://books.toscrape.com/\"\n"
                                + "* When I click \"Travel\"\n* Then the URL should contain \"travel\"\n"
                                + "* And I should see \"Travel\"",
                        "Ready for QA", seen),
                validateStoryRow(2, "PORTAL-502", "Student Portal Login Validation",
                        "https://practicetestautomation.com", "authentication", "ready-for-qa",
                        "1. Valid student logs in\n"
                                + "* Given I open \"https://practicetestautomation.com/practice-test-login/\"\n"
                                + "* When I enter \"student\" into \"Username\"\n"
                                + "* And I enter \"Password123\" into \"Password\"\n"
                                + "* And I click \"Submit\"\n"
                                + "* Then I should see \"Logged In Successfully\"",
                        "Ready for QA", seen),
                validateStoryRow(3, "QA-999", "Upcoming Wishlist Heart Icon",
                        "", "shopping", "in-dev",
                        "User can click wishlist icon on product card.",
                        "In Progress", seen)
        );
        return new ImportValidationReport(
                "JIRA_DEMO", "Demo Jira Sprint (Sandbox)", 0, "demo-jira", true, "PARTIAL",
                Instant.now().toString(), checks, 3, 2, 1, 0, stories);
    }

    private static HttpResponse<String> jiraGet(String fullUrl, String email, String token) throws Exception {
        String basic = Base64.getEncoder().encodeToString((email + ":" + token).getBytes(StandardCharsets.UTF_8));
        HttpRequest req = HttpRequest.newBuilder(URI.create(fullUrl))
                .timeout(Duration.ofSeconds(15))
                .header("Authorization", "Basic " + basic)
                .header("Accept", "application/json")
                .GET()
                .build();
        return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
    }

    static String extractJiraDescription(JsonElement descEl) {
        if (descEl == null || descEl.isJsonNull()) {
            return "";
        }
        if (descEl.isJsonPrimitive()) {
            return descEl.getAsString();
        }
        StringBuilder sb = new StringBuilder();
        flattenAdf(descEl, sb);
        return sb.toString().replaceAll("\\n{3,}", "\n\n").trim();
    }

    private static void flattenAdf(JsonElement el, StringBuilder out) {
        if (el == null || el.isJsonNull()) {
            return;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            String type = str(obj, "type");
            if ("text".equals(type) && obj.has("text")) {
                out.append(obj.get("text").getAsString());
                return;
            }
            if ("hardBreak".equals(type)) {
                out.append('\n');
                return;
            }
            if ("listItem".equals(type)) {
                out.append("* ");
            }
            if (obj.has("content") && obj.get("content").isJsonArray()) {
                for (JsonElement child : obj.getAsJsonArray("content")) {
                    flattenAdf(child, out);
                }
            }
            if ("paragraph".equals(type) || "heading".equals(type)
                    || "listItem".equals(type) || "codeBlock".equals(type)) {
                out.append('\n');
            }
        } else if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                flattenAdf(child, out);
            }
        }
    }

    private static String mapJiraStatusToStage(String jiraStatus) {
        String low = jiraStatus == null ? "" : jiraStatus.toLowerCase(Locale.ROOT);
        if (low.contains("qa") || low.contains("review") || low.contains("test")
                || low.contains("done") || low.contains("ready")) {
            return "ready-for-qa";
        }
        return "in-dev";
    }

    private static String normalizeStage(String raw) {
        String low = raw == null ? "" : raw.toLowerCase(Locale.ROOT).trim();
        if (low.contains("qa") || low.contains("ready") || low.contains("automated") || low.contains("stage 2")) {
            return "ready-for-qa";
        }
        return "in-dev";
    }

    private static String inferCapabilityFromLabels(JsonElement labelsEl) {
        if (labelsEl != null && labelsEl.isJsonArray()) {
            for (JsonElement el : labelsEl.getAsJsonArray()) {
                if (el.isJsonPrimitive()) {
                    String clean = el.getAsString().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_");
                    if (!clean.isBlank()) {
                        return clean;
                    }
                }
            }
        }
        return "jira";
    }

    private static String extractFirstHttpUrl(String text) {
        if (text == null || text.isBlank()) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(https?://[^\\s\"'<>)]+)").matcher(text);
        if (!m.find()) {
            return "";
        }
        String raw = m.group(1);
        try {
            URI uri = URI.create(raw);
            return uri.getScheme() + "://" + uri.getAuthority();
        } catch (IllegalArgumentException ignored) {
            return raw;
        }
    }

    private static String describeJiraHttpError(int status, String context) {
        return switch (status) {
            case 401 -> "HTTP 401 Unauthorized — Check Jira Email and API Token.";
            case 403 -> "HTTP 403 Forbidden — Account lacks read permission for '" + context + "'.";
            case 404 -> "HTTP 404 Not Found — Jira ticket or endpoint '" + context + "' does not exist.";
            case 400 -> "HTTP 400 Bad Request — Check your JQL syntax for '" + context + "'.";
            default -> "HTTP " + status + " returned by Jira for '" + context + "'.";
        };
    }

    private static ImportValidationReport failedReport(String type, String label, long size, String message) {
        return new ImportValidationReport(
                type, label, size, "", false, "FAILED", Instant.now().toString(),
                List.of(new ValidationCheck("Upload & Structure Check", "FAIL", message)),
                0, 0, 0, 0, List.of());
    }

    private static String cell(List<String> row, Integer idx) {
        return (idx == null || idx < 0 || idx >= row.size() || row.get(idx) == null) ? "" : row.get(idx).trim();
    }

    private static int colIndexFromRef(String ref) {
        int col = 0;
        for (int i = 0; i < ref.length(); i++) {
            char ch = ref.charAt(i);
            if (ch >= 'A' && ch <= 'Z') {
                col = col * 26 + (ch - 'A' + 1);
            } else if (ch >= 'a' && ch <= 'z') {
                col = col * 26 + (ch - 'a' + 1);
            } else {
                break;
            }
        }
        return Math.max(0, col - 1);
    }

    private static String colRef(int index) {
        int n = index;
        StringBuilder sb = new StringBuilder();
        while (n >= 0) {
            sb.insert(0, (char) ('A' + (n % 26)));
            n = (n / 26) - 1;
        }
        return sb.toString();
    }

    private static void putZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static String xmlEsc(String s) {
        return s == null ? "" : s
                .replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static JsonObject parseJsonObj(String raw) {
        try {
            JsonElement el = GSON.fromJson(raw, JsonElement.class);
            return el != null && el.isJsonObject() ? el.getAsJsonObject() : null;
        } catch (JsonParseException ignored) {
            return null;
        }
    }

    private static String str(JsonObject obj, String key) {
        return obj != null && obj.has(key) && obj.get(key).isJsonPrimitive()
                ? obj.get(key).getAsString() : "";
    }

    private static String normalizeBaseUrl(String raw) {
        return raw == null ? "" : raw.trim().replaceAll("/+$", "");
    }

    private static String firstNonBlank(String primary, String fallback) {
        if (primary != null && !primary.isBlank()) {
            return primary.trim();
        }
        return fallback == null ? "" : fallback.trim();
    }

    private static String shortSha256(byte[] data) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(data);
            return HexFormat.of().formatHex(hash).substring(0, 10);
        } catch (NoSuchAlgorithmException e) {
            return "n/a";
        }
    }
}
