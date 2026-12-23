package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.SerenityRunSummary;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.UniversalReportImporter.ImportedTestCase;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

public final class UnifiedHtmlReportGenerator {

    public static final String POLYGLOT_SUMMARY_JSON = "aegis-polyglot-run.json";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private UnifiedHtmlReportGenerator() {
    }

    public static SerenityRunSummary publishPolyglotReport(
            Path projectRoot,
            String engineId,
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported) throws IOException {
        Path reportDir = projectRoot.toAbsolutePath().normalize().resolve("target/site/serenity");
        Files.createDirectories(reportDir);
        cleanStaleSerenityJson(reportDir);

        List<FeatureSummary> workspaceFeatures = new WorkspaceScanner(projectRoot).scanFeatures();
        List<OutcomeSummary> outcomes = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int pending = 0;

        for (ImportedTestCase tc : imported.cases()) {
            String normalizedResult = switch (tc.status()) {
                case "PASSED" -> {
                    passed++;
                    yield "SUCCESS";
                }
                case "FAILED" -> {
                    failed++;
                    yield "FAILURE";
                }
                default -> {
                    pending++;
                    yield "PENDING";
                }
            };
            long durMs = Math.max(1L, Math.round(tc.durationSeconds() * 1000.0));
            List<String> tags = resolveScenarioTags(engineId, tc.name(), workspaceFeatures);
            outcomes.add(new OutcomeSummary(
                    tc.name(),
                    tc.suite(),
                    normalizedResult,
                    durMs,
                    tc.failureMessage() == null ? "" : tc.failureMessage(),
                    tags,
                    1
            ));
        }

        int total = passed + failed + pending;
        String executedAt = Instant.now().toString();
        SerenityRunSummary runSummary = new SerenityRunSummary(
                total,
                passed,
                failed,
                0,
                pending,
                true,
                true,
                outcomes,
                engineLabel,
                targetUrl == null ? "" : targetUrl,
                executedAt
        );

        Files.writeString(
                reportDir.resolve(POLYGLOT_SUMMARY_JSON),
                GSON.toJson(runSummary),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("index.html"),
                renderInteractiveHtml(engineLabel, targetUrl, imported, runSummary),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("serenity-summary.html"),
                renderExecutiveSummaryHtml(engineLabel, targetUrl, imported, runSummary),
                StandardCharsets.UTF_8
        );
        return runSummary;
    }

