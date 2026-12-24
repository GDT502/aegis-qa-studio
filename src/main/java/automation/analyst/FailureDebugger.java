package automation.analyst;

import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class FailureDebugger {

    private static final Gson GSON = new Gson();
    private final Path projectRoot;

    public FailureDebugger(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record FailureDiagnosis(
            String scenarioName,
            String featureName,
            String result,
            String rootCauseCategory,
            String severity,
            String errorMessage,
            String failingStep,
            String screenshotUrl,
            String explanation,
            String recommendedFix,
            String jiraMarkdownTicket) {
    }

    public List<FailureDiagnosis> inspectLatestFailures() {
        Path aegisDir = projectRoot.resolve("target/site/aegis-reports");
        if (!Files.isDirectory(aegisDir)) {
            return List.of();
        }
        Path polyglotRunJson = aegisDir.resolve(UnifiedHtmlReportGenerator.POLYGLOT_SUMMARY_JSON);
        if (Files.isRegularFile(polyglotRunJson)) {
            try {
                TestRunSummary poly = GSON.fromJson(
                        Files.readString(polyglotRunJson, StandardCharsets.UTF_8),
                        TestRunSummary.class
                );
                if (poly != null && poly.outcomes() != null) {
                    List<FilmstripService.ScenarioFilmstrip> strips =
                            new FilmstripService(projectRoot).scanFilmstrips();
                    List<FailureDiagnosis> polyFailures = new ArrayList<>();
                    for (OutcomeSummary o : poly.outcomes()) {
                        String res = o.result() == null ? "" : o.result().trim().toUpperCase(Locale.ROOT);
                        boolean isFail = "FAILURE".equals(res) || "ERROR".equals(res)
                                || "COMPROMISED".equals(res) || "FAILED".equals(res);
                        if (isFail) {
                            String shotUrl = "";
                            for (FilmstripService.ScenarioFilmstrip strip : strips) {
                                if (UnifiedHtmlReportGenerator.namesMatch(o.name(), strip.scenarioName())
                                        && !strip.frames().isEmpty()) {
                                    shotUrl = strip.frames().get(strip.frames().size() - 1).imageUrl();
                                    break;
                                }
                            }
                            polyFailures.add(classifyFailure(
                                    o.name(),
                                    o.featureName(),
                                    o.result(),
                                    o.errorMessage(),
                                    o.featureName() + " :: " + o.name(),
                                    shotUrl,
                                    List.of("Re-run in " + (poly.engine() == null ? "selected engine" : poly.engine()))
                            ));
                        }
                    }
                    return polyFailures;
                }
            } catch (IOException | JsonParseException ignored) {
                // Fall back to Aegis JSON scan
            }
        }
        List<FailureDiagnosis> diagnoses = new ArrayList<>();
        try (Stream<Path> files = Files.list(aegisDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            for (Path file : jsonFiles) {
                FailureDiagnosis diag = parseFailureFile(file);
                if (diag != null) {
                    diagnoses.add(diag);
                }
            }
        } catch (IOException ignored) {
            return List.of();
        }
        return diagnoses;
    }

    public static FailureDiagnosis classifyFailure(
            String scenarioName,
            String featureName,
            String result,
            String errorMessage,
            String failingStep,
            String screenshotUrl,
            List<String> reproSteps) {
        String err = errorMessage == null ? "" : errorMessage;
        String lower = err.toLowerCase(Locale.ROOT);

        String category;
        String severity;
        String explanation;
        String fix;

        if (lower.contains("nosuchelement") || lower.contains("staleelement")
                || lower.contains("not visible") || lower.contains("element not interactable")) {
            category = "Stale Locator / UI Drift";
            severity = "Medium";
            explanation = "The browser could not locate or interact with a target UI element. "
                    + "This usually indicates a renamed selector or changed DOM structure.";
            fix = "Enable Self-Healing (Tab 3/4) to auto-discover the updated selector, or verify "
                    + "the Dev data-test contract for this screen.";
        } else if (lower.contains("timeout") || lower.contains("connection refused")
                || lower.contains("unknownhost") || lower.contains("503") || lower.contains("502")) {
            category = "Environment / Network Outage";
            severity = "High";
            explanation = "The target environment or downstream service timed out or was unreachable.";
            fix = "Verify QA environment health, network connectivity, and re-run only failed scenarios.";
        } else if (lower.contains("not yet implemented") || lower.contains("pendingexception")
                || lower.contains("featureavailability")) {
            category = "Not Yet Built (In-Dev Backlog)";
            severity = "Low";
            explanation = "This scenario verifies an upcoming sprint feature not yet deployed to QA.";
            fix = "Keep tagged @pending @stage:In_Dev_Backlog until Dev completes the PR handoff.";
        } else if (lower.contains("ambiguousstep") || lower.contains("duplicatestep")
                || lower.contains("undefinedstep")) {
            category = "Test Automation Glue Issue";
            severity = "Low";
            explanation = "Cucumber step definition wiring conflict or missing step method.";
            fix = "Remove duplicate step annotation or regenerate glue via Tab 1.";
        } else {
            category = "Product Bug (Assertion Mismatch)";
            severity = "High";
            explanation = "The application behavior did not match the expected Acceptance Criteria assertion.";
            fix = "Log a defect ticket with the steps and screenshot below and assign to the feature team.";
        }

        String ticket = buildBugTicketMarkdown(
                scenarioName, featureName, category, severity, err, failingStep, screenshotUrl, reproSteps, fix);

        return new FailureDiagnosis(
                scenarioName,
                featureName,
                result,
                category,
                severity,
                err,
                failingStep,
                screenshotUrl,
                explanation,
                fix,
                ticket
        );
    }

    private static String buildBugTicketMarkdown(
            String scenarioName,
            String featureName,
            String category,
            String severity,
            String errorMessage,
            String failingStep,
            String screenshotUrl,
            List<String> reproSteps,
            String recommendedFix) {
        StringBuilder md = new StringBuilder();
        md.append("## [QA Defect] ").append(scenarioName).append("\n\n");
        md.append("- **Feature:** ").append(featureName == null || featureName.isBlank() ? "N/A" : featureName)
                .append("\n");
        md.append("- **Root Cause Classification:** ").append(category).append("\n");
        md.append("- **Severity:** ").append(severity).append("\n");
        if (failingStep != null && !failingStep.isBlank()) {
            md.append("- **Failing Step:** `").append(failingStep).append("`\n");
        }
        if (screenshotUrl != null && !screenshotUrl.isBlank()) {
            md.append("- **Aegis Screenshot:** `").append(screenshotUrl).append("`\n");
        }
        md.append("\n### Steps to Reproduce\n");
        if (reproSteps == null || reproSteps.isEmpty()) {
            md.append("1. Execute scenario `").append(scenarioName).append("`\n");
        } else {
            for (int i = 0; i < reproSteps.size(); i++) {
                md.append(i + 1).append(". ").append(reproSteps.get(i)).append("\n");
            }
        }
        md.append("\n### Actual Error\n```\n")
                .append(errorMessage == null || errorMessage.isBlank() ? "(no error text)" : errorMessage)
                .append("\n```\n\n### Recommended Action\n").append(recommendedFix).append("\n");
        return md.toString();
    }

    private FailureDiagnosis parseFailureFile(Path jsonFile) {
        try {
            String raw = Files.readString(jsonFile, StandardCharsets.UTF_8);
            JsonObject obj = GSON.fromJson(raw, JsonObject.class);
            if (obj == null || !obj.has("result")) {
                return null;
            }
            String result = str(obj, "result");
            if (!"FAILURE".equalsIgnoreCase(result)
                    && !"ERROR".equalsIgnoreCase(result)
                    && !"COMPROMISED".equalsIgnoreCase(result)) {
                return null;
            }
            String scenarioName = str(obj, "title");
            String featureName = obj.has("userStory") && obj.get("userStory").isJsonObject()
                    ? str(obj.getAsJsonObject("userStory"), "storyName")
                    : "";
            String errorMsg = str(obj, "testFailureMessage");
            List<String> steps = new ArrayList<>();
            String failingStep = "";
            String screenshotUrl = "";

            if (obj.has("testSteps") && obj.get("testSteps").isJsonArray()) {
                JsonArray arr = obj.getAsJsonArray("testSteps");
                for (JsonElement el : arr) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject stepObj = el.getAsJsonObject();
                    String desc = str(stepObj, "description");
                    if (!desc.isBlank()) {
                        steps.add(desc);
                    }
                    String stepRes = str(stepObj, "result");
                    if (failingStep.isBlank()
                            && ("FAILURE".equalsIgnoreCase(stepRes) || "ERROR".equalsIgnoreCase(stepRes))) {
                        failingStep = desc;
                    }
                    if (stepObj.has("screenshots") && stepObj.get("screenshots").isJsonArray()) {
                        JsonArray shots = stepObj.getAsJsonArray("screenshots");
                        for (JsonElement shot : shots) {
                            if (shot.isJsonObject()) {
                                String png = str(shot.getAsJsonObject(), "screenshot");
                                if (!png.isBlank()) {
                                    screenshotUrl = "/reports/" + png;
                                }
                            }
                        }
                    }
                }
            }
            return classifyFailure(scenarioName, featureName, result, errorMsg, failingStep, screenshotUrl, steps);
        } catch (IOException | JsonParseException | IllegalStateException ignored) {
            return null;
        }
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        return obj.get(key).getAsString();
    }
}
