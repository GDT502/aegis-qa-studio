package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.FailureEvidenceStore.ConsoleEntry;
import automation.analyst.FailureEvidenceStore.NetworkFailure;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.FilmstripService.FilmstripFrame;
import automation.analyst.FilmstripService.ScenarioFilmstrip;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class UnifiedHtmlReportGenerator {

    public static final String POLYGLOT_SUMMARY_JSON = "aegis-polyglot-run.json";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Pattern STORY_TAG = Pattern.compile(
            "@(?:story[:_-])?([A-Za-z]{2,12}[-_]\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AC_PREFIX = Pattern.compile("\\b(AC\\d+[a-z]?)\\b", Pattern.CASE_INSENSITIVE);

    private UnifiedHtmlReportGenerator() {
    }

    private record ScenarioSpec(
            String requirementId,
            String featureTitle,
            String featurePath,
            String scenarioTitle,
            String sprintStage,
            List<String> tags,
            String cucumberBlock) {
    }

    public static TestRunSummary publishPolyglotReport(
            Path projectRoot,
            String engineId,
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported) throws IOException {
        Path reportDir = projectRoot.toAbsolutePath().normalize().resolve("target/site/aegis-reports");
        Files.createDirectories(reportDir);
        cleanStaleReportJson(reportDir);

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
        TestRunSummary runSummary = new TestRunSummary(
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

        List<ScenarioSpec> specs = extractAllScenarioSpecs(workspaceFeatures);
        List<ScenarioFilmstrip> filmstrips = new FilmstripService(projectRoot).scanFilmstrips();
        List<ScenarioEvidence> evidences = new FailureEvidenceStore(projectRoot).loadAll();

        Files.writeString(
                reportDir.resolve(POLYGLOT_SUMMARY_JSON),
                GSON.toJson(runSummary),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("index.html"),
                renderInteractiveHtml(engineLabel, targetUrl, imported, runSummary, specs, filmstrips, evidences),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("executive-summary.html"),
                renderExecutiveSummaryHtml(engineLabel, targetUrl, imported, runSummary, specs),
                StandardCharsets.UTF_8
        );
        return runSummary;
    }

    public static TestRunSummary publishJavaBddReport(
            Path projectRoot,
            String targetUrl,
            TestRunSummary javaSummary,
            List<ScenarioFilmstrip> filmstrips) throws IOException {
        Path reportDir = projectRoot.toAbsolutePath().normalize().resolve("target/site/aegis-reports");
        Files.createDirectories(reportDir);

        List<FeatureSummary> workspaceFeatures = new WorkspaceScanner(projectRoot).scanFeatures();
        List<ScenarioSpec> specs = extractAllScenarioSpecs(workspaceFeatures);
        String url = (targetUrl == null || targetUrl.isBlank()) ? "https://www.saucedemo.com" : targetUrl.trim();
        String executedAt = Instant.now().toString();

        List<OutcomeSummary> outcomes = javaSummary == null || javaSummary.outcomes() == null
                ? List.of() : javaSummary.outcomes();
        int passed = javaSummary == null ? 0 : javaSummary.passed();
        int failed = javaSummary == null ? 0 : javaSummary.failed();
        int broken = javaSummary == null ? 0 : javaSummary.broken();
        int pending = javaSummary == null ? 0 : javaSummary.pending();
        int total = passed + failed + broken + pending;

        double totalSec = outcomes.stream().mapToLong(OutcomeSummary::durationMs).sum() / 1000.0;
        int pct = total > 0 ? (int) Math.round((passed * 100.0) / total) : 0;
        ImportedReportSummary synth = new ImportedReportSummary(
                executedAt, "Java BDD", "Java • BDD", total, passed, failed + broken, pending,
                pct, totalSec, passed + "/" + total + " passed (" + pct + "%)", List.of());

        TestRunSummary unified = new TestRunSummary(
                total, passed, failed, broken, pending, true, true,
                outcomes, "Java • BDD", url, executedAt);

        List<ScenarioEvidence> evidences = new FailureEvidenceStore(projectRoot).loadAll();
        Files.writeString(
                reportDir.resolve(POLYGLOT_SUMMARY_JSON),
                GSON.toJson(unified),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("index.html"),
                renderInteractiveHtml("Java • BDD", url, synth, unified, specs, filmstrips, evidences),
                StandardCharsets.UTF_8
        );
        Files.writeString(
                reportDir.resolve("executive-summary.html"),
                renderExecutiveSummaryHtml("Java • BDD", url, synth, unified, specs),
                StandardCharsets.UTF_8
        );
        return unified;
    }

    private static String renderInteractiveHtml(
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported,
            TestRunSummary summary,
            List<ScenarioSpec> specs,
            List<ScenarioFilmstrip> filmstrips,
            List<ScenarioEvidence> evidences) {
        int passPct = summary.total() > 0
                ? (int) Math.round((summary.passed() * 100.0) / summary.total()) : 0;
        Map<String, List<OutcomeSummary>> bySuite = new LinkedHashMap<>();
        for (OutcomeSummary o : summary.outcomes()) {
            bySuite.computeIfAbsent(o.featureName(), k -> new ArrayList<>()).add(o);
        }

        StringBuilder suitesHtml = new StringBuilder();
        int rowId = 1;
        for (Map.Entry<String, List<OutcomeSummary>> entry : bySuite.entrySet()) {
            long sPass = entry.getValue().stream().filter(o -> "SUCCESS".equals(o.result())).count();
            long sFail = entry.getValue().stream().filter(o -> isFailureResult(o.result())).count();
            suitesHtml.append("<div class=\"suite\"><div class=\"suite-head\"><strong>")
                    .append(esc(entry.getKey())).append("</strong><span>")
                    .append(sPass).append("/").append(entry.getValue().size()).append(" passed")
                    .append(sFail > 0 ? " &bull; " + sFail + " failed" : "")
                    .append("</span></div><table><thead><tr>")
                    .append("<th style=\"width:32px;\"></th><th>Status</th><th>Test Case / AC</th>")
                    .append("<th>Duration</th><th>Detail</th></tr></thead><tbody>");
            for (OutcomeSummary o : entry.getValue()) {
                String cls = "SUCCESS".equals(o.result()) ? "ok"
                        : (isFailureResult(o.result()) ? "bad" : "warn");
                String errMsg = o.errorMessage() == null ? "" : o.errorMessage();
                ScenarioSpec spec = matchSpec(o.name(), specs);
                ScenarioFilmstrip strip = matchFilmstrip(o.name(), filmstrips);
                ScenarioEvidence ev = FailureEvidenceStore.matchEvidence(o.name(), evidences);
                String reqId = spec != null ? spec.requirementId() : "TEST-" + rowId;
                String scTitle = spec != null ? spec.scenarioTitle() : o.name();
                String featTitle = spec != null ? spec.featureTitle() : o.featureName();
                String featPath = spec != null ? spec.featurePath() : "";
                String stage = spec != null ? spec.sprintStage() : "Automated Suite";
                String cucumberHtml = formatGherkinHtml(spec != null
                        ? spec.cucumberBlock()
                        : "Scenario: " + o.name() + "\n  # Executed via " + engineLabel);
                String detailId = "detail-" + rowId++;
                String searchText = (o.name() + " " + reqId + " " + featTitle + " " + scTitle + " "
                        + (spec != null ? spec.cucumberBlock() : "") + " " + errMsg)
                        .toLowerCase(Locale.ROOT);

                suitesHtml.append("<tr class=\"row-item clickable\" data-status=\"").append(cls)
                        .append("\" data-detail=\"").append(detailId)
                        .append("\" data-search=\"").append(esc(searchText))
                        .append("\" onclick=\"toggleDetail('").append(detailId).append("', this)\">")
                        .append("<td class=\"chev\">&#9656;</td>")
                        .append("<td><span class=\"badge ").append(cls).append("\">")
                        .append(esc(o.result())).append("</span></td>")
                        .append("<td><span class=\"req-pill\">").append(esc(reqId)).append("</span> ")
                        .append("<strong>").append(esc(scTitle)).append("</strong>")
                        .append("<div class=\"sub-line\">").append(esc(o.name())).append("</div></td>")
                        .append("<td>").append(o.durationMs()).append(" ms</td>")
                        .append("<td>").append(errMsg.isBlank()
                                ? "Passed all assertions" : esc(errMsg)).append("</td></tr>");

                suitesHtml.append("<tr id=\"").append(detailId).append("\" class=\"detail-row\" data-status=\"")
                        .append(cls).append("\"><td colspan=\"5\"><div class=\"drill-box\">")
                        .append("<div class=\"drill-grid\">")
                        .append("<div><div class=\"lbl\">Acceptance Criterion / Req ID</div>")
                        .append("<div class=\"val\"><strong>").append(esc(reqId)).append("</strong> &mdash; ")
                        .append(esc(scTitle)).append("</div></div>")
                        .append("<div><div class=\"lbl\">Feature &amp; Sprint Stage</div>")
                        .append("<div class=\"val\">").append(esc(featTitle))
                        .append(" <span class=\"tag-pill\">").append(esc(stage)).append("</span></div></div>")
                        .append("<div><div class=\"lbl\">Execution Context</div>")
                        .append("<div class=\"val\">").append(esc(engineLabel)).append(" &bull; ")
                        .append(o.durationMs()).append(" ms")
                        .append(featPath.isBlank() ? "" : " &bull; <code>" + esc(featPath) + "</code>")
                        .append("</div></div>")
                        .append("</div>");

                if (!errMsg.isBlank()) {
                    suitesHtml.append("<div class=\"err-box\"><strong>Failure Detail:</strong> ")
                            .append(esc(errMsg)).append("</div>");
                }
                if (ev != null && ev.hasSignals()) {
                    suitesHtml.append(renderEvidenceHtml(ev));
                }
                suitesHtml.append("<div class=\"lbl\" style=\"margin-top:10px;\">")
                        .append("Cucumber / Gherkin Specification</div>")
                        .append("<pre class=\"gherkin-pre\">").append(cucumberHtml).append("</pre>");

                if (strip != null && !strip.frames().isEmpty()) {
                    suitesHtml.append("<div class=\"lbl\" style=\"margin-top:10px;\">Captured Step Screenshots (")
                            .append(strip.frames().size()).append(" frames)</div><div class=\"shot-strip\">");
                    for (FilmstripFrame f : strip.frames()) {
                        String safeImg = sanitizeReportImageUrl(f.imageUrl());
                        if (safeImg.isBlank()) {
                            continue;
                        }
                        suitesHtml.append("<figure class=\"shot-card\"><img src=\"").append(esc(safeImg))
                                .append("\" alt=\"").append(esc(f.stepDescription())).append("\"><figcaption>")
                                .append(f.index()).append(". ").append(esc(f.stepDescription()))
                                .append("</figcaption></figure>");
                    }
                    suitesHtml.append("</div>");
                }
                suitesHtml.append("</div></td></tr>");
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
                  .wrap{max-width:1200px;margin:0 auto;padding:24px;}
                  .hero{display:flex;justify-content:space-between;align-items:center;gap:16px;flex-wrap:wrap;
                    background:#151f33;border:1px solid #26334d;border-radius:14px;
                    padding:20px 24px;margin-bottom:18px;}
                  h1{margin:0;font-size:21px;} .sub{color:#94a3b8;font-size:13px;margin-top:4px;}
                  .hero-actions{display:flex;align-items:center;gap:10px;flex-wrap:wrap;}
                  .kpis{display:grid;grid-template-columns:repeat(auto-fit,minmax(150px,1fr));
                    gap:10px;margin-bottom:18px;}
                  .kpi{background:#151f33;border:1px solid #26334d;border-radius:10px;padding:14px;text-align:center;}
                  .kpi strong{display:block;font-size:24px;} .kpi span{font-size:12px;color:#94a3b8;}
                  .toolbar{display:flex;gap:8px;margin-bottom:14px;flex-wrap:wrap;align-items:center;}
                  .toolbar input{flex:1;min-width:220px;padding:8px 12px;border-radius:8px;border:1px solid #26334d;
                    background:#0f172a;color:#f1f5f9;}
                  .btn{padding:7px 12px;border-radius:8px;border:1px solid #26334d;background:#1e293b;color:#e2e8f0;
                    cursor:pointer;font-weight:600;font-size:12px;}
                  .btn:hover{border-color:#6366f1;}
                  .btn.active,.btn.primary{background:#4f46e5;border-color:#6366f1;color:#fff;}
                  .suite{background:#151f33;border:1px solid #26334d;border-radius:12px;
                    margin-bottom:14px;overflow:hidden;}
                  .suite-head{display:flex;justify-content:space-between;padding:11px 16px;background:#0f172a;
                    border-bottom:1px solid #26334d;font-size:13px;}
                  table{width:100%%;border-collapse:collapse;font-size:13px;}
                  th,td{padding:10px 14px;border-bottom:1px solid #26334d;text-align:left;vertical-align:top;}
                  th{color:#94a3b8;font-size:11px;text-transform:uppercase;}
                  .clickable{cursor:pointer;transition:background .12s;}
                  .clickable:hover{background:rgba(99,102,241,.08);}
                  .chev{color:#94a3b8;font-size:14px;user-select:none;text-align:center;}
                  .sub-line{font-size:11px;color:#94a3b8;margin-top:2px;}
                  .badge{padding:2px 8px;border-radius:999px;font-size:11px;font-weight:700;}
                  .badge.ok{background:rgba(34,197,94,.18);color:#4ade80;}
                  .badge.bad{background:rgba(239,68,68,.2);color:#f87171;}
                  .badge.warn{background:rgba(245,158,11,.2);color:#fbbf24;}
                  .req-pill{display:inline-block;padding:1px 7px;border-radius:6px;font-size:11px;font-weight:700;
                    background:rgba(99,102,241,.22);color:#a5b4fc;margin-right:4px;font-family:monospace;}
                  .tag-pill{display:inline-block;padding:1px 7px;border-radius:999px;font-size:11px;
                    background:#1e293b;color:#cbd5e1;border:1px solid #334155;margin-left:4px;}
                  .detail-row{display:none;background:#0f172a;}
                  .detail-row.open{display:table-row;}
                  .drill-box{padding:12px 14px;border-left:3px solid #6366f1;background:#0d1526;border-radius:8px;}
                  .drill-grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(230px,1fr));gap:12px;}
                  .lbl{font-size:11px;text-transform:uppercase;color:#94a3b8;font-weight:700;margin-bottom:3px;}
                  .val{font-size:13px;color:#f1f5f9;}
                  .err-box{margin-top:10px;padding:8px 10px;border-radius:6px;background:rgba(239,68,68,.12);
                    border:1px solid rgba(239,68,68,.35);color:#fca5a5;font-size:12px;}
                  .ev-box{margin-top:10px;padding:10px 12px;border-radius:8px;background:#0a1324;
                    border:1px solid #334155;font-size:12px;}
                  .ev-table{width:100%%;border-collapse:collapse;margin-top:6px;font-size:11.5px;}
                  .ev-table th,.ev-table td{padding:5px 8px;border-bottom:1px solid #1e293b;}
                  .ev-list{margin:6px 0 0;padding-left:18px;color:#fda4af;}
                  .ev-list li{margin-bottom:3px;font-family:ui-monospace,SFMono-Regular,monospace;font-size:11.5px;}
                  .gherkin-pre{margin:4px 0 0;padding:12px 14px;border-radius:8px;background:#070c17;
                    border:1px solid #1e293b;color:#e2e8f0;font-family:ui-monospace,SFMono-Regular,monospace;
                    font-size:12px;line-height:1.55;white-space:pre-wrap;overflow-x:auto;}
                  .gk-kw{color:#38bdf8;font-weight:700;}
                  .gk-tag{color:#a78bfa;}
                  .gk-str{color:#4ade80;}
                  .shot-strip{display:grid;grid-template-columns:repeat(auto-fill,minmax(190px,1fr));
                    gap:10px;margin-top:6px;}
                  .shot-card{margin:0;background:#070c17;border:1px solid #1e293b;border-radius:8px;overflow:hidden;}
                  .shot-card img{width:100%%;display:block;border-bottom:1px solid #1e293b;}
                  .shot-card figcaption{padding:6px 8px;font-size:11px;color:#cbd5e1;}
                  @media print {
                    body{background:#fff !important;color:#0f172a !important;}
                    .wrap{max-width:100%%;padding:8px;}
                    .toolbar,.no-print{display:none !important;}
                    .hero,.kpi,.suite{background:#fff !important;border-color:#cbd5e1 !important;
                      color:#0f172a !important;box-shadow:none !important;}
                    .suite{break-inside:avoid;}
                    .suite-head{background:#f1f5f9 !important;color:#0f172a !important;
                      border-bottom:1px solid #cbd5e1 !important;}
                    th,td{border-color:#cbd5e1 !important;color:#0f172a !important;}
                    .sub,.sub-line,.lbl{color:#475569 !important;}
                    .val{color:#0f172a !important;}
                    .detail-row{display:table-row !important;background:#fff !important;}
                    .drill-box{background:#f8fafc !important;border-left:3px solid #4f46e5 !important;
                      break-inside:avoid;}
                    .gherkin-pre{background:#f8fafc !important;color:#0f172a !important;
                      border-color:#cbd5e1 !important;}
                    .gk-kw{color:#1d4ed8 !important;} .gk-tag{color:#6d28d9 !important;}
                    .gk-str{color:#15803d !important;}
                    .badge.ok{background:#dcfce7 !important;color:#166534 !important;}
                    .badge.bad{background:#fee2e2 !important;color:#991b1b !important;}
                    .req-pill{background:#e0e7ff !important;color:#3730a3 !important;}
                    .tag-pill{background:#f1f5f9 !important;color:#334155 !important;border-color:#cbd5e1 !important;}
                  }
                </style>
                </head>
                <body>
                <div class="wrap">
                  <div class="hero">
                    <div>
                      <h1>Aegis QA Interactive Test Report</h1>
                      <div class="sub">Engine: <strong>%s</strong> &bull; Target: %s &bull; Generated: %s</div>
                    </div>
                    <div class="hero-actions">
                      <span class="badge %s" style="font-size:14px;padding:6px 14px;">%d%% PASS RATE</span>
                      <button class="btn primary no-print" onclick="printFullReport()">Print / Save PDF</button>
                    </div>
                  </div>
                  <div class="kpis">
                    <div class="kpi"><strong>%d</strong><span>Total Executed</span></div>
                    <div class="kpi"><strong style="color:#4ade80;">%d</strong><span>Passed</span></div>
                    <div class="kpi"><strong style="color:#f87171;">%d</strong><span>Failed</span></div>
                    <div class="kpi"><strong style="color:#fbbf24;">%d</strong><span>Pending / Skipped</span></div>
                    <div class="kpi"><strong>%.2fs</strong><span>Total Duration</span></div>
                  </div>
                  <div class="toolbar">
                    <input id="q" type="search" placeholder="Search test cases, ACs, Cucumber steps, or errors...">
                    <button class="btn active" onclick="filterStatus('all',this)">All</button>
                    <button class="btn" onclick="filterStatus('ok',this)">Passed</button>
                    <button class="btn" onclick="filterStatus('bad',this)">Failed</button>
                    <button class="btn" onclick="setAllDetails(true)">Expand All</button>
                    <button class="btn" onclick="setAllDetails(false)">Collapse All</button>
                  </div>
                  %s
                </div>
                <script>
                  let cur = 'all';
                  function toggleDetail(id, rowEl){
                    const d = document.getElementById(id);
                    if(!d) return;
                    const open = d.classList.toggle('open');
                    const chev = rowEl ? rowEl.querySelector('.chev') : null;
                    if(chev) chev.innerHTML = open ? '&#9662;' : '&#9656;';
                  }
                  function setAllDetails(open){
                    document.querySelectorAll('.row-item').forEach(r => {
                      const d = document.getElementById(r.dataset.detail);
                      if(d && r.style.display !== 'none'){
                        d.classList.toggle('open', open);
                        const chev = r.querySelector('.chev');
                        if(chev) chev.innerHTML = open ? '&#9662;' : '&#9656;';
                      }
                    });
                  }
                  function printFullReport(){
                    setAllDetails(true);
                    setTimeout(() => window.print(), 60);
                  }
                  function apply(){
                    const q = document.getElementById('q').value.toLowerCase();
                    document.querySelectorAll('.row-item').forEach(r => {
                      const okS = cur === 'all' || r.dataset.status === cur;
                      const hay = r.dataset.search || r.textContent.toLowerCase();
                      const okQ = !q || hay.includes(q);
                      const show = okS && okQ;
                      r.style.display = show ? '' : 'none';
                      const d = document.getElementById(r.dataset.detail);
                      if(d && !show) d.classList.remove('open');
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
                esc(engineLabel) + " &bull; Aegis " + AppInfo.VERSION,
                esc(targetUrl),
                esc(Instant.now().toString()),
                (summary.failed() + summary.broken()) == 0 ? "ok" : "bad",
                passPct,
                summary.total(),
                summary.passed(),
                summary.failed() + summary.broken(),
                summary.pending(),
                imported.totalDurationSeconds(),
                suitesHtml.toString()
        );
    }

    private static String renderExecutiveSummaryHtml(
            String engineLabel,
            String targetUrl,
            ImportedReportSummary imported,
            TestRunSummary summary,
            List<ScenarioSpec> specs) {
        int passPct = summary.total() > 0
                ? (int) Math.round((summary.passed() * 100.0) / summary.total()) : 0;
        int totalFailures = summary.failed() + summary.broken();
        String verdict = totalFailures == 0 ? "PASS — READY FOR RELEASE" : "ACTION REQUIRED — FAILURES DETECTED";
        StringBuilder rows = new StringBuilder();
        int idx = 1;
        for (OutcomeSummary o : summary.outcomes()) {
            ScenarioSpec spec = matchSpec(o.name(), specs);
            String reqId = spec != null ? spec.requirementId() : "TEST-" + idx;
            String scTitle = spec != null ? spec.scenarioTitle() : o.name();
            String cucumber = spec != null ? spec.cucumberBlock() : "Scenario: " + o.name();
            rows.append("<tr><td><strong>").append(esc(o.result())).append("</strong></td>")
                    .append("<td><code>").append(esc(reqId)).append("</code></td>")
                    .append("<td><strong>").append(esc(scTitle)).append("</strong>")
                    .append("<details open style=\"margin-top:6px;\"><summary style=\"cursor:pointer;font-size:12px;")
                    .append("color:#475569;\">Cucumber / Gherkin Specification</summary>")
                    .append("<pre class=\"gk\">").append(esc(cucumber)).append("</pre></details></td>")
                    .append("<td>").append(o.durationMs()).append(" ms</td></tr>");
            idx++;
        }
        return String.format(Locale.ROOT, """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                <meta charset="UTF-8">
                <title>Aegis QA Executive Test Summary — %s</title>
                <style>
                  body{font-family:system-ui,-apple-system,sans-serif;margin:28px;color:#0f172a;background:#f8fafc;}
                  .banner{display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;
                    padding:18px 22px;border-radius:12px;color:#fff;margin-bottom:18px;background:%s;}
                  h1{margin:0 0 4px;font-size:22px;} p{margin:0;opacity:.92;}
                  .pbtn{padding:8px 14px;border-radius:8px;border:1px solid rgba(255,255,255,.45);
                    background:rgba(255,255,255,.16);color:#fff;font-weight:700;cursor:pointer;font-size:13px;}
                  .grid{display:grid;grid-template-columns:repeat(4,1fr);gap:12px;margin-bottom:18px;}
                  .box{background:#fff;border:1px solid #cbd5e1;border-radius:10px;padding:14px;text-align:center;}
                  .box strong{display:block;font-size:24px;} .box span{font-size:12px;color:#64748b;}
                  table{width:100%%;border-collapse:collapse;background:#fff;font-size:13px;}
                  th,td{border:1px solid #cbd5e1;padding:9px 10px;text-align:left;vertical-align:top;}
                  th{background:#0f172a;color:#f8fafc;}
                  .gk{margin:6px 0 0;padding:8px 10px;background:#f8fafc;border:1px solid #e2e8f0;
                    border-radius:6px;font-family:ui-monospace,monospace;font-size:11.5px;white-space:pre-wrap;}
                  @media print {
                    body{margin:10px;background:#fff;}
                    .pbtn{display:none !important;}
                    tr{break-inside:avoid;}
                  }
                </style>
                </head>
                <body>
                  <div class="banner">
                    <div>
                      <h1>%s</h1>
                      <p>Engine: %s &bull; Target: %s &bull; Executed: %s</p>
                    </div>
                    <button class="pbtn" onclick="window.print()">Print / Save PDF</button>
                  </div>
                  <div class="grid">
                    <div class="box"><strong>%d%%</strong><span>Pass Rate</span></div>
                    <div class="box"><strong style="color:#15803d;">%d</strong><span>Passed</span></div>
                    <div class="box"><strong style="color:#b91c1c;">%d</strong><span>Failed</span></div>
                    <div class="box"><strong>%.2fs</strong><span>Duration</span></div>
                  </div>
                  <table>
                    <thead><tr><th>Status</th><th>AC / Req ID</th>
                    <th>Scenario &amp; Cucumber Specification</th><th>Duration</th></tr></thead>
                    <tbody>%s</tbody>
                  </table>
                </body>
                </html>
                """,
                esc(engineLabel),
                totalFailures == 0 ? "#15803d" : "#b91c1c",
                verdict,
                esc(engineLabel) + " (Aegis v" + AppInfo.VERSION + ")",
                esc(targetUrl),
                esc(Instant.now().toString()),
                passPct,
                summary.passed(),
                totalFailures,
                imported.totalDurationSeconds(),
                rows.toString()
        );
    }

    private static List<ScenarioSpec> extractAllScenarioSpecs(List<FeatureSummary> features) {
        List<ScenarioSpec> specs = new ArrayList<>();
        for (FeatureSummary f : features) {
            if (f.content() == null || f.content().isBlank()) {
                continue;
            }
            String storyId = extractStoryId(f.tags(), f.capability());
            String stage = inferStage(f.tags());
            String[] lines = f.content().split("\\R");
            List<String> bgLines = new ArrayList<>();
            boolean inBg = false;
            String curTitle = null;
            List<String> curBlock = new ArrayList<>();
            List<String> pendingTags = new ArrayList<>();
            int scIdx = 1;

            for (String raw : lines) {
                String trimmed = raw.trim();
                if (trimmed.startsWith("@")) {
                    if (curTitle != null) {
                        specs.add(buildSpec(storyId, f, curTitle, stage, bgLines, curBlock, scIdx++));
                        curTitle = null;
                        curBlock = new ArrayList<>();
                    }
                    pendingTags.add(trimmed);
                    continue;
                }
                if (trimmed.startsWith("Background:")) {
                    inBg = true;
                    bgLines.clear();
                    bgLines.add(trimmed);
                    continue;
                }
                if (trimmed.startsWith("Scenario:") || trimmed.startsWith("Scenario Outline:")) {
                    inBg = false;
                    if (curTitle != null) {
                        specs.add(buildSpec(storyId, f, curTitle, stage, bgLines, curBlock, scIdx++));
                    }
                    curTitle = trimmed.replaceFirst("^Scenario(?:\\s+Outline)?:\\s*", "").trim();
                    curBlock = new ArrayList<>();
                    if (!pendingTags.isEmpty()) {
                        curBlock.addAll(pendingTags);
                        pendingTags = new ArrayList<>();
                    }
                    curBlock.add(trimmed);
                    continue;
                }
                if (trimmed.startsWith("Feature:")) {
                    pendingTags = new ArrayList<>();
                    continue;
                }
                if (inBg && !trimmed.isEmpty()) {
                    bgLines.add("  " + trimmed);
                } else if (curTitle != null && !trimmed.isEmpty()) {
                    curBlock.add("  " + trimmed);
                }
            }
            if (curTitle != null) {
                specs.add(buildSpec(storyId, f, curTitle, stage, bgLines, curBlock, scIdx));
            }
        }
        return specs;
    }

    private static ScenarioSpec buildSpec(
            String storyId,
            FeatureSummary f,
            String scTitle,
            String stage,
            List<String> bgLines,
            List<String> scLines,
            int idx) {
        Matcher m = AC_PREFIX.matcher(scTitle == null ? "" : scTitle);
        String reqId = m.find() ? storyId + "-" + m.group(1).toUpperCase(Locale.ROOT) : storyId + "-SC" + idx;
        StringBuilder block = new StringBuilder();
        block.append("Feature: ").append(f.featureTitle()).append('\n');
        if (!bgLines.isEmpty()) {
            for (String b : bgLines) {
                block.append("  ").append(b).append('\n');
            }
            block.append('\n');
        }
        for (String line : scLines) {
            block.append("  ").append(line).append('\n');
        }
        return new ScenarioSpec(reqId, f.featureTitle(), f.relativePath(), scTitle, stage, f.tags(),
                block.toString().trim());
    }

    private static ScenarioSpec matchSpec(String outcomeName, List<ScenarioSpec> specs) {
        String norm = normalizeName(outcomeName);
        if (norm.isEmpty()) {
            return null;
        }
        for (ScenarioSpec s : specs) {
            String scNorm = normalizeName(s.scenarioTitle());
            if (!scNorm.isEmpty() && namesMatch(norm, scNorm)) {
                return s;
            }
        }
        return null;
    }

    private static ScenarioFilmstrip matchFilmstrip(String outcomeName, List<ScenarioFilmstrip> strips) {
        String norm = normalizeName(outcomeName);
        if (norm.isEmpty() || strips == null) {
            return null;
        }
        for (ScenarioFilmstrip st : strips) {
            String stNorm = normalizeName(st.scenarioName());
            if (!stNorm.isEmpty() && namesMatch(norm, stNorm)) {
                return st;
            }
        }
        return null;
    }

    private static String extractStoryId(List<String> tags, String capability) {
        for (String tag : tags) {
            Matcher m = STORY_TAG.matcher(tag);
            if (m.find()) {
                return m.group(1).toUpperCase(Locale.ROOT);
            }
        }
        String cap = (capability == null || capability.isBlank()) ? "CORE" : capability.toUpperCase(Locale.ROOT);
        return "REQ-" + cap.replaceAll("[^A-Z0-9]+", "_");
    }

    private static String inferStage(List<String> tags) {
        for (String t : tags) {
            String low = t.toLowerCase(Locale.ROOT);
            if (low.contains("pending") || low.contains("in_dev")) {
                return "Stage 1: In Dev";
            }
            if (low.contains("ready-for-qa") || low.contains("ready_in_qa")) {
                return "Stage 2: Ready in QA";
            }
            if (low.contains("shipped_regression")) {
                return "Stage 4: Shipped Regression";
            }
            if (low.contains("self-healing") || low.contains("self_healing")) {
                return "Stage 3: Self-Healing";
            }
        }
        return "Stage 4: Shipped Regression";
    }

    private static String formatGherkinHtml(String raw) {
        StringBuilder out = new StringBuilder();
        for (String line : raw.split("\\R")) {
            String escaped = esc(line);
            String trimmed = escaped.trim();
            if (trimmed.startsWith("@")) {
                out.append("<span class=\"gk-tag\">").append(escaped).append("</span>\n");
            } else {
                String highlighted = escaped
                        .replaceFirst(
                                "^(\\s*)(Feature:|Background:|Scenario Outline:|Scenario:|Examples:|"
                                        + "Given|When|Then|And|But)\\b",
                                "$1<span class=\"gk-kw\">$2</span>")
                        .replaceAll("&quot;([^&]*)&quot;", "<span class=\"gk-str\">&quot;$1&quot;</span>");
                out.append(highlighted).append('\n');
            }
        }
        return out.toString().trim();
    }

    private static void cleanStaleReportJson(Path reportDir) {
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

    private static boolean isFailureResult(String result) {
        if (result == null) {
            return false;
        }
        String r = result.trim().toUpperCase(Locale.ROOT);
        return "FAILURE".equals(r) || "ERROR".equals(r) || "COMPROMISED".equals(r) || "FAILED".equals(r);
    }

    private static String renderEvidenceHtml(ScenarioEvidence ev) {
        StringBuilder sb = new StringBuilder();
        sb.append("<div class=\"ev-box\"><div class=\"lbl\">Captured Failure Evidence");
        if (ev.summary() != null && !ev.summary().isBlank()) {
            sb.append(" &mdash; ").append(esc(ev.summary()));
        }
        sb.append("</div>");
        if (ev.pageUrl() != null && !ev.pageUrl().isBlank()) {
            sb.append("<div class=\"sub-line\">Page URL: <code>").append(esc(ev.pageUrl())).append("</code></div>");
        }
        if (ev.networkFailures() != null && !ev.networkFailures().isEmpty()) {
            sb.append("<table class=\"ev-table\"><thead><tr>")
                    .append("<th>Status</th><th>Method</th><th>Request URL</th><th>Duration</th></tr></thead><tbody>");
            int limit = Math.min(12, ev.networkFailures().size());
            for (int i = 0; i < limit; i++) {
                NetworkFailure nf = ev.networkFailures().get(i);
                String stBadge = nf.status() >= 500 || nf.status() == 0 ? "bad" : "warn";
                String stText = nf.status() > 0 ? String.valueOf(nf.status()) : "ERR";
                sb.append("<tr><td><span class=\"badge ").append(stBadge).append("\">")
                        .append(esc(stText)).append("</span></td><td><code>").append(esc(nf.method()))
                        .append("</code></td><td><code>").append(esc(nf.url()))
                        .append("</code></td><td>").append(nf.durationMs()).append(" ms</td></tr>");
            }
            sb.append("</tbody></table>");
        }
        if (ev.consoleErrors() != null && !ev.consoleErrors().isEmpty()) {
            sb.append("<div class=\"lbl\" style=\"margin-top:8px;\">Browser Console / JS Errors (")
                    .append(ev.consoleErrors().size()).append(")</div><ul class=\"ev-list\">");
            int limit = Math.min(12, ev.consoleErrors().size());
            for (int i = 0; i < limit; i++) {
                ConsoleEntry ce = ev.consoleErrors().get(i);
                sb.append("<li>[").append(esc(ce.level())).append("] ").append(esc(ce.message())).append("</li>");
            }
            sb.append("</ul>");
        }
        if (ev.domSnippet() != null && !ev.domSnippet().isBlank()) {
            sb.append("<div class=\"lbl\" style=\"margin-top:8px;\">Captured DOM / Alert Text</div>")
                    .append("<pre class=\"gherkin-pre\">").append(esc(ev.domSnippet())).append("</pre>");
        }
        String safeShot = sanitizeReportImageUrl(ev.screenshotUrl());
        if (!safeShot.isBlank()) {
            sb.append("<div style=\"margin-top:8px;\"><figure class=\"shot-card\" style=\"max-width:340px;\">")
                    .append("<img src=\"").append(esc(safeShot)).append("\" alt=\"Failure evidence screenshot\">")
                    .append("<figcaption>Captured Failure Snapshot</figcaption></figure></div>");
        }
        sb.append("</div>");
        return sb.toString();
    }

    private static String sanitizeReportImageUrl(String url) {
        if (url == null) {
            return "";
        }
        String trimmed = url.trim();
        return trimmed.startsWith("/reports/") ? trimmed : "";
    }

    private static String esc(String s) {
        return s == null ? "" : s
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
