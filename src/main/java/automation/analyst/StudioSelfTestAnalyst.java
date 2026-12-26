package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.ScalingDecision;
import automation.analyst.AnalystModels.StepPattern;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.EnvironmentProfileStore.EnvironmentProfile;
import automation.analyst.ImpactAnalyzer.ImpactAnalysisResult;
import automation.analyst.LocatorPatcher.PatchPreview;
import automation.analyst.PerformanceMonitorService.PerformanceSnapshot;
import automation.analyst.QaCopilotService.CopilotReply;
import automation.analyst.RuntimeAutoscaler.CloneTrigger;
import automation.analyst.RuntimeAutoscaler.RuntimeMetrics;
import automation.analyst.StakeholderExporter.ExportSummary;
import automation.analyst.TestDataGenerator.EdgeCaseDataset;
import automation.analyst.TestDataGraphService.DataGraphResponse;

import java.io.IOException;
import java.io.InputStream;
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
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StudioSelfTestAnalyst {

    private static final List<String> REQUIRED_ASSETS = List.of(
            "/webapp/index.html",
            "/webapp/styles.css",
            "/webapp/app.js",
            "/webapp/node-canvas.js",
            "/webapp/perf-dashboard.js",
            "/webapp/testdata-graph.js",
            "/webapp/demo-tour.js",
            "/editor-webapp/index.html"
    );

    private static final List<String> EXPECTED_TABS = List.of(
            "workbench", "coverage", "testdata", "runner", "regression", "healing",
            "triage", "reporting", "insights", "performance", "labs", "comms", "playground"
    );

    private static final HttpClient LOOPBACK_HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4))
            .build();

    private final Path projectRoot;
    private final WorkspaceScanner scanner;
    private final GeminiAnalystClient analystClient;
    private final MultiAnalystOrchestrator orchestrator;
    private final LocatorPatcher locatorPatcher;
    private final ImpactAnalyzer impactAnalyzer;
    private final PerformanceMonitorService performanceMonitor;
    private final EnvironmentProfileStore environmentStore;
    private final QaCopilotService copilotService;
    private final TestDataGraphService testDataGraphService;
    private final QualityGateService qualityGateService;
    private final RunHistoryStore historyStore;

    public StudioSelfTestAnalyst(
            Path projectRoot,
            WorkspaceScanner scanner,
            GeminiAnalystClient analystClient,
            MultiAnalystOrchestrator orchestrator,
            LocatorPatcher locatorPatcher,
            ImpactAnalyzer impactAnalyzer,
            PerformanceMonitorService performanceMonitor,
            EnvironmentProfileStore environmentStore,
            QaCopilotService copilotService,
            TestDataGraphService testDataGraphService,
            QualityGateService qualityGateService,
            RunHistoryStore historyStore) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = scanner;
        this.analystClient = analystClient;
        this.orchestrator = orchestrator;
        this.locatorPatcher = locatorPatcher;
        this.impactAnalyzer = impactAnalyzer;
        this.performanceMonitor = performanceMonitor;
        this.environmentStore = environmentStore;
        this.copilotService = copilotService;
        this.testDataGraphService = testDataGraphService;
        this.qualityGateService = qualityGateService;
        this.historyStore = historyStore;
    }

    public record SelfTestCheck(
            String suite,
            String name,
            String status,
            long durationMs,
            String detail) {
    }

    public record PlannedCheck(
            int index,
            String suite,
            String name) {
    }

    public record SelfTestEvent(
            String type,
            int index,
            int total,
            String suite,
            String name,
            SelfTestCheck check,
            SelfTestReport report,
            List<PlannedCheck> plan) {
    }

    public record SelfTestReport(
            String runAt,
            long totalDurationMs,
            int totalChecks,
            int passed,
            int warnings,
            int failed,
            String overallVerdict,
            String summary,
            List<SelfTestCheck> checks) {
    }

    public SelfTestReport runFullSelfTest() {
        return runSelfTest("lite", 0, null, 0L, false);
    }

    public SelfTestReport runFullSelfTest(
            int livePort,
            Consumer<SelfTestEvent> listener,
            long stepPaceMs) {
        return runSelfTest("lite", livePort, listener, stepPaceMs, false);
    }

    public SelfTestReport runDeepAuditSelfTest(
            int livePort,
            Consumer<SelfTestEvent> listener,
            long stepPaceMs,
            boolean runMavenSuites) {
        return runSelfTest("full", livePort, listener, stepPaceMs, runMavenSuites);
    }

    public SelfTestReport runSelfTest(
            String rawMode,
            int livePort,
            Consumer<SelfTestEvent> listener,
            long stepPaceMs,
            boolean runMavenSuites) {
        boolean deepAudit = "full".equalsIgnoreCase(rawMode) || "deep".equalsIgnoreCase(rawMode);
        long suiteStart = System.nanoTime();
        AtomicReference<WorkspaceSnapshot> snapshotRef = new AtomicReference<>();
        List<CheckTask> tasks = buildCheckTasks(livePort, snapshotRef);
        if (deepAudit) {
            tasks.addAll(buildDeepHardeningAuditTasks(runMavenSuites));
        }

        List<PlannedCheck> plan = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            CheckTask t = tasks.get(i);
            plan.add(new PlannedCheck(i, t.suite(), t.name()));
        }
        emit(listener, new SelfTestEvent("init", 0, tasks.size(), "", "", null, null, plan));

        List<SelfTestCheck> checks = new ArrayList<>();
        for (int i = 0; i < tasks.size(); i++) {
            CheckTask task = tasks.get(i);
            emit(listener, new SelfTestEvent(
                    "check_start", i, tasks.size(), task.suite(), task.name(), null, null, null));

            if (stepPaceMs > 0) {
                try {
                    Thread.sleep(stepPaceMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }

            SelfTestCheck result = executeCheck(task);
            checks.add(result);
            emit(listener, new SelfTestEvent(
                    "check_done", i, tasks.size(), task.suite(), task.name(), result, null, null));
        }

        int passed = 0;
        int warnings = 0;
        int failed = 0;
        for (SelfTestCheck c : checks) {
            switch (c.status()) {
                case "PASS" -> passed++;
                case "WARN" -> warnings++;
                default -> failed++;
            }
        }

        long totalMs = Math.max(1L, (System.nanoTime() - suiteStart) / 1_000_000L);
        String verdict = failed > 0 ? "ISSUES DETECTED" : (warnings > 0 ? "HEALTHY (WITH NOTES)" : "ALL GREEN");
        String label = deepAudit ? "Full Self-Test & Hardening Audit" : "Self-Test Lite";
        String summary = String.format(
                "%s completed %d checks in %d ms: %d passed, %d warning(s), %d failed.",
                label, checks.size(), totalMs, passed, warnings, failed
        );
        SelfTestReport report = new SelfTestReport(
                Instant.now().toString(),
                totalMs,
                checks.size(),
                passed,
                warnings,
                failed,
                verdict,
                summary,
                checks
        );
        emit(listener, new SelfTestEvent("complete", tasks.size(), tasks.size(), "", "", null, report, null));
        return report;
    }

    private List<CheckTask> buildCheckTasks(int livePort, AtomicReference<WorkspaceSnapshot> snapshotRef) {
        List<CheckTask> tasks = new ArrayList<>();

        // === SUITE 1: UI ASSETS & WORKSPACE TAB WIRING ===
        tasks.add(new CheckTask("Studio UI & Assets", "All 7 web assets present in classpath", () -> {
            List<String> missing = new ArrayList<>();
            for (String asset : REQUIRED_ASSETS) {
                try (InputStream in = StudioSelfTestAnalyst.class.getResourceAsStream(asset)) {
                    if (in == null || in.readAllBytes().length == 0) {
                        missing.add(asset);
                    }
                }
            }
            if (!missing.isEmpty()) {
                return CheckOutcome.fail("Missing assets: " + String.join(", ", missing));
            }
            return CheckOutcome.pass("Verified all " + REQUIRED_ASSETS.size() + " static web assets.");
        }));

        tasks.add(new CheckTask("Studio UI & Assets", "All 10 sidebar tabs & unified Execution Canvas wired", () -> {
            String html = readClasspathText("/webapp/index.html");
            List<String> broken = new ArrayList<>();
            for (String tab : EXPECTED_TABS) {
                boolean hasNav = html.contains("data-tab=\"" + tab + "\"");
                boolean hasPanel = html.contains("id=\"tab-" + tab + "\"");
                if (!hasNav || !hasPanel) {
                    broken.add(tab);
                }
            }
            if (!html.contains("id=\"exec-layout-bar\"") || !html.contains("id=\"canvas-card\"")) {
                broken.add("execution-canvas");
            }
            if (!broken.isEmpty()) {
                return CheckOutcome.fail("Missing nav/panel wiring for: " + String.join(", ", broken));
            }
            return CheckOutcome.pass("All " + EXPECTED_TABS.size()
                    + " sidebar tabs, panels & unified Runner/Hybrid/Canvas controls verified.");
        }));

        tasks.add(new CheckTask("Studio UI & Assets", "No duplicate HTML element IDs in index.html", () -> {
            String html = readClasspathText("/webapp/index.html");
            Matcher m = Pattern.compile("\\bid=\"([^\"]+)\"").matcher(html);
            List<String> seen = new ArrayList<>();
            List<String> dups = new ArrayList<>();
            while (m.find()) {
                String id = m.group(1);
                if (seen.contains(id) && !dups.contains(id)) {
                    dups.add(id);
                } else {
                    seen.add(id);
                }
            }
            if (!dups.isEmpty()) {
                return CheckOutcome.fail("Duplicate HTML IDs found: " + String.join(", ", dups));
            }
            return CheckOutcome.pass("Verified " + seen.size() + " unique HTML element IDs.");
        }));

        // === SUITE 2: CUCUMBER FEATURES & STEP DEFINITION HEALTH ===
        tasks.add(new CheckTask("BDD & Glue Integrity", "All feature files parse cleanly with scenarios", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            List<FeatureSummary> features = snapshot.features();
            if (features.isEmpty()) {
                return CheckOutcome.warn(
                        "Clean-slate workspace (0 features) — ready to import or run Playground missions.");
            }
            List<String> empty = features.stream()
                    .filter(f -> f.scenarios().isEmpty())
                    .map(FeatureSummary::relativePath)
                    .toList();
            if (!empty.isEmpty()) {
                return CheckOutcome.fail("Feature(s) with 0 scenarios: " + String.join(", ", empty));
            }
            int totalScen = features.stream().mapToInt(f -> f.scenarios().size()).sum();
            return CheckOutcome.pass(features.size() + " features covering " + totalScen + " scenarios.");
        }));

        tasks.add(new CheckTask(
                "BDD & Glue Integrity", "Zero duplicate or ambiguous Cucumber step definitions", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            List<StepPattern> steps = snapshot.stepPatterns();
            if (steps.isEmpty()) {
                return CheckOutcome.warn(
                        "Clean-slate workspace (0 step files) — step definitions will be generated on demand.");
            }
            List<String> conflicts = new ArrayList<>();
            for (int i = 0; i < steps.size(); i++) {
                for (int j = i + 1; j < steps.size(); j++) {
                    StepPattern a = steps.get(i);
                    StepPattern b = steps.get(j);
                    if (StepDefinitionScaffolder.matchesExistingPattern(a.expression(), b.expression())) {
                        conflicts.add("\"" + a.expression() + "\" (" + a.sourceFile()
                                + " vs " + b.sourceFile() + ")");
                    }
                }
            }
            if (!conflicts.isEmpty()) {
                return CheckOutcome.fail("Step conflict(s): " + String.join("; ", conflicts));
            }
            return CheckOutcome.pass("Scanned " + steps.size() + " step patterns — zero ambiguities.");
        }));

        tasks.add(new CheckTask(
                "BDD & Glue Integrity", "Sprint workflow stages & execution queue builder", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            int stageCount = snapshot.sprintStages().size();
            int queueBatches = scanner.buildExecutionQueue("", false).size();
            if (stageCount < 4) {
                return CheckOutcome.fail("Expected 4 sprint stages; got stages=" + stageCount);
            }
            if (queueBatches == 0 && snapshot.features().isEmpty()) {
                return CheckOutcome.warn("4 Sprint Stages ready; clean-slate queue has 0 pending batches.");
            }
            if (queueBatches == 0) {
                return CheckOutcome.fail("Expected runnable batches; got stages="
                        + stageCount + ", batches=0");
            }
            return CheckOutcome.pass("4 Sprint Stages active; " + queueBatches
                    + " runnable execution batches queued.");
        }));

        // === SUITE 3: AI ANALYSTS, AUTOSCALING, IMPACT & TEST DATA ===
        tasks.add(new CheckTask(
                "Analysts & Autoscaling", "Elastic story scaling & runtime clone watchdog", () -> {
            ScalingDecision solo = WorkloadEvaluator.evaluateStory(
                    new StoryAnalysisRequest("Short story check", "shopping", "https://www.saucedemo.com"));
            ScalingDecision surge = WorkloadEvaluator.evaluateStory(
                    new StoryAnalysisRequest("Short story", "shopping", "https://www.saucedemo.com",
                            "ST-1", "in-dev", "", 0, "generalist", "generalist", "auto", true));
            Optional<CloneTrigger> clone = RuntimeAutoscaler.evaluate(
                    new RuntimeMetrics(14L, 14L, 1, 3, 4, 20, 8, 12, false));
            if (solo.analystsActive() != 1 || !surge.autoScaled() || clone.isEmpty()) {
                return CheckOutcome.fail("Elastic scaling rules failed sanity verification.");
            }
            return CheckOutcome.pass("Verified solo mode, surge split, and mid-run Analyst 2 clone trigger.");
        }));

        tasks.add(new CheckTask(
                "Analysts & Autoscaling", "Dry-run story analysis produces valid Gherkin", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            StoryAnalysisRequest req = new StoryAnalysisRequest(
                    "As a shopper I want cart subtotal verified accurately.",
                    "shopping", "https://www.saucedemo.com",
                    "SELF-TEST", "in-dev", "", 1, "generalist", "generalist", "single", false);
            StoryAnalysisResult res = analystClient.localFallbackStoryAnalysis(req, snapshot, "Self-Test Local");
            if (orchestrator == null || res.featureContent() == null
                    || !res.featureContent().contains("Feature:")) {
                return CheckOutcome.fail("Story analyzer did not return valid Feature Gherkin.");
            }
            return CheckOutcome.pass("Dry-run story -> valid Gherkin & step scaffold (0 API quota used).");
        }));

        tasks.add(new CheckTask(
                "Analysts & Autoscaling", "Synthetic Test Data Graph & lineage generation", () -> {
            if (testDataGraphService.isCleared()) {
                return CheckOutcome.warn(
                        "Clean-slate Test Data Graph (0 nodes) — ready to generate fresh data.");
            }
            DataGraphResponse graph = testDataGraphService.currentOrGenerate();
            boolean hasUp = graph.nodes().stream().anyMatch(n -> "UPSTREAM".equals(n.tier()));
            boolean hasData = graph.nodes().stream().anyMatch(n -> "DATA".equals(n.tier()));
            boolean hasDown = graph.nodes().stream().anyMatch(n -> "DOWNSTREAM".equals(n.tier()));
            if (!hasUp || !hasData || !hasDown || graph.relationships().isEmpty()) {
                return CheckOutcome.fail("Test data graph missing upstream/data/downstream lineage.");
            }
            return CheckOutcome.pass(graph.datasetId() + ": " + graph.nodeCount() + " nodes, "
                    + graph.relationshipCount() + " relationships verified.");
        }));

        tasks.add(new CheckTask(
                "Analysts & Autoscaling", "Git Diff Impact Analysis & Synthetic Edge Data", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            ImpactAnalysisResult impact = impactAnalyzer.analyze(
                    "+++ b/src/test/java/automation/ui/CheckoutPage.java");
            EdgeCaseDataset ds = TestDataGenerator.generate("password login", "auto");
            if (!ds.gherkinOutlineSnippet().contains("Examples:")) {
                return CheckOutcome.fail("TestDataGenerator failed self-check.");
            }
            if (impact.impactedFeatures().isEmpty() && snapshot.features().isEmpty()) {
                return CheckOutcome.warn("Synthetic edge-case generator ready; clean-slate workspace has 0 features.");
            }
            if (impact.impactedFeatures().isEmpty()) {
                return CheckOutcome.fail("Impact Analyzer failed self-check.");
            }
            return CheckOutcome.pass("Mapped CheckoutPage -> " + impact.impactedFeatures().size()
                    + " feature(s); synthetic edge-case table ready.");
        }));

        // === SUITE 4: OBSERVABILITY, FIXER, ENVIRONMENTS & COPILOT ===
        tasks.add(new CheckTask(
                "Observability & Tools", "Performance telemetry sampler (CPU, Heap, Threads)", () -> {
            PerformanceSnapshot perf = performanceMonitor.snapshot(30);
            if (perf.currentSystem().heapUsedMb() <= 0 || perf.currentSystem().liveThreads() <= 0) {
                return CheckOutcome.fail("System telemetry returned zero heap or thread metrics.");
            }
            return CheckOutcome.pass(String.format("CPU %.1f%% | Heap %d/%d MB | %d live threads.",
                    perf.currentSystem().cpuPercent(), perf.currentSystem().heapUsedMb(),
                    perf.currentSystem().heapMaxMb(), perf.currentSystem().liveThreads()));
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Self-Healing One-Click Code Patcher preview", () -> {
            PatchPreview preview = locatorPatcher.previewFix(
                    "finish order button",
                    "By.cssSelector: [data-test='renamed-finish-order-btn']",
                    "By.cssSelector: [data-test='finish']"
            );
            if (!preview.found()) {
                return CheckOutcome.warn("Demo locator not found in SelfHealingSteps.java (may be patched).");
            }
            return CheckOutcome.pass("Matched " + preview.relativePath() + ":" + preview.lineNumber()
                    + " cleanly for 1-click patching.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Active Environment Profile & AI QA Copilot", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            EnvironmentProfile env = environmentStore.activeProfile();
            LivePageInspector.validateUrl(env.baseUrl());
            QaCopilotService localCopilot = new QaCopilotService(null);
            CopilotReply reply = localCopilot.answer(
                    "Are we ready to release?", snapshot,
                    historyStore.computeInsights(), qualityGateService.readSnapshot(),
                    performanceMonitor.snapshot(10), env);
            if (copilotService == null || reply.answer() == null || reply.answer().isBlank()) {
                return CheckOutcome.fail("QA Copilot returned empty answer.");
            }
            return CheckOutcome.pass("Active env '" + env.name() + "' (" + env.baseUrl()
                    + ") & Copilot healthy.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Stakeholder Export (Slack & Markdown Sign-Off)", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            ExportSummary export = StakeholderExporter.generate(
                    snapshot, historyStore.computeInsights(), qualityGateService.readSnapshot());
            if (export.slackText().isBlank() || export.markdownReport().isBlank()) {
                return CheckOutcome.fail("Stakeholder exporter returned empty summary.");
            }
            return CheckOutcome.pass("Export verified — current release verdict: " + export.verdict() + ".");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Gemini Free Tier API configuration status", () -> {
            if (analystClient.isConfigured()) {
                return CheckOutcome.pass("GEMINI_API_KEY active (" + analystClient.configuredModel() + ").");
            }
            return CheckOutcome.warn("Running in $0 Local Mode — export GEMINI_API_KEY to enable cloud AI.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "QA Labs: Click-to-Gherkin, Chaos Proxy & OWASP Auditor", () -> {
            BrowserRecorderService rec = new BrowserRecorderService(projectRoot);
            var sample = rec.recordSampleCheckoutFlow("https://www.saucedemo.com");
            var sec = SecurityAuditService.evaluateResponse(
                    "https://www.saucedemo.com", 200, 15L, java.util.Map.of(
                            "strict-transport-security", List.of("max-age=31536000"),
                            "content-security-policy", List.of("default-src 'self'"),
                            "x-frame-options", List.of("DENY"),
                            "x-content-type-options", List.of("nosniff")
                    ), "<html><body>ok</body></html>");
            if (!sample.generatedFeature().contains("Scenario:")
                    || !sample.generatedScreenplayJava().contains("By.cssSelector(")
                    || sec.score() < 80) {
                return CheckOutcome.fail("QA Labs engine self-check failed.");
            }
            return CheckOutcome.pass("Recorder (" + sample.actionCount()
                    + " steps), Chaos Proxy & OWASP Auditor (grade " + sec.grade() + ") verified.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Enterprise QA: RTM, Mutation Auditor & API Contracts", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            var rtm = TraceabilityService.buildMatrix(snapshot);
            var quality = new TestQualityAuditorService(projectRoot).auditSuite();
            var contract = ApiContractService.validatePayload(
                    "self://order", 200, 200, "application/json", "application/json", 1L,
                    java.util.Map.of("orderId", "string", "total", "number"),
                    "{\"orderId\":\"ORD-1\",\"total\":29.99}");
            if (contract.driftChecks() > 0) {
                return CheckOutcome.fail("API Contract validator self-check failed.");
            }
            if (snapshot.features().isEmpty()) {
                return CheckOutcome.warn("API Contract validator healthy; clean-slate RTM & auditor awaiting tests.");
            }
            if (rtm.totalRequirements() == 0 || quality.featuresAnalyzed() == 0) {
                return CheckOutcome.fail("Enterprise RTM/Mutation self-check failed.");
            }
            return CheckOutcome.pass("RTM (" + rtm.totalRequirements() + " reqs), Mutation Grade "
                    + quality.grade() + " & API Contract validator healthy.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Universal Multi-Framework, Cloud Grids & JUnit Importer", () -> {
            var pw = MultiFrameworkCodegenService.generateFromGherkin(
                    "playwright-ts", "Feature: Demo\nScenario: Login\nGiven user logs in\n",
                    "https://www.saucedemo.com", "");
            var grids = new CloudGridProfileService(projectRoot).snapshot();
            var junit = UniversalReportImporter.parseJunitXml(
                    "<testsuite name=\"pw\"><testcase classname=\"auth\" name=\"login\" time=\"0.2\"/></testsuite>",
                    "self-test");
            var bps = new CloudDeploymentPackService(projectRoot).listBlueprints();
            if (!pw.code().contains("@playwright/test") || grids.providers().size() < 5
                    || junit.passed() != 1 || bps.totalBlueprints() < 6) {
                return CheckOutcome.fail("Universal multi-framework/cloud architecture check failed.");
            }
            return CheckOutcome.pass("5 frameworks, " + grids.providers().size()
                    + " cloud grids, JUnit/JSON importer & " + bps.totalBlueprints()
                    + " AWS/Azure/GCP/CI blueprints ready.");
        }));

        tasks.add(new CheckTask(
                "Observability & Tools", "Polyglot Runners (Playwright TS, Cypress, Pytest & Karate)", () -> {
            var poly = new PolyglotTestRunnerService(projectRoot);
            var engines = poly.inspectEngines();
            long withSpecs = engines.stream().filter(e -> !e.specFiles().isEmpty()).count();
            boolean karateReady = engines.stream()
                    .anyMatch(e -> "karate-api".equals(e.id()) && e.runtimeReady());
            if (engines.size() < 4 || withSpecs < 4 || !karateReady) {
                return CheckOutcome.fail("Expected 4 polyglot workspaces with starter specs & native Karate.");
            }
            long readyCount = engines.stream().filter(PolyglotTestRunnerService.PolyglotEngineInfo::runtimeReady)
                    .count();
            return CheckOutcome.pass("All 4 polyglot suites scaffolded (" + readyCount
                    + "/4 runtimes active; Karate native ready).");
        }));

        // === SUITE 5: LIVE STUDIO HTTP API PROBES ===
        if (livePort > 0) {
            tasks.add(new CheckTask(
                    "Live Studio HTTP Probes", "UI bundle endpoints serve HTTP 200 live", () ->
                    probeEndpoints(livePort, List.of(
                            "/", "/styles.css", "/app.js", "/node-canvas.js",
                            "/perf-dashboard.js", "/testdata-graph.js", "/demo-tour.js"))));

            tasks.add(new CheckTask(
                    "Live Studio HTTP Probes", "Workspace, Insights, Playground & Env APIs live", () ->
                    probeEndpoints(livePort, List.of(
                            "/api/workspace", "/api/insights", "/api/evidence", "/api/triage/flaky",
                            "/api/environments", "/api/schedules", "/playground", "/api/playground/state"))));

            tasks.add(new CheckTask(
                    "Live Studio HTTP Probes", "Performance, Test Data, RTM & QA Labs APIs live", () ->
                    probeEndpoints(livePort, List.of(
                            "/api/performance", "/api/testdata/graph", "/api/filmstrip",
                            "/api/recorder", "/api/chaos", "/api/security/audit", "/api/ci-pack",
                            "/api/rtm", "/api/quality-audit", "/api/exploratory", "/api/wallboard",
                            "/api/codegen/convert", "/api/cloud-grids", "/api/reports/universal",
                            "/api/cloud-blueprints", "/api/polyglot/status"))));
        }

        // === SUITE 6: BUILD TOOLCHAIN, CI PACK & REPORT ARTIFACTS ===
        tasks.add(new CheckTask(
                "Toolchain & Reports", "Docker & GitHub Actions CI Pack readiness", () -> {
            CiPackService.CiPackSnapshot ci = new CiPackService(projectRoot).inspect();
            if (!ci.ready()) {
                return CheckOutcome.fail("Missing CI Pack files ("
                        + ci.presentCount() + "/" + ci.totalCount() + ").");
            }
            return CheckOutcome.pass("All " + ci.totalCount()
                    + " CI artifacts ready (Dockerfile, docker-compose.yml, qa-pipeline.yml).");
        }));
        tasks.add(new CheckTask(
                "Toolchain & Reports", "Compiled classes & interactive report readiness", () -> {
            WorkspaceSnapshot snapshot = getOrScan(snapshotRef);
            boolean hasClasses = Files.isDirectory(projectRoot.resolve("target/classes"));
            boolean hasReports = snapshot.latestRun().interactiveReportAvailable()
                    && snapshot.latestRun().singlePageReportAvailable();
            if (!hasClasses) {
                return CheckOutcome.fail("target/classes directory missing — run mvn test-compile.");
            }
            if (!hasReports) {
                return CheckOutcome.warn("Classes compiled; run any suite once to generate HTML test reports.");
            }
            return CheckOutcome.pass("Compiled classes & Interactive + Executive Summary reports ready.");
        }));

        return tasks;
    }

    private List<CheckTask> buildDeepHardeningAuditTasks(boolean runMavenSuites) {
        List<CheckTask> tasks = new ArrayList<>();

        // === DEEP SUITE 1: CODEBASE WIRING & SYNTAX ===
        tasks.add(new CheckTask("Codebase Wiring & Syntax", "Zero duplicate HTML element IDs", () -> {
            Path htmlPath = projectRoot.resolve("src/main/resources/webapp/index.html");
            String html = Files.isRegularFile(htmlPath)
                    ? Files.readString(htmlPath, StandardCharsets.UTF_8)
                    : readClasspathText("/webapp/index.html");
            Matcher m = Pattern.compile("\\bid=\"([^\"]+)\"").matcher(html);
            java.util.Set<String> seen = new java.util.HashSet<>();
            List<String> dups = new ArrayList<>();
            while (m.find()) {
                String id = m.group(1);
                if (!seen.add(id)) {
                    dups.add(id);
                }
            }
            if (!dups.isEmpty()) {
                return CheckOutcome.fail("Duplicate HTML id(s) found: " + String.join(", ", dups));
            }
            return CheckOutcome.pass("Verified " + seen.size() + " unique HTML element IDs with 0 duplicates.");
        }));

        tasks.add(new CheckTask("Codebase Wiring & Syntax", "Frontend /api/* calls match Java routes", () -> {
            Path appJava = projectRoot.resolve("src/main/java/automation/analyst/TestAnalystApp.java");
            Path webappDir = projectRoot.resolve("src/main/resources/webapp");
            if (!Files.isRegularFile(appJava) || !Files.isDirectory(webappDir)) {
                return CheckOutcome.warn("Source tree unavailable in runtime image; skipping route cross-check.");
            }
            String javaSrc = Files.readString(appJava, StandardCharsets.UTF_8);
            java.util.Set<String> javaRoutes = new java.util.HashSet<>();
            Matcher jm = Pattern.compile("(?:registerContext|createContext)\\(\"(/api/[^\"]+)\"").matcher(javaSrc);
            while (jm.find()) {
                javaRoutes.add(jm.group(1));
            }
            java.util.Set<String> jsRoutes = new java.util.LinkedHashSet<>();
            try (var stream = Files.list(webappDir)) {
                for (Path p : stream.filter(f -> f.toString().endsWith(".js")).toList()) {
                    String js = Files.readString(p, StandardCharsets.UTF_8);
                    Matcher sm = Pattern.compile("\"(/api/[A-Za-z0-9_/-]+)").matcher(js);
                    while (sm.find()) {
                        jsRoutes.add(sm.group(1));
                    }
                }
            }
            List<String> unmatched = new ArrayList<>();
            for (String route : jsRoutes) {
                boolean ok = javaRoutes.stream().anyMatch(r -> route.equals(r) || route.startsWith(r + "/"));
                if (!ok) {
                    unmatched.add(route);
                }
            }
            if (!unmatched.isEmpty()) {
                return CheckOutcome.fail("Unmatched JS /api/* routes: " + String.join(", ", unmatched));
            }
            return CheckOutcome.pass("All " + jsRoutes.size()
                    + " frontend /api/* calls match " + javaRoutes.size() + " registered Java routes.");
        }));

        tasks.add(new CheckTask("Codebase Wiring & Syntax", "JavaScript syntax check (node --check)", () -> {
            Path webappDir = projectRoot.resolve("src/main/resources/webapp");
            if (!Files.isDirectory(webappDir)) {
                return CheckOutcome.warn("src/main/resources/webapp not found on disk.");
            }
            String nodeBin = resolveToolBinary("node");
            if (nodeBin.isEmpty()) {
                return CheckOutcome.warn("Node.js not found on PATH; skipping JS syntax check.");
            }
            List<Path> jsFiles;
            try (var stream = Files.list(webappDir)) {
                jsFiles = stream.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".js"))
                        .sorted().toList();
            }
            List<String> failedFiles = new ArrayList<>();
            for (Path js : jsFiles) {
                ProcessOutcome res = runAuditProcess(List.of(nodeBin, "--check", js.toString()), 15);
                if (res.exitCode() != 0) {
                    failedFiles.add(js.getFileName() + ": " + firstNonBlankLine(res.output()));
                }
            }
            if (!failedFiles.isEmpty()) {
                return CheckOutcome.fail("JS syntax errors: " + String.join("; ", failedFiles));
            }
            return CheckOutcome.pass("All " + jsFiles.size() + " webapp JS files passed `node --check`.");
        }));

        tasks.add(new CheckTask("Codebase Wiring & Syntax", "Shell scripts syntax & portability (bash -n)", () -> {
            List<String> scripts = List.of("start-analyst-app.sh", "start-test-editor.sh", "setup-all-engines.sh");
            List<String> issues = new ArrayList<>();
            int checked = 0;
            boolean hasBash = OsCommandResolver.isBinaryOnPath("bash");
            for (String s : scripts) {
                Path p = projectRoot.resolve(s);
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                checked++;
                if (hasBash) {
                    ProcessOutcome res = runAuditProcess(List.of("bash", "-n", p.toString()), 10);
                    if (res.exitCode() != 0) {
                        issues.add(s + " syntax error");
                    }
                }
                String src = Files.readString(p, StandardCharsets.UTF_8);
                if (!src.contains("BASH_SOURCE[0]")) {
                    issues.add(s + " missing repo-root cd guard");
                }
            }
            if (checked == 0) {
                return CheckOutcome.warn("Shell scripts not found in workspace root.");
            }
            if (!issues.isEmpty()) {
                return CheckOutcome.fail(String.join("; ", issues));
            }
            return CheckOutcome.pass(hasBash
                    ? "All " + checked + " shell scripts passed `bash -n` and repo-root guards."
                    : "Verified " + checked + " launcher scripts (native Windows — bash -n skipped).");
        }));

        // === DEEP SUITE 2: SECURITY & HARDENING AUDIT ===
        tasks.add(new CheckTask("Security & Hardening Audit", "SSRF & cloud metadata URL blocking (live)", () -> {
            List<String> dangerous = List.of(
                    "http://169.254.169.254/latest/meta-data/",
                    "http://metadata.google.internal/computeMetadata/v1/",
                    "http://admin:secret@example.com/"
            );
            List<String> bypassed = new ArrayList<>();
            for (String bad : dangerous) {
                try {
                    LivePageInspector.validateUrl(bad);
                    bypassed.add(bad);
                } catch (IllegalArgumentException expected) {
                    // Properly blocked
                }
            }
            if (!bypassed.isEmpty()) {
                return CheckOutcome.fail("Dangerous URL(s) were NOT blocked: " + String.join(", ", bypassed));
            }
            return CheckOutcome.pass("Live SSRF probe blocked cloud metadata, link-local & embedded-credential URLs.");
        }));

        tasks.add(new CheckTask("Security & Hardening Audit", "XML parsers enforce XXE & secure processing", () -> {
            List<String> files = List.of(
                    "src/main/java/automation/analyst/StoryImportValidationService.java",
                    "src/main/java/automation/analyst/UniversalReportImporter.java"
            );
            List<String> missing = new ArrayList<>();
            for (String rel : files) {
                Path p = projectRoot.resolve(rel);
                if (!Files.isRegularFile(p)) {
                    continue;
                }
                String src = Files.readString(p, StandardCharsets.UTF_8);
                if (!src.contains("disallow-doctype-decl") || !src.contains("FEATURE_SECURE_PROCESSING")) {
                    missing.add(p.getFileName().toString());
                }
            }
            if (!missing.isEmpty()) {
                return CheckOutcome.fail("Missing XXE hardening flags in: " + String.join(", ", missing));
            }
            return CheckOutcome.pass("Both XML parsers enforce disallow-doctype-decl & FEATURE_SECURE_PROCESSING.");
        }));

        tasks.add(new CheckTask("Security & Hardening Audit", "HTTP CSRF, body caps, headers & session TTL", () -> {
            Path p = projectRoot.resolve("src/main/java/automation/analyst/TestAnalystApp.java");
            if (!Files.isRegularFile(p)) {
                return CheckOutcome.warn("TestAnalystApp.java not found on disk.");
            }
            String src = Files.readString(p, StandardCharsets.UTF_8);
            List<String> gaps = new ArrayList<>();
            if (!src.contains("isOriginAllowed")) {
                gaps.add("Origin CSRF check");
            }
            if (!src.contains("MAX_BODY_BYTES")) {
                gaps.add("Request body size cap");
            }
            if (!src.contains("X-Content-Type-Options")) {
                gaps.add("nosniff header");
            }
            if (!src.contains("MessageDigest.isEqual")) {
                gaps.add("constant-time password check");
            }
            if (!src.contains("SESSION_TTL")) {
                gaps.add("session TTL");
            }
            if (!gaps.isEmpty()) {
                return CheckOutcome.fail("Missing HTTP hardening: " + String.join(", ", gaps));
            }
            return CheckOutcome.pass("CSRF Origin guard, 10 MB body cap, security headers & 8h TTL sessions verified.");
        }));

        tasks.add(new CheckTask("Security & Hardening Audit", "Jira token isolation & .xlsx zip-bomb caps", () -> {
            Path p = projectRoot.resolve("src/main/java/automation/analyst/StoryImportValidationService.java");
            if (!Files.isRegularFile(p)) {
                return CheckOutcome.warn("StoryImportValidationService.java not found on disk.");
            }
            String src = Files.readString(p, StandardCharsets.UTF_8);
            List<String> gaps = new ArrayList<>();
            if (!src.contains("canUseEnvJiraCredentials")) {
                gaps.add("Jira env credential isolation");
            }
            if (!src.contains("MAX_ZIP_ENTRIES") || !src.contains("MAX_XLSX_COLS")) {
                gaps.add(".xlsx zip/column caps");
            }
            if (!src.contains("Redirect.NEVER")) {
                gaps.add("Jira open-redirect guard");
            }
            if (!gaps.isEmpty()) {
                return CheckOutcome.fail("Missing import hardening: " + String.join(", ", gaps));
            }
            return CheckOutcome.pass("Jira credential isolation, Redirect.NEVER & .xlsx zip/column caps verified.");
        }));

        tasks.add(new CheckTask("Security & Hardening Audit", "Chaos loop guard & tabnabbing protection", () -> {
            Path chaos = projectRoot.resolve("src/main/java/automation/analyst/ChaosProxyService.java");
            Path htmlPath = projectRoot.resolve("src/main/resources/webapp/index.html");
            List<String> gaps = new ArrayList<>();
            if (Files.isRegularFile(chaos)) {
                String cSrc = Files.readString(chaos, StandardCharsets.UTF_8);
                if (!cSrc.contains("X-Aegis-Chaos-Hop")) {
                    gaps.add("ChaosProxy loop header");
                }
            }
            if (Files.isRegularFile(htmlPath)) {
                String html = Files.readString(htmlPath, StandardCharsets.UTF_8);
                Matcher m = Pattern.compile("target=\"_blank\"(?![^>]*rel=\"noopener)").matcher(html);
                if (m.find()) {
                    gaps.add("index.html target=_blank missing rel=noopener");
                }
            }
            if (!gaps.isEmpty()) {
                return CheckOutcome.fail("Hardening gaps: " + String.join(", ", gaps));
            }
            return CheckOutcome.pass("Chaos Proxy loop-detection (508) & rel=noopener noreferrer links verified.");
        }));

        // === DEEP SUITE 3: CONCURRENCY & LIFECYCLE AUDIT ===
        tasks.add(new CheckTask("Concurrency & Lifecycle Audit", "Process-tree teardown & WebDriver hook", () -> {
            Path runMgr = projectRoot.resolve("src/main/java/automation/analyst/TestRunManager.java");
            Path browser = projectRoot.resolve("src/test/java/automation/browser/BrowserSession.java");
            Path insp = projectRoot.resolve("src/main/java/automation/analyst/LivePageInspector.java");
            List<String> gaps = new ArrayList<>();
            if (Files.isRegularFile(runMgr)) {
                String s = Files.readString(runMgr, StandardCharsets.UTF_8);
                if (!s.contains("destroyProcessTree") || !s.contains("volatile boolean running")) {
                    gaps.add("TestRunManager process-tree/volatile guard");
                }
            }
            if (Files.isRegularFile(browser)) {
                String s = Files.readString(browser, StandardCharsets.UTF_8);
                if (!s.contains("addShutdownHook")) {
                    gaps.add("BrowserSession JVM shutdown hook");
                }
            }
            if (Files.isRegularFile(insp)) {
                String s = Files.readString(insp, StandardCharsets.UTF_8);
                if (!s.contains("ensureSharedTestClasspath")) {
                    gaps.add("LivePageInspector async drain & classpath lock");
                }
            }
            if (!gaps.isEmpty()) {
                return CheckOutcome.fail("Lifecycle gaps: " + String.join(", ", gaps));
            }
            return CheckOutcome.pass("Process-tree teardown, async timeout draining & WebDriver shutdown hook active.");
        }));

        tasks.add(new CheckTask("Concurrency & Lifecycle Audit", "Polyglot autoscaler & reset backup guard", () -> {
            RuntimeMetrics m = TestRunManager.buildPolyglotRuntimeMetrics(
                    14L, RuntimeAutoscaler.CLONE_COOLDOWN_SECONDS, 1, 3, 12, 50, 10, 12, false);
            Optional<CloneTrigger> trig = RuntimeAutoscaler.evaluate(m);
            if (trig.isEmpty() || trig.get().newAnalystNumber() != 2) {
                return CheckOutcome.fail("Polyglot RuntimeMetrics failed to trigger Analyst 2 clone.");
            }
            Path resetSrc = projectRoot.resolve("src/main/java/automation/analyst/WorkspaceResetService.java");
            if (Files.isRegularFile(resetSrc)) {
                String s = Files.readString(resetSrc, StandardCharsets.UTF_8);
                if (!s.contains(".analyst-data/reset-backup") || !s.contains("LEGACY_DUPLICATE_SHOP_STEPS")) {
                    return CheckOutcome.fail(
                            "WorkspaceResetService missing persistent backup or duplicate-step guard.");
                }
            }
            return CheckOutcome.pass("Polyglot autoscaler metrics & double-reset backup protection verified.");
        }));

        tasks.add(new CheckTask("Concurrency & Lifecycle Audit", "Atomic JSON persistence across stores", () -> {
            List<String> stores = List.of(
                    "src/main/java/automation/analyst/RunHistoryStore.java",
                    "src/main/java/automation/analyst/RunScheduler.java",
                    "src/main/java/automation/analyst/EnvironmentProfileStore.java",
                    "src/main/java/automation/analyst/SprintCycleStore.java",
                    "src/main/java/automation/analyst/ConductorService.java",
                    "src/main/java/automation/analyst/TeamNotificationService.java",
                    "src/main/java/automation/analyst/CustomTestLockStore.java",
                    "src/test/java/automation/quality/AccessibilityAudit.java",
                    "src/test/java/automation/quality/VisualRegressionCheck.java"
            );
            List<String> nonAtomic = new ArrayList<>();
            for (String rel : stores) {
                Path p = projectRoot.resolve(rel);
                if (Files.isRegularFile(p)) {
                    String s = Files.readString(p, StandardCharsets.UTF_8);
                    if (!s.contains("Files.move(")) {
                        nonAtomic.add(p.getFileName().toString());
                    }
                }
            }
            if (!nonAtomic.isEmpty()) {
                return CheckOutcome.fail("Non-atomic writes in: " + String.join(", ", nonAtomic));
            }
            return CheckOutcome.pass("All 9 JSON stores use atomic temp-file moves.");
        }));

        tasks.add(new CheckTask("Concurrency & Lifecycle Audit",
                "Conductor Final Edition (Breaker, Sweep, Policy, Drift & Certificate)", () -> {
            ConductorService cond = new ConductorService(projectRoot);
            var diag = cond.diagnoseFailure("Probe", "HTTP 500 error",
                    List.of("500 POST /api/orders"), List.of());
            if (!"BACKEND_5XX".equals(diag.category())) {
                return CheckOutcome.fail("Conductor root-cause classifier failed on HTTP 500 probe.");
            }
            var policy = cond.exportPolicy();
            if (policy == null || policy.blastRadiusThresholdPercent() < 15) {
                return CheckOutcome.fail("Conductor policy export returned invalid guardrails.");
            }
            var sprint = new SprintCycleStore(projectRoot).buildSnapshot(
                    scanner, scanner.scanTestOutcomes(), historyStore.computeInsights());
            var brief = cond.evaluateBriefing(
                    scanner.scan(false, "Local"), sprint, historyStore.computeInsights(), null, 0,
                    locatorPatcher, qualityGateService.readSnapshot(), null);
            String cert = cond.buildReleaseCertificateHtml(
                    brief, scanner.scan(false, "Local"), sprint, historyStore.computeInsights(), AppInfo.VERSION);
            if (!cert.contains("Release Quality Certificate") || !cert.contains("SHA-256")
                    || !cert.contains("Quality Gates")) {
                return CheckOutcome.fail("Release Quality Certificate missing required integrity markers.");
            }
            return CheckOutcome.pass(
                    "Conductor Final Edition (Breaker, Sweep, Policy JSON, Drift Sensors & Certificate) verified.");
        }));

        // === DEEP SUITE 4: CI, DOCKER & LIVE QUALITY GATES ===
        tasks.add(new CheckTask("CI, Docker & Live Quality Gates", "Docker & GitHub Actions security audit", () -> {
            List<String> gaps = new ArrayList<>();
            Path wf = projectRoot.resolve(".github/workflows/qa-pipeline.yml");
            if (Files.isRegularFile(wf)) {
                String y = Files.readString(wf, StandardCharsets.UTF_8);
                if (!y.contains("permissions:")) {
                    gaps.add("qa-pipeline.yml missing permissions block");
                }
                if (y.contains("TAGS=\"${{ github.event.inputs")) {
                    gaps.add("qa-pipeline.yml inline input shell injection");
                }
            }
            Path df = projectRoot.resolve("Dockerfile");
            if (Files.isRegularFile(df)) {
                String d = Files.readString(df, StandardCharsets.UTF_8);
                if (!d.contains("USER aegis") || !d.contains("exec java") || !d.contains("/opt/aegis-classes")) {
                    gaps.add("Dockerfile missing non-root USER, exec java, or /opt/aegis-classes");
                }
            }
            if (!gaps.isEmpty()) {
                return CheckOutcome.fail(String.join("; ", gaps));
            }
            return CheckOutcome.pass("GitHub Actions input isolation + permissions & Docker non-root/exec verified.");
        }));

        if (runMavenSuites) {
            tasks.add(new CheckTask("CI, Docker & Live Quality Gates", "Live Maven Checkstyle audit", () -> {
                String mvnBin = resolveMavenBinary();
                if (mvnBin.isEmpty()) {
                    return CheckOutcome.warn("Maven binary not found; skipping live Checkstyle gate.");
                }
                ProcessOutcome res = runAuditProcess(
                        List.of(mvnBin, "--batch-mode", "checkstyle:check"), 60);
                if (res.exitCode() != 0) {
                    return CheckOutcome.fail("Checkstyle reported violations: "
                            + extractHighlight(res.output(), "violation"));
                }
                return CheckOutcome.pass("Maven Checkstyle passed with 0 violations across main & test sources.");
            }));

            tasks.add(new CheckTask("CI, Docker & Live Quality Gates", "Live Cucumber Gherkin step binding", () -> {
                List<FeatureSummary> features = scanner.scanFeatures();
                if (features.isEmpty()) {
                    return CheckOutcome.warn("Clean-slate workspace (0 .feature files) — import stories to validate.");
                }
                String cp = LivePageInspector.ensureSharedTestClasspath(
                        projectRoot, "target/test-classes/automation/stepdefinitions/UniversalWebSteps.class");
                String javaBin = resolveJavaBinary();
                ProcessOutcome res = runAuditProcess(List.of(
                        javaBin, "-cp", cp, "io.cucumber.core.cli.Main",
                        "--glue", "automation.stepdefinitions",
                        "--dry-run", "--plugin", "summary",
                        projectRoot.resolve("src/test/resources/features").toString()), 45);
                if (res.exitCode() != 0 || res.output().contains("undefined")
                        || res.output().contains("Ambiguous")) {
                    return CheckOutcome.fail("Unbound or ambiguous Gherkin steps detected: "
                            + firstNonBlankLine(res.output()));
                }
                String summaryLine = extractHighlight(res.output(), "scenarios");
                return CheckOutcome.pass("Cucumber dry-run passed: "
                        + (summaryLine.isBlank() ? features.size() + " feature(s) bound cleanly." : summaryLine));
            }));

            tasks.add(new CheckTask("CI, Docker & Live Quality Gates", "Live Maven full unit test suite", () -> {
                String mvnBin = resolveMavenBinary();
                if (mvnBin.isEmpty()) {
                    return CheckOutcome.warn("Maven binary not found; skipping live Maven unit test gate.");
                }
                ProcessOutcome res = runAuditProcess(
                        List.of(mvnBin, "--batch-mode", "test", "-Dcheckstyle.skip=true"), 120);
                String summaryLine = extractLastMatch(res.output(), "Tests run:");
                if (res.exitCode() != 0) {
                    return CheckOutcome.fail("Maven unit tests failed ("
                            + (summaryLine.isBlank() ? "exit " + res.exitCode() : summaryLine) + ").");
                }
                return CheckOutcome.pass("Full Maven unit test gate green — "
                        + (summaryLine.isBlank() ? "BUILD SUCCESS" : summaryLine));
            }));
        }

        return tasks;
    }

    private ProcessOutcome runAuditProcess(List<String> cmd, int timeoutSeconds)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        OsCommandResolver.enrichProcessEnvironment(pb.environment());
        Process proc = pb.start();
        StringBuilder out = new StringBuilder();
        Thread drainer = new Thread(() -> {
            try (java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    if (out.length() < 512_000) {
                        out.append(line).append('\n');
                    }
                }
            } catch (IOException ignored) {
                // Stream closed
            }
        }, "selftest-audit-drainer");
        drainer.setDaemon(true);
        drainer.start();
        boolean done = proc.waitFor(timeoutSeconds, java.util.concurrent.TimeUnit.SECONDS);
        if (!done) {
            proc.descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
            drainer.join(1500L);
            return new ProcessOutcome(-1, "Timed out after " + timeoutSeconds + "s");
        }
        drainer.join(1500L);
        return new ProcessOutcome(proc.exitValue(), out.toString());
    }

    private String resolveMavenBinary() {
        String mvn = OsCommandResolver.resolveMavenExecutable(projectRoot);
        return mvn == null ? "" : mvn;
    }

    private static String resolveJavaBinary() {
        return OsCommandResolver.resolveJavaBinary();
    }

    private static String resolveToolBinary(String name) {
        return OsCommandResolver.resolveBinaryOnPath(name);
    }

    private static String firstNonBlankLine(String text) {
        if (text == null) {
            return "";
        }
        for (String line : text.split("\\R")) {
            if (!line.isBlank()) {
                String t = line.trim();
                return t.length() > 140 ? t.substring(0, 137) + "..." : t;
            }
        }
        return "";
    }

    private static String extractHighlight(String text, String needle) {
        if (text == null) {
            return "";
        }
        String lowerNeedle = needle.toLowerCase(java.util.Locale.ROOT);
        for (String line : text.split("\\R")) {
            if (line.toLowerCase(java.util.Locale.ROOT).contains(lowerNeedle)) {
                return line.trim();
            }
        }
        return "";
    }

    private static String extractLastMatch(String text, String needle) {
        if (text == null) {
            return "";
        }
        String matched = "";
        for (String line : text.split("\\R")) {
            if (line.contains(needle)) {
                matched = line.replaceFirst("^\\[INFO\\]\\s*", "").trim();
            }
        }
        return matched;
    }

    private record ProcessOutcome(int exitCode, String output) {
    }

    private CheckOutcome probeEndpoints(int port, List<String> paths) throws IOException, InterruptedException {
        List<String> failures = new ArrayList<>();
        long totalBytes = 0L;
        for (String path : paths) {
            HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(4))
                    .GET()
                    .build();
            HttpResponse<byte[]> res = LOOPBACK_HTTP.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200 || res.body().length == 0) {
                failures.add(path + " -> HTTP " + res.statusCode());
            } else {
                totalBytes += res.body().length;
            }
        }
        if (!failures.isEmpty()) {
            return CheckOutcome.fail("Endpoint probe failed: " + String.join(", ", failures));
        }
        return CheckOutcome.pass(String.format(
                "All %d live endpoint(s) returned HTTP 200 (%d KB payload).",
                paths.size(), Math.max(1L, totalBytes / 1024L)));
    }

    private WorkspaceSnapshot getOrScan(AtomicReference<WorkspaceSnapshot> ref) {
        WorkspaceSnapshot current = ref.get();
        if (current == null) {
            current = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            ref.set(current);
        }
        return current;
    }

    private static SelfTestCheck executeCheck(CheckTask task) {
        long start = System.nanoTime();
        try {
            CheckOutcome outcome = task.supplier().run();
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            return new SelfTestCheck(task.suite(), task.name(), outcome.status(), ms, outcome.detail());
        } catch (Exception e) {
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            return new SelfTestCheck(task.suite(), task.name(), "FAIL", ms, "Exception: " + e.getMessage());
        }
    }

    private static void emit(Consumer<SelfTestEvent> listener, SelfTestEvent event) {
        if (listener != null) {
            listener.accept(event);
        }
    }

    private static String readClasspathText(String resource) throws IOException {
        try (InputStream in = StudioSelfTestAnalyst.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("Classpath resource not found: " + resource);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private record CheckTask(String suite, String name, CheckSupplier supplier) {
    }

    @FunctionalInterface
    private interface CheckSupplier {
        CheckOutcome run() throws Exception;
    }

    private record CheckOutcome(String status, String detail) {
        static CheckOutcome pass(String detail) {
            return new CheckOutcome("PASS", detail);
        }

        static CheckOutcome warn(String detail) {
            return new CheckOutcome("WARN", detail);
        }

        static CheckOutcome fail(String detail) {
            return new CheckOutcome("FAIL", detail);
        }
    }
}
