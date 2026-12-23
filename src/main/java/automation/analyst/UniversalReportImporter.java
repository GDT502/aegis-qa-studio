package automation.analyst;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class UniversalReportImporter {

    private UniversalReportImporter() {
    }

    public record ImportedTestCase(
            String suite,
            String name,
            String status,
            double durationSeconds,
            String failureMessage) {
    }

    public record ImportedReportSummary(
            String importedAt,
            String detectedFormat,
            String sourceLabel,
            int total,
            int passed,
            int failed,
            int skipped,
            int passRatePercent,
            double totalDurationSeconds,
            String summary,
            List<ImportedTestCase> cases) {
    }

    public static ImportedReportSummary importRaw(String rawContent, String sourceLabel) {
        if (rawContent == null || rawContent.isBlank()) {
            throw new IllegalArgumentException("Paste JUnit XML or Cucumber/Playwright JSON content to import.");
        }
        String trimmed = rawContent.trim();
        String label = (sourceLabel == null || sourceLabel.isBlank()) ? "Uploaded Report" : sourceLabel.trim();
        if (trimmed.startsWith("<")) {
            return parseJunitXml(trimmed, label);
        }
        if (trimmed.startsWith("{") || trimmed.startsWith("[")) {
            return parseJsonReport(trimmed, label);
        }
        throw new IllegalArgumentException(
                "Unsupported report format. Provide JUnit XML (<testsuite...>) or Cucumber/Playwright JSON.");
    }

    public static ImportedReportSummary scanLocalJunitReports(Path projectRoot) {
        Path root = projectRoot.toAbsolutePath().normalize();
        List<ImportedTestCase> allCases = new ArrayList<>();
        int filesRead = 0;

        for (String dirName : List.of(
                "target/universal-reports", "target/surefire-reports", "target/failsafe-reports")) {
            Path dir = root.resolve(dirName);
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.list(dir)) {
                List<Path> xmls = walk
                        .filter(p -> Files.isRegularFile(p)
                                && p.getFileName().toString().endsWith(".xml")
                                && (p.getFileName().toString().startsWith("TEST-")
                                || dirName.endsWith("universal-reports")))
                        .sorted()
                        .toList();
                for (Path xmlFile : xmls) {
                    String content = Files.readString(xmlFile, StandardCharsets.UTF_8);
                    ImportedReportSummary single = parseJunitXml(content, xmlFile.getFileName().toString());
                    allCases.addAll(single.cases());
                    filesRead++;
                }
            } catch (IOException ignored) {
                // Skip unreadable directories.
            }
        }
        return summarize("JUnit XML (Local Workspace)", filesRead + " XML report file(s)", allCases);
    }

    public static ImportedReportSummary parseJunitXml(String xml, String sourceLabel) {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
            factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
            factory.setXIncludeAware(false);
            factory.setExpandEntityReferences(false);

            DocumentBuilder builder = factory.newDocumentBuilder();
            Document doc = builder.parse(new InputSource(new StringReader(xml)));
            NodeList testcases = doc.getElementsByTagName("testcase");

            List<ImportedTestCase> cases = new ArrayList<>();
            for (int i = 0; i < testcases.getLength(); i++) {
                Element tc = (Element) testcases.item(i);
                String suite = tc.getAttribute("classname");
                if (suite == null || suite.isBlank()) {
                    suite = tc.getParentNode() instanceof Element parent
                            ? parent.getAttribute("name") : "Test Suite";
                }
                String name = tc.getAttribute("name");
                double secs = parseDoubleSafe(tc.getAttribute("time"));

                String status = "PASSED";
                String failMsg = "";
                NodeList failures = tc.getElementsByTagName("failure");
                NodeList errors = tc.getElementsByTagName("error");
                NodeList skipped = tc.getElementsByTagName("skipped");
                if (failures.getLength() > 0) {
                    status = "FAILED";
                    failMsg = extractMessage((Element) failures.item(0));
                } else if (errors.getLength() > 0) {
                    status = "FAILED";
                    failMsg = extractMessage((Element) errors.item(0));
                } else if (skipped.getLength() > 0) {
                    status = "SKIPPED";
                    failMsg = extractMessage((Element) skipped.item(0));
                }
                cases.add(new ImportedTestCase(suite, name, status, secs, failMsg));
            }
            return summarize("JUnit XML", sourceLabel, cases);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JUnit XML: " + e.getMessage(), e);
        }
    }

    public static ImportedReportSummary parseJsonReport(String json, String sourceLabel) {
        try {
            JsonElement root = JsonParser.parseString(json);
            List<ImportedTestCase> cases = new ArrayList<>();
            String format = "Universal JSON";

            if (root.isJsonArray()) {
                // Cucumber JSON format
                format = "Cucumber JSON";
                for (JsonElement featEl : root.getAsJsonArray()) {
                    if (!featEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject feat = featEl.getAsJsonObject();
                    String suite = getStr(feat, "name", "Feature");
                    JsonArray elements = feat.getAsJsonArray("elements");
                    if (elements == null) {
                        continue;
                    }
                    for (JsonElement scEl : elements) {
                        if (!scEl.isJsonObject()) {
                            continue;
                        }
                        JsonObject sc = scEl.getAsJsonObject();
                        String name = getStr(sc, "name", "Scenario");
                        String status = "PASSED";
                        String failMsg = "";
                        long durNanos = 0L;
                        JsonArray steps = sc.getAsJsonArray("steps");
                        if (steps != null) {
                            for (JsonElement stEl : steps) {
                                JsonObject res = stEl.getAsJsonObject().getAsJsonObject("result");
                                if (res == null) {
                                    continue;
                                }
                                if (res.has("duration")) {
                                    durNanos += res.get("duration").getAsLong();
                                }
                                String st = getStr(res, "status", "passed").toLowerCase(Locale.ROOT);
                                if ("failed".equals(st)) {
                                    status = "FAILED";
                                    failMsg = getStr(res, "error_message", "Step failed");
                                } else if (("skipped".equals(st) || "pending".equals(st))
                                        && !"FAILED".equals(status)) {
                                    status = "SKIPPED";
                                }
                            }
                        }
                        cases.add(new ImportedTestCase(suite, name, status, durNanos / 1_000_000_000.0, failMsg));
                    }
                }
            } else if (root.isJsonObject()) {
                // Playwright JSON report format ({ suites: [ { title, specs: [...] } ] })
                format = "Playwright JSON";
                JsonObject obj = root.getAsJsonObject();
                JsonArray suites = obj.getAsJsonArray("suites");
                if (suites != null) {
                    collectPlaywrightSuites(suites, "", cases);
                }
            }
            return summarize(format, sourceLabel, cases);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid JSON test report: " + e.getMessage(), e);
        }
    }

    private static void collectPlaywrightSuites(
            JsonArray suites, String parentTitle, List<ImportedTestCase> sink) {
        for (JsonElement sEl : suites) {
            if (!sEl.isJsonObject()) {
                continue;
            }
            JsonObject sObj = sEl.getAsJsonObject();
            String title = getStr(sObj, "title", "Suite");
            String fullSuite = parentTitle.isBlank() ? title : parentTitle + " > " + title;
            JsonArray specs = sObj.getAsJsonArray("specs");
            if (specs != null) {
                for (JsonElement spEl : specs) {
                    if (!spEl.isJsonObject()) {
                        continue;
                    }
                    JsonObject sp = spEl.getAsJsonObject();
                    String name = getStr(sp, "title", "Spec");
                    boolean ok = !sp.has("ok") || sp.get("ok").getAsBoolean();
                    double secs = 0.0;
                    String failMsg = "";
                    JsonArray tests = sp.getAsJsonArray("tests");
                    if (tests != null && !tests.isEmpty()) {
                        JsonObject firstTest = tests.get(0).getAsJsonObject();
                        JsonArray results = firstTest.getAsJsonArray("results");
                        if (results != null && !results.isEmpty()) {
                            JsonObject r0 = results.get(0).getAsJsonObject();
                            if (r0.has("duration")) {
                                secs = r0.get("duration").getAsDouble() / 1000.0;
                            }
                            if (r0.has("error") && r0.get("error").isJsonObject()) {
                                failMsg = getStr(r0.getAsJsonObject("error"), "message", "Assertion failed");
                            }
                        }
                    }
                    sink.add(new ImportedTestCase(fullSuite, name, ok ? "PASSED" : "FAILED", secs, failMsg));
                }
            }
            JsonArray nested = sObj.getAsJsonArray("suites");
            if (nested != null) {
                collectPlaywrightSuites(nested, fullSuite, sink);
            }
        }
    }

    private static ImportedReportSummary summarize(
            String format, String sourceLabel, List<ImportedTestCase> cases) {
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        double dur = 0.0;
        for (ImportedTestCase c : cases) {
            dur += c.durationSeconds();
            switch (c.status()) {
                case "PASSED" -> passed++;
                case "FAILED" -> failed++;
                default -> skipped++;
            }
        }
        int total = cases.size();
        int passPct = total > 0 ? (int) Math.round((passed * 100.0) / total) : 0;
        String summary = total == 0
                ? "No test cases discovered in " + sourceLabel + "."
                : String.format("Imported %d %s test(s) from %s: %d passed (%d%%), %d failed, %d skipped (%.2fs).",
                total, format, sourceLabel, passed, passPct, failed, skipped, dur);
        return new ImportedReportSummary(
                Instant.now().toString(),
                format,
                sourceLabel,
                total,
                passed,
                failed,
                skipped,
                passPct,
                Math.round(dur * 100.0) / 100.0,
                summary,
                cases
        );
    }

    private static String extractMessage(Element el) {
        String msg = el.getAttribute("message");
        if (msg != null && !msg.isBlank()) {
            return msg.trim();
        }
        String text = el.getTextContent();
        if (text == null || text.isBlank()) {
            return "Test failed";
        }
        String firstLine = text.trim().split("\\R")[0];
        return firstLine.length() > 140 ? firstLine.substring(0, 137) + "..." : firstLine;
    }

    private static double parseDoubleSafe(String raw) {
        if (raw == null || raw.isBlank()) {
            return 0.0;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ignored) {
            return 0.0;
        }
    }

    private static String getStr(JsonObject obj, String key, String fallback) {
        return obj.has(key) && !obj.get(key).isJsonNull() ? obj.get(key).getAsString() : fallback;
    }
}
