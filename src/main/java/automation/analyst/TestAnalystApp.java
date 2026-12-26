package automation.analyst;

import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.TriageReport;
import automation.analyst.AnalystModels.TriageRequest;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.ApiContractService.ContractValidationRequest;
import automation.analyst.ApiContractService.ContractValidationResult;
import automation.analyst.BacklogBatchAnalyzer.BatchAnalysisResponse;
import automation.analyst.BrowserRecorderService.RecorderSnapshot;
import automation.analyst.ChaosProxyService.ChaosConfig;
import automation.analyst.ChaosProxyService.ChaosProbeResult;
import automation.analyst.ChaosProxyService.ChaosSnapshot;
import automation.analyst.CiPackService.CiPackSnapshot;
import automation.analyst.CiPackService.WorkflowOptions;
import automation.analyst.ConductorService.ConductorBriefing;
import automation.analyst.SprintCycleStore.CycleActionResult;
import automation.analyst.SprintCycleStore.SprintCycleSnapshot;
import automation.analyst.TeamNotificationService.NotificationBundle;
import automation.analyst.TeamNotificationService.RunSummaryContext;
import automation.analyst.TeamNotificationService.WebhookConfigSnapshot;
import automation.analyst.TeamNotificationService.WebhookDeliveryRecord;
import automation.analyst.CloudDeploymentPackService.BlueprintPackSnapshot;
import automation.analyst.CloudDeploymentPackService.CloudBlueprint;
import automation.analyst.CloudGridProfileService.CloudGridSnapshot;
import automation.analyst.EnvironmentProfileStore.EnvironmentProfile;
import automation.analyst.EnvironmentProfileStore.EnvironmentState;
import automation.analyst.ExploratorySessionService.ConvertedArtifacts;
import automation.analyst.ExploratorySessionService.ExploratorySession;
import automation.analyst.FailureDebugger.FailureDiagnosis;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.FilmstripService.ScenarioFilmstrip;
import automation.analyst.ImpactAnalyzer.ImpactAnalysisResult;
import automation.analyst.LivePageInspector.PageInspectionResult;
import automation.analyst.LocatorPatcher.PatchPreview;
import automation.analyst.LocatorPatcher.PatchResult;
import automation.analyst.MultiFrameworkCodegenService.GeneratedCodeArtifact;
import automation.analyst.PerformanceMonitorService.LoadProbeResult;
import automation.analyst.PerformanceMonitorService.PerformanceSnapshot;
import automation.analyst.PolyglotTestRunnerService.PolyglotRunStatus;
import automation.analyst.QaCopilotService.CopilotReply;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.ReleaseWallboardService.WallboardSnapshot;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunScheduler.ScheduleEntry;
import automation.analyst.SecurityAuditService.SecurityAuditReport;
import automation.analyst.StakeholderExporter.ExportSummary;
import automation.analyst.StoryImportValidationService.ImportValidationReport;
import automation.analyst.StudioSelfTestAnalyst.SelfTestReport;
import automation.analyst.TestDataGenerator.EdgeCaseDataset;
import automation.analyst.TestDataGraphService.DataGraphResponse;
import automation.analyst.TestQualityAuditorService.TestQualityReport;
import automation.analyst.TestRunManager.RunRequest;
import automation.analyst.TestRunManager.RunStatus;
import automation.analyst.TraceabilityService.RtmSnapshot;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.WorkspaceResetService.ResetResult;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

public final class TestAnalystApp {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Gson COMPACT_GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int DEFAULT_PORT = 8080;
    private static final int MAX_BODY_BYTES = 10 * 1024 * 1024;
    private static final int MAX_SESSIONS = 256;
    private static final java.time.Duration SESSION_TTL = java.time.Duration.ofHours(8);
    private static final java.security.SecureRandom SECURE_RANDOM = new java.security.SecureRandom();

    private record SessionRecord(String username, java.time.Instant expiresAt) {
    }

    private final Path projectRoot;
    private final Map<String, SessionRecord> activeSessions = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicBoolean stopping =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile java.time.Instant serverStartedAt = java.time.Instant.now();
    private java.util.concurrent.ExecutorService httpExecutor;
    private final WorkspaceScanner scanner;
    private final GeminiAnalystClient analystClient;
    private final MultiAnalystOrchestrator orchestrator;
    private final TestRunManager runManager;
    private final LocatorPatcher locatorPatcher;
    private final LivePageInspector livePageInspector;
    private final FailureDebugger failureDebugger;
    private final FailureEvidenceStore failureEvidenceStore;
    private final QualityGateService qualityGateService;
    private final BacklogBatchAnalyzer backlogBatchAnalyzer;
    private final ImpactAnalyzer impactAnalyzer;
    private final FilmstripService filmstripService;
    private final RunScheduler runScheduler;
    private final PerformanceMonitorService performanceMonitor;
    private final EnvironmentProfileStore environmentStore;
    private final QaCopilotService copilotService;
    private final TestDataGraphService testDataGraphService;
    private final BrowserRecorderService recorderService;
    private final ChaosProxyService chaosProxyService;
    private final SecurityAuditService securityAuditService;
    private final CiPackService ciPackService;
    private final TeamNotificationService teamNotificationService;
    private final SprintCycleStore sprintCycleStore;
    private final ConductorService conductorService;
    private final TestQualityAuditorService testQualityAuditor;
    private final ExploratorySessionService exploratoryService;
    private final CloudGridProfileService cloudGridService;
    private final CloudDeploymentPackService cloudDeploymentPack;
    private final PolyglotTestRunnerService polyglotRunner;
    private final WorkspaceResetService resetService;
    private final TrainingPlaygroundService playgroundService;
    private final StudioSelfTestAnalyst selfTestAnalyst;
    private final AppTestModeService appTestModeService;
    private final CustomTestLockStore customTestLockStore;
    private volatile Process managedEditorProcess;
    private volatile int managedEditorPort = TestEditorAddOnApp.DEFAULT_PORT;
    private HttpServer server;

    public TestAnalystApp(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = new WorkspaceScanner(this.projectRoot);
        this.analystClient = new GeminiAnalystClient();
        this.orchestrator = new MultiAnalystOrchestrator(this.analystClient);
        this.runManager = new TestRunManager(this.projectRoot);
        this.locatorPatcher = new LocatorPatcher(this.projectRoot);
        this.livePageInspector = new LivePageInspector(this.projectRoot);
        this.failureDebugger = new FailureDebugger(this.projectRoot);
        this.failureEvidenceStore = new FailureEvidenceStore(this.projectRoot);
        this.qualityGateService = new QualityGateService(this.projectRoot);
        this.backlogBatchAnalyzer = new BacklogBatchAnalyzer(this.orchestrator);
        this.impactAnalyzer = new ImpactAnalyzer(this.projectRoot);
        this.filmstripService = new FilmstripService(this.projectRoot);
        this.runScheduler = new RunScheduler(this.projectRoot, this.runManager);
        this.performanceMonitor = new PerformanceMonitorService(this.scanner, this.runManager);
        this.environmentStore = new EnvironmentProfileStore(this.projectRoot);
        this.copilotService = new QaCopilotService(this.analystClient);
        this.testDataGraphService = new TestDataGraphService(this.projectRoot);
        this.recorderService = new BrowserRecorderService(this.projectRoot);
        this.chaosProxyService = new ChaosProxyService();
        this.securityAuditService = new SecurityAuditService(this.projectRoot);
        this.ciPackService = new CiPackService(this.projectRoot);
        this.teamNotificationService = new TeamNotificationService(this.projectRoot);
        this.sprintCycleStore = new SprintCycleStore(this.projectRoot);
        this.conductorService = new ConductorService(this.projectRoot);
        this.testQualityAuditor = new TestQualityAuditorService(this.projectRoot);
        this.exploratoryService = new ExploratorySessionService(this.projectRoot);
        this.cloudGridService = new CloudGridProfileService(this.projectRoot);
        this.cloudDeploymentPack = new CloudDeploymentPackService(this.projectRoot);
        this.polyglotRunner = new PolyglotTestRunnerService(this.projectRoot);
        this.resetService = new WorkspaceResetService(this.projectRoot);
        this.playgroundService = new TrainingPlaygroundService();
        this.appTestModeService = new AppTestModeService(this.projectRoot);
        this.customTestLockStore = new CustomTestLockStore(this.projectRoot);
        this.selfTestAnalyst = new StudioSelfTestAnalyst(
                this.projectRoot,
                this.scanner,
                this.analystClient,
                this.orchestrator,
                this.locatorPatcher,
                this.impactAnalyzer,
                this.performanceMonitor,
                this.environmentStore,
                this.copilotService,
                this.testDataGraphService,
                this.qualityGateService,
                this.runManager.historyStore()
        );
        EnvironmentProfile active = this.environmentStore.activeProfile();
        this.runManager.setActiveEnvironment(active.name(), active.baseUrl());
        this.runManager.setTestDataGraphService(this.testDataGraphService);
    }

