package automation.analyst;

import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.FailureEvidenceStore.ConsoleEntry;
import automation.analyst.FailureEvidenceStore.NetworkFailure;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.ScenarioStability;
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
            String jiraMarkdownTicket,
            String pageUrl,
            String evidenceSummary,
            List<ConsoleEntry> consoleErrors,
            List<NetworkFailure> networkFailures,
            String domSnippet,
            String stabilityStatus,
            boolean quarantined) {
    }

    public List<FailureDiagnosis> inspectLatestFailures() {
        return inspectLatestFailures(null);
    }

    public List<FailureDiagnosis> inspectLatestFailures(HistoryInsights history) {
        List<ScenarioEvidence> evidences = new FailureEvidenceStore(projectRoot).loadAll();
        Path activeTriageJson = projectRoot.resolve(".analyst-data/active-triage.json");
        Path aegisDir = projectRoot.resolve("target/site/aegis-reports");
        Path summarySource = Files.isRegularFile(activeTriageJson)
                ? activeTriageJson
                : (Files.isDirectory(aegisDir)
                        ? aegisDir.resolve(UnifiedHtmlReportGenerator.POLYGLOT_SUMMARY_JSON)
                        : null);
        if (summarySource != null && Files.isRegularFile(summarySource)) {
            try {
                TestRunSummary poly = GSON.fromJson(
                        Files.readString(summarySource, StandardCharsets.UTF_8),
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
                            ScenarioEvidence ev = FailureEvidenceStore.matchEvidence(o.name(), evidences);
                            ScenarioStability stab = matchStability(o.name(), history);
                            polyFailures.add(classifyFailure(
                                    o.name(),
                                    o.featureName(),
                                    o.result(),
                                    o.errorMessage(),
                                    o.featureName() + " :: " + o.name(),
                                    shotUrl,
                                    List.of("Re-run in " + (poly.engine() == null ? "selected engine" : poly.engine())),
                                    ev,
                                    stab == null ? "NEW_FAILURE" : stab.classification(),
                                    stab != null && stab.quarantined()
                            ));
                        }
                    }
                    return polyFailures;
                }
            } catch (IOException | JsonParseException ignored) {
                // Fall back to Aegis JSON scan
            }
        }
        if (!Files.isDirectory(aegisDir)) {
            return List.of();
        }
        List<FailureDiagnosis> diagnoses = new ArrayList<>();
        try (Stream<Path> files = Files.list(aegisDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            for (Path file : jsonFiles) {
                FailureDiagnosis diag = parseFailureFile(file, evidences, history);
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
        return classifyFailure(
                scenarioName, featureName, result, errorMessage, failingStep,
                screenshotUrl, reproSteps, null, "NEW_FAILURE", false);
    }

    public static FailureDiagnosis classifyFailure(
            String scenarioName,
            String featureName,
            String result,
            String errorMessage,
            String failingStep,
            String screenshotUrl,
            List<String> reproSteps,
            ScenarioEvidence evidence,
            String stabilityStatus,
            boolean quarantined) {
        String err = errorMessage == null ? "" : errorMessage;
        String lower = err.toLowerCase(Locale.ROOT);
        List<ConsoleEntry> consoleErrors = evidence != null && evidence.consoleErrors() != null
                ? evidence.consoleErrors() : List.of();
        List<NetworkFailure> networkFailures = evidence != null && evidence.networkFailures() != null
                ? evidence.networkFailures() : List.of();
        String pageUrl = evidence == null || evidence.pageUrl() == null ? "" : evidence.pageUrl();
        String domSnippet = evidence == null || evidence.domSnippet() == null ? "" : evidence.domSnippet();
        String resolvedShot = (screenshotUrl == null || screenshotUrl.isBlank())
                && evidence != null && evidence.screenshotUrl() != null && !evidence.screenshotUrl().isBlank()
                ? evidence.screenshotUrl()
                : (screenshotUrl == null ? "" : screenshotUrl);
        String evSummary = evidence != null && evidence.hasSignals()
                ? (evidence.summary() == null || evidence.summary().isBlank()
                        ? FailureEvidenceStore.buildSummary(consoleErrors, networkFailures)
                        : evidence.summary())
                : "";

        NetworkFailure server5xx = networkFailures.stream()
                .filter(n -> n != null && n.status() >= 500 && n.status() < 600)
                .findFirst().orElse(null);
        NetworkFailure auth4xx = networkFailures.stream()
                .filter(n -> n != null && (n.status() == 401 || n.status() == 403))
                .findFirst().orElse(null);
        NetworkFailure droppedNet = networkFailures.stream()
                .filter(n -> n != null && n.status() == 0)
                .findFirst().orElse(null);
        ConsoleEntry uncaughtJs = consoleErrors.stream()
                .filter(c -> c != null && ("PAGEERROR".equalsIgnoreCase(c.level())
                        || "UNHANDLED_REJECTION".equalsIgnoreCase(c.level())
                        || (c.message() != null && (c.message().contains("TypeError")
                        || c.message().contains("ReferenceError")))))
                .findFirst().orElse(null);

        String category;
        String severity;
        String explanation;
        String fix;

        if (server5xx != null) {
            category = "Backend / API Error (HTTP " + server5xx.status() + ")";
            severity = "High";
            explanation = "Captured a failing backend response (" + server5xx.method() + " "
                    + server5xx.url() + " returned HTTP " + server5xx.status()
                    + ") during this scenario. The UI failure is a downstream symptom of a server error.";
            fix = "Inspect backend service logs for " + server5xx.method() + " " + server5xx.url()
                    + " (HTTP " + server5xx.status() + ") and file a high-priority backend defect.";
        } else if (auth4xx != null) {
            category = "Auth / Session Failure (HTTP " + auth4xx.status() + ")";
            severity = "High";
            explanation = "Browser network telemetry recorded an authorization failure ("
                    + auth4xx.method() + " " + auth4xx.url() + " -> HTTP " + auth4xx.status() + ").";
            fix = "Verify test user credentials, session cookie expiry, CSRF headers, or RBAC permissions.";
        } else if (uncaughtJs != null) {
            category = "Frontend JS Exception";
            severity = "High";
            explanation = "Browser console captured an uncaught JavaScript error: \""
                    + truncate(uncaughtJs.message(), 180) + "\".";
            fix = "Attach the console stack trace below to a frontend bug ticket "
                    + "and verify null-safety in the UI bundle.";
        } else if (droppedNet != null || lower.contains("timeout") || lower.contains("connection refused")
                || lower.contains("unknownhost") || lower.contains("503") || lower.contains("502")) {
            category = "Environment / Network Outage";
            severity = "High";
            explanation = droppedNet != null
                    ? "Network request failed or was aborted (" + droppedNet.method() + " " + droppedNet.url()
                            + (droppedNet.errorText().isBlank() ? "" : ": " + droppedNet.errorText()) + ")."
                    : "The target environment or downstream service timed out or was unreachable.";
            fix = "Verify QA environment health, network connectivity, and re-run only failed scenarios.";
        } else if (lower.contains("nosuchelement") || lower.contains("staleelement")
                || lower.contains("not visible") || lower.contains("element not interactable")) {
            category = "Stale Locator / UI Drift";
            severity = "Medium";
            explanation = "The browser could not locate or interact with a target UI element. "
                    + "This usually indicates a renamed selector or changed DOM structure.";
            fix = "Enable Self-Healing (Tab 3/4) to auto-discover the updated selector, or verify "
                    + "the Dev data-test contract for this screen.";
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
            fix = "Log a defect ticket with the steps, evidence telemetry, and screenshot below.";
        }

        String normalizedStability = stabilityStatus == null || stabilityStatus.isBlank()
                ? "NEW_FAILURE" : stabilityStatus;
        String ticket = buildBugTicketMarkdown(
                scenarioName, featureName, category, severity, err, failingStep, resolvedShot,
                reproSteps, fix, pageUrl, consoleErrors, networkFailures, domSnippet,
                normalizedStability, quarantined);

        return new FailureDiagnosis(
                scenarioName,
                featureName,
                result,
                category,
                severity,
                err,
                failingStep,
                resolvedShot,
                explanation,
                fix,
                ticket,
                pageUrl,
                evSummary,
                consoleErrors,
                networkFailures,
                domSnippet,
                normalizedStability,
                quarantined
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
            String recommendedFix,
            String pageUrl,
            List<ConsoleEntry> consoleErrors,
            List<NetworkFailure> networkFailures,
            String domSnippet,
            String stabilityStatus,
            boolean quarantined) {
        StringBuilder md = new StringBuilder();
        md.append("## [QA Defect] ").append(scenarioName).append("\n\n");
        md.append("- **Feature:** ").append(featureName == null || featureName.isBlank() ? "N/A" : featureName)
                .append("\n");
        md.append("- **Root Cause Classification:** ").append(category).append("\n");
        md.append("- **Severity:** ").append(severity).append("\n");
        if (stabilityStatus != null && !"NEW_FAILURE".equals(stabilityStatus)) {
            md.append("- **Stability Triage:** ").append(stabilityStatus)
                    .append(quarantined ? " (Quarantined)" : "").append("\n");
        }
        if (pageUrl != null && !pageUrl.isBlank()) {
            md.append("- **Page URL:** `").append(pageUrl).append("`\n");
        }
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
                .append("\n```\n");

        if (networkFailures != null && !networkFailures.isEmpty()) {
            md.append("\n### Failed Network Requests\n");
            md.append("| Status | Method | URL | Duration |\n|---|---|---|---|\n");
            int limit = Math.min(10, networkFailures.size());
            for (int i = 0; i < limit; i++) {
                NetworkFailure n = networkFailures.get(i);
                String st = n.status() > 0 ? String.valueOf(n.status()) : "ERR";
                md.append("| `").append(st).append("` | `").append(n.method()).append("` | `")
                        .append(n.url()).append("` | ").append(n.durationMs()).append(" ms |\n");
            }
        }

        if (consoleErrors != null && !consoleErrors.isEmpty()) {
            md.append("\n### Browser Console Errors\n");
            int limit = Math.min(10, consoleErrors.size());
            for (int i = 0; i < limit; i++) {
                ConsoleEntry c = consoleErrors.get(i);
                md.append("- **[").append(c.level()).append("]** `").append(truncate(c.message(), 240)).append("`\n");
            }
        }

        if (domSnippet != null && !domSnippet.isBlank()) {
            md.append("\n### Captured Page / Error Banner\n```\n")
                    .append(truncate(domSnippet, 500)).append("\n```\n");
        }

        md.append("\n### Recommended Action\n").append(recommendedFix).append("\n");
        return md.toString();
    }

    private FailureDiagnosis parseFailureFile(
            Path jsonFile,
            List<ScenarioEvidence> evidences,
            HistoryInsights history) {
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
            ScenarioEvidence ev = FailureEvidenceStore.matchEvidence(scenarioName, evidences);
            ScenarioStability stab = matchStability(scenarioName, history);
            return classifyFailure(
                    scenarioName, featureName, result, errorMsg, failingStep, screenshotUrl, steps,
                    ev, stab == null ? "NEW_FAILURE" : stab.classification(),
                    stab != null && stab.quarantined());
        } catch (IOException | JsonParseException | IllegalStateException ignored) {
            return null;
        }
    }

    private static ScenarioStability matchStability(String scenarioName, HistoryInsights history) {
        if (history == null || history.scenarioStability() == null || scenarioName == null) {
            return null;
        }
        for (ScenarioStability s : history.scenarioStability()) {
            if (UnifiedHtmlReportGenerator.namesMatch(scenarioName, s.scenarioName())) {
                return s;
            }
        }
        return null;
    }

    private static String truncate(String raw, int max) {
        if (raw == null) {
            return "";
        }
        return raw.length() <= max ? raw : raw.substring(0, max) + "...";
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        return obj.get(key).getAsString();
    }
}
