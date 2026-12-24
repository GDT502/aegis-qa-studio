package automation.analyst;

import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.UniversalReportImporter.ImportedTestCase;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class KarateDslExecutor {

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();
    private static final Pattern QUOTED = Pattern.compile("['\"]([^'\"]+)['\"]");
    private static final Pattern HEADER_PAT = Pattern.compile(
            "header\\s+([A-Za-z0-9-]+)\\s*=\\s*['\"]([^'\"]+)['\"]", Pattern.CASE_INSENSITIVE);
    private static final Pattern STATUS_PAT = Pattern.compile("status\\s+(\\d{3})", Pattern.CASE_INSENSITIVE);
    private static final Pattern TIME_PAT = Pattern.compile(
            "responseTime\\s*<\\s*(\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern METHOD_PAT = Pattern.compile(
            "method\\s+(GET|POST|PUT|PATCH|DELETE|HEAD)", Pattern.CASE_INSENSITIVE);

    private KarateDslExecutor() {
    }

    public static ImportedReportSummary executeFeatureFiles(
            List<Path> featureFiles,
            Path junitXmlOutput,
            Consumer<String> logConsumer) throws IOException {
        List<ImportedTestCase> cases = new ArrayList<>();
        for (Path file : featureFiles) {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            cases.addAll(runSingleFeature(file.getFileName().toString(), lines, logConsumer));
        }

        if (junitXmlOutput != null) {
            if (junitXmlOutput.getParent() != null) {
                Files.createDirectories(junitXmlOutput.getParent());
            }
            Files.writeString(junitXmlOutput, toJunitXml("Karate API DSL Suite", cases), StandardCharsets.UTF_8);
        }

        int passed = (int) cases.stream().filter(c -> "PASSED".equals(c.status())).count();
        int failed = (int) cases.stream().filter(c -> "FAILED".equals(c.status())).count();
        int skipped = cases.size() - passed - failed;
        double totalSecs = cases.stream().mapToDouble(ImportedTestCase::durationSeconds).sum();
        int pct = cases.isEmpty() ? 0 : (int) Math.round((passed * 100.0) / cases.size());

        return new ImportedReportSummary(
                Instant.now().toString(),
                "Karate API DSL (Native)",
                featureFiles.size() + " Karate feature(s)",
                cases.size(),
                passed,
                failed,
                skipped,
                pct,
                Math.round(totalSecs * 100.0) / 100.0,
                String.format("Karate DSL executed %d scenario(s): %d passed (%d%%), %d failed (%.2fs).",
                        cases.size(), passed, pct, failed, totalSecs),
                cases
        );
    }

    private static List<ImportedTestCase> runSingleFeature(
            String fileName, List<String> lines, Consumer<String> log) {
        String featureTitle = fileName;
        String baseUrl = "";
        Map<String, String> bgHeaders = new LinkedHashMap<>();
        boolean inBackground = false;
        String currentScenario = null;
        List<String> currentSteps = new ArrayList<>();
        List<ScenarioSpec> specs = new ArrayList<>();

        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("Feature:")) {
                featureTitle = line.substring("Feature:".length()).trim();
                continue;
            }
            if (line.startsWith("Background:")) {
                inBackground = true;
                currentScenario = null;
                continue;
            }
            if (line.startsWith("Scenario:")) {
                if (currentScenario != null) {
                    specs.add(new ScenarioSpec(currentScenario, new ArrayList<>(currentSteps)));
                }
                inBackground = false;
                currentScenario = line.substring("Scenario:".length()).trim();
                currentSteps.clear();
                continue;
            }
            if (inBackground) {
                if (line.toLowerCase(Locale.ROOT).contains("url ")) {
                    String q = firstQuoted(line);
                    if (!q.isBlank()) {
                        baseUrl = q;
                    }
                }
                Matcher hm = HEADER_PAT.matcher(line);
                if (hm.find()) {
                    bgHeaders.put(hm.group(1), hm.group(2));
                }
            } else if (currentScenario != null) {
                currentSteps.add(line);
            }
        }
        if (currentScenario != null) {
            specs.add(new ScenarioSpec(currentScenario, currentSteps));
        }

        emit(log, "[KARATE] Feature: " + featureTitle + " (" + specs.size() + " scenario(s))");
        List<ImportedTestCase> results = new ArrayList<>();
        for (ScenarioSpec spec : specs) {
            results.add(executeScenario(featureTitle, baseUrl, bgHeaders, spec, log));
        }
        return results;
    }

    private static ImportedTestCase executeScenario(
            String suite,
            String bgUrl,
            Map<String, String> bgHeaders,
            ScenarioSpec spec,
            Consumer<String> log) {
        String url = bgUrl;
        String path = "";
        String method = "GET";
        Map<String, String> headers = new LinkedHashMap<>(bgHeaders);
        Integer expectedStatus = null;
        Long maxResponseMs = null;
        List<String> containsChecks = new ArrayList<>();

        for (String step : spec.steps()) {
            String stripped = step.replaceFirst("^(?i)(?:Given|When|Then|And|But|\\*)\\s+", "").trim();
            String low = stripped.toLowerCase(Locale.ROOT);
            if (low.startsWith("url ")) {
                String q = firstQuoted(stripped);
                if (!q.isBlank()) {
                    url = q;
                }
            } else if (low.startsWith("path ")) {
                path = firstQuoted(stripped);
            } else if (low.startsWith("header ")) {
                Matcher hm = HEADER_PAT.matcher(stripped);
                if (hm.find()) {
                    headers.put(hm.group(1), hm.group(2));
                }
            } else if (low.startsWith("method ")) {
                Matcher mm = METHOD_PAT.matcher(stripped);
                if (mm.find()) {
                    method = mm.group(1).toUpperCase(Locale.ROOT);
                }
            } else if (low.startsWith("status ")) {
                Matcher sm = STATUS_PAT.matcher(stripped);
                if (sm.find()) {
                    expectedStatus = Integer.parseInt(sm.group(1));
                }
            } else if (low.contains("responsetime")) {
                Matcher tm = TIME_PAT.matcher(stripped);
                if (tm.find()) {
                    maxResponseMs = Long.parseLong(tm.group(1));
                }
            } else if (low.startsWith("match") && low.contains("contains")) {
                String q = firstQuoted(stripped);
                if (!q.isBlank()) {
                    containsChecks.add(q);
                }
            }
        }

        String fullUrl = combineUrl(url, path);
        emit(log, "[KARATE] ▶ Scenario: " + spec.name() + " (" + method + " " + fullUrl + ")");
        long start = System.nanoTime();
        try {
            LivePageInspector.validateUrl(fullUrl);
            HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(fullUrl))
                    .timeout(Duration.ofSeconds(12));
            headers.forEach(rb::header);
            if ("POST".equals(method)) {
                rb.POST(HttpRequest.BodyPublishers.ofString("{}"));
            } else if ("PUT".equals(method)) {
                rb.PUT(HttpRequest.BodyPublishers.ofString("{}"));
            } else if ("PATCH".equals(method)) {
                rb.method("PATCH", HttpRequest.BodyPublishers.ofString("{}"));
            } else if ("DELETE".equals(method)) {
                rb.DELETE();
            } else if ("HEAD".equals(method)) {
                rb.method("HEAD", HttpRequest.BodyPublishers.noBody());
            } else {
                rb.GET();
            }
            HttpResponse<String> res = HTTP.send(rb.build(), HttpResponse.BodyHandlers.ofString());
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            double secs = Math.round((ms / 1000.0) * 1000.0) / 1000.0;

            if (expectedStatus != null && res.statusCode() != expectedStatus) {
                String msg = "Expected HTTP " + expectedStatus + " but got HTTP " + res.statusCode();
                emit(log, "[KARATE] ✖ FAIL: " + msg);
                return new ImportedTestCase(suite, spec.name(), "FAILED", secs, msg);
            }
            if (maxResponseMs != null && ms >= maxResponseMs) {
                String msg = "Response time " + ms + "ms exceeded SLA < " + maxResponseMs + "ms";
                emit(log, "[KARATE] ✖ FAIL: " + msg);
                return new ImportedTestCase(suite, spec.name(), "FAILED", secs, msg);
            }
            String body = res.body() == null ? "" : res.body();
            for (String expected : containsChecks) {
                if (!body.contains(expected)) {
                    String msg = "Response body did not contain '" + expected + "'";
                    emit(log, "[KARATE] ✖ FAIL: " + msg);
                    return new ImportedTestCase(suite, spec.name(), "FAILED", secs, msg);
                }
            }
            emit(log, "[KARATE] ✔ PASS: HTTP " + res.statusCode() + " in " + ms + " ms");
            return new ImportedTestCase(suite, spec.name(), "PASSED", secs, "");
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            String msg = "Request error: " + e.getMessage();
            emit(log, "[KARATE] ✖ ERROR: " + msg);
            return new ImportedTestCase(suite, spec.name(), "FAILED", ms / 1000.0, msg);
        }
    }

    private static String toJunitXml(String suiteName, List<ImportedTestCase> cases) {
        long fails = cases.stream().filter(c -> "FAILED".equals(c.status())).count();
        double totalTime = cases.stream().mapToDouble(ImportedTestCase::durationSeconds).sum();
        StringBuilder sb = new StringBuilder();
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
        sb.append(String.format(Locale.ROOT,
                "<testsuite name=\"%s\" tests=\"%d\" failures=\"%d\" time=\"%.3f\">\n",
                escXml(suiteName), cases.size(), fails, totalTime));
        for (ImportedTestCase c : cases) {
            sb.append(String.format(Locale.ROOT,
                    "  <testcase classname=\"%s\" name=\"%s\" time=\"%.3f\"",
                    escXml(c.suite()), escXml(c.name()), c.durationSeconds()));
            if ("FAILED".equals(c.status())) {
                sb.append(">\n    <failure message=\"").append(escXml(c.failureMessage()))
                        .append("\"/>\n  </testcase>\n");
            } else {
                sb.append("/>\n");
            }
        }
        sb.append("</testsuite>\n");
        return sb.toString();
    }

    private static String combineUrl(String base, String path) {
        if (path == null || path.isBlank()) {
            return base;
        }
        if (path.startsWith("http://") || path.startsWith("https://")) {
            return path;
        }
        String cleanBase = base.replaceAll("/+$", "");
        String cleanPath = path.startsWith("/") ? path : "/" + path;
        return cleanBase + cleanPath;
    }

    private static String firstQuoted(String line) {
        Matcher m = QUOTED.matcher(line);
        return m.find() ? m.group(1) : "";
    }

    private static String escXml(String s) {
        if (s == null) {
            return "";
        }
        String cleaned = s.replaceAll("[\\x00-\\x08\\x0B\\x0C\\x0E-\\x1F]", "");
        return cleaned.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static void emit(Consumer<String> log, String line) {
        if (log != null) {
            log.accept(line);
        }
    }

    private record ScenarioSpec(String name, List<String> steps) {
    }
}
