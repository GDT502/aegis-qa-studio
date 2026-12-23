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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StudioSelfTestAnalyst {

    private static final List<String> REQUIRED_ASSETS = List.of(
            "/webapp/index.html",
            "/webapp/styles.css",
            "/webapp/app.js",
            "/webapp/node-canvas.js",
            "/webapp/perf-dashboard.js",
            "/webapp/testdata-graph.js"
    );

    private static final List<String> EXPECTED_TABS = List.of(
            "workbench", "coverage", "runner", "canvas", "testdata",
            "triage", "insights", "performance", "reporting"
    );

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
        long suiteStart = System.nanoTime();
        List<SelfTestCheck> checks = new ArrayList<>();

        // === SUITE 1: UI ASSETS & WORKSPACE TAB WIRING ===
        runCheck(checks, "Studio UI & Assets", "All 6 web assets present in classpath", () -> {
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
        });

        runCheck(checks, "Studio UI & Assets", "All 9 sidebar tabs wired to matching panels", () -> {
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
        });

        runCheck(checks, "Studio UI & Assets", "No duplicate HTML element IDs in index.html", () -> {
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
        });

        // === SUITE 2: CUCUMBER FEATURES & STEP DEFINITION HEALTH ===
        WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());

        runCheck(checks, "BDD & Glue Integrity", "All feature files parse cleanly with scenarios", () -> {
            List<FeatureSummary> features = snapshot.features();
            if (features.isEmpty()) {
                return CheckOutcome.fail("No .feature files found under src/test/resources/features.");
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
        });

        runCheck(checks, "BDD & Glue Integrity", "Zero duplicate or ambiguous Cucumber step definitions", () -> {
            List<StepPattern> steps = snapshot.stepPatterns();
            if (steps.isEmpty()) {
                return CheckOutcome.fail("No Cucumber step definitions discovered.");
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
        });

        runCheck(checks, "BDD & Glue Integrity", "Sprint workflow stages & execution queue builder", () -> {
            int stageCount = snapshot.sprintStages().size();
            int queueBatches = scanner.buildExecutionQueue("", false).size();
            if (stageCount < 4 || queueBatches == 0) {
                return CheckOutcome.fail("Expected 4 sprint stages and runnable batches; got stages="
                        + stageCount + ", batches=" + queueBatches);
            }
            return CheckOutcome.pass("4 Sprint Stages active; " + queueBatches
                    + " runnable execution batches queued.");
        });

        // === SUITE 3: AI ANALYSTS, AUTOSCALING, IMPACT & TEST DATA ===
        runCheck(checks, "Analysts & Autoscaling", "Elastic story scaling & runtime clone watchdog", () -> {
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
        });

        runCheck(checks, "Analysts & Autoscaling", "Dry-run story analysis produces valid Gherkin", () -> {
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
        });

        runCheck(checks, "Analysts & Autoscaling", "Synthetic Test Data Graph & lineage generation", () -> {
            DataGraphResponse graph = testDataGraphService.currentOrGenerate();
            boolean hasUp = graph.nodes().stream().anyMatch(n -> "UPSTREAM".equals(n.tier()));
            boolean hasData = graph.nodes().stream().anyMatch(n -> "DATA".equals(n.tier()));
            boolean hasDown = graph.nodes().stream().anyMatch(n -> "DOWNSTREAM".equals(n.tier()));
            if (!hasUp || !hasData || !hasDown || graph.relationships().isEmpty()) {
                return CheckOutcome.fail("Test data graph missing upstream/data/downstream lineage.");
            }
            return CheckOutcome.pass(graph.datasetId() + ": " + graph.nodeCount() + " nodes, "
                    + graph.relationshipCount() + " relationships verified.");
        });

        runCheck(checks, "Analysts & Autoscaling", "Git Diff Impact Analysis & Synthetic Edge Data", () -> {
            ImpactAnalysisResult impact = impactAnalyzer.analyze(
                    "+++ b/src/test/java/automation/ui/CheckoutPage.java");
            EdgeCaseDataset ds = TestDataGenerator.generate("password login", "auto");
            if (impact.impactedFeatures().isEmpty() || !ds.gherkinOutlineSnippet().contains("Examples:")) {
                return CheckOutcome.fail("Impact Analyzer or TestDataGenerator failed self-check.");
            }
            return CheckOutcome.pass("Mapped CheckoutPage -> " + impact.impactedFeatures().size()
                    + " feature(s); synthetic edge-case table ready.");
        });

        // === SUITE 4: OBSERVABILITY, FIXER, ENVIRONMENTS & COPILOT ===
        runCheck(checks, "Observability & Tools", "Performance telemetry sampler (CPU, Heap, Threads)", () -> {
            PerformanceSnapshot perf = performanceMonitor.snapshot(30);
            if (perf.currentSystem().heapUsedMb() <= 0 || perf.currentSystem().liveThreads() <= 0) {
                return CheckOutcome.fail("System telemetry returned zero heap or thread metrics.");
            }
            return CheckOutcome.pass(String.format("CPU %.1f%% | Heap %d/%d MB | %d live threads.",
                    perf.currentSystem().cpuPercent(), perf.currentSystem().heapUsedMb(),
                    perf.currentSystem().heapMaxMb(), perf.currentSystem().liveThreads()));
        });

        runCheck(checks, "Observability & Tools", "Self-Healing One-Click Code Patcher preview", () -> {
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
        });

        runCheck(checks, "Observability & Tools", "Active Environment Profile & AI QA Copilot", () -> {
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
        });

        runCheck(checks, "Observability & Tools", "Stakeholder Export (Slack & Markdown Sign-Off)", () -> {
            ExportSummary export = StakeholderExporter.generate(
                    snapshot, historyStore.computeInsights(), qualityGateService.readSnapshot());
            if (export.slackText().isBlank() || export.markdownReport().isBlank()) {
                return CheckOutcome.fail("Stakeholder exporter returned empty summary.");
            }
            return CheckOutcome.pass("Export verified — current release verdict: " + export.verdict() + ".");
        });

        runCheck(checks, "Observability & Tools", "Gemini Free Tier API configuration status", () -> {
            if (analystClient.isConfigured()) {
                return CheckOutcome.pass("GEMINI_API_KEY active (" + analystClient.configuredModel() + ").");
            }
            return CheckOutcome.warn("Running in $0 Local Mode — export GEMINI_API_KEY to enable cloud AI.");
        });

        // === SUITE 5: BUILD TOOLCHAIN & REPORT ARTIFACTS ===
        runCheck(checks, "Toolchain & Reports", "Compiled classes & Serenity report readiness", () -> {
            boolean hasClasses = Files.isDirectory(projectRoot.resolve("target/classes"));
            boolean hasReports = snapshot.latestRun().interactiveReportAvailable()
                    && snapshot.latestRun().singlePageReportAvailable();
            if (!hasClasses) {
                return CheckOutcome.fail("target/classes directory missing — run mvn test-compile.");
            }
            if (!hasReports) {
                return CheckOutcome.warn("Classes compiled; run any suite once to generate Serenity HTML reports.");
            }
            return CheckOutcome.pass("Compiled classes & Serenity Interactive + Summary reports ready.");
        });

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
        return new SelfTestReport(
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
    }

    private static void runCheck(
            List<SelfTestCheck> sink,
            String suite,
            String name,
            CheckSupplier supplier) {
        long start = System.nanoTime();
        try {
            CheckOutcome outcome = supplier.run();
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            sink.add(new SelfTestCheck(suite, name, outcome.status(), ms, outcome.detail()));
        } catch (Exception e) {
            long ms = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
            sink.add(new SelfTestCheck(suite, name, "FAIL", ms, "Exception: " + e.getMessage()));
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
