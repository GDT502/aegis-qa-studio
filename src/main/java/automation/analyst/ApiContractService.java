package automation.analyst;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ApiContractService {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private ApiContractService() {
    }

    public record ContractValidationRequest(
            String endpointUrl,
            int expectedStatus,
            String expectedContentType,
            Map<String, String> requiredFields,
            String sampleJsonOverride) {
    }

    public record ContractCheckItem(
            String field,
            String expected,
            String actual,
            String status,
            String detail) {
    }

    public record ContractValidationResult(
            String checkedAt,
            String endpointUrl,
            int actualStatus,
            long latencyMs,
            String verdict,
            int passedChecks,
            int driftChecks,
            String summary,
            List<ContractCheckItem> checks) {
    }

    public static ContractValidationResult validateLive(ContractValidationRequest req) {
        if (req == null) {
            throw new IllegalArgumentException("Contract validation request is required.");
        }
        int expectedStatus = req.expectedStatus() <= 0 ? 200 : req.expectedStatus();
        String expectedCt = req.expectedContentType() == null || req.expectedContentType().isBlank()
                ? "application/json" : req.expectedContentType().trim();
        Map<String, String> required = req.requiredFields() == null
                ? Map.of() : new LinkedHashMap<>(req.requiredFields());

        if (req.sampleJsonOverride() != null && !req.sampleJsonOverride().isBlank()) {
            return validatePayload(
                    req.endpointUrl() == null || req.endpointUrl().isBlank()
                            ? "offline://sample-payload" : req.endpointUrl(),
                    expectedStatus,
                    expectedStatus,
                    expectedCt,
                    expectedCt,
                    1L,
                    required,
                    req.sampleJsonOverride()
            );
        }

        String url = LivePageInspector.validateUrl(req.endpointUrl());
        long start = System.nanoTime();
        try {
            HttpRequest httpReq = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(10))
                    .header("Accept", "application/json, text/html, */*")
                    .GET()
                    .build();
            HttpResponse<String> res = HTTP.send(httpReq, HttpResponse.BodyHandlers.ofString());
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            String actualCt = res.headers().firstValue("Content-Type").orElse("missing");
            return validatePayload(
                    url,
                    expectedStatus,
                    res.statusCode(),
                    expectedCt,
                    actualCt,
                    ms,
                    required,
                    res.body()
            );
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            List<ContractCheckItem> items = List.of(new ContractCheckItem(
                    "HTTP Connectivity", "HTTP " + expectedStatus, "UNREACHABLE", "DRIFT",
                    "Request failed: " + e.getMessage()));
            return new ContractValidationResult(
                    Instant.now().toString(), url, 0, ms, "DRIFT DETECTED", 0, 1,
                    "Could not reach endpoint " + url + ": " + e.getMessage(), items);
        }
    }

    public static ContractValidationResult validatePayload(
            String endpointUrl,
            int expectedStatus,
            int actualStatus,
            String expectedContentType,
            String actualContentType,
            long latencyMs,
            Map<String, String> requiredFields,
            String responseBody) {
        List<ContractCheckItem> items = new ArrayList<>();

        // 1. Status Code
        if (actualStatus == expectedStatus) {
            items.add(new ContractCheckItem(
                    "HTTP Status", String.valueOf(expectedStatus), String.valueOf(actualStatus),
                    "MATCH", "Response status code matches consumer contract."));
        } else {
            items.add(new ContractCheckItem(
                    "HTTP Status", String.valueOf(expectedStatus), String.valueOf(actualStatus),
                    "DRIFT", "Breaking status mismatch! Expected " + expectedStatus + " got " + actualStatus));
        }

        // 2. Content-Type Header
        String ctExpLow = expectedContentType == null ? "" : expectedContentType.toLowerCase(Locale.ROOT);
        String ctActLow = actualContentType == null ? "" : actualContentType.toLowerCase(Locale.ROOT);
        if (ctExpLow.isBlank() || ctActLow.contains(ctExpLow)) {
            items.add(new ContractCheckItem(
                    "Content-Type", expectedContentType, actualContentType,
                    "MATCH", "Content-Type header satisfies contract."));
        } else {
            items.add(new ContractCheckItem(
                    "Content-Type", expectedContentType, actualContentType,
                    "DRIFT", "Expected Content-Type containing '" + expectedContentType + "'."));
        }

        // 3. JSON Field Schema & Type Validation
        if (requiredFields != null && !requiredFields.isEmpty()) {
            try {
                JsonElement root = JsonParser.parseString(responseBody == null ? "" : responseBody);
                if (!root.isJsonObject()) {
                    items.add(new ContractCheckItem(
                            "JSON Root", "object", jsonTypeOf(root), "DRIFT",
                            "Expected JSON object payload at root."));
                } else {
                    JsonObject obj = root.getAsJsonObject();
                    for (Map.Entry<String, String> entry : requiredFields.entrySet()) {
                        String path = entry.getKey().trim();
                        String expectedType = entry.getValue() == null || entry.getValue().isBlank()
                                ? "any" : entry.getValue().trim().toLowerCase(Locale.ROOT);
                        JsonElement resolved = resolvePath(obj, path);
                        if (resolved == null || resolved.isJsonNull()) {
                            items.add(new ContractCheckItem(
                                    path, expectedType, "MISSING", "DRIFT",
                                    "Required contract field '" + path + "' is missing or null."));
                        } else {
                            String actualType = jsonTypeOf(resolved);
                            if ("any".equals(expectedType) || expectedType.equals(actualType)) {
                                items.add(new ContractCheckItem(
                                        path, expectedType, actualType, "MATCH",
                                        "Field present with expected type (" + actualType + ")."));
                            } else {
                                items.add(new ContractCheckItem(
                                        path, expectedType, actualType, "DRIFT",
                                        "Type drift on '" + path + "': expected "
                                                + expectedType + ", got " + actualType + "."));
                            }
                        }
                    }
                }
            } catch (JsonSyntaxException ex) {
                items.add(new ContractCheckItem(
                        "JSON Body", "valid JSON", "MALFORMED", "DRIFT",
                        "Response body is not valid JSON: " + ex.getMessage()));
            }
        }

        int passed = (int) items.stream().filter(i -> "MATCH".equals(i.status())).count();
        int drift = items.size() - passed;
        String verdict = drift == 0 ? "CONTRACT VALID" : "DRIFT DETECTED";
        String summary = drift == 0
                ? String.format("All %d API contract check(s) matched on %s (%d ms).",
                passed, endpointUrl, latencyMs)
                : String.format("Contract Drift Detected on %s: %d breaking mismatch(es), %d matched.",
                endpointUrl, drift, passed);

        return new ContractValidationResult(
                Instant.now().toString(),
                endpointUrl,
                actualStatus,
                latencyMs,
                verdict,
                passed,
                drift,
                summary,
                items
        );
    }

    private static JsonElement resolvePath(JsonObject root, String dottedPath) {
        String[] parts = dottedPath.split("\\.");
        JsonElement current = root;
        for (String part : parts) {
            if (current == null || !current.isJsonObject()) {
                return null;
            }
            current = current.getAsJsonObject().get(part);
        }
        return current;
    }

    private static String jsonTypeOf(JsonElement el) {
        if (el == null || el.isJsonNull()) {
            return "null";
        }
        if (el.isJsonArray()) {
            return "array";
        }
        if (el.isJsonObject()) {
            return "object";
        }
        if (el.isJsonPrimitive()) {
            var p = el.getAsJsonPrimitive();
            if (p.isBoolean()) {
                return "boolean";
            }
            if (p.isNumber()) {
                return "number";
            }
            return "string";
        }
        return "unknown";
    }
}
