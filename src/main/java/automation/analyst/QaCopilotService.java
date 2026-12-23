package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.SerenityRunSummary;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.EnvironmentProfileStore.EnvironmentProfile;
import automation.analyst.PerformanceMonitorService.PerformanceSnapshot;
import automation.analyst.PerformanceMonitorService.SlowScenarioItem;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.RunHistoryStore.HistoryInsights;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Locale;

public final class QaCopilotService {

    private static final Gson GSON = new Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(12))
            .build();

    private final GeminiAnalystClient geminiClient;

    public QaCopilotService(GeminiAnalystClient geminiClient) {
        this.geminiClient = geminiClient;
    }

    public record CopilotReply(String engine, String answer) {
    }

    public CopilotReply answer(
            String rawQuestion,
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality,
            PerformanceSnapshot perf,
            EnvironmentProfile activeEnv) {
        if (rawQuestion == null || rawQuestion.isBlank()) {
            throw new IllegalArgumentException("Please enter a question for the QA Copilot.");
        }
        String question = rawQuestion.trim();
        String context = buildLiveContext(snapshot, history, quality, perf, activeEnv);

        if (geminiClient != null && geminiClient.isConfigured()) {
            String aiAnswer = callGeminiChat(question, context);
            if (!aiAnswer.isBlank()) {
                return new CopilotReply("Gemini AI (" + geminiClient.configuredModel() + ")", aiAnswer);
            }
        }
        return new CopilotReply("Local QA Copilot ($0)", buildLocalAnswer(question, snapshot, history, quality, perf,
                activeEnv));
    }

    private String callGeminiChat(String question, String context) {
        String apiKey = System.getProperty("gemini.api.key", System.getenv().getOrDefault("GEMINI_API_KEY", ""));
        if (apiKey == null || apiKey.isBlank()) {
            return "";
        }
        String[] models = {geminiClient.configuredModel(), "gemini-flash-lite-latest"};
        String prompt = """
                You are an expert Principal QA Test Analyst embedded inside Serenity Test Analyst Studio.
                Answer the user's question concisely (4-8 bullet points or short paragraphs max) grounded
                strictly in the LIVE STUDIO TELEMETRY below. Do not invent test results not in the data.

                LIVE STUDIO TELEMETRY:
                %s

                USER QUESTION:
                %s
                """.formatted(context, question);

        for (String model : models) {
            try {
                JsonObject body = new JsonObject();
                JsonArray contents = new JsonArray();
                JsonObject msg = new JsonObject();
                JsonArray parts = new JsonArray();
                JsonObject part = new JsonObject();
                part.addProperty("text", prompt);
                parts.add(part);
                msg.add("parts", parts);
                contents.add(msg);
                body.add("contents", contents);

                JsonObject genConfig = new JsonObject();
                genConfig.addProperty("temperature", 0.2);
                genConfig.addProperty("maxOutputTokens", 1024);
                body.add("generationConfig", genConfig);

                String url = "https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent";
                HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                        .timeout(Duration.ofSeconds(30))
                        .header("Content-Type", "application/json")
                        .header("x-goog-api-key", apiKey.trim())
                        .POST(HttpRequest.BodyPublishers.ofString(GSON.toJson(body)))
                        .build();
                HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                if (res.statusCode() == 200) {
                    String text = extractText(res.body());
                    if (!text.isBlank()) {
                        return text.trim();
                    }
                }
            } catch (IOException | InterruptedException ignored) {
                if (ignored instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        return "";
    }

    private static String extractText(String rawJson) {
        try {
            JsonObject root = GSON.fromJson(rawJson, JsonObject.class);
            JsonArray candidates = root.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) {
                return "";
            }
            JsonArray parts = candidates.get(0).getAsJsonObject()
                    .getAsJsonObject("content").getAsJsonArray("parts");
            for (JsonElement el : parts) {
                JsonObject p = el.getAsJsonObject();
                if (p.has("thought") && p.get("thought").getAsBoolean()) {
                    continue;
                }
                if (p.has("text")) {
                    return p.get("text").getAsString();
                }
            }
        } catch (RuntimeException ignored) {
            return "";
        }
        return "";
    }

    static String buildLocalAnswer(
            String question,
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality,
            PerformanceSnapshot perf,
            EnvironmentProfile env) {
        String q = question.toLowerCase(Locale.ROOT);
        SerenityRunSummary run = snapshot.latestRun();
        int failures = run.failed() + run.broken();
        int heals = snapshot.healingEvents() == null ? 0 : snapshot.healingEvents().size();

        if (q.contains("slow") || q.contains("perf") || q.contains("latency") || q.contains("cpu")
                || q.contains("heap")) {
            StringBuilder sb = new StringBuilder();
            if (perf != null) {
                sb.append(String.format("Performance Snapshot (%s):\n", env != null ? env.name() : "QA"));
                sb.append(String.format("- Scenario p95 latency: %d ms (p50: %d ms, throughput: %.1f/min)\n",
                        perf.scenarioMetrics().p95Ms(), perf.scenarioMetrics().p50Ms(),
                        perf.scenarioMetrics().scenariosPerMinute()));
                sb.append(String.format("- Studio Host: CPU %.1f%% | JVM Heap %d/%d MB (%.1f%%)\n",
                        perf.currentSystem().cpuPercent(), perf.currentSystem().heapUsedMb(),
                        perf.currentSystem().heapMaxMb(), perf.currentSystem().heapPercent()));
                List<SlowScenarioItem> slow = perf.scenarioMetrics().slowestScenarios();
                if (!slow.isEmpty()) {
                    sb.append("- Slowest scenarios:\n");
                    for (int i = 0; i < Math.min(3, slow.size()); i++) {
                        SlowScenarioItem s = slow.get(i);
                        sb.append(String.format("  • %s (%d ms — %s)\n",
                                s.scenarioName(), s.durationMs(), s.result()));
                    }
                }
            }
            return sb.toString().trim();
        }

        if (q.contains("clone") || q.contains("fast") || q.contains("speed") || q.contains("roi")) {
            String bench = history != null ? history.speedBenchmark().summary() : "No runs recorded yet.";
            int count = history != null ? history.runs().size() : 0;
            return "Elastic Analyst Speed Benchmark (" + count + " recorded run(s)):\n- " + bench
                    + "\n- Tip: Run once with 1 Analyst and once with Runtime Auto-Clone to compare live ROI.";
        }

        if (q.contains("heal") || q.contains("locator") || q.contains("broken")) {
            if (heals == 0) {
                return "No stale/healed locators recorded in the latest run. Run @self-healing to verify recovery.";
            }
            StringBuilder sb = new StringBuilder("Self-Healing Summary (" + heals + " alert(s)):\n");
            snapshot.healingEvents().forEach(e -> sb.append(String.format(
                    "- %s: %s -> %s via %s (%.0f%%)\n",
                    e.targetName(), e.failedLocator(), e.healedLocator(), e.strategy(), e.confidence() * 100)));
            sb.append("Use Tab 5 (Self-Healing & Debug) -> 'Preview & Fix Code' to patch in 1 click.");
            return sb.toString().trim();
        }

        if (q.contains("cover") || q.contains("feature") || q.contains("password") || q.contains("checkout")
                || q.contains("auth")) {
            StringBuilder sb = new StringBuilder(String.format(
                    "Workspace Coverage (%d feature files, %d reusable steps):\n",
                    snapshot.features().size(), snapshot.stepPatterns().size()));
            for (FeatureSummary f : snapshot.features()) {
                sb.append(String.format("- %s (%s): %d scenario(s)\n",
                        f.featureTitle(), f.capability(), f.scenarios().size()));
            }
            return sb.toString().trim();
        }

        // Default: Executive Release Readiness Summary
        String verdict = run.total() == 0 ? "NOT RUN"
                : (failures > 0 ? "NO-GO" : (heals > 0 || run.pending() > 0 ? "CONDITIONAL GO" : "GO"));
        StringBuilder sb = new StringBuilder();
        sb.append(String.format("Release Readiness Verdict: %s (Environment: %s)\n",
                verdict, env != null ? env.name() : "QA"));
        sb.append(String.format("- Latest Run: %d passed / %d total (%d failed, %d pending)\n",
                run.passed(), run.total(), failures, run.pending()));
        sb.append(String.format("- Self-Healing Alerts: %d locator(s) healed\n", heals));
        for (StageSummary st : snapshot.sprintStages()) {
            sb.append(String.format("- %s: %d scenario(s) (%d pass, %d fail)\n",
                    st.label(), st.totalScenarios(), st.latestPassed(), st.latestFailed()));
        }
        if (history != null && !history.flakyScenarios().isEmpty()) {
            sb.append("- Flaky Scenarios Detected: ").append(history.flakyScenarios().size()).append("\n");
        }
        return sb.toString().trim();
    }

    private static String buildLiveContext(
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality,
            PerformanceSnapshot perf,
            EnvironmentProfile env) {
        StringBuilder sb = new StringBuilder();
        sb.append("Active Environment: ")
                .append(env == null ? "QA" : env.name() + " (" + env.baseUrl() + ")").append("\n");
        sb.append("Features: ").append(snapshot.features().size())
                .append(" | Reusable Steps: ").append(snapshot.stepPatterns().size()).append("\n");
        SerenityRunSummary r = snapshot.latestRun();
        sb.append(String.format("Latest Run: %d total, %d passed, %d failed, %d broken, %d pending%n",
                r.total(), r.passed(), r.failed(), r.broken(), r.pending()));
        sb.append("Sprint Stages:\n");
        for (StageSummary s : snapshot.sprintStages()) {
            sb.append(String.format("  - %s: %d total (%d pass, %d fail, %d pending)%n",
                    s.label(), s.totalScenarios(), s.latestPassed(), s.latestFailed(), s.latestPending()));
        }
        sb.append("Self-Healing Alerts: ")
                .append(snapshot.healingEvents() == null ? 0 : snapshot.healingEvents().size()).append("\n");
        if (history != null) {
            sb.append("Speed Benchmark: ").append(history.speedBenchmark().summary()).append("\n");
            sb.append("Flaky Scenarios: ").append(history.flakyScenarios().size()).append("\n");
        }
        if (perf != null) {
            sb.append(String.format("Perf: p95=%dms, CPU=%.1f%%, Heap=%d/%dMB%n",
                    perf.scenarioMetrics().p95Ms(), perf.currentSystem().cpuPercent(),
                    perf.currentSystem().heapUsedMb(), perf.currentSystem().heapMaxMb()));
        }
        if (quality != null) {
            sb.append("Accessibility Audits: ").append(quality.accessibilityReports().size())
                    .append(" | Visual Baselines: ").append(quality.visualReports().size()).append("\n");
        }
        return sb.toString();
    }
}