    private static String renderInteractiveHtml(
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported,
            SerenityRunSummary summary) {
        int passPct = summary.total() > 0
                ? (int) Math.round((summary.passed() * 100.0) / summary.total()) : 0;
        Map<String, List<OutcomeSummary>> bySuite = new LinkedHashMap<>();
        for (OutcomeSummary o : summary.outcomes()) {
            bySuite.computeIfAbsent(o.featureName(), k -> new ArrayList<>()).add(o);
        }

        StringBuilder suitesHtml = new StringBuilder();
        for (Map.Entry<String, List<OutcomeSummary>> entry : bySuite.entrySet()) {
            long sPass = entry.getValue().stream().filter(o -> "SUCCESS".equals(o.result())).count();
            long sFail = entry.getValue().stream().filter(o -> "FAILURE".equals(o.result())).count();
            suitesHtml.append("<div class=\"suite\"><div class=\"suite-head\"><strong>")
                    .append(esc(entry.getKey())).append("</strong><span>")
                    .append(sPass).append("/").append(entry.getValue().size()).append(" passed")
                    .append(sFail > 0 ? " • " + sFail + " failed" : "")
                    .append("</span></div><table><thead><tr><th>Status</th><th>Test Case</th>")
                    .append("<th>Duration</th><th>Detail</th></tr></thead><tbody>");
            for (OutcomeSummary o : entry.getValue()) {
                String cls = "SUCCESS".equals(o.result()) ? "ok"
                        : ("FAILURE".equals(o.result()) ? "bad" : "warn");
                suitesHtml.append("<tr class=\"row-item\" data-status=\"").append(cls).append("\">")
                        .append("<td><span class=\"badge ").append(cls).append("\">")
                        .append(esc(o.result())).append("</span></td>")
                        .append("<td><strong>").append(esc(o.name())).append("</strong></td>")
                        .append("<td>").append(o.durationMs()).append(" ms</td>")
                        .append("<td>").append(o.errorMessage().isBlank()
                                ? "Passed all assertions" : esc(o.errorMessage())).append("</td></tr>");
            }
            suitesHtml.append("</tbody></table></div>");
        }

        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="UTF-8">
                <title>Aegis QA Interactive Test Report — %s</title>
                <style>
                  body{font-family:system-ui,-apple-system,sans-serif;margin:0;background:#0b1120;color:#e2e8f0;}
                  .wrap{max-width:1180px;margin:0 auto;padding:24px;}
                  .hero{display:flex;justify-content:space-between;align-items:center;gap:16px;flex-wrap:wrap;
                    background:#151f33;border:1px solid #26334d;border-radius:14px;
                    padding:20px 24px;margin-bottom:18px;}
                  h1{margin:0;font-size:21px;} .sub{color:#94a3b8;font-size:13px;margin-top:4px;}
                  .kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));
                    gap:10px;margin-bottom:18px;}
                  .kpi{background:#151f33;border:1px solid #26334d;border-radius:10px;padding:14px;text-align:center;}
                  .kpi strong{display:block;font-size:24px;} .kpi span{font-size:12px;color:#94a3b8;}
                  .toolbar{display:flex;gap:8px;margin-bottom:14px;flex-wrap:wrap;}
                  .toolbar input{flex:1;min-width:220px;padding:8px 12px;border-radius:8px;border:1px solid #26334d;
                    background:#0f172a;color:#f1f5f9;}
                  .btn{padding:7px 12px;border-radius:8px;border:1px solid #26334d;background:#1e293b;color:#e2e8f0;
                    cursor:pointer;font-weight:600;font-size:12px;}
                  .btn.active{background:#4f46e5;border-color:#6366f1;color:#fff;}
                  .suite{background:#151f33;border:1px solid #26334d;border-radius:12px;
                    margin-bottom:14px;overflow:hidden;}
                  .suite-head{display:flex;justify-content:space-between;padding:11px 16px;background:#0f172a;
                    border-bottom:1px solid #26334d;font-size:13px;}
                  table{width:100%%;border-collapse:collapse;font-size:13px;}
                  th,td{padding:9px 14px;border-bottom:1px solid #26334d;text-align:left;}
                  th{color:#94a3b8;font-size:11px;text-transform:uppercase;}
                  .badge{padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;}
                  .badge.ok{background:rgba(34,197,94,.18);color:#4ade80;}
                  .badge.bad{background:rgba(239,68,68,.2);color:#f87171;}
                  .badge.warn{background:rgba(245,158,11,.2);color:#fbbf24;}
                </style>
                </head>
                <body>
                <div class="wrap">
                  <div class="hero">
                    <div>
                      <h1>Aegis QA Interactive Test Report</h1>
                      <div class="sub">Engine: <strong>%s</strong> &bull; Target: %s &bull; Generated: %s</div>
                    </div>
                    <span class="badge %s" style="font-size:15px;padding:6px 14px;">%d%% PASS RATE</span>
                  </div>
                  <div class="kpis">
                    <div class="kpi"><strong>%d</strong><span>Total Executed</span></div>
                    <div class="kpi"><strong style="color:#4ade80;">%d</strong><span>Passed</span></div>
                    <div class="kpi"><strong style="color:#f87171;">%d</strong><span>Failed</span></div>
                    <div class="kpi"><strong style="color:#fbbf24;">%d</strong><span>Pending / Skipped</span></div>
                    <div class="kpi"><strong>%.2fs</strong><span>Total Duration</span></div>
                  </div>
                  <div class="toolbar">
                    <input id="q" type="search" placeholder="Search test cases or errors...">
                    <button class="btn active" onclick="filterStatus('all',this)">All</button>
                    <button class="btn" onclick="filterStatus('ok',this)">Passed</button>
                    <button class="btn" onclick="filterStatus('bad',this)">Failed</button>
                  </div>
                  %s
                </div>
                <script>
                  let cur = 'all';
                  function apply(){
                    const q = document.getElementById('q').value.toLowerCase();
                    document.querySelectorAll('.row-item').forEach(r => {
                      const okS = cur === 'all' || r.dataset.status === cur;
                      const okQ = !q || r.textContent.toLowerCase().includes(q);
                      r.style.display = (okS && okQ) ? '' : 'none';
                    });
                  }
                  function filterStatus(s, btn){
                    cur = s;
                    document.querySelectorAll('.toolbar .btn').forEach(b => b.classList.remove('active'));
                    btn.classList.add('active');
                    apply();
                  }
                  document.getElementById('q').addEventListener('input', apply);
                </script>
                </body>
                </html>
                """.formatted(
                esc(engineLabel),
                esc(engineLabel),
                esc(targetUrl),
                esc(Instant.now().toString()),
                summary.failed() == 0 ? "ok" : "bad",
                passPct,
                summary.total(),
                summary.passed(),
                summary.failed(),
                summary.pending(),
                imported.totalDurationSeconds(),
                suitesHtml.toString()
        );
    }

    private static String renderExecutiveSummaryHtml(
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported,
            SerenityRunSummary summary) {
        int passPct = summary.total() > 0
                ? (int) Math.round((summary.passed() * 100.0) / summary.total()) : 0;
        String verdict = summary.failed() == 0 ? "PASS — READY FOR RELEASE" : "ACTION REQUIRED — FAILURES DETECTED";
        StringBuilder rows = new StringBuilder();
        for (OutcomeSummary o : summary.outcomes()) {
            rows.append("<tr><td>").append(esc(o.result())).append("</td><td>")
                    .append(esc(o.featureName())).append("</td><td>")
                    .append(esc(o.name())).append("</td><td>")
                    .append(o.durationMs()).append(" ms</td></tr>");
        }
        return String.format(Locale.ROOT, """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="UTF-8">
                <title>Aegis QA Executive Test Summary — %s</title>
                <style>
                  body{font-family:system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc;}
                  .banner{padding:18px 22px;border-radius:12px;color:#fff;margin-bottom:18px;
                    background:%s;}
                  h1{margin:0 0 4px;font-size:22px;} p{margin:0;opacity:.92;}
                  .grid{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin-bottom:18px;}
                  .box{background:#fff;border:1px solid #cbd5e1;border-radius:10px;padding:14px;text-align:center;}
                  .box strong{display:block;font-size:24px;} .box span{font-size:12px;color:#64748b;}
                  table{width:100%%;border-collapse:collapse;background:#fff;font-size:13px;}
                  th,td{border:1px solid #cbd5e1;padding:8px 10px;text-align:left;}
                  th{background:#0f172a;color:#f8fafc;}
                </style>
                </head>
                <body>
                  <div class="banner">
                    <h1>%s</h1>
                    <p>Engine: %s &bull; Target: %s &bull; Executed: %s</p>
                  </div>
                  <div class="grid">
                    <div class="box"><strong>%d%%</strong><span>Pass Rate</span></div>
                    <div class="box"><strong style="color:#15803d;">%d</strong><span>Passed</span></div>
                    <div class="box"><strong style="color:#b91c1c;">%d</strong><span>Failed</span></div>
                    <div class="box"><strong>%.2fs</strong><span>Duration</span></div>
                  </div>
                  <table>
                    <thead><tr><th>Status</th><th>Suite</th><th>Test Case</th><th>Duration</th></tr></thead>
                    <tbody>%s</tbody>
                  </table>
                </body>
                </html>
                """,
                esc(engineLabel),
                summary.failed() == 0 ? "#15803d" : "#b91c1c",
                verdict,
                esc(engineLabel),
                esc(targetUrl),
                esc(Instant.now().toString()),
                passPct,
                summary.passed(),
                summary.failed(),
                imported.totalDurationSeconds(),
                rows.toString()
        );
    }

    private static void cleanStaleSerenityJson(Path reportDir) {
        try (Stream<Path> files = Files.list(reportDir)) {
            files.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .forEach(p -> {
                        try {
                            Files.deleteIfExists(p);
                        } catch (IOException ignored) {
                            // Best-effort cleanup of stale Java BDD outcomes
                        }
                    });
        } catch (IOException ignored) {
            // Ignore
        }
    }

    private static List<String> resolveScenarioTags(
            String engineId, String testName, List<FeatureSummary> features) {
        Set<String> tags = new LinkedHashSet<>();
        tags.add("@" + engineId);
        tags.add("@automated");
        String norm = normalizeName(testName);
        if (norm.isEmpty()) {
            return List.copyOf(tags);
        }
        for (FeatureSummary f : features) {
            for (String sc : f.scenarios()) {
                String scNorm = normalizeName(sc);
                if (!scNorm.isEmpty() && namesMatch(norm, scNorm)) {
                    tags.addAll(f.tags());
                    return List.copyOf(tags);
                }
            }
        }
        return List.copyOf(tags);
    }

    static boolean namesMatch(String outcomeNorm, String scenarioNorm) {
        if (outcomeNorm.equals(scenarioNorm)
                || outcomeNorm.contains(scenarioNorm)
                || scenarioNorm.contains(outcomeNorm)) {
            return true;
        }
        String stripped = outcomeNorm
                .replaceFirst("^test\\s+\\d+\\s+", "")
                .replaceFirst("\\s+(firefox|chromium|webkit|chrome)$", "")
                .trim();
        if (stripped.length() >= 14 && (scenarioNorm.startsWith(stripped) || stripped.startsWith(scenarioNorm))) {
            return true;
        }
        return stripped.length() >= 14
                && (scenarioNorm.contains(stripped) || stripped.contains(scenarioNorm));
    }

    static String normalizeName(String raw) {
        return raw == null ? "" : raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String esc(String s) {
        return s == null ? "" : s
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
