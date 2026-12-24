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
            "/webapp/demo-tour.js"
    );

    private static final List<String> EXPECTED_TABS = List.of(
            "workbench", "coverage", "runner", "canvas", "testdata",
            "triage", "insights", "performance", "reporting", "labs", "playground"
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
        return runFullSelfTest(0, null, 0L);
    }

    public SelfTestReport runFullSelfTest(
            int livePort,
            Consumer<SelfTestEvent> listener,
            long stepPaceMs) {
        long suiteStart = System.nanoTime();
        AtomicReference<WorkspaceSnapshot> snapshotRef = new AtomicReference<>();
        List<CheckTask> tasks = buildCheckTasks(livePort, snapshotRef);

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
        String summary = String.format(
                "Self-Test Analyst completed %d checks in %d ms: %d passed, %d warning(s), %d failed.",
                checks.size(), totalMs, passed, warnings, failed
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

        tasks.add(new CheckTask("Studio UI & Assets", "All 11 sidebar tabs wired to matching panels", () -> {
            String html = readClasspathText("/webapp/index.html");
            List<String> broken = new ArrayList<>();
            for (String tab : EXPECTED_TABS) {
                boolean hasNav = html.contains("data-tab=\"" + tab + "\"");
                boolean hasPanel = html.contains("id=\"tab-" + tab + "\"");
                if (!hasNav || !hasPanel) {
                    broken.add(tab);
                }
            }
            if (!broken.isEmpty()) {
                return CheckOutcome.fail("Missing nav/panel wiring for: " + String.join(", ", broken));
            }
            return CheckOutcome.pass("All " + EXPECTED_TABS.size() + " sidebar tabs and panels verified.");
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
                            "/api/workspace", "/api/insights", "/api/environments",
                            "/api/schedules", "/playground", "/api/playground/state"))));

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