    public static void main(String[] args) throws IOException {
        int port = resolvePort();
        Path root = Path.of("").toAbsolutePath().normalize();
        TestAnalystApp app = new TestAnalystApp(root);
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop, "aegis-shutdown"));
        int boundPort = app.start(port);
        System.out.println("=================================================================");
        System.out.println("  Aegis QA Studio running at http://localhost:" + boundPort);
        System.out.println("  Gemini Free Tier AI: "
                + (app.analystClient.isConfigured()
                ? "ENABLED (" + app.analystClient.configuredModel() + ")"
                : "LOCAL MODE (set GEMINI_API_KEY to enable Gemini AI)"));
        System.out.println("  Press Ctrl+C to stop.");
        System.out.println("=================================================================");
    }

    private static String resolveBindHost() {
        String host = System.getProperty("analyst.host");
        if (host == null || host.isBlank()) {
            host = System.getenv("ANALYST_HOST");
        }
        return (host == null || host.isBlank()) ? "127.0.0.1" : host.trim();
    }

    private com.sun.net.httpserver.HttpHandler guarded(com.sun.net.httpserver.HttpHandler delegate) {
        return exchange -> {
            try {
                if (!isOriginAllowed(exchange)) {
                    sendJson(exchange, 403, Map.of("error", "Cross-origin state-changing request rejected."));
                    return;
                }
                delegate.handle(exchange);
            } catch (IllegalArgumentException e) {
                sendJson(exchange, 400, Map.of("error",
                        e.getMessage() == null ? "Invalid request" : e.getMessage()));
            } catch (RuntimeException e) {
                sendJson(exchange, 500, Map.of("error", "Internal server error"));
            }
        };
    }

    private static boolean isOriginAllowed(HttpExchange exchange) {
        String method = exchange.getRequestMethod();
        if ("GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method)
                || "OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin == null || origin.isBlank()) {
            return true;
        }
        try {
            java.net.URI uri = java.net.URI.create(origin.trim());
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            return "localhost".equals(host) || "127.0.0.1".equals(host) || "::1".equals(host);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public int start(int port) throws IOException {
        stopping.set(false);
        serverStartedAt = java.time.Instant.now();
        server = HttpServer.create(new InetSocketAddress(resolveBindHost(), port), 0);
        registerContext("/api/about", this::handleAbout);
        registerContext("/api/auth/login", this::handleAuthLogin);
        registerContext("/api/auth/logout", this::handleAuthLogout);
        registerContext("/api/auth/session", this::handleAuthSession);
        registerContext("/api/workspace/reset", this::handleWorkspaceReset);
        registerContext("/playground", this::handlePlaygroundPage);
        registerContext("/api/playground/state", this::handlePlaygroundState);
        registerContext("/api/playground/translate", this::handlePlaygroundTranslate);
        registerContext("/api/playground/products", this::handlePlaygroundProducts);
        registerContext("/api/playground/orders", this::handlePlaygroundOrders);
        registerContext("/api/workspace", this::handleWorkspace);
        registerContext("/api/analyze-story", this::handleAnalyzeStory);
        registerContext("/api/autopilot/batch", this::handleAutopilotBatch);
        registerContext("/api/autopilot", this::handleAutopilot);
        registerContext("/api/import/template", this::handleImportTemplate);
        registerContext("/api/import/spreadsheet", this::handleImportSpreadsheet);
        registerContext("/api/import/jira/status", this::handleJiraStatus);
        registerContext("/api/import/jira", this::handleImportJira);
        registerContext("/api/inspect-url", this::handleInspectUrl);
        registerContext("/api/features/save", this::handleSaveFeature);
        registerContext("/api/steps/save", this::handleSaveSteps);
        registerContext("/api/runs/start", this::handleStartRun);
        registerContext("/api/runs/rerun-failed", this::handleRerunFailed);
        registerContext("/api/runs/rerun-scenarios", this::handleRerunScenarios);
        registerContext("/api/runs/status", this::handleRunStatus);
        registerContext("/api/runs/capacity", this::handleRunCapacity);
        registerContext("/api/runs/stream", this::handleRunStream);
        registerContext("/api/runs/clone", this::handleCloneAnalyst);
        registerContext("/api/runs/stop", this::handleStopRun);
        registerContext("/api/triage/quarantine", this::handleQuarantine);
        registerContext("/api/triage/flaky", this::handleFlakyTriage);
        registerContext("/api/triage/dismiss", this::handleDismissFailure);
        registerContext("/api/triage", this::handleTriage);
        registerContext("/api/evidence", this::handleEvidence);
        registerContext("/api/healing/preview-fix", this::handlePreviewFix);
        registerContext("/api/healing/apply-fix", this::handleApplyFix);
        registerContext("/api/healing/fix-and-verify", this::handleHealingFixAndVerify);
        registerContext("/api/healing/verify-all", this::handleHealingVerifyAll);
        registerContext("/api/healing/verify-status", this::handleHealingVerifyStatus);
        registerContext("/api/healing/bulk-fix", this::handleHealingBulkFix);
        registerContext("/api/sprints/state", this::handleSprintState);
        registerContext("/api/sprints/next-cycle", this::handleSprintNextCycle);
        registerContext("/api/sprints/close-sprint", this::handleSprintClose);
        registerContext("/api/sprints/update", this::handleSprintUpdate);
        registerContext("/api/conductor/briefing", this::handleConductorBriefing);
        registerContext("/api/conductor/config", this::handleConductorConfig);
        registerContext("/api/conductor/snooze", this::handleConductorSnooze);
        registerContext("/api/conductor/action", this::handleConductorAction);
        registerContext("/api/conductor/auto-heal", this::handleConductorAutoHeal);
        registerContext("/api/conductor/diagnose", this::handleConductorDiagnose);
        registerContext("/api/conductor/certificate", this::handleConductorCertificate);
        registerContext("/api/conductor/digest", this::handleConductorDigest);
        registerContext("/api/conductor/sweep", this::handleConductorSweep);
        registerContext("/api/conductor/policy", this::handleConductorPolicy);
        registerContext("/api/insights", this::handleInsights);
        registerContext("/api/quality/accept-baseline", this::handleAcceptBaseline);
        registerContext("/api/backlog/import", this::handleBacklogImport);
        registerContext("/api/export/summary", this::handleExportSummary);
        registerContext("/api/impact/analyze", this::handleImpactAnalyze);
        registerContext("/api/filmstrip", this::handleFilmstrip);
        registerContext("/api/schedules/test-webhook", this::handleTestWebhook);
        registerContext("/api/schedules", this::handleSchedules);
        registerContext("/api/generate-test-data", this::handleGenerateTestData);
        registerContext("/api/performance/probe", this::handlePerformanceProbe);
        registerContext("/api/performance", this::handlePerformanceSnapshot);
        registerContext("/api/environments", this::handleEnvironments);
        registerContext("/api/copilot/chat", this::handleCopilotChat);
        registerContext("/api/testdata/graph", this::handleTestDataGraph);
        registerContext("/api/testdata/generate", this::handleTestDataGenerate);
        registerContext("/api/testdata/save-fixture", this::handleTestDataSaveFixture);
        registerContext("/api/recorder", this::handleRecorder);
        registerContext("/api/chaos/probe", this::handleChaosProbe);
        registerContext("/api/chaos", this::handleChaos);
        registerContext("/api/security/audit", this::handleSecurityAudit);
        registerContext("/api/ci-pack/pr-summary", this::handleCiPrSummary);
        registerContext("/api/ci-pack/sync-workflow", this::handleCiSyncWorkflow);
        registerContext("/api/ci-pack", this::handleCiPack);
        registerContext("/api/webhooks/config", this::handleWebhookConfig);
        registerContext("/api/webhooks/preview", this::handleWebhookPreview);
        registerContext("/api/webhooks/send", this::handleWebhookSend);
        registerContext("/api/rtm/export", this::handleRtmExport);
        registerContext("/api/rtm", this::handleRtm);
        registerContext("/api/quality-audit", this::handleQualityAudit);
        registerContext("/api/contracts/validate", this::handleContractValidate);
        registerContext("/api/exploratory", this::handleExploratory);
        registerContext("/api/wallboard", this::handleWallboard);
        registerContext("/api/codegen/convert", this::handleCodegenConvert);
        registerContext("/api/cloud-grids", this::handleCloudGrids);
        registerContext("/api/reports/universal", this::handleUniversalReports);
        registerContext("/api/cloud-blueprints", this::handleCloudBlueprints);
        registerContext("/api/polyglot/status", this::handlePolyglotStatus);
        registerContext("/api/polyglot/save", this::handlePolyglotSave);
        registerContext("/api/polyglot/run", this::handlePolyglotRun);
        registerContext("/api/polyglot/install", this::handlePolyglotInstall);
        registerContext("/api/polyglot/stop", this::handlePolyglotStop);
        registerContext("/api/self-test/run", this::handleSelfTest);
        registerContext("/api/self-test/stream", this::handleSelfTestStream);
        registerContext("/api/self-test/live-browser", this::handleLiveBrowserSelfTest);
        registerContext("/api/test-mode/start", this::handleTestModeStart);
        registerContext("/api/test-mode/status", this::handleTestModeStatus);
        registerContext("/api/test-mode/stop", this::handleTestModeStop);
        registerContext("/api/custom-tests/locks", this::handleCustomTestLocks);
        registerContext("/api/custom-tests/lock", this::handleCustomTestLockToggle);
        registerContext("/api/stages/move", this::handleStageMove);
        registerContext("/api/stages/promote-passed", this::handleStagePromotePassed);
        registerContext("/api/editor-addon/status", this::handleEditorAddonStatus);
        registerContext("/api/editor-addon/start", this::handleEditorAddonStart);
        registerContext("/api/editor-addon/stop", this::handleEditorAddonStop);
        registerContext("/reports", this::handleTestReports);
        registerContext("/", this::handleStaticWebApp);
        httpExecutor = Executors.newFixedThreadPool(32, r -> {
            Thread t = new Thread(r, "aegis-http-worker");
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(httpExecutor);
        server.start();
        runScheduler.start();
        performanceMonitor.start();
        conductorService.startMorningBriefScheduler(() -> {
            try {
                if (teamNotificationService.readConfigSnapshot().configured()) {
                    var rec = teamNotificationService.dispatchRichWebhook("", "", buildNotificationContext());
                    return rec != null && rec.delivered();
                }
                return false;
            } catch (RuntimeException ignored) {
                return false;
            }
        });
        return server.getAddress().getPort();
    }

    private void registerContext(String path, com.sun.net.httpserver.HttpHandler handler) {
        server.createContext(path, guarded(handler));
    }

    public void stop() {
        stopping.set(true);
        conductorService.stop();
        runScheduler.stop();
        performanceMonitor.stop();
        recorderService.stopRecording();
        chaosProxyService.stopProxy();
        polyglotRunner.stopRun();
        runManager.stopRun();
        appTestModeService.stop();
        stopManagedEditorAddon();
        if (server != null) {
            server.stop(0);
        }
        if (httpExecutor != null) {
            httpExecutor.shutdownNow();
            httpExecutor = null;
        }
    }

    private void handleAbout(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        AppInfo.AboutSnapshot info = AppInfo.buildSnapshot(
                projectRoot,
                serverStartedAt,
                analystClient,
                environmentStore,
                polyglotRunner,
                scanner
        );
        sendJson(exchange, 200, info);
    }

    private void handleAuthLogin(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            AuthLoginRequest req = readJson(exchange, AuthLoginRequest.class);
            String user = req == null || req.username() == null ? "" : req.username().trim();
            String pass = req == null || req.password() == null ? "" : req.password();
            String envUser = System.getenv("AEGIS_LOGIN_USER");
            String envPass = System.getenv("AEGIS_LOGIN_PASSWORD");
            String expectedUser = (envUser == null || envUser.isBlank()) ? "admin" : envUser.trim();
            String expectedPass = (envPass == null || envPass.isBlank()) ? "aegis2026" : envPass;

            boolean demoMode = envUser == null || envUser.isBlank();
            boolean validUser = user.equalsIgnoreCase(expectedUser)
                    || (demoMode && user.equalsIgnoreCase("qa-lead"));
            boolean validPass = java.security.MessageDigest.isEqual(
                    expectedPass.getBytes(StandardCharsets.UTF_8),
                    pass.getBytes(StandardCharsets.UTF_8));
            if (user.isBlank() || pass.isBlank() || !validUser || !validPass) {
                String errMsg = (envPass == null || envPass.isBlank())
                        ? "Invalid username or password. Try admin / aegis2026."
                        : "Invalid username or password.";
                sendJson(exchange, 401, Map.of(
                        "authenticated", false,
                        "error", errMsg
                ));
                return;
            }
            pruneExpiredSessions();
            byte[] tokenBytes = new byte[32];
            SECURE_RANDOM.nextBytes(tokenBytes);
            String token = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes);
            activeSessions.put(token, new SessionRecord(user, java.time.Instant.now().plus(SESSION_TTL)));
            exchange.getResponseHeaders().add(
                    "Set-Cookie", "aegis_session=" + token + "; Path=/; HttpOnly; SameSite=Lax");
            sendJson(exchange, 200, Map.of(
                    "authenticated", true,
                    "username", user,
                    "displayName", user.equalsIgnoreCase("admin") ? "QA Admin" : user,
                    "token", token
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("authenticated", false, "error", e.getMessage()));
        }
    }

    private void pruneExpiredSessions() {
        java.time.Instant now = java.time.Instant.now();
        activeSessions.entrySet().removeIf(e -> e.getValue() == null || e.getValue().expiresAt().isBefore(now));
        if (activeSessions.size() >= MAX_SESSIONS) {
            activeSessions.clear();
        }
    }

    private void handleAuthLogout(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        String token = extractSessionToken(exchange);
        if (!token.isBlank()) {
            activeSessions.remove(token);
        }
        exchange.getResponseHeaders().add(
                "Set-Cookie", "aegis_session=; Path=/; Max-Age=0; HttpOnly; SameSite=Lax");
        sendJson(exchange, 200, Map.of("authenticated", false));
    }

    private void handleAuthSession(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String token = extractSessionToken(exchange);
        SessionRecord rec = token.isBlank() ? null : activeSessions.get(token);
        if (rec != null && rec.expiresAt().isAfter(java.time.Instant.now())) {
            String user = rec.username();
            sendJson(exchange, 200, Map.of(
                    "authenticated", true,
                    "username", user,
                    "displayName", user.equalsIgnoreCase("admin") ? "QA Admin" : user
            ));
            return;
        }
        if (rec != null) {
            activeSessions.remove(token);
        }
        String demoUser = System.getenv().getOrDefault("AEGIS_LOGIN_USER", "admin").trim();
        sendJson(exchange, 200, Map.of(
                "authenticated", false,
                "demoUser", demoUser
        ));
    }

    private static String extractSessionToken(HttpExchange exchange) {
        String headerToken = exchange.getRequestHeaders().getFirst("X-Aegis-Token");
        if (headerToken != null && !headerToken.isBlank()) {
            return headerToken.trim();
        }
        String cookieHeader = exchange.getRequestHeaders().getFirst("Cookie");
        if (cookieHeader != null) {
            for (String part : cookieHeader.split(";")) {
                String trimmed = part.trim();
                if (trimmed.startsWith("aegis_session=")) {
                    return trimmed.substring("aegis_session=".length()).trim();
                }
            }
        }
        return "";
    }

    private void handleWorkspaceReset(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, resetService.inspectStatus());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        if (runManager.status().running()) {
            sendJson(exchange, 409, Map.of(
                    "error", "Stop the active test run before resetting the workspace."));
            return;
        }
        try {
            WorkspaceResetRequest req = readJson(exchange, WorkspaceResetRequest.class);
            String action = req == null || req.action() == null ? "" : req.action().trim().toLowerCase(Locale.ROOT);
            ResetResult result = switch (action) {
                case "generated-only" -> {
                    ResetResult r = resetService.flushGeneratedOnly();
                    testDataGraphService.clearGraph();
                    yield r;
                }
                case "clean-slate" -> {
                    boolean preserveLocked = req.preserveLocked() == null || req.preserveLocked();
                    ResetResult r = resetService.fullCleanSlateReset(preserveLocked);
                    testDataGraphService.clearGraph();
                    yield r;
                }
                case "restore" -> {
                    ResetResult r = resetService.restoreLastBackup();
                    testDataGraphService.resetClearedFlag();
                    yield r;
                }
                default -> throw new IllegalArgumentException(
                        "Unsupported reset action '" + action + "'. Use generated-only, clean-slate, or restore.");
            };
            sendJson(exchange, 200, result);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleWorkspace(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        sendJson(exchange, 200, snapshot);
    }

    private void handleAnalyzeStory(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            StoryAnalysisRequest req = readJson(exchange, StoryAnalysisRequest.class);
            WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            StoryAnalysisResult result = orchestrator.analyze(req, snapshot);
            sendJson(exchange, 200, result);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleAutopilot(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            AutopilotRequest req = readJson(exchange, AutopilotRequest.class);
            if (req == null || req.story() == null || req.story().isBlank()) {
                throw new IllegalArgumentException("Acceptance criteria or user story text is required.");
            }
            String targetUrl = (req.targetUrl() == null || req.targetUrl().isBlank())
                    ? "https://www.saucedemo.com" : req.targetUrl().trim();
            if (!targetUrl.startsWith("http://") && !targetUrl.startsWith("https://")) {
                throw new IllegalArgumentException("Target URL must start with http:// or https://");
            }
            String engine = (req.engine() == null || req.engine().isBlank())
                    ? "playwright-ts" : req.engine().trim().toLowerCase(Locale.ROOT);

            String hostLabel = targetUrl.replaceFirst("^https?://", "").replaceFirst("/.*$", "");
            runManager.setActiveEnvironment("Autopilot (" + hostLabel + ")", targetUrl);

            String devContext = req.devContext() == null ? "" : req.devContext().trim();
            boolean liveScanned = false;
            if (req.scanLivePage() && devContext.isBlank()) {
                try {
                    PageInspectionResult inspected = livePageInspector.inspectUrl(targetUrl, false);
                    if (inspected.success() && inspected.devContextSnippet() != null) {
                        devContext = inspected.devContextSnippet();
                        liveScanned = true;
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort live DOM scan; continue cleanly for API or offline URLs.
                }
            }

            WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            String capability = (req.capability() == null || req.capability().isBlank())
                    ? "autopilot" : req.capability().trim();
            StoryAnalysisRequest analysisReq = new StoryAnalysisRequest(
                    req.story(), capability, targetUrl,
                    req.storyId() == null ? "" : req.storyId().trim(),
                    "ready-for-qa", devContext);
            StoryAnalysisResult analysis = orchestrator.analyze(analysisReq, snapshot);

            String slug = analysis.recommendedFilename().replaceAll("\\.feature$", "")
                    .replaceAll("[^a-zA-Z0-9_]+", "_").toLowerCase(Locale.ROOT);
            if (slug.isBlank()) {
                slug = "story";
            }
            String uniqueTag = "@autopilot_" + slug;
            String executableFeature = ensureAutopilotExecutable(analysis.featureContent(), uniqueTag);
            Path savedFeature = scanner.saveFeatureFile(
                    analysis.recommendedCapability(), analysis.recommendedFilename(), executableFeature);

            String savedSteps = "";
            if ("java-bdd".equals(engine)
                    && analysis.stepDefinitionJava() != null && !analysis.stepDefinitionJava().isBlank()
                    && analysis.recommendedStepClassName() != null && !analysis.recommendedStepClassName().isBlank()) {
                Path stepPath = scanner.saveStepDefinitionFile(
                        analysis.recommendedStepClassName(), analysis.stepDefinitionJava());
                savedSteps = stepPath.toString().replace('\\', '/');
            }

            String analystMode = (req.analystMode() == null || req.analystMode().isBlank())
                    ? "runtime-auto" : req.analystMode().trim();
            int maxClones = req.maxAnalysts() != null && req.maxAnalysts() > 0
                    ? req.maxAnalysts() : RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS;
            DataGraphResponse synthGraph = testDataGraphService.synthesizeForWorkspaceTests(
                    "Autopilot Pre-Run (" + engine + ")", targetUrl, uniqueTag);
            boolean shouldRun = req.autoRun() == null || req.autoRun();
            TestRunManager.RunStatus runStatus = shouldRun
                    ? runManager.startRun(new RunRequest(
                            "firefox", uniqueTag, "heuristic-first", true, false, false,
                            analystMode, false, RuntimeAutoscaler.DEFAULT_SLA_SECONDS,
                            maxClones, "desktop", "", engine, ""))
                    : runManager.status();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("targetUrl", targetUrl);
            payload.put("engine", engine);
            payload.put("tagFilter", uniqueTag);
            payload.put("featurePath", savedFeature.toString().replace('\\', '/'));
            payload.put("stepPath", savedSteps);
            payload.put("liveScanned", liveScanned);
            payload.put("syntheticDatasetId", synthGraph.datasetId());
            payload.put("analysis", analysis);
            payload.put("runStatus", runStatus);
            sendJson(exchange, 200, payload);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleAutopilotBatch(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            BatchAutopilotRequest req = readJson(exchange, BatchAutopilotRequest.class);
            if (req == null || req.stories() == null || req.stories().isEmpty()) {
                throw new IllegalArgumentException("At least one valid story is required for batch Autopilot.");
            }
            String engine = (req.engine() == null || req.engine().isBlank())
                    ? "playwright-ts" : req.engine().trim().toLowerCase(Locale.ROOT);
            String batchTag = "@autopilot_batch_" + (System.currentTimeMillis() % 1_000_000L);

            WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            List<String> savedFeatures = new ArrayList<>();
            int skipped = 0;
            String preferredBaseUrl = "";
            boolean hasSauceDemo = false;

            int seq = 1;
            for (BatchStoryItem item : req.stories()) {
                if (item == null || item.acceptanceCriteria() == null || item.acceptanceCriteria().isBlank()) {
                    skipped++;
                    continue;
                }
                String url = (item.targetUrl() == null || item.targetUrl().isBlank())
                        ? "https://www.saucedemo.com" : item.targetUrl().trim();
                if (!url.startsWith("http://") && !url.startsWith("https://")) {
                    skipped++;
                    continue;
                }
                if (url.toLowerCase(Locale.ROOT).contains("saucedemo")) {
                    hasSauceDemo = true;
                } else if (preferredBaseUrl.isBlank()) {
                    preferredBaseUrl = url;
                }

                String storyBody = qualifyRelativePaths(item.acceptanceCriteria(), url);
                String cap = (item.capability() == null || item.capability().isBlank())
                        ? "autopilot_batch" : item.capability().trim();
                String storyId = item.storyId() == null ? "BATCH-" + seq : item.storyId().trim();

                StoryAnalysisRequest analysisReq = new StoryAnalysisRequest(
                        storyBody, cap, url, storyId, "ready-for-qa", "",
                        1, "generalist", "generalist", "single", false);
                StoryAnalysisResult analysis = orchestrator.analyze(analysisReq, snapshot);

                String idSlug = storyId.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "_")
                        .replaceAll("^_+|_+$", "");
                String filename = (idSlug.isBlank() ? "batch_" + seq : idSlug) + "_"
                        + analysis.recommendedFilename().replaceFirst("^\\d+_", "");
                String executable = ensureAutopilotExecutable(analysis.featureContent(), batchTag);
                Path saved = scanner.saveFeatureFile(analysis.recommendedCapability(), filename, executable);
                savedFeatures.add(saved.toString().replace('\\', '/'));
                seq++;
            }

            if (savedFeatures.isEmpty()) {
                throw new IllegalArgumentException("No valid stories could be compiled from the batch.");
            }

            String activeUrl = hasSauceDemo ? "https://www.saucedemo.com"
                    : (preferredBaseUrl.isBlank() ? "https://www.saucedemo.com" : preferredBaseUrl);
            runManager.setActiveEnvironment("Batch Autopilot (" + savedFeatures.size() + " stories)", activeUrl);

            String analystMode = (req.analystMode() == null || req.analystMode().isBlank())
                    ? "runtime-auto" : req.analystMode().trim();
            int maxClones = req.maxAnalysts() != null && req.maxAnalysts() > 0
                    ? req.maxAnalysts() : RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS;
            DataGraphResponse synthGraph = testDataGraphService.synthesizeForWorkspaceTests(
                    "Batch Autopilot Pre-Run (" + savedFeatures.size() + " stories)", activeUrl, batchTag);
            boolean shouldRun = req.autoRun() == null || req.autoRun();
            RunStatus runStatus = shouldRun
                    ? runManager.startRun(new RunRequest(
                            "firefox", batchTag, "heuristic-first", true, false, false,
                            analystMode, false, RuntimeAutoscaler.DEFAULT_SLA_SECONDS,
                            maxClones, "desktop", "", engine, ""))
                    : runManager.status();

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("batchTag", batchTag);
            payload.put("engine", engine);
            payload.put("savedCount", savedFeatures.size());
            payload.put("skippedCount", skipped);
            payload.put("savedFeatures", savedFeatures);
            payload.put("syntheticDatasetId", synthGraph.datasetId());
            payload.put("runStatus", runStatus);
            sendJson(exchange, 200, payload);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    static String qualifyRelativePaths(String acText, String targetUrl) {
        if (acText == null || targetUrl == null || targetUrl.isBlank()
                || targetUrl.toLowerCase(Locale.ROOT).contains("saucedemo")) {
            return acText == null ? "" : acText;
        }
        String base = targetUrl.trim().replaceAll("/+$", "");
        String quotedBase = java.util.regex.Matcher.quoteReplacement(base);
        return acText.replaceAll("\"(/[^\"\\s]*)\"", "\"" + quotedBase + "$1\"");
    }

    static String ensureAutopilotExecutable(String rawFeature, String uniqueTag) {
        String cleaned = (rawFeature == null ? "" : rawFeature)
                .replace("@pending", "@automated")
                .replace("@wip", "@automated");
        String trimmed = cleaned.trim();
        if (trimmed.startsWith("@")) {
            int nl = trimmed.indexOf('\n');
            if (nl > 0) {
                String tagLine = trimmed.substring(0, nl);
                String add = (tagLine.contains("@autopilot") ? "" : " @autopilot")
                        + (tagLine.contains(uniqueTag) ? "" : " " + uniqueTag);
                return tagLine + add + trimmed.substring(nl) + "\n";
            }
        }
        return "@autopilot " + uniqueTag + " @automated\n" + trimmed + "\n";
    }

    private void handleImportTemplate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String query = exchange.getRequestURI().getQuery();
        String lowerQ = query == null ? "" : query.toLowerCase(Locale.ROOT);
        if (lowerQ.contains("format=multisprint")) {
            String origin = resolveOriginUrl(exchange);
            byte[] xlsx = StoryImportValidationService.generateMultiSprintShowcaseXlsx(origin);
            exchange.getResponseHeaders().set(
                    "Content-Disposition", "attachment; filename=\"aegis-multisprint-showcase-pack.xlsx\"");
            sendBytes(exchange, 200,
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx);
        } else if (lowerQ.contains("format=xlsx")) {
            byte[] xlsx = StoryImportValidationService.generateSampleXlsxTemplate();
            exchange.getResponseHeaders().set(
                    "Content-Disposition", "attachment; filename=\"aegis-stories-template.xlsx\"");
            sendBytes(exchange, 200,
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", xlsx);
        } else {
            String csv = StoryImportValidationService.generateSampleCsvTemplate();
            exchange.getResponseHeaders().set(
                    "Content-Disposition", "attachment; filename=\"aegis-stories-template.csv\"");
            sendText(exchange, 200, "text/csv; charset=UTF-8", csv);
        }
    }

    private void handleImportSpreadsheet(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SpreadsheetImportRequest req = readJson(exchange, SpreadsheetImportRequest.class);
            ImportValidationReport report = StoryImportValidationService.parseAndValidateSpreadsheet(
                    req.filename(), req.contentBase64(), req.contentText());
            sendJson(exchange, 200, report);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleJiraStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, StoryImportValidationService.jiraEnvironmentStatus());
    }

    private void handleImportJira(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            JiraImportRequest req = readJson(exchange, JiraImportRequest.class);
            String action = req.action() == null ? "fetch" : req.action().trim().toLowerCase(Locale.ROOT);
            ImportValidationReport report = "test".equals(action)
                    ? StoryImportValidationService.testJiraConnection(req.baseUrl(), req.email(), req.apiToken())
                    : StoryImportValidationService.fetchAndValidateJiraTickets(
                            req.baseUrl(), req.email(), req.apiToken(),
                            req.mode(), req.query(), Boolean.TRUE.equals(req.demoMode()));
            sendJson(exchange, 200, report);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleInspectUrl(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            InspectUrlRequest req = readJson(exchange, InspectUrlRequest.class);
            PageInspectionResult result = livePageInspector.inspectUrl(req.url(), req.loginAsStandardUser());
            sendJson(exchange, result.success() ? 200 : 422, result);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleSaveFeature(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SaveFeatureRequest req = readJson(exchange, SaveFeatureRequest.class);
            Path savedRelative = scanner.saveFeatureFile(req.capability(), req.filename(), req.content());
            EnvironmentProfile activeEnv = environmentStore.activeProfile();
            DataGraphResponse synth = testDataGraphService.synthesizeForWorkspaceTests(
                    "Feature Saved: " + savedRelative.getFileName(),
                    activeEnv == null ? "" : activeEnv.baseUrl(),
                    "");
            sendJson(exchange, 200, Map.of(
                    "saved", true,
                    "path", savedRelative.toString().replace('\\', '/'),
                    "syntheticDatasetId", synth.datasetId()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleSaveSteps(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SaveStepsRequest req = readJson(exchange, SaveStepsRequest.class);
            Path savedRelative = scanner.saveStepDefinitionFile(req.className(), req.content());
            sendJson(exchange, 200, Map.of(
                    "saved", true,
                    "path", savedRelative.toString().replace('\\', '/')
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleStartRun(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            RunRequest req = readJson(exchange, RunRequest.class);
            sendJson(exchange, 200, runManager.startRun(req));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleRerunFailed(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            String raw = readLimitedBody(exchange);
            RunRequest req = raw.isBlank()
                    ? new RunRequest("firefox", "", "heuristic-first", true, false, false)
                    : GSON.fromJson(raw, RunRequest.class);
            sendJson(exchange, 200, runManager.startRerunFailed(req));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleRunCapacity(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, RuntimeAutoscaler.detectHardwareCapacity());
    }

    private void handleRunStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, runManager.status());
    }

    private void handleCloneAnalyst(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            sendJson(exchange, 200, runManager.cloneAnalystNow());
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleStopRun(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        sendJson(exchange, 200, runManager.stopRun());
    }

    private void handleTriage(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        String tagFilter = "";
        try {
            String rawBody = readLimitedBody(exchange);
            if (!rawBody.isBlank()) {
                TriageRequest req = GSON.fromJson(rawBody, TriageRequest.class);
                if (req != null && req.tagFilter() != null) {
                    tagFilter = req.tagFilter().trim();
                }
            }
        } catch (JsonParseException ignored) {
            tagFilter = "";
        }
        WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        TriageReport report = analystClient.generateTriage(snapshot, tagFilter);
        sendJson(exchange, 200, report);
    }

    private void handlePreviewFix(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            HealingFixRequest req = readJson(exchange, HealingFixRequest.class);
            PatchPreview preview = locatorPatcher.previewFix(
                    req.targetName(), req.failedLocator(), req.healedLocator());
            sendJson(exchange, 200, preview);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleApplyFix(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            HealingFixRequest req = readJson(exchange, HealingFixRequest.class);
            PatchResult result = locatorPatcher.applyFix(
                    req.targetName(), req.failedLocator(), req.healedLocator());
            sendJson(exchange, result.applied() ? 200 : 400, result);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleHealingFixAndVerify(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            InlineVerifyRequest req = readJson(exchange, InlineVerifyRequest.class);
            String featurePath = req.featurePath() == null ? "" : req.featurePath().trim();
            PatchResult patch = null;
            if (req.failedLocator() != null && !req.failedLocator().isBlank()
                    && req.healedLocator() != null && !req.healedLocator().isBlank()) {
                patch = locatorPatcher.applyFix(
                        req.targetName(), req.failedLocator(), req.healedLocator());
                if (patch.applied() && patch.relativePath() != null
                        && patch.relativePath().toLowerCase(Locale.ROOT).endsWith(".feature")) {
                    featurePath = patch.relativePath();
                }
            }
            if (!featurePath.toLowerCase(Locale.ROOT).endsWith(".feature")) {
                featurePath = "";
            }
            List<String> targetPaths = new ArrayList<>();
            if (!featurePath.isBlank()) {
                targetPaths.add(featurePath);
            } else {
                for (AnalystModels.FeatureSummary f : scanner.scanFeatures()) {
                    if ("self_healing".equals(WorkspaceScanner.classifyFeatureStage(f.tags()))) {
                        targetPaths.add(f.relativePath());
                    }
                }
            }
            if (targetPaths.isEmpty()) {
                sendJson(exchange, 400, Map.of("error",
                        patch != null ? patch.message() : "Could not locate feature file to verify."));
                return;
            }
            TestRunManager.InlineVerifyStatus status = runManager.startInlineHealingVerify(
                    targetPaths.size() == 1 ? "single" : "all",
                    req.targetKey() == null ? targetPaths.get(0) : req.targetKey(),
                    targetPaths,
                    req.browser(),
                    req.targetStage(),
                    conductorService
            );
            sendJson(exchange, 200, Map.of(
                    "patch", patch == null ? Map.of("applied", false) : patch,
                    "verify", status
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleHealingVerifyAll(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            InlineVerifyRequest req = readJson(exchange, InlineVerifyRequest.class);
            List<String> paths = new ArrayList<>();
            if (req != null && req.featurePath() != null && !req.featurePath().isBlank()) {
                paths.add(req.featurePath().trim());
            } else {
                for (AnalystModels.HealingRecord rec : scanner.readHealingEvents()) {
                    if (rec.patched() && rec.patchedFile() != null && rec.patchedFile().endsWith(".feature")) {
                        paths.add(rec.patchedFile());
                    }
                }
                if (paths.isEmpty()) {
                    for (AnalystModels.FeatureSummary f : scanner.scanFeatures()) {
                        if ("self_healing".equals(WorkspaceScanner.classifyFeatureStage(f.tags()))) {
                            paths.add(f.relativePath());
                        }
                    }
                }
            }
            TestRunManager.InlineVerifyStatus status = runManager.startInlineHealingVerify(
                    paths.size() == 1 ? "single" : "all",
                    paths.size() == 1 ? paths.get(0) : "all",
                    paths,
                    req == null ? "firefox" : req.browser(),
                    req == null ? "in_sprint_regression" : req.targetStage(),
                    conductorService
            );
            sendJson(exchange, 200, status);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleHealingVerifyStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, runManager.inlineVerifyStatus());
    }

    private void handleSprintState(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        HistoryInsights history = runManager.historyStore().computeInsights();
        SprintCycleSnapshot snap = sprintCycleStore.buildSnapshot(
                scanner, scanner.scanTestOutcomes(), history);
        sendJson(exchange, 200, snap);
    }

    private void handleSprintNextCycle(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SprintActionRequest req = readJson(exchange, SprintActionRequest.class);
            boolean pullInDev = req != null && Boolean.TRUE.equals(req.pullInDev());
            HistoryInsights history = runManager.historyStore().computeInsights();
            CycleActionResult res = sprintCycleStore.startNextCycle(
                    scanner, scanner.scanTestOutcomes(), history, pullInDev);
            conductorService.recordActivity(res.message());
            sendJson(exchange, 200, res);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleSprintClose(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        HistoryInsights history = runManager.historyStore().computeInsights();
        CycleActionResult res = sprintCycleStore.closeSprintAndShip(
                scanner, scanner.scanTestOutcomes(), history);
        conductorService.recordActivity(res.message());
        sendJson(exchange, 200, res);
    }

    private void handleSprintUpdate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SprintActionRequest req = readJson(exchange, SprintActionRequest.class);
            sprintCycleStore.updateState(
                    req == null ? null : req.sprintName(),
                    req == null ? null : req.cycleNumber(),
                    req == null ? null : req.startDate(),
                    req == null ? null : req.endDate());
            HistoryInsights history = runManager.historyStore().computeInsights();
            sendJson(exchange, 200, sprintCycleStore.buildSnapshot(
                    scanner, scanner.scanTestOutcomes(), history));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private volatile ImpactAnalysisResult cachedLocalImpact;
    private volatile long cachedLocalImpactAtMs;

    private ImpactAnalysisResult safeAnalyzeLocalImpact() {
        long now = System.currentTimeMillis();
        ImpactAnalysisResult cached = this.cachedLocalImpact;
        if (cached != null && (now - this.cachedLocalImpactAtMs) < 5_000L) {
            return cached;
        }
        return safeAnalyzeLocalImpactFresh();
    }

    private ImpactAnalysisResult safeAnalyzeLocalImpactFresh() {
        try {
            ImpactAnalysisResult fresh = impactAnalyzer.analyze("");
            this.cachedLocalImpact = fresh;
            this.cachedLocalImpactAtMs = System.currentTimeMillis();
            return fresh;
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private ConductorBriefing buildLiveConductorBriefing() {
        WorkspaceSnapshot ws = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        SprintCycleSnapshot sprint = sprintCycleStore.buildSnapshot(scanner, ws.latestRun(), history);
        int activeFails = failureDebugger.inspectLatestFailures(history).size();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        ImpactAnalysisResult impact = safeAnalyzeLocalImpact();
        return conductorService.evaluateBriefing(
                ws, sprint, history, runManager.historyStore(), activeFails, locatorPatcher, quality, impact);
    }

    private void handleHealingBulkFix(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            InlineVerifyRequest req = readJson(exchange, InlineVerifyRequest.class);
            LocatorPatcher.BulkPatchResult res = locatorPatcher.applyBulkFix(
                    req == null ? "" : req.targetName(),
                    req == null ? "" : req.failedLocator(),
                    req == null ? "" : req.healedLocator());
            if (res.applied()) {
                conductorService.recordActivity(res.message());
            }
            sendJson(exchange, 200, Map.of(
                    "result", res,
                    "briefing", buildLiveConductorBriefing()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleConductorBriefing(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, buildLiveConductorBriefing());
    }

    private void handleConductorConfig(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ConductorConfigRequest req = readJson(exchange, ConductorConfigRequest.class);
            conductorService.updateConfig(
                    req == null ? null : req.mode(),
                    req == null ? null : req.graduationPassStreak(),
                    req == null ? null : req.expiryWarningDays(),
                    req == null ? null : req.autoNotifyExpiringQuarantine(),
                    req == null ? null : req.autoHealConfidencePercent(),
                    req == null ? null : req.blastRadiusThresholdPercent(),
                    req == null ? null : req.morningBriefEnabled(),
                    req == null ? null : req.morningBriefTime());
            sendJson(exchange, 200, buildLiveConductorBriefing());
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleConductorSnooze(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ConductorActionRequest req = readJson(exchange, ConductorActionRequest.class);
            int hours = req == null || req.hours() == null ? 24 : req.hours();
            conductorService.snoozeAlert(req == null ? "" : req.alertId(), hours);
            sendJson(exchange, 200, buildLiveConductorBriefing());
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleConductorAction(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ConductorActionRequest req = readJson(exchange, ConductorActionRequest.class);
            String action = req == null || req.actionType() == null ? "" : req.actionType().trim();
            String target = req == null || req.actionTarget() == null ? "" : req.actionTarget().trim();
            String message;
            switch (action) {
                case "release-quarantine" -> {
                    RunHistoryStore.QuarantineRecord prev = runManager.historyStore().getQuarantineRecord(target);
                    runManager.historyStore().setQuarantined(target, false, "");
                    if (prev != null && !prev.effectiveTicketId().isBlank()) {
                        String ownerPart = prev.effectiveOwner().isBlank()
                                ? "" : " (" + prev.effectiveOwner() + ")";
                        message = "Closed-loop ready: Ticket " + prev.effectiveTicketId() + ownerPart
                                + " can now be closed — '" + target + "' graduated out of quarantine!";
                    } else {
                        message = "Conductor graduated '" + target + "' out of quarantine!";
                    }
                }
                case "extend-quarantine" -> {
                    RunHistoryStore.QuarantineRecord prev = runManager.historyStore().getQuarantineRecord(target);
                    runManager.historyStore().setQuarantined(
                            target, true, "Extended +7d via Conductor",
                            RunHistoryStore.DEFAULT_QUARANTINE_DAYS,
                            prev == null ? null : prev.effectiveOwner(),
                            prev == null ? null : prev.effectiveTicketId());
                    message = "Conductor extended quarantine for '" + target + "' by 7 days.";
                }
                case "start-next-cycle" -> {
                    HistoryInsights hi = runManager.historyStore().computeInsights();
                    CycleActionResult cr = sprintCycleStore.startNextCycle(
                            scanner, scanner.scanTestOutcomes(), hi, "pull-in-dev".equals(target));
                    message = cr.message();
                }
                case "close-sprint" -> {
                    HistoryInsights hi = runManager.historyStore().computeInsights();
                    CycleActionResult cr = sprintCycleStore.closeSprintAndShip(
                            scanner, scanner.scanTestOutcomes(), hi);
                    message = cr.message();
                }
                case "pull-in-dev" -> {
                    var res = scanner.promoteAllInStage("in_dev", "ready_in_qa");
                    message = res.message();
                }
                case "promote-healing" -> {
                    var res = scanner.promotePassedToTargetStage(
                            scanner.scanTestOutcomes(), "self_healing", "", "in_sprint_regression");
                    message = res.message();
                }
                case "run-auto-heal" -> {
                    WorkspaceSnapshot ws = scanner.scan(
                            analystClient.isConfigured(), analystClient.configuredModel());
                    ConductorService.AutoHealSummary sum =
                            conductorService.runConfidenceGatedAutoHeal(ws, locatorPatcher);
                    message = sum.message();
                }
                default -> throw new IllegalArgumentException("Unsupported Conductor action: " + action);
            }
            conductorService.recordActivity(message);
            sendJson(exchange, 200, Map.of(
                    "message", message,
                    "briefing", buildLiveConductorBriefing()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleConductorAutoHeal(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        WorkspaceSnapshot ws = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        ConductorService.AutoHealSummary sum = conductorService.runConfidenceGatedAutoHeal(ws, locatorPatcher);
        sendJson(exchange, 200, Map.of(
                "summary", sum,
                "briefing", buildLiveConductorBriefing()
        ));
    }

    private void handleConductorDiagnose(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ConductorDiagnoseRequest req = readJson(exchange, ConductorDiagnoseRequest.class);
            ConductorService.RootCauseDiagnosis diag = conductorService.diagnoseFailure(
                    req == null ? "" : req.scenarioName(),
                    req == null ? "" : req.errorMessage(),
                    req == null ? List.of() : req.networkFailures(),
                    req == null ? List.of() : req.consoleErrors());
            sendJson(exchange, 200, diag);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleConductorCertificate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkspaceSnapshot ws = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        SprintCycleSnapshot sprint = sprintCycleStore.buildSnapshot(scanner, ws.latestRun(), history);
        int activeFails = failureDebugger.inspectLatestFailures(history).size();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        ImpactAnalysisResult impact = safeAnalyzeLocalImpact();
        ConductorBriefing briefing = conductorService.evaluateBriefing(
                ws, sprint, history, runManager.historyStore(), activeFails, locatorPatcher, quality, impact);
        String html = conductorService.buildReleaseCertificateHtml(
                briefing, ws, sprint, history, AppInfo.VERSION);
        exchange.getResponseHeaders().set(
                "Content-Disposition", "attachment; filename=\"aegis-release-quality-certificate.html\"");
        sendBytes(exchange, 200, "text/html; charset=UTF-8", html.getBytes(StandardCharsets.UTF_8));
    }

    private void handleConductorSweep(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        WorkspaceSnapshot ws = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        SprintCycleSnapshot sprint = sprintCycleStore.buildSnapshot(scanner, ws.latestRun(), history);
        int activeFails = failureDebugger.inspectLatestFailures(history).size();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        ImpactAnalysisResult impact = safeAnalyzeLocalImpactFresh();
        ConductorService.ConductorSweepResult sweep = conductorService.runConductorSweep(
                ws, sprint, history, runManager.historyStore(), activeFails, locatorPatcher, quality, impact);
        sendJson(exchange, 200, Map.of(
                "sweep", sweep,
                "briefing", buildLiveConductorBriefing()
        ));
    }

    private void handleConductorPolicy(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if ("GET".equalsIgnoreCase(method)) {
            sendJson(exchange, 200, conductorService.exportPolicy());
            return;
        }
        if ("POST".equalsIgnoreCase(method)) {
            try {
                ConductorService.ConductorPolicySnapshot policy =
                        readJson(exchange, ConductorService.ConductorPolicySnapshot.class);
                conductorService.importPolicy(policy);
                sendJson(exchange, 200, Map.of(
                        "policy", conductorService.exportPolicy(),
                        "briefing", buildLiveConductorBriefing()
                ));
            } catch (IllegalArgumentException | JsonParseException e) {
                sendJson(exchange, 400, Map.of("error", e.getMessage()));
            }
            return;
        }
        sendJson(exchange, 405, Map.of("error", "Method not allowed."));
    }

    private void handleConductorDigest(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ConductorBriefing briefing = buildLiveConductorBriefing();
            String digestMd = conductorService.buildDigestMarkdown(briefing);
            TeamNotificationService.WebhookConfigSnapshot cfg = teamNotificationService.readConfigSnapshot();
            if (!cfg.configured()) {
                sendJson(exchange, 200, Map.of(
                        "delivered", false,
                        "message", "Conductor digest generated (configure a Team Webhook in Comms to send live).",
                        "markdown", digestMd,
                        "briefing", briefing
                ));
                return;
            }
            RunSummaryContext ctx = buildNotificationContext();
            WebhookDeliveryRecord rec = teamNotificationService.dispatchRichWebhook("", "", ctx);
            conductorService.recordActivity("Dispatched Conductor Digest -> " + rec.message());
            sendJson(exchange, 200, Map.of(
                    "delivered", rec.delivered(),
                    "message", rec.message(),
                    "delivery", rec,
                    "markdown", digestMd,
                    "briefing", buildLiveConductorBriefing()
            ));
        } catch (IllegalArgumentException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleInsights(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        HistoryInsights history = runManager.historyStore().computeInsights();
        List<FailureDiagnosis> failures = failureDebugger.inspectLatestFailures(history);
        List<ScenarioEvidence> evidence = failureEvidenceStore.loadAll();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        sendJson(exchange, 200, Map.of(
                "history", history,
                "failures", failures,
                "evidence", evidence,
                "quality", quality
        ));
    }

    private void handleEvidence(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        List<ScenarioEvidence> items = failureEvidenceStore.loadAll();
        sendJson(exchange, 200, Map.of(
                "count", items.size(),
                "items", items
        ));
    }

    private void handleFlakyTriage(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        HistoryInsights history = runManager.historyStore().computeInsights();
        sendJson(exchange, 200, Map.of(
                "history", history,
                "quarantined", runManager.historyStore().loadQuarantined()
        ));
    }

    private void handleQuarantine(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            QuarantineRequest req = readJson(exchange, QuarantineRequest.class);
            if (req == null || req.scenarioName() == null || req.scenarioName().isBlank()) {
                sendJson(exchange, 400, Map.of("error", "scenarioName is required."));
                return;
            }
            boolean flag = Boolean.TRUE.equals(req.quarantined());
            int days = req.expiryDays() == null ? RunHistoryStore.DEFAULT_QUARANTINE_DAYS : req.expiryDays();
            RunHistoryStore.QuarantineRecord prev = runManager.historyStore().getQuarantineRecord(req.scenarioName());
            HistoryInsights updated = runManager.historyStore()
                    .setQuarantined(req.scenarioName(), flag, req.reason(), days, req.owner(), req.ticketId());
            if (!flag && prev != null && !prev.effectiveTicketId().isBlank()) {
                String ownerPart = prev.effectiveOwner().isBlank() ? "" : " (" + prev.effectiveOwner() + ")";
                conductorService.recordActivity("Closed-loop ready: Ticket " + prev.effectiveTicketId()
                        + ownerPart + " can now be closed — '" + req.scenarioName().trim() + "' released.");
            }
            RunHistoryStore.QuarantineRecord currentRec =
                    flag ? runManager.historyStore().getQuarantineRecord(req.scenarioName()) : null;
            List<FailureDiagnosis> failures = failureDebugger.inspectLatestFailures(updated);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("updated", true);
            body.put("scenarioName", req.scenarioName().trim());
            body.put("quarantined", flag);
            body.put("owner", currentRec == null ? "" : currentRec.effectiveOwner());
            body.put("ticketId", currentRec == null ? "" : currentRec.effectiveTicketId());
            body.put("history", updated);
            body.put("failures", failures);
            sendJson(exchange, 200, body);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleDismissFailure(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            QuarantineRequest req = readJson(exchange, QuarantineRequest.class);
            if (req == null || req.scenarioName() == null || req.scenarioName().isBlank()) {
                sendJson(exchange, 400, Map.of("error", "scenarioName is required."));
                return;
            }
            boolean dismissed = runManager.dismissActiveFailure(req.scenarioName());
            HistoryInsights history = runManager.historyStore().computeInsights();
            List<FailureDiagnosis> failures = failureDebugger.inspectLatestFailures(history);
            List<ScenarioEvidence> evidence = failureEvidenceStore.loadAll();
            sendJson(exchange, 200, Map.of(
                    "dismissed", dismissed,
                    "scenarioName", req.scenarioName().trim(),
                    "remainingFailures", failures.size(),
                    "failures", failures,
                    "evidence", evidence
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleRerunScenarios(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            RerunScenariosRequest req = readJson(exchange, RerunScenariosRequest.class);
            String browser = (req == null || req.browser() == null || req.browser().isBlank())
                    ? "firefox" : req.browser();
            String viewport = (req == null || req.viewport() == null || req.viewport().isBlank())
                    ? "desktop" : req.viewport();
            RunRequest runReq = new RunRequest(
                    browser,
                    "",
                    "auto",
                    true,
                    false,
                    false,
                    "1",
                    false,
                    12,
                    1,
                    viewport,
                    "",
                    "java-bdd",
                    ""
            );
            String label = (req != null && req.scenarioNames() != null && req.scenarioNames().size() == 1)
                    ? "Re-run Scenario: " + req.scenarioNames().get(0)
                    : "Re-run Flaky Scenarios";
            sendJson(exchange, 200, runManager.startRerunScenarios(
                    runReq, req == null ? List.of() : req.scenarioNames(), label));
        } catch (IllegalArgumentException | IllegalStateException | JsonParseException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleAcceptBaseline(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            AcceptBaselineRequest req = readJson(exchange, AcceptBaselineRequest.class);
            String msg = qualityGateService.acceptVisualBaseline(req.pageKey());
            sendJson(exchange, 200, Map.of("accepted", true, "message", msg));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleBacklogImport(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            BacklogImportRequest req = readJson(exchange, BacklogImportRequest.class);
            WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            BatchAnalysisResponse response = backlogBatchAnalyzer.analyzeBacklog(
                    req.backlogText(), req.capability(), req.stage(), snapshot);
            sendJson(exchange, 200, response);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleExportSummary(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        ExportSummary summary = StakeholderExporter.generate(snapshot, history, quality);
        sendJson(exchange, 200, summary);
    }

    private void handleRunStream(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.sendResponseHeaders(200, 0);

        BlockingQueue<RunStatus> queue = new LinkedBlockingQueue<>();
        Consumer<RunStatus> listener = status -> {
            queue.clear();
            queue.offer(status);
        };
        runManager.addStatusListener(listener);
        try (OutputStream out = exchange.getResponseBody()) {
            writeSsePayload(out, runManager.status());
            while (!stopping.get() && !Thread.currentThread().isInterrupted()) {
                RunStatus next = queue.poll(1500, TimeUnit.MILLISECONDS);
                if (next != null) {
                    writeSsePayload(out, next);
                } else {
                    RunStatus current = runManager.status();
                    if (current.running()) {
                        writeSsePayload(out, current);
                    } else {
                        out.write(": ping\n\n".getBytes(StandardCharsets.UTF_8));
                        out.flush();
                    }
                }
            }
        } catch (IOException | InterruptedException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            runManager.removeStatusListener(listener);
        }
    }

    private static void writeSsePayload(OutputStream out, RunStatus status) throws IOException {
        String data = "data: " + COMPACT_GSON.toJson(status) + "\n\n";
        out.write(data.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private void handleImpactAnalyze(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        String rawDiff = "";
        try {
            String body = readLimitedBody(exchange);
            if (!body.isBlank()) {
                ImpactRequest req = GSON.fromJson(body, ImpactRequest.class);
                if (req != null && req.rawDiff() != null) {
                    rawDiff = req.rawDiff();
                }
            }
        } catch (JsonParseException ignored) {
            rawDiff = "";
        }
        ImpactAnalysisResult result = impactAnalyzer.analyze(rawDiff);
        sendJson(exchange, 200, result);
    }

    private void handleFilmstrip(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        List<ScenarioFilmstrip> strips = filmstripService.scanFilmstrips();
        sendJson(exchange, 200, Map.of("scenarios", strips));
    }

    private void handleSchedules(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, Map.of("schedules", runScheduler.list()));
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ScheduleActionRequest req = readJson(exchange, ScheduleActionRequest.class);
            String action = req.action() == null ? "add" : req.action().trim().toLowerCase();
            switch (action) {
                case "toggle" -> runScheduler.toggleSchedule(req.id());
                case "delete" -> runScheduler.deleteSchedule(req.id());
                default -> runScheduler.addSchedule(
                        req.name(), req.tags(), req.viewport(), req.intervalMinutes(), req.webhookUrl());
            }
            List<ScheduleEntry> list = runScheduler.list();
            sendJson(exchange, 200, Map.of("schedules", list));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleTestWebhook(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            WebhookTestRequest req = readJson(exchange, WebhookTestRequest.class);
            RunSummaryContext ctx = buildNotificationContext();
            WebhookDeliveryRecord rec = teamNotificationService.dispatchRichWebhook(
                    req.webhookUrl(), req.platform(), ctx);
            sendJson(exchange, 200, Map.of(
                    "message", rec.message(),
                    "delivery", rec
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleGenerateTestData(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            TestDataRequest req = readJson(exchange, TestDataRequest.class);
            EdgeCaseDataset ds = TestDataGenerator.generate(req.story(), req.profile());
            sendJson(exchange, 200, ds);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handlePerformanceSnapshot(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        int maxPoints = 60;
        String query = exchange.getRequestURI().getQuery();
        if (query != null && query.contains("points=")) {
            try {
                String val = query.replaceAll(".*points=(\\d+).*", "$1");
                maxPoints = Integer.parseInt(val);
            } catch (NumberFormatException ignored) {
                maxPoints = 60;
            }
        }
        PerformanceSnapshot snap = performanceMonitor.snapshot(maxPoints);
        sendJson(exchange, 200, snap);
    }

    private void handlePerformanceProbe(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            LoadProbeRequest req = readJson(exchange, LoadProbeRequest.class);
            LoadProbeResult res = performanceMonitor.runHttpLoadProbe(
                    req.url(), req.virtualUsers(), req.totalRequests());
            sendJson(exchange, 200, res);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleEnvironments(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, environmentStore.getState());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            EnvironmentActionRequest req = readJson(exchange, EnvironmentActionRequest.class);
            String action = req.action() == null ? "select" : req.action().trim().toLowerCase();
            EnvironmentState updated = switch (action) {
                case "save" -> environmentStore.saveProfile(
                        req.id(), req.name(), req.baseUrl(), req.defaultTags(), req.notes());
                case "delete" -> environmentStore.deleteProfile(req.id());
                default -> environmentStore.select(req.id());
            };
            EnvironmentProfile active = environmentStore.activeProfile();
            runManager.setActiveEnvironment(active.name(), active.baseUrl());
            sendJson(exchange, 200, updated);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleCopilotChat(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            CopilotRequest req = readJson(exchange, CopilotRequest.class);
            WorkspaceSnapshot snapshot = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            HistoryInsights history = runManager.historyStore().computeInsights();
            QualitySnapshot quality = qualityGateService.readSnapshot();
            PerformanceSnapshot perf = performanceMonitor.snapshot(30);
            EnvironmentProfile activeEnv = environmentStore.activeProfile();
            CopilotReply reply = copilotService.answer(
                    req.question(), snapshot, history, quality, perf, activeEnv);
            sendJson(exchange, 200, reply);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleTestDataGraph(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, testDataGraphService.currentGraph());
    }

    private void handleTestDataGenerate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            TestDataGraphRequest req = readJson(exchange, TestDataGraphRequest.class);
            DataGraphResponse resp = testDataGraphService.generate(
                    req.domain(), req.count(), req.includeFuzz(), req.customPrompt());
            sendJson(exchange, 200, resp);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleTestDataSaveFixture(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            SaveFixtureRequest req = readJson(exchange, SaveFixtureRequest.class);
            Path saved = testDataGraphService.saveFixture(req.filename(), req.content());
            sendJson(exchange, 200, Map.of(
                    "saved", true,
                    "path", saved.toString().replace('\\', '/'),
                    "savedFixtures", testDataGraphService.listSavedFixtures()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleTestReports(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String rawPath = exchange.getRequestURI().getPath();
        String relative = rawPath.replaceFirst("^/reports/?", "");
        if (relative.isBlank()) {
            relative = "index.html";
        }
        Path reportRoot = projectRoot.resolve("target/site/aegis-reports").normalize();
        Path file = reportRoot.resolve(relative).normalize();
        if (!file.startsWith(reportRoot) || !Files.isRegularFile(file)) {
            sendText(exchange, 404, "text/plain; charset=UTF-8",
                    "Test report file not found. Run a test suite first.");
            return;
        }
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, must-revalidate");
        byte[] bytes = Files.readAllBytes(file);
        sendBytes(exchange, 200, contentTypeFor(file.getFileName().toString()), bytes);
    }

    private void handleRecorder(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, recorderService.snapshot());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            RecorderActionRequest req = readJson(exchange, RecorderActionRequest.class);
            String action = req.action() == null ? "status" : req.action().trim().toLowerCase();
            String url = (req.url() == null || req.url().isBlank())
                    ? environmentStore.activeProfile().baseUrl() : req.url().trim();
            RecorderSnapshot snap = switch (action) {
                case "start" -> recorderService.startLiveRecording(url);
                case "stop" -> recorderService.stopRecording();
                case "sample" -> recorderService.recordSampleCheckoutFlow(url);
                case "add" -> recorderService.addManualAction(
                        req.stepAction(), req.selector(), req.label(), req.value(), url);
                case "clear" -> recorderService.clearActions();
                default -> recorderService.snapshot();
            };
            sendJson(exchange, 200, snap);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleChaos(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, chaosProxyService.snapshot());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ChaosActionRequest req = readJson(exchange, ChaosActionRequest.class);
            if ("reset".equalsIgnoreCase(req.action())) {
                sendJson(exchange, 200, chaosProxyService.resetCounters());
                return;
            }
            String upstream = (req.upstreamBaseUrl() == null || req.upstreamBaseUrl().isBlank())
                    ? environmentStore.activeProfile().baseUrl() : req.upstreamBaseUrl().trim();
            ChaosSnapshot snap = chaosProxyService.configure(new ChaosConfig(
                    req.enabled(),
                    upstream,
                    req.urlPattern(),
                    req.latencyMs(),
                    req.errorRatePercent(),
                    req.faultStatusCode(),
                    req.offlineMode()
            ));
            sendJson(exchange, 200, snap);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleChaosProbe(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        int count = 6;
        try {
            String raw = readLimitedBody(exchange);
            if (!raw.isBlank()) {
                ChaosProbeRequest req = GSON.fromJson(raw, ChaosProbeRequest.class);
                if (req != null && req.count() > 0) {
                    count = req.count();
                }
            }
        } catch (JsonParseException ignored) {
            count = 6;
        }
        ChaosProbeResult result = chaosProxyService.runResilienceProbe(count);
        sendJson(exchange, 200, result);
    }

    private void handleSecurityAudit(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, securityAuditService.latestOrEmpty());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            String raw = readLimitedBody(exchange);
            String targetUrl = environmentStore.activeProfile().baseUrl();
            if (!raw.isBlank()) {
                SecurityAuditRequest req = GSON.fromJson(raw, SecurityAuditRequest.class);
                if (req != null && req.url() != null && !req.url().isBlank()) {
                    targetUrl = req.url().trim();
                }
            }
            SecurityAuditReport report = securityAuditService.auditUrl(targetUrl);
            sendJson(exchange, 200, report);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private RunSummaryContext buildNotificationContext() {
        WorkspaceSnapshot snap = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        List<ScenarioEvidence> evidences = failureEvidenceStore.loadAll();
        return teamNotificationService.buildContext(snap, history, quality, evidences);
    }

    private void handleCiPack(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        CiPackSnapshot snap = ciPackService.inspect();
        sendJson(exchange, 200, snap);
    }

    private void handleCiPrSummary(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkspaceSnapshot snap = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        HistoryInsights history = runManager.historyStore().computeInsights();
        QualitySnapshot quality = qualityGateService.readSnapshot();
        List<ScenarioEvidence> evidences = failureEvidenceStore.loadAll();
        NotificationBundle bundle = teamNotificationService.buildNotificationBundle(
                snap, history, quality, evidences, "", "");
        sendJson(exchange, 200, bundle);
    }

    private void handleCiSyncWorkflow(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            WorkflowSyncRequest req = readJson(exchange, WorkflowSyncRequest.class);
            WorkflowOptions opts = new WorkflowOptions(
                    req.defaultBranch(),
                    req.defaultTagFilter(),
                    req.postPrComment() == null || req.postPrComment(),
                    req.dispatchWebhookSecret() == null || req.dispatchWebhookSecret(),
                    req.uploadReportsArtifact() == null || req.uploadReportsArtifact()
            );
            CiPackSnapshot snap = ciPackService.writeGitHubActionsWorkflow(opts);
            sendJson(exchange, 200, Map.of(
                    "message", "Updated " + CiPackService.GITHUB_WORKFLOW_REL_PATH
                            + " with PR Quality Gate & Team Webhook steps.",
                    "pack", snap
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleWebhookConfig(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, teamNotificationService.readConfigSnapshot());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            WebhookConfigRequest req = readJson(exchange, WebhookConfigRequest.class);
            WebhookConfigSnapshot snap = teamNotificationService.saveConfig(
                    req.webhookUrl(),
                    req.platform(),
                    req.notifyOnRunComplete() == null || req.notifyOnRunComplete(),
                    Boolean.TRUE.equals(req.notifyOnFailureOnly()),
                    req.includeFailureEvidence() == null || req.includeFailureEvidence(),
                    req.includeFlakyRadar() == null || req.includeFlakyRadar()
            );
            sendJson(exchange, 200, snap);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleWebhookPreview(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            WebhookTestRequest req = readJson(exchange, WebhookTestRequest.class);
            WorkspaceSnapshot snap = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
            HistoryInsights history = runManager.historyStore().computeInsights();
            QualitySnapshot quality = qualityGateService.readSnapshot();
            List<ScenarioEvidence> evidences = failureEvidenceStore.loadAll();
            NotificationBundle bundle = teamNotificationService.buildNotificationBundle(
                    snap, history, quality, evidences, req.webhookUrl(), req.platform());
            sendJson(exchange, 200, bundle);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleWebhookSend(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            WebhookTestRequest req = readJson(exchange, WebhookTestRequest.class);
            RunSummaryContext ctx = buildNotificationContext();
            WebhookDeliveryRecord rec = teamNotificationService.dispatchRichWebhook(
                    req.webhookUrl(), req.platform(), ctx);
            sendJson(exchange, 200, Map.of(
                    "delivery", rec,
                    "config", teamNotificationService.readConfigSnapshot()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleRtm(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String timeframe = queryParam(exchange.getRequestURI().getRawQuery(), "timeframe");
        WorkspaceSnapshot snap = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        RtmSnapshot rtm = TraceabilityService.buildMatrix(
                snap, runManager.historyStore().loadRuns(), timeframe);
        sendJson(exchange, 200, rtm);
    }

    private void handleRtmExport(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String query = exchange.getRequestURI().getRawQuery();
        boolean html = "html".equalsIgnoreCase(queryParam(query, "format"));
        String timeframe = TraceabilityService.normalizeTimeframe(queryParam(query, "timeframe"));
        WorkspaceSnapshot snap = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        RtmSnapshot rtm = TraceabilityService.buildMatrix(
                snap, runManager.historyStore().loadRuns(), timeframe);
        String suffix = "all".equals(timeframe) ? "" : "-" + timeframe;
        if (html) {
            exchange.getResponseHeaders().set(
                    "Content-Disposition", "attachment; filename=\"aegis-rtm-audit" + suffix + ".html\"");
            sendText(exchange, 200, "text/html; charset=UTF-8", TraceabilityService.toAuditHtml(rtm));
        } else {
            exchange.getResponseHeaders().set(
                    "Content-Disposition", "attachment; filename=\"aegis-rtm-audit" + suffix + ".csv\"");
            sendText(exchange, 200, "text/csv; charset=UTF-8", TraceabilityService.toCsv(rtm));
        }
    }

    private void handleQualityAudit(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        TestQualityReport report = testQualityAuditor.auditSuite();
        sendJson(exchange, 200, report);
    }

    private void handleContractValidate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ContractValidationRequest rawReq = readJson(exchange, ContractValidationRequest.class);
            String endpoint = rawReq.endpointUrl();
            if ("__SELF_WORKSPACE__".equals(endpoint) && server != null) {
                endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/api/workspace";
            }
            ContractValidationRequest resolved = new ContractValidationRequest(
                    endpoint,
                    rawReq.expectedStatus(),
                    rawReq.expectedContentType(),
                    rawReq.requiredFields(),
                    rawReq.sampleJsonOverride()
            );
            ContractValidationResult result = ApiContractService.validateLive(resolved);
            sendJson(exchange, 200, result);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleExploratory(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, exploratoryService.currentSession());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            ExploratoryActionRequest req = readJson(exchange, ExploratoryActionRequest.class);
            String action = req.action() == null ? "get" : req.action().trim().toLowerCase();
            if ("convert".equals(action)) {
                ConvertedArtifacts artifacts = exploratoryService.convertToBddAndTickets();
                sendJson(exchange, 200, artifacts);
                return;
            }
            ExploratorySession updated = switch (action) {
                case "start" -> exploratoryService.startCharter(
                        req.title(), req.mission(), req.testerName(), req.durationMinutes());
                case "add" -> exploratoryService.addNote(req.category(), req.area(), req.note());
                case "delete" -> exploratoryService.deleteNote(req.noteId());
                default -> exploratoryService.currentSession();
            };
            sendJson(exchange, 200, updated);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleWallboard(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        WorkspaceSnapshot ws = scanner.scan(analystClient.isConfigured(), analystClient.configuredModel());
        RtmSnapshot rtm = TraceabilityService.buildMatrix(ws);
        TestQualityReport quality = testQualityAuditor.auditSuite();
        SelfTestReport selfTest = selfTestAnalyst.runFullSelfTest(0, null, 0L);
        WallboardSnapshot wb = ReleaseWallboardService.build(
                ws,
                runManager.historyStore().computeInsights(),
                performanceMonitor.snapshot(15),
                securityAuditService.latestOrEmpty(),
                quality,
                rtm,
                selfTest,
                environmentStore.activeProfile()
        );
        sendJson(exchange, 200, wb);
    }

    private void handleCodegenConvert(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, Map.of("frameworks", MultiFrameworkCodegenService.supportedFrameworks()));
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            CodegenConvertRequest req = readJson(exchange, CodegenConvertRequest.class);
            String url = (req.targetUrl() == null || req.targetUrl().isBlank())
                    ? environmentStore.activeProfile().baseUrl() : req.targetUrl().trim();
            GeneratedCodeArtifact artifact = "recorder".equalsIgnoreCase(req.sourceMode())
                    ? MultiFrameworkCodegenService.generateFromRecordedActions(
                    req.framework(), url, recorderService.snapshot().actions())
                    : MultiFrameworkCodegenService.generateFromGherkin(
                    req.framework(), req.gherkin(), url, req.devContext());
            sendJson(exchange, 200, artifact);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleCloudGrids(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 200, cloudGridService.snapshot());
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            CloudGridSelectRequest req = readJson(exchange, CloudGridSelectRequest.class);
            CloudGridSnapshot snap = cloudGridService.select(
                    req.providerId(), req.matrixId(), req.customRemoteHubUrl());
            sendJson(exchange, 200, snap);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleUniversalReports(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            ImportedReportSummary summary = UniversalReportImporter.scanLocalJunitReports(projectRoot);
            sendJson(exchange, 200, summary);
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            UniversalReportRequest req = readJson(exchange, UniversalReportRequest.class);
            ImportedReportSummary summary = "scan-local".equalsIgnoreCase(req.mode())
                    ? UniversalReportImporter.scanLocalJunitReports(projectRoot)
                    : UniversalReportImporter.importRaw(req.rawContent(), req.sourceLabel());
            sendJson(exchange, 200, summary);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleCloudBlueprints(HttpExchange exchange) throws IOException {
        if ("GET".equalsIgnoreCase(exchange.getRequestMethod())) {
            BlueprintPackSnapshot snap = cloudDeploymentPack.listBlueprints();
            sendJson(exchange, 200, snap);
            return;
        }
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            BlueprintSaveRequest req = readJson(exchange, BlueprintSaveRequest.class);
            CloudBlueprint saved = cloudDeploymentPack.saveBlueprint(req.blueprintId());
            sendJson(exchange, 200, saved);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handlePolyglotStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, polyglotRunner.status());
    }

    private void handlePolyglotSave(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            PolyglotSaveRequest req = readJson(exchange, PolyglotSaveRequest.class);
            Path saved = polyglotRunner.saveSpecFile(req.framework(), req.filename(), req.content());
            sendJson(exchange, 200, Map.of(
                    "saved", true,
                    "path", saved.toString().replace('\\', '/'),
                    "engines", polyglotRunner.inspectEngines()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handlePolyglotRun(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            PolyglotRunRequest req = readJson(exchange, PolyglotRunRequest.class);
            String baseUrl = environmentStore.activeProfile().baseUrl();
            PolyglotRunStatus status = polyglotRunner.startRun(req.framework(), req.specFile(), baseUrl);
            sendJson(exchange, 200, status);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handlePolyglotInstall(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            PolyglotRunRequest req = readJson(exchange, PolyglotRunRequest.class);
            PolyglotRunStatus status = polyglotRunner.installEngine(req.framework());
            sendJson(exchange, 200, status);
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        } catch (IllegalStateException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handlePolyglotStop(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        sendJson(exchange, 200, polyglotRunner.stopRun());
    }

    private void handleSelfTest(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        if (!"GET".equalsIgnoreCase(method) && !"POST".equalsIgnoreCase(method)) {
            sendJson(exchange, 405, Map.of("error", "Method not allowed"));
            return;
        }
        String query = exchange.getRequestURI().getQuery();
        boolean fullMode = query != null && (query.contains("mode=full") || query.contains("mode=deep"));
        int livePort = server != null ? server.getAddress().getPort() : 0;
        SelfTestReport report = fullMode
                ? selfTestAnalyst.runDeepAuditSelfTest(livePort, null, 0L, true)
                : selfTestAnalyst.runFullSelfTest(livePort, null, 0L);
        sendJson(exchange, 200, report);
    }

    private void handleSelfTestStream(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String query = exchange.getRequestURI().getQuery();
        boolean fast = query != null && query.contains("fast=1");
        boolean fullMode = query != null && (query.contains("mode=full") || query.contains("mode=deep"));
        long paceMs = fast ? 0L : (fullMode ? 60L : 140L);
        int livePort = server != null ? server.getAddress().getPort() : 0;

        exchange.getResponseHeaders().set("Content-Type", "text/event-stream; charset=UTF-8");
        exchange.getResponseHeaders().set("Cache-Control", "no-cache");
        exchange.getResponseHeaders().set("Connection", "keep-alive");
        exchange.getResponseHeaders().set("X-Accel-Buffering", "no");
        exchange.sendResponseHeaders(200, 0);

        try (OutputStream out = exchange.getResponseBody()) {
            Consumer<StudioSelfTestAnalyst.SelfTestEvent> emitter = event -> {
                try {
                    String payload = "data: " + COMPACT_GSON.toJson(event) + "\n\n";
                    out.write(payload.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException ignored) {
                    // Client disconnected mid-stream.
                }
            };
            if (fullMode) {
                selfTestAnalyst.runDeepAuditSelfTest(livePort, emitter, paceMs, true);
            } else {
                selfTestAnalyst.runFullSelfTest(livePort, emitter, paceMs);
            }
        }
    }

    private void handlePlaygroundPage(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendText(exchange, 200, "text/html; charset=UTF-8", playgroundService.renderPracticeAppHtml());
    }

    private void handlePlaygroundState(HttpExchange exchange) throws IOException {
        String method = exchange.getRequestMethod();
        String origin = resolveOriginUrl(exchange);
        if ("GET".equalsIgnoreCase(method)) {
            sendJson(exchange, 200, playgroundService.state(origin));
            return;
        }
        if (!"POST".equalsIgnoreCase(method)) {
            sendJson(exchange, 405, Map.of("error", "Method not allowed"));
            return;
        }
        try {
            PlaygroundActionRequest req = readJson(exchange, PlaygroundActionRequest.class);
            String action = req.action() == null ? "bugs" : req.action().trim().toLowerCase(Locale.ROOT);
            TrainingPlaygroundService.PlaygroundState updated = switch (action) {
                case "reset" -> playgroundService.resetAll(origin);
                case "mission" -> playgroundService.toggleMission(
                        req.missionId(), Boolean.TRUE.equals(req.completed()), origin);
                default -> playgroundService.updateBugs(
                        req.brokenButtonId(),
                        req.wrongCartMath(),
                        req.missingImageAlt(),
                        req.slowApiDelay(),
                        req.apiCheckout500(),
                        origin);
            };
            sendJson(exchange, 200, updated);
        } catch (IllegalArgumentException | JsonParseException ex) {
            sendJson(exchange, 400, Map.of("error", ex.getMessage()));
        }
    }

    private void handlePlaygroundTranslate(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            PlaygroundTranslateRequest req = readJson(exchange, PlaygroundTranslateRequest.class);
            sendJson(exchange, 200, TrainingPlaygroundService.translateSampleStep(req.step()));
        } catch (IllegalArgumentException | JsonParseException ex) {
            sendJson(exchange, 400, Map.of("error", ex.getMessage()));
        }
    }

    private void handlePlaygroundProducts(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        if (playgroundService.isSlowApiDelay()) {
            try {
                Thread.sleep(1800L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        String path = exchange.getRequestURI().getPath();
        String prefix = "/api/playground/products/";
        if (path.startsWith(prefix) && path.length() > prefix.length()) {
            String rawId = path.substring(prefix.length()).trim();
            try {
                int id = Integer.parseInt(rawId);
                Map<String, Object> item = playgroundService.findProductById(id);
                if (item == null) {
                    sendJson(exchange, 404, Map.of("error", "Product not found", "id", id));
                } else {
                    sendJson(exchange, 200, item);
                }
            } catch (NumberFormatException nfe) {
                sendJson(exchange, 400, Map.of("error", "Invalid product id: " + rawId));
            }
            return;
        }
        sendJson(exchange, 200, Map.of(
                "store", "Aegis Training Store",
                "count", playgroundService.productsCatalog().size(),
                "products", playgroundService.productsCatalog()
        ));
    }

    private void handlePlaygroundOrders(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        String query = exchange.getRequestURI().getRawQuery();
        String fault = queryParam(query, "fault").toLowerCase(Locale.ROOT);
        String caseId = queryParam(query, "case");
        if (playgroundService.isSlowApiDelay() || "slow".equals(fault)) {
            try {
                Thread.sleep("slow".equals(fault) ? 1200L : 1800L);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }
        if ("auth401".equals(fault)) {
            sendJson(exchange, 401, Map.of(
                    "error", "Session expired or invalid bearer token on Checkout API",
                    "bugFlag", "fault=auth401"));
            return;
        }
        if ("flaky".equals(fault) && playgroundService.nextFlakyAttemptShouldFail(caseId)) {
            sendJson(exchange, 503, Map.of(
                    "error", "Transient upstream 503 Service Unavailable (flaky scenario " + caseId + ")",
                    "bugFlag", "fault=flaky"));
            return;
        }
        if (playgroundService.isApiCheckout500() || "api500".equals(fault)) {
            sendJson(exchange, 500, Map.of(
                    "error", "Injected 500 Internal Server Error on Checkout API",
                    "bugFlag", "apiCheckout500"));
            return;
        }
        sendJson(exchange, 201, Map.of(
                "orderId", "ORD-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT),
                "status", "CONFIRMED"));
    }

    private static String queryParam(String rawQuery, String key) {
        if (rawQuery == null || rawQuery.isBlank() || key == null) {
            return "";
        }
        for (String pair : rawQuery.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equalsIgnoreCase(k)) {
                String v = eq >= 0 ? pair.substring(eq + 1) : "";
                return java.net.URLDecoder.decode(v, StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    private String resolveOriginUrl(HttpExchange exchange) {
        int bound = server != null ? server.getAddress().getPort() : DEFAULT_PORT;
        String host = exchange.getRequestHeaders().getFirst("Host");
        if (host != null && host.trim().matches("^(localhost|127\\.0\\.0\\.1)(:\\d{1,5})?$")) {
            return "http://" + host.trim();
        }
        return "http://127.0.0.1:" + bound;
    }

    private void handleLiveBrowserSelfTest(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            RunStatus started = runManager.startLiveBrowserSelfTest(resolveOriginUrl(exchange));
            sendJson(exchange, 202, started);
        } catch (IllegalStateException ex) {
            sendJson(exchange, 409, Map.of("error", ex.getMessage()));
        }
    }

    private void handleTestModeStart(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            TestModeStartRequest req = readJson(exchange, TestModeStartRequest.class);
            boolean headed = req != null && Boolean.TRUE.equals(req.headed());
            boolean allEngines = req == null || req.allEngines() == null || Boolean.TRUE.equals(req.allEngines());
            sendJson(exchange, 202, appTestModeService.start(headed, allEngines));
        } catch (IllegalStateException | IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 409, Map.of("error", e.getMessage()));
        }
    }

    private void handleTestModeStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        sendJson(exchange, 200, appTestModeService.status());
    }

    private void handleTestModeStop(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        sendJson(exchange, 200, appTestModeService.stop());
    }

    private void handleStaticWebApp(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        String path = exchange.getRequestURI().getPath();
        String resourcePath = switch (path) {
            case "/", "/index.html" -> "/webapp/index.html";
            case "/styles.css" -> "/webapp/styles.css";
            case "/app.js" -> "/webapp/app.js";
            case "/node-canvas.js" -> "/webapp/node-canvas.js";
            case "/perf-dashboard.js" -> "/webapp/perf-dashboard.js";
            case "/testdata-graph.js" -> "/webapp/testdata-graph.js";
            case "/demo-tour.js" -> "/webapp/demo-tour.js";
            default -> "";
        };
        if (resourcePath.isEmpty()) {
            sendText(exchange, 404, "text/plain; charset=UTF-8", "Not found");
            return;
        }
        exchange.getResponseHeaders().set("Cache-Control", "no-cache, must-revalidate");
        Path liveDevAsset = projectRoot.resolve("src/main/resources" + resourcePath).normalize();
        Path allowedWebapp = projectRoot.resolve("src/main/resources/webapp").normalize();
        if (liveDevAsset.startsWith(allowedWebapp) && Files.isRegularFile(liveDevAsset)) {
            sendBytes(exchange, 200, contentTypeFor(resourcePath), Files.readAllBytes(liveDevAsset));
            return;
        }
        try (InputStream stream = TestAnalystApp.class.getResourceAsStream(resourcePath)) {
            if (stream == null) {
                sendText(exchange, 404, "text/plain; charset=UTF-8", "Asset missing: " + resourcePath);
                return;
            }
            sendBytes(exchange, 200, contentTypeFor(resourcePath), stream.readAllBytes());
        }
    }

    private static boolean requireMethod(HttpExchange exchange, String expected) throws IOException {
        if (!expected.equalsIgnoreCase(exchange.getRequestMethod())) {
            sendJson(exchange, 405, Map.of("error", "Method not allowed"));
            return false;
        }
        return true;
    }

    private static String readLimitedBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            java.io.ByteArrayOutputStream buf = new java.io.ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(chunk)) != -1) {
                total += read;
                if (total > MAX_BODY_BYTES) {
                    throw new IllegalArgumentException("Request payload exceeds maximum allowed size (10 MB).");
                }
                buf.write(chunk, 0, read);
            }
            return buf.toString(StandardCharsets.UTF_8);
        }
    }

    private static <T> T readJson(HttpExchange exchange, Class<T> type) throws IOException {
        String body = readLimitedBody(exchange);
        if (body.isBlank()) {
            throw new IllegalArgumentException("Request body must not be empty");
        }
        T parsed = GSON.fromJson(body, type);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid JSON payload");
        }
        return parsed;
    }

    private static void sendJson(HttpExchange exchange, int status, Object payload) throws IOException {
        byte[] bytes = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        sendBytes(exchange, status, "application/json; charset=UTF-8", bytes);
    }

    private static void sendText(HttpExchange exchange, int status, String contentType, String text)
            throws IOException {
        sendBytes(exchange, status, contentType, text.getBytes(StandardCharsets.UTF_8));
    }

    private static void sendBytes(HttpExchange exchange, int status, String contentType, byte[] bytes)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("Cache-Control", "no-store");
        exchange.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        exchange.getResponseHeaders().set("X-Frame-Options", "SAMEORIGIN");
        exchange.getResponseHeaders().set("Referrer-Policy", "no-referrer");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String contentTypeFor(String filename) {
        String lower = filename.toLowerCase();
        if (lower.endsWith(".html")) {
            return "text/html; charset=UTF-8";
        }
        if (lower.endsWith(".css")) {
            return "text/css; charset=UTF-8";
        }
        if (lower.endsWith(".js")) {
            return "application/javascript; charset=UTF-8";
        }
        if (lower.endsWith(".json")) {
            return "application/json; charset=UTF-8";
        }
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".svg")) {
            return "image/svg+xml";
        }
        if (lower.endsWith(".ico")) {
            return "image/x-icon";
        }
        return "application/octet-stream";
    }

    private static int resolvePort() {
        String raw = System.getProperty("analyst.port", System.getenv().getOrDefault("ANALYST_PORT", ""));
        if (raw == null || raw.isBlank()) {
            return DEFAULT_PORT;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ignored) {
            return DEFAULT_PORT;
        }
    }

    private record SaveFeatureRequest(String capability, String filename, String content) {
    }

    private record SaveStepsRequest(String className, String content) {
    }

    private record InspectUrlRequest(String url, boolean loginAsStandardUser) {
    }

    private record HealingFixRequest(String targetName, String failedLocator, String healedLocator) {
    }

    private record AcceptBaselineRequest(String pageKey) {
    }

    private record BacklogImportRequest(String backlogText, String capability, String stage) {
    }

    private record ImpactRequest(String rawDiff) {
    }

    private record ScheduleActionRequest(
            String action,
            String id,
            String name,
            String tags,
            String viewport,
            int intervalMinutes,
            String webhookUrl) {
    }

    private record WebhookTestRequest(String webhookUrl, String platform) {
    }

    private record WebhookConfigRequest(
            String webhookUrl,
            String platform,
            Boolean notifyOnRunComplete,
            Boolean notifyOnFailureOnly,
            Boolean includeFailureEvidence,
            Boolean includeFlakyRadar) {
    }

    private record WorkflowSyncRequest(
            String defaultBranch,
            String defaultTagFilter,
            Boolean postPrComment,
            Boolean dispatchWebhookSecret,
            Boolean uploadReportsArtifact) {
    }

    private record TestDataRequest(String story, String profile) {
    }

    private record LoadProbeRequest(String url, int virtualUsers, int totalRequests) {
    }

    private record EnvironmentActionRequest(
            String action,
            String id,
            String name,
            String baseUrl,
            String defaultTags,
            String notes) {
    }

    private record CopilotRequest(String question) {
    }

    private record TestDataGraphRequest(String domain, int count, boolean includeFuzz, String customPrompt) {
    }

    private record SaveFixtureRequest(String filename, String content) {
    }

    private record RecorderActionRequest(
            String action,
            String url,
            String stepAction,
            String selector,
            String label,
            String value) {
    }

    private record ChaosActionRequest(
            String action,
            boolean enabled,
            String upstreamBaseUrl,
            String urlPattern,
            int latencyMs,
            int errorRatePercent,
            int faultStatusCode,
            boolean offlineMode) {
    }

    private record ChaosProbeRequest(int count) {
    }

    private record SecurityAuditRequest(String url) {
    }

    private record ExploratoryActionRequest(
            String action,
            String title,
            String mission,
            String testerName,
            int durationMinutes,
            String category,
            String area,
            String note,
            String noteId) {
    }

    private record CodegenConvertRequest(
            String framework,
            String sourceMode,
            String gherkin,
            String targetUrl,
            String devContext) {
    }

    private record CloudGridSelectRequest(
            String providerId,
            String matrixId,
            String customRemoteHubUrl) {
    }

    private record UniversalReportRequest(String mode, String rawContent, String sourceLabel) {
    }

    private record BlueprintSaveRequest(String blueprintId) {
    }

    private record PolyglotSaveRequest(String framework, String filename, String content) {
    }

    private record PolyglotRunRequest(String framework, String specFile) {
    }

    private record AutopilotRequest(
            String targetUrl,
            String story,
            String capability,
            String storyId,
            String engine,
            String devContext,
            boolean scanLivePage,
            Boolean autoRun,
            String analystMode,
            Integer maxAnalysts) {
    }

    private record SpreadsheetImportRequest(
            String filename,
            String contentBase64,
            String contentText) {
    }

    private record JiraImportRequest(
            String action,
            String baseUrl,
            String email,
            String apiToken,
            String mode,
            String query,
            Boolean demoMode) {
    }

    private record BatchStoryItem(
            String storyId,
            String title,
            String targetUrl,
            String capability,
            String stage,
            String acceptanceCriteria) {
    }

    private record BatchAutopilotRequest(
            List<BatchStoryItem> stories,
            String engine,
            Boolean autoRun,
            String analystMode,
            Integer maxAnalysts) {
    }

    private record AuthLoginRequest(String username, String password) {
    }

    private void handleCustomTestLocks(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        var entries = customTestLockStore.listLocked();
        sendJson(exchange, 200, Map.of(
                "count", entries.size(),
                "lockedPaths", customTestLockStore.lockedPaths(),
                "entries", entries
        ));
    }

    private void handleCustomTestLockToggle(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            CustomLockRequest req = readJson(exchange, CustomLockRequest.class);
            if (req == null || req.path() == null || req.path().isBlank()) {
                sendJson(exchange, 400, Map.of("error", "Missing test file path."));
                return;
            }
            TestCodeValidator validator = new TestCodeValidator(projectRoot);
            String rel = validator.normalizeSandboxedRelative(req.path());
            boolean locked;
            if (req.locked() == null) {
                locked = customTestLockStore.toggle(rel, req.reason(), "QA Engineer").locked();
            } else if (req.locked()) {
                customTestLockStore.lock(rel, req.reason(), "QA Engineer");
                locked = true;
            } else {
                customTestLockStore.unlock(rel);
                locked = false;
            }
            sendJson(exchange, 200, Map.of(
                    "relativePath", rel,
                    "locked", locked,
                    "count", customTestLockStore.count(),
                    "lockedPaths", customTestLockStore.lockedPaths()
            ));
        } catch (SecurityException se) {
            sendJson(exchange, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleEditorAddonStatus(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "GET")) {
            return;
        }
        int editorPort = TestEditorAddOnApp.DEFAULT_PORT;
        boolean running = isLocalPortOpen(editorPort);
        boolean managed = managedEditorProcess != null && managedEditorProcess.isAlive();
        sendJson(exchange, 200, Map.of(
                "running", running,
                "port", editorPort,
                "url", "http://localhost:" + editorPort,
                "managedByStudio", managed,
                "launchScript", "./start-test-editor.sh"
        ));
    }

    private void handleEditorAddonStart(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        EditorStartRequest req = null;
        try {
            req = readJson(exchange, EditorStartRequest.class);
        } catch (JsonParseException ignored) {
            // Optional JSON body
        }
        int editorPort = (req != null && req.port() != null && req.port() >= 1024 && req.port() <= 65535)
                ? req.port() : TestEditorAddOnApp.DEFAULT_PORT;
        String url = "http://localhost:" + editorPort;
        if (isLocalPortOpen(editorPort)) {
            sendJson(exchange, 200, Map.of(
                    "running", true,
                    "port", editorPort,
                    "url", url,
                    "managedByStudio", managedEditorProcess != null && managedEditorProcess.isAlive(),
                    "message", "Aegis Test Code Editor Add-On is already running at " + url
            ));
            return;
        }
        String startupError = "";
        synchronized (this) {
            if (!isLocalPortOpen(editorPort)) {
                String javaBin = OsCommandResolver.resolveJavaBinary();
                String cp = resolveChildJvmClasspath();
                int studioPort = server == null ? DEFAULT_PORT : server.getAddress().getPort();
                Path logFile = projectRoot.resolve("target/aegis-editor-addon.log");
                Files.createDirectories(logFile.getParent());
                ProcessBuilder pb = new ProcessBuilder(
                        javaBin,
                        "-Deditor.port=" + editorPort,
                        "-Daegis.studio.url=http://localhost:" + studioPort,
                        "-cp", cp,
                        TestEditorAddOnApp.class.getName()
                );
                pb.directory(projectRoot.toFile());
                pb.redirectErrorStream(true);
                pb.redirectOutput(logFile.toFile());
                managedEditorPort = editorPort;
                managedEditorProcess = pb.start();
                long deadline = System.currentTimeMillis() + 8000L;
                while (System.currentTimeMillis() < deadline && !isLocalPortOpen(editorPort)) {
                    if (!managedEditorProcess.isAlive()) {
                        break;
                    }
                    try {
                        Thread.sleep(150L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                if (!isLocalPortOpen(editorPort) && Files.isRegularFile(logFile)) {
                    String raw = Files.readString(logFile, StandardCharsets.UTF_8).trim();
                    startupError = raw.length() > 360 ? raw.substring(0, 360) : raw;
                }
            }
        }
        boolean up = isLocalPortOpen(editorPort);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("running", up);
        body.put("port", editorPort);
        body.put("url", url);
        body.put("managedByStudio", managedEditorProcess != null && managedEditorProcess.isAlive());
        body.put("message", up
                ? "Launched Aegis Test Code Editor Add-On at " + url
                : "Could not start Test Editor Add-On"
                + (startupError.isBlank() ? " — try ./start-test-editor.sh" : ": " + startupError));
        if (!up) {
            body.put("error", body.get("message"));
        }
        sendJson(exchange, up ? 200 : 500, body);
    }

    private void handleEditorAddonStop(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        int portToCheck = managedEditorPort;
        stopManagedEditorAddon();
        boolean stillUp = isLocalPortOpen(portToCheck);
        sendJson(exchange, 200, Map.of(
                "running", stillUp,
                "message", stillUp
                        ? "External editor process (started via ./start-test-editor.sh) is still running."
                        : "Stopped Aegis Test Code Editor Add-On."
        ));
    }

    private synchronized void stopManagedEditorAddon() {
        Process proc = managedEditorProcess;
        managedEditorProcess = null;
        if (proc != null && proc.isAlive()) {
            proc.descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
        }
    }

    private String resolveChildJvmClasspath() {
        java.util.LinkedHashSet<String> entries = new java.util.LinkedHashSet<>();
        Path classesDir = projectRoot.resolve("target/classes");
        if (Files.isDirectory(classesDir)) {
            entries.add(classesDir.toString());
        }
        Path testClassesDir = projectRoot.resolve("target/test-classes");
        if (Files.isDirectory(testClassesDir)) {
            entries.add(testClassesDir.toString());
        }
        // Collect URLClassLoader entries (critical when launched via `mvn exec:java`)
        ClassLoader cl = TestEditorAddOnApp.class.getClassLoader();
        while (cl != null) {
            if (cl instanceof java.net.URLClassLoader urlCl) {
                for (java.net.URL u : urlCl.getURLs()) {
                    try {
                        entries.add(Path.of(u.toURI()).toString());
                    } catch (Exception ignored) {
                        // Skip non-file URLs
                    }
                }
            }
            cl = cl.getParent();
        }
        String sep = System.getProperty("path.separator", ":");
        String jvmCp = System.getProperty("java.class.path", "");
        if (!jvmCp.isBlank()) {
            for (String item : jvmCp.split(java.util.regex.Pattern.quote(sep))) {
                if (!item.isBlank()) {
                    entries.add(item);
                }
            }
        }
        for (String cpRel : List.of("target/aegis-test-classpath.txt", "target/test-classpath.txt")) {
            Path cpFile = projectRoot.resolve(cpRel);
            if (Files.isRegularFile(cpFile)) {
                try {
                    String raw = Files.readString(cpFile, StandardCharsets.UTF_8).trim();
                    for (String item : raw.split(java.util.regex.Pattern.quote(sep))) {
                        if (!item.isBlank()) {
                            entries.add(item);
                        }
                    }
                } catch (IOException ignored) {
                    // Best-effort
                }
            }
        }
        return String.join(sep, entries);
    }

    private static boolean isLocalPortOpen(int port) {
        try (java.net.Socket s = new java.net.Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (IOException ignored) {
            return false;
        }
    }

    private void handleStageMove(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        try {
            StageMoveRequest req = readJson(exchange, StageMoveRequest.class);
            if (req == null || req.targetStage() == null || req.targetStage().isBlank()) {
                sendJson(exchange, 400, Map.of("error", "Missing targetStage."));
                return;
            }
            WorkspaceScanner.StagePromotionResult res;
            if (req.fromStage() != null && !req.fromStage().isBlank()) {
                res = scanner.promoteAllInStage(req.fromStage(), req.targetStage());
            } else if (req.path() != null && !req.path().isBlank()) {
                res = scanner.updateFeatureStage(req.path(), req.targetStage());
            } else {
                sendJson(exchange, 400, Map.of("error", "Provide either 'path' or 'fromStage'."));
                return;
            }
            sendJson(exchange, 200, Map.of(
                    "promotedCount", res.promotedCount(),
                    "targetStage", res.targetStage(),
                    "promotedFiles", res.promotedFiles(),
                    "message", res.message(),
                    "sprintStages", scanner.scanSprintStages()
            ));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(exchange, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleStagePromotePassed(HttpExchange exchange) throws IOException {
        if (!requireMethod(exchange, "POST")) {
            return;
        }
        String sourceStage = "";
        String onlyPath = "";
        String targetStage = "shipped";
        try {
            StageMoveRequest req = readJson(exchange, StageMoveRequest.class);
            if (req != null) {
                if (req.fromStage() != null && !req.fromStage().isBlank()) {
                    sourceStage = req.fromStage().trim();
                }
                if (req.path() != null && !req.path().isBlank()) {
                    onlyPath = req.path().trim();
                }
                if (req.targetStage() != null && !req.targetStage().isBlank()) {
                    targetStage = req.targetStage().trim();
                }
            }
        } catch (IllegalArgumentException | JsonParseException ignored) {
            // Empty body promotes all passing Ready-in-QA & Self-Healing features
        }
        var res = scanner.promotePassedToTargetStage(
                scanner.scanTestOutcomes(), sourceStage, onlyPath, targetStage);
        sendJson(exchange, 200, Map.of(
                "promotedCount", res.promotedCount(),
                "targetStage", res.targetStage(),
                "promotedFiles", res.promotedFiles(),
                "message", res.message(),
                "sprintStages", scanner.scanSprintStages()
        ));
    }

    private record WorkspaceResetRequest(String action, Boolean preserveLocked) {
    }

    private record StageMoveRequest(String path, String fromStage, String targetStage) {
    }

    private record CustomLockRequest(String path, Boolean locked, String reason) {
    }

    private record EditorStartRequest(Integer port) {
    }

    private record PlaygroundActionRequest(
            String action,
            Boolean brokenButtonId,
            Boolean wrongCartMath,
            Boolean missingImageAlt,
            Boolean slowApiDelay,
            Boolean apiCheckout500,
            String missionId,
            Boolean completed) {
    }

    private record PlaygroundTranslateRequest(String step) {
    }

    private record QuarantineRequest(
            String scenarioName,
            Boolean quarantined,
            String reason,
            Integer expiryDays,
            String owner,
            String ticketId) {
    }

    private record InlineVerifyRequest(
            String targetKey,
            String targetName,
            String failedLocator,
            String healedLocator,
            String featurePath,
            String browser,
            String targetStage) {
    }

    private record SprintActionRequest(
            String sprintName,
            Integer cycleNumber,
            String startDate,
            String endDate,
            Boolean pullInDev) {
    }

    private record ConductorConfigRequest(
            String mode,
            Integer graduationPassStreak,
            Integer expiryWarningDays,
            Boolean autoNotifyExpiringQuarantine,
            Integer autoHealConfidencePercent,
            Integer blastRadiusThresholdPercent,
            Boolean morningBriefEnabled,
            String morningBriefTime) {
    }

    private record ConductorDiagnoseRequest(
            String scenarioName,
            String errorMessage,
            List<String> networkFailures,
            List<String> consoleErrors) {
    }

    private record ConductorActionRequest(
            String alertId,
            Integer hours,
            String actionType,
            String actionTarget) {
    }

    private record RerunScenariosRequest(List<String> scenarioNames, String browser, String viewport) {
    }

    private record TestModeStartRequest(Boolean headed, Boolean allEngines) {
    }
}
