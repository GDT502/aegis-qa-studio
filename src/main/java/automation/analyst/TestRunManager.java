package automation.analyst;

import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.ScalingDecision;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AutonomousFeatureCompiler.CompilationResult;
import automation.analyst.AutonomousFeatureCompiler.PolyglotBatch;
import automation.analyst.AutonomousFeatureCompiler.ShardedCompilationResult;
import automation.analyst.RunHistoryStore.RunHistoryEntry;
import automation.analyst.RuntimeAutoscaler.CloneTrigger;
import automation.analyst.RuntimeAutoscaler.RuntimeMetrics;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.UniversalReportImporter.ImportedTestCase;
import automation.analyst.WorkspaceScanner.WorkBatch;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class TestRunManager {

    private static final int MAX_LOG_LINES = 800;
    private static final int THREADS_PER_ANALYST_WORKER = 2;
    private static final Set<String> ALLOWED_BROWSERS = Set.of("firefox", "chrome", "edge", "remote");
    private static final Pattern SAFE_TAG_EXPRESSION = Pattern.compile("^[A-Za-z0-9_:@()\\s-]+$");
    private static final Path HOMEBREW_JDK =
            Path.of("/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path projectRoot;
    private final WorkspaceScanner scanner;
    private final RunHistoryStore historyStore;
    private volatile TestDataGraphService testDataGraphService;
    private volatile String activeBaseUrl = "https://www.saucedemo.com";
    private volatile String activeEnvName = "QA — SauceDemo";
    private final Deque<String> logBuffer = new ArrayDeque<>();
    private final Set<Process> activeProcesses = ConcurrentHashMap.newKeySet();
    private final List<WorkerState> workerStates = new CopyOnWriteArrayList<>();
    private final List<Thread> workerThreads = new CopyOnWriteArrayList<>();
    private final List<String> scalingTimeline = new CopyOnWriteArrayList<>();
    private final List<String> cloneTimestamps = new CopyOnWriteArrayList<>();
    private final List<Consumer<RunStatus>> statusListeners = new CopyOnWriteArrayList<>();

    private volatile boolean stopRequested;
    private volatile boolean targetedRerun;
    private volatile TestRunSummary preRerunSummary;
    private volatile boolean running;
    private Integer lastExitCode;
    private String lastCommand = "";
    private String startedAt = "";
    private String finishedAt = "";
    private Instant startedInstant;
    private Instant executionPhaseStart;
    private Instant lastCloneInstant;
    private Instant finishedInstant;

    private String phase = "Idle";
    private int progressPercent;
    private int expectedScenarios;
    private int completedScenarios;
    private int passedScenarios;
    private int failedScenarios;
    private int pendingScenarios;
    private String currentScenario = "";
    private List<String> includedStages = List.of();
    private List<String> excludedStages = List.of();
    private ScalingDecision scalingDecision;
    private int parallelThreads = THREADS_PER_ANALYST_WORKER;

    private int queueTotal;
    private long estimatedRemainingSeconds;
    private int maxAnalysts = RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS;
    private int activeHardwareLimit = RuntimeAutoscaler.effectiveHardMax(false);
    private int slaSeconds = RuntimeAutoscaler.DEFAULT_SLA_SECONDS;
    private boolean runtimeCloningEnabled = true;
    private int clonesSpawned;

    private RunRequest activeRequest;
    private String activeClasspath = "";
    private ConcurrentLinkedQueue<WorkBatch> activeQueue;
    private ConcurrentLinkedQueue<PolyglotBatch> activePolyglotQueue;
    private final List<ImportedReportSummary> activePolyglotResults = new CopyOnWriteArrayList<>();
    private volatile String activePolyglotEngine = "";
    private volatile String activePolyglotLabel = "";
    private final AtomicInteger runningWorkers = new AtomicInteger(0);
    private final AtomicInteger workerProcessFailures = new AtomicInteger(0);
    private volatile InlineVerifyStatus inlineVerifyState = InlineVerifyStatus.idle();

    public record InlineVerifyStatus(
            boolean running,
            String mode,
            String targetKey,
            String featurePath,
            int progressPercent,
            String phase,
            String outcome,
            int verifiedCount,
            int promotedCount,
            int failedCount,
            String promotedToStage,
            String message,
            List<String> promotedFiles,
            List<String> logs) {

        public static InlineVerifyStatus idle() {
            return new InlineVerifyStatus(
                    false, "", "", "", 0, "Idle", "IDLE",
                    0, 0, 0, "", "", List.of(), List.of());
        }
    }

    public InlineVerifyStatus inlineVerifyStatus() {
        return inlineVerifyState;
    }

    public synchronized InlineVerifyStatus startInlineHealingVerify(
            String mode,
            String targetKey,
            List<String> featurePaths,
            String browser,
            String promoteTargetStage,
            ConductorService conductor) {
        if (running) {
            throw new IllegalStateException("A main test run is already in progress. Wait for it to finish.");
        }
        if (inlineVerifyState.running()) {
            throw new IllegalStateException("An inline Self-Healing verification is already running.");
        }
        Path featuresRoot = projectRoot.resolve("src/test/resources/features").toAbsolutePath().normalize();
        Path realRoot = featuresRoot;
        try {
            if (Files.isDirectory(featuresRoot)) {
                realRoot = featuresRoot.toRealPath();
            }
        } catch (IOException ignored) {
            // Fall back to normalized path
        }
        List<String> cleanPaths = new ArrayList<>();
        if (featurePaths != null) {
            for (String p : featurePaths) {
                if (p == null || p.isBlank()) {
                    continue;
                }
                String norm = p.trim().replace('\\', '/');
                if (norm.startsWith("src/test/resources/features/")) {
                    norm = norm.substring("src/test/resources/features/".length());
                }
                if (norm.isBlank() || norm.contains("..") || norm.startsWith("/")
                        || norm.contains(":") || !norm.toLowerCase(Locale.ROOT).endsWith(".feature")) {
                    throw new IllegalArgumentException("Invalid feature path for inline verify: " + norm);
                }
                Path resolved = featuresRoot.resolve(norm).normalize();
                if (!resolved.startsWith(featuresRoot) || !Files.isRegularFile(resolved)) {
                    throw new IllegalArgumentException("Feature file not found: " + norm);
                }
                try {
                    if (!resolved.toRealPath().startsWith(realRoot)) {
                        throw new IllegalArgumentException("Feature path escapes workspace sandbox: " + norm);
                    }
                } catch (IOException e) {
                    throw new IllegalArgumentException("Unable to resolve feature file: " + norm);
                }
                if (!cleanPaths.contains(norm)) {
                    cleanPaths.add(norm);
                }
            }
        }
        if (cleanPaths.isEmpty()) {
            throw new IllegalArgumentException("No Self-Healing feature file(s) found to verify.");
        }
        String firstPath = cleanPaths.get(0);
        String targetStage = (promoteTargetStage == null || promoteTargetStage.isBlank())
                ? "in_sprint_regression" : promoteTargetStage.trim().toLowerCase(Locale.ROOT);
        if (!"in_sprint_regression".equals(targetStage) && !"shipped".equals(targetStage)
                && !"ready_in_qa".equals(targetStage)) {
            throw new IllegalArgumentException("Unsupported promotion target stage: " + targetStage);
        }
        String effectiveBrowser = (browser == null || browser.isBlank())
                ? "firefox" : browser.trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_BROWSERS.contains(effectiveBrowser)) {
            throw new IllegalArgumentException("Unsupported browser: " + effectiveBrowser);
        }

        inlineVerifyState = new InlineVerifyStatus(
                true,
                mode == null ? "single" : mode,
                targetKey == null ? "" : targetKey,
                firstPath,
                12,
                "Preparing inline verification (" + cleanPaths.size() + " test"
                        + (cleanPaths.size() == 1 ? "" : "s") + ")...",
                "RUNNING",
                0, 0, 0, targetStage,
                "Starting headless verification without leaving Self-Healing...",
                List.of(),
                List.of("[INLINE-VERIFY] Queued " + cleanPaths.size() + " feature(s): " + cleanPaths)
        );

        Thread verifyThread = new Thread(
                () -> runInlineHealingVerifyWorker(
                        mode == null ? "single" : mode,
                        targetKey == null ? "" : targetKey,
                        cleanPaths,
                        effectiveBrowser,
                        targetStage,
                        conductor),
                "inline-healing-verifier");
        verifyThread.setDaemon(true);
        verifyThread.start();
        return inlineVerifyState;
    }

    private void runInlineHealingVerifyWorker(
            String mode,
            String targetKey,
            List<String> relPaths,
            String browser,
            String targetStage,
            ConductorService conductor) {
        List<String> vLogs = new ArrayList<>();
        List<String> promotedFiles = new ArrayList<>();
        int verifiedCount = 0;
        int failedCount = 0;
        int needsMoreFixCount = 0;
        String firstPath = relPaths.get(0);

        try {
            vLogs.add("[INLINE-VERIFY] Resolving test runtime classpath...");
            Path cpFile = projectRoot.resolve("target/test-classpath.txt");
            if (!Files.isRegularFile(cpFile) || !Files.isDirectory(projectRoot.resolve("target/test-classes"))) {
                inlineVerifyState = new InlineVerifyStatus(
                        true, mode, targetKey, firstPath, 20,
                        "Compiling & caching runtime classpath...", "RUNNING",
                        0, 0, 0, targetStage, "Building runtime classpath...", List.of(), List.copyOf(vLogs));
                List<String> mvnPrep = OsCommandResolver.buildCommand(resolveMavenExecutable(), List.of(
                        "--batch-mode", "-q", "test-compile",
                        "dependency:build-classpath", "-Dmdep.outputFile=target/test-classpath.txt"));
                ProcessBuilder prepPb = new ProcessBuilder(mvnPrep);
                prepPb.directory(projectRoot.toFile());
                prepPb.redirectErrorStream(true);
                OsCommandResolver.enrichProcessEnvironment(prepPb.environment());
                Process prep = prepPb.start();
                activeProcesses.add(prep);
                Thread drain = new Thread(() -> {
                    try (BufferedReader dr = new BufferedReader(
                            new InputStreamReader(prep.getInputStream(), StandardCharsets.UTF_8))) {
                        String ignoredLine;
                        while ((ignoredLine = dr.readLine()) != null) {
                            if (ignoredLine.startsWith("[ERROR]")) {
                                vLogs.add(ignoredLine);
                            }
                        }
                    } catch (IOException ignored) {
                        // Stream closed
                    }
                }, "inline-prep-drain");
                drain.setDaemon(true);
                drain.start();
                try {
                    if (!prep.waitFor(120, TimeUnit.SECONDS)) {
                        destroyProcessTree(prep);
                        throw new IOException("Timed out compiling runtime classpath for inline verify.");
                    }
                } finally {
                    activeProcesses.remove(prep);
                }
            }
            String depsCp = Files.isRegularFile(cpFile)
                    ? Files.readString(cpFile, StandardCharsets.UTF_8).trim() : "";
            String sep = File.pathSeparator;
            String classpath = projectRoot.resolve("target/test-classes") + sep
                    + projectRoot.resolve("target/classes") + sep + depsCp;

            Path junitDir = projectRoot.resolve("target/universal-reports");
            Files.createDirectories(junitDir);
            String stageLabel = "shipped".equalsIgnoreCase(targetStage)
                    ? "Production Shipped Regression" : "In-Sprint Regression";

            for (int i = 0; i < relPaths.size(); i++) {
                String relPath = relPaths.get(i);
                int pct = Math.min(92, 25 + (int) Math.round(((i + 0.4) * 65.0) / relPaths.size()));
                inlineVerifyState = new InlineVerifyStatus(
                        true, mode, targetKey, relPath, pct,
                        "Verifying " + relPath + " (" + (i + 1) + "/" + relPaths.size() + ")...",
                        "RUNNING", verifiedCount, promotedFiles.size(), failedCount, targetStage,
                        "Running headless Firefox verification...", List.copyOf(promotedFiles), List.copyOf(vLogs));

                Path healPath = projectRoot.resolve("target/healing-report-inline-" + i + ".json");
                Files.deleteIfExists(healPath);
                WorkBatch batch = new WorkBatch(
                        "INLINE-" + i,
                        "Inline Verify " + relPath,
                        List.of("src/test/resources/features/" + relPath),
                        1
                );
                RunRequest req = new RunRequest(
                        browser, "", "heuristic-first", true, false, false,
                        "1", false, 30, 1, "desktop", "", "java-bdd", "", Boolean.FALSE
                );
                Path batchXml = junitDir.resolve("java-bdd-inline-" + i + ".xml");
                Files.deleteIfExists(batchXml);

                List<String> cmd = buildWorkerJvmCommand(req, classpath, batch, healPath);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(projectRoot.toFile());
                pb.redirectErrorStream(true);
                OsCommandResolver.enrichProcessEnvironment(pb.environment());
                Process proc = pb.start();
                activeProcesses.add(proc);
                int exit;
                try {
                    Thread outReader = new Thread(() -> {
                        try (BufferedReader reader = new BufferedReader(
                                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                            String line;
                            while ((line = reader.readLine()) != null) {
                                if (vLogs.size() < 120) {
                                    vLogs.add(line);
                                }
                            }
                        } catch (IOException ignored) {
                            // Stream closed
                        }
                    }, "inline-verify-reader");
                    outReader.setDaemon(true);
                    outReader.start();
                    boolean finished = proc.waitFor(120, TimeUnit.SECONDS);
                    if (!finished) {
                        destroyProcessTree(proc);
                        vLogs.add("[INLINE-VERIFY] Timed out after 120s for " + relPath);
                        exit = -1;
                    } else {
                        exit = proc.exitValue();
                    }
                    outReader.join(1000L);
                } finally {
                    activeProcesses.remove(proc);
                }

                boolean passed = exit == 0;
                if (Files.isRegularFile(batchXml)) {
                    ImportedReportSummary rep = UniversalReportImporter.parseJunitXml(
                            Files.readString(batchXml, StandardCharsets.UTF_8), "Java • BDD");
                    passed = rep != null && rep.total() > 0 && rep.failed() == 0;
                }

                List<HealingRecord> newHeals = readHealingFile(healPath);
                Files.deleteIfExists(batchXml);
                Files.deleteIfExists(healPath);
                if (passed && newHeals.isEmpty()) {
                    verifiedCount++;
                    scanner.updateFeatureStage(relPath, targetStage);
                    promotedFiles.add(relPath);
                    pruneResolvedHealingEventsForFeature(relPath);
                    vLogs.add("[INLINE-VERIFY] PASSED CLEANLY (0 heals needed) -> Promoted "
                            + relPath + " to " + stageLabel);
                    if (conductor != null) {
                        conductor.recordActivity("Inline Self-Healing verified '" + relPath
                                + "' cleanly and promoted it to " + stageLabel + ".");
                    }
                } else if (passed) {
                    verifiedCount++;
                    needsMoreFixCount++;
                    vLogs.add("[INLINE-VERIFY] Passed via runtime heal — " + newHeals.size()
                            + " additional broken locator(s) still remain in " + relPath);
                } else {
                    failedCount++;
                    vLogs.add("[INLINE-VERIFY] FAILED verification: " + relPath);
                }
            }

            String outcome;
            String msg;
            if (failedCount > 0 && promotedFiles.isEmpty()) {
                outcome = "FAILED";
                msg = "Verification failed for " + failedCount + " test(s) — check Failure Triage for evidence.";
            } else if (!promotedFiles.isEmpty() && failedCount == 0 && needsMoreFixCount == 0) {
                outcome = "PASSED_PROMOTED";
                msg = "Verified clean (0 heals needed) — promoted " + promotedFiles.size()
                        + " test(s) to " + stageLabel + "!";
            } else if (needsMoreFixCount > 0 && promotedFiles.isEmpty()) {
                outcome = "PASSED_NEEDS_MORE_FIXES";
                msg = "Fix verified, but another broken locator still remains in this scenario — fix it below.";
            } else {
                outcome = "PASSED_PROMOTED";
                msg = "Promoted " + promotedFiles.size() + " clean test(s) to " + stageLabel
                        + (needsMoreFixCount > 0 ? " (" + needsMoreFixCount + " need another locator fix)" : "")
                        + (failedCount > 0 ? " (" + failedCount + " failed)" : "") + ".";
            }

            inlineVerifyState = new InlineVerifyStatus(
                    false, mode, targetKey, firstPath, 100,
                    "Completed", outcome, verifiedCount, promotedFiles.size(), failedCount,
                    targetStage, msg, List.copyOf(promotedFiles), List.copyOf(vLogs));
        } catch (Exception ex) {
            vLogs.add("[INLINE-VERIFY] Error: " + ex.getMessage());
            inlineVerifyState = new InlineVerifyStatus(
                    false, mode, targetKey, firstPath, 100,
                    "Error", "FAILED", verifiedCount, promotedFiles.size(), failedCount + 1,
                    targetStage, "Inline verification error: " + ex.getMessage(),
                    List.copyOf(promotedFiles), List.copyOf(vLogs));
        }
    }

    private List<HealingRecord> readHealingFile(Path file) {
        if (file == null || !Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            Type listType = new TypeToken<List<HealingRecord>>() {
            }.getType();
            List<HealingRecord> list = GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), listType);
            return list == null ? List.of() : list;
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }

    private void pruneResolvedHealingEventsForFeature(String featureRelPath) {
        Path reportFile = projectRoot.resolve("target/healing-report.json");
        if (!Files.isRegularFile(reportFile)) {
            return;
        }
        List<HealingRecord> current = readHealingFile(reportFile);
        if (current.isEmpty()) {
            return;
        }
        String normRel = featureRelPath.replace('\\', '/');
        List<HealingRecord> kept = new ArrayList<>();
        for (HealingRecord rec : current) {
            String pf = rec.patchedFile() == null ? "" : rec.patchedFile().replace('\\', '/');
            boolean matchesPatched = !pf.isBlank()
                    && (pf.equalsIgnoreCase(normRel) || pf.endsWith("/" + normRel));
            if (rec.patched() && matchesPatched) {
                continue;
            }
            kept.add(rec);
        }
        try {
            Files.writeString(reportFile, GSON.toJson(kept) + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Non-fatal
        }
    }

    public TestRunManager(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = new WorkspaceScanner(this.projectRoot);
        this.historyStore = new RunHistoryStore(this.projectRoot);
    }

    public RunHistoryStore historyStore() {
        return historyStore;
    }

    public void setTestDataGraphService(TestDataGraphService testDataGraphService) {
        this.testDataGraphService = testDataGraphService;
    }

    public void setActiveEnvironment(String envName, String baseUrl) {
        if (envName != null && !envName.isBlank()) {
            this.activeEnvName = envName.trim();
        }
        if (baseUrl != null && !baseUrl.isBlank()) {
            this.activeBaseUrl = baseUrl.trim();
        }
    }

    public void addStatusListener(Consumer<RunStatus> listener) {
        statusListeners.add(listener);
    }

    public void removeStatusListener(Consumer<RunStatus> listener) {
        statusListeners.remove(listener);
    }

    private volatile long lastNotifyMillis;

    private void notifyListeners() {
        notifyListeners(true);
    }

    private void notifyListeners(boolean force) {
        if (statusListeners.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && (now - lastNotifyMillis) < 250L) {
            return;
        }
        lastNotifyMillis = now;
        RunStatus snapshot = status();
        for (Consumer<RunStatus> listener : statusListeners) {
            try {
                listener.accept(snapshot);
            } catch (RuntimeException ignored) {
                // Ignore closed SSE listener
            }
        }
    }

    public record RunRequest(
            String browser,
            String tags,
            String healingStrategy,
            boolean headless,
            boolean includePending,
            boolean strictFeatures,
            String analystMode,
            boolean simulateSurge,
            int autoCloneAfterSeconds,
            int maxAnalysts,
            String viewport,
            String webhookUrl,
            String engine,
            String specFile,
            Boolean retryShippedFlakes) {

        public boolean effectiveRetryShippedFlakes() {
            return !Boolean.FALSE.equals(retryShippedFlakes);
        }

        public RunRequest(
                String browser,
                String tags,
                String healingStrategy,
                boolean headless,
                boolean includePending,
                boolean strictFeatures,
                String analystMode,
                boolean simulateSurge,
                int autoCloneAfterSeconds,
                int maxAnalysts,
                String viewport,
                String webhookUrl,
                String engine,
                String specFile) {
            this(browser, tags, healingStrategy, headless, includePending, strictFeatures,
                    analystMode, simulateSurge, autoCloneAfterSeconds, maxAnalysts,
                    viewport, webhookUrl, engine, specFile, Boolean.TRUE);
        }

        public RunRequest(
                String browser,
                String tags,
                String healingStrategy,
                boolean headless,
                boolean includePending,
                boolean strictFeatures) {
            this(browser, tags, healingStrategy, headless, includePending, strictFeatures,
                    "runtime-auto", false, RuntimeAutoscaler.DEFAULT_SLA_SECONDS,
                    RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS, "desktop", "", "java-bdd", "", Boolean.TRUE);
        }

        public RunRequest(
                String browser,
                String tags,
                String healingStrategy,
                boolean headless,
                boolean includePending,
                boolean strictFeatures,
                String analystMode,
                boolean simulateSurge) {
            this(browser, tags, healingStrategy, headless, includePending, strictFeatures,
                    analystMode, simulateSurge, RuntimeAutoscaler.DEFAULT_SLA_SECONDS,
                    RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS, "desktop", "", "java-bdd", "", Boolean.TRUE);
        }

        public RunRequest(
                String browser,
                String tags,
                String healingStrategy,
                boolean headless,
                boolean includePending,
                boolean strictFeatures,
                String analystMode,
                boolean simulateSurge,
                int autoCloneAfterSeconds,
                int maxAnalysts) {
            this(browser, tags, healingStrategy, headless, includePending, strictFeatures,
                    analystMode, simulateSurge, autoCloneAfterSeconds, maxAnalysts,
                    "desktop", "", "java-bdd", "", Boolean.TRUE);
        }

        public RunRequest(
                String browser,
                String tags,
                String healingStrategy,
                boolean headless,
                boolean includePending,
                boolean strictFeatures,
                String analystMode,
                boolean simulateSurge,
                int autoCloneAfterSeconds,
                int maxAnalysts,
                String viewport,
                String webhookUrl) {
            this(browser, tags, healingStrategy, headless, includePending, strictFeatures,
                    analystMode, simulateSurge, autoCloneAfterSeconds, maxAnalysts,
                    viewport, webhookUrl, "java-bdd", "", Boolean.TRUE);
        }
    }

    public record AnalystLane(
            String analystId,
            String name,
            String status,
            int browserThreads,
            int completedScenarios,
            String currentTask,
            boolean clonedAtRuntime,
            String clonedAt) {
    }

    public record RunStatus(
            boolean running,
            Integer exitCode,
            String command,
            String startedAt,
            String finishedAt,
            long elapsedSeconds,
            String phase,
            int progressPercent,
            int expectedScenarios,
            int completedScenarios,
            int passedScenarios,
            int failedScenarios,
            int pendingScenarios,
            String currentScenario,
            List<String> includedStages,
            List<String> excludedStages,
            ScalingDecision scalingDecision,
            int parallelThreads,
            int queueTotal,
            int queueRemaining,
            long estimatedRemainingSeconds,
            int activeAnalysts,
            int maxAnalysts,
            int clonesSpawned,
            boolean canCloneNow,
            List<String> scalingTimeline,
            List<AnalystLane> analystLanes,
            List<String> logs) {
    }

    private static final class WorkerState {
        final int number;
        final String analystId;
        final String name;
        final boolean clonedAtRuntime;
        final String clonedAt;
        volatile String status;
        final AtomicInteger completed = new AtomicInteger(0);
        volatile String currentTask;

        WorkerState(int number, boolean clonedAtRuntime, String clonedAt) {
            this.number = number;
            this.analystId = "A" + number;
            this.name = number == 1
                    ? "Alex (Analyst 1 — Base)"
                    : "Alex-Clone-" + number + " (Analyst " + number + ")";
            this.clonedAtRuntime = clonedAtRuntime;
            this.clonedAt = clonedAt;
            this.status = clonedAtRuntime ? "Cloned at " + clonedAt + "!" : "Active";
            this.currentTask = clonedAtRuntime
                    ? "Cloned from Analyst 1 — stealing next batch..."
                    : "Booting worker...";
        }

        AnalystLane toLane() {
            return new AnalystLane(
                    analystId,
                    name,
                    status,
                    THREADS_PER_ANALYST_WORKER,
                    completed.get(),
                    currentTask,
                    clonedAtRuntime,
                    clonedAt
            );
        }
    }

    public synchronized RunStatus startRun(RunRequest request) {
        String engine = normalizeEngine(request == null ? null : request.engine());
        if (!"java-bdd".equals(engine)) {
            return startPolyglotUnifiedRun(request, engine);
        }
        List<WorkBatch> batches = scanner.buildExecutionQueue(
                request == null ? "" : request.tags(),
                request != null && request.includePending()
        );
        return startWithBatches(request, batches, "");
    }

    public synchronized RunStatus startLiveBrowserSelfTest(String studioOrigin) {
        if (running) {
            throw new IllegalStateException("A test run is already in progress.");
        }
        String origin = (studioOrigin == null || studioOrigin.isBlank())
                ? "http://127.0.0.1:8080" : studioOrigin.trim().replaceAll("/+$", "");
        String engine = "playwright-ts";
        String engineLabel = "Live Browser Self-Test (Playwright Firefox)";

        logBuffer.clear();
        workerStates.clear();
        workerThreads.clear();
        scalingTimeline.clear();
        cloneTimestamps.clear();
        activeProcesses.clear();
        activeQueue = null;
        activeClasspath = "";
        activePolyglotQueue = null;
        activePolyglotResults.clear();
        activePolyglotEngine = engine;
        activePolyglotLabel = engineLabel;
        runningWorkers.set(0);
        workerProcessFailures.set(0);

        stopRequested = false;
        running = true;
        lastExitCode = null;
        startedInstant = Instant.now();
        executionPhaseStart = startedInstant;
        lastCloneInstant = null;
        finishedInstant = null;
        startedAt = startedInstant.toString();
        finishedAt = "";
        activeRequest = new RunRequest(
                "firefox", "@self-test-browser", "heuristic-first", true, false, false,
                "1", false, 30, 1, "desktop", "", engine, "");
        phase = "Running Live Browser Self-Test (Headless Firefox)";
        progressPercent = 12;
        expectedScenarios = 3;
        completedScenarios = 0;
        passedScenarios = 0;
        failedScenarios = 0;
        pendingScenarios = 0;
        currentScenario = "Launching Headless Firefox against " + origin + "/playground...";
        queueTotal = 1;
        clonesSpawned = 0;
        parallelThreads = 1;
        estimatedRemainingSeconds = 8L;
        includedStages = List.of("studio_self_test");
        excludedStages = List.of();
        scalingDecision = new ScalingDecision(
                "1", 1, 20, false,
                "Studio Self-Test launched 1 Headless Firefox Analyst against built-in Practice Store.");
        lastCommand = engineLabel + " -> " + origin + "/playground";
        scalingTimeline.add("[00:00] Live Browser Self-Test started against " + origin);
        appendLog("[AEGIS SELF-TEST] Live Browser Check started (Headless Firefox) -> " + origin);
        notifyListeners();

        Thread runnerThread = new Thread(
                () -> executeLiveBrowserSelfTest(origin, engine, engineLabel),
                "aegis-selftest-browser");
        runnerThread.setDaemon(true);
        runnerThread.start();
        return status();
    }

    private void executeLiveBrowserSelfTest(String origin, String engine, String engineLabel) {
        int exitCode = 1;
        WorkerState worker = new WorkerState(1, false, "");
        worker.status = "Running Live Browser Self-Test";
        worker.currentTask = "Headless Firefox -> " + origin + "/playground";
        workerStates.add(worker);
        runningWorkers.set(1);
        notifyListeners();
        try {
            cleanPreviousRunArtifacts();
            Path outDir = projectRoot.resolve("target/aegis-generated/self-test");
            Path reportsDir = projectRoot.resolve("target/universal-reports");
            Files.createDirectories(outDir);
            Files.createDirectories(reportsDir);
            Path junitPath = reportsDir.resolve("selftest-browser-junit.xml");
            Files.deleteIfExists(junitPath);

            String specCode = buildLiveBrowserSelfTestSpec(origin);
            Files.writeString(outDir.resolve("studio_live_browser.spec.ts"), specCode, StandardCharsets.UTF_8);

            String junitStr = junitPath.toAbsolutePath().toString().replace('\\', '/').replace("'", "\\'");
            String cfgCode = """
                    import { defineConfig } from '@playwright/test';
                    export default defineConfig({
                      testDir: '.',
                      timeout: 30000,
                      workers: 1,
                      retries: 0,
                      reporter: [
                        ['list'],
                        ['junit', { outputFile: '%s' }]
                      ],
                      use: {
                        baseURL: '%s',
                        headless: true,
                        screenshot: 'only-on-failure'
                      },
                      projects: [{ name: 'firefox', use: { browserName: 'firefox' } }]
                    });
                    """.formatted(junitStr, origin.replace("'", "\\'"));
            Path cfgPath = outDir.resolve("playwright.selftest.config.ts");
            Files.writeString(cfgPath, cfgCode, StandardCharsets.UTF_8);

            Path pwBin = OsCommandResolver.resolveNodeBin(projectRoot, "playwright");
            if (!OsCommandResolver.isRunnableFile(pwBin)) {
                throw new IllegalStateException(
                        "Playwright runtime not installed yet. Open Test Runner -> Setup All Engines.");
            }
            List<String> cmd = OsCommandResolver.buildCommand(
                    pwBin.toString(), List.of("test", "--config", cfgPath.toString()));
            appendLog("[AEGIS SELF-TEST] Command: " + String.join(" ", cmd));

            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            pb.environment().remove("ELECTRON_RUN_AS_NODE");
            pb.environment().put("BASE_URL", origin);
            OsCommandResolver.enrichProcessEnvironment(pb.environment());
            Process proc = pb.start();
            activeProcesses.add(proc);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    appendLog(line);
                    updatePolyglotLineProgress(line, worker);
                }
            }
            int procExit = proc.waitFor();
            activeProcesses.remove(proc);
            worker.status = procExit == 0 ? "Completed" : "Completed (Failures)";

            ImportedReportSummary merged = Files.isRegularFile(junitPath)
                    ? UniversalReportImporter.parseJunitXml(
                            Files.readString(junitPath, StandardCharsets.UTF_8), engineLabel)
                    : null;
            if (merged != null && !stopRequested) {
                phase = "Publishing Full Interactive Report & Filmstrip";
                progressPercent = 92;
                notifyListeners();
                TestRunSummary unified = UnifiedHtmlReportGenerator.publishPolyglotReport(
                        projectRoot, engine, engineLabel, origin + "/playground", merged);
                expectedScenarios = unified.total();
                completedScenarios = unified.total();
                passedScenarios = unified.passed();
                failedScenarios = unified.failed();
                pendingScenarios = unified.pending();
                scalingTimeline.add("[" + formatElapsedStamp() + "] Live Browser Self-Test published: "
                        + unified.passed() + "/" + unified.total() + " passed.");
                appendLog("[AEGIS SELF-TEST] Full Interactive Report & Filmstrip published -> /reports/index.html");
                recordRunHistory(activeRequest);
                exitCode = unified.failed() == 0 && procExit == 0 ? 0 : 1;
            } else {
                appendLog("[AEGIS SELF-TEST] Playwright finished with exit " + procExit
                        + " but no JUnit XML was written.");
                exitCode = 1;
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            exitCode = 1;
            appendLog("[AEGIS SELF-TEST] Live Browser Check error: " + e.getMessage());
        } finally {
            runningWorkers.set(0);
            completeRun(stopRequested ? 130 : exitCode);
        }
    }

    private static String buildLiveBrowserSelfTestSpec(String origin) {
        String safeOrigin = origin.replace("'", "\\'");
        return """
                import * as fs from 'fs';
                import * as path from 'path';
                import { test, expect, Page } from '@playwright/test';

                const ORIGIN = '{{ORIGIN}}';
                const FS_DIR = path.resolve(process.cwd(), 'target/site/aegis-reports/filmstrip');

                async function snap(page: Page, slug: string, desc: string, res: string, frames: any[]) {
                  try {
                    fs.mkdirSync(FS_DIR, { recursive: true });
                    const n = frames.length + 1;
                    const fname = `${slug}_${String(n).padStart(2, '0')}.png`;
                    await page.screenshot({ path: path.join(FS_DIR, fname), fullPage: false });
                    frames.push({ index: n, stepDescription: desc, stepResult: res,
                      imageUrl: '/reports/filmstrip/' + fname });
                  } catch { /* non-fatal */ }
                }

                function saveStrip(id: string, sc: string, res: string, dur: number, frames: any[]) {
                  try {
                    if (!frames.length) return;
                    fs.mkdirSync(FS_DIR, { recursive: true });
                    const data = { id, scenarioName: sc,
                      featureName: 'Aegis Studio Live Browser Self-Test',
                      result: res, durationMs: dur, frames };
                    fs.writeFileSync(path.join(FS_DIR, id + '.json'), JSON.stringify(data, null, 2));
                  } catch { /* non-fatal */ }
                }

                test.describe('Aegis Studio Live Browser Self-Test', () => {
                  test('#1 Studio Login Gate renders cleanly in Firefox', async ({ page }) => {
                    const frames: any[] = [];
                    const t0 = Date.now();
                    let status = 'SUCCESS';
                    try {
                      await page.goto(ORIGIN + '/');
                      await expect(page.locator('#aegis-login-form')).toBeVisible();
                      await snap(page, 'selftest_01_login_gate',
                        'Given Aegis Studio opens in Headless Firefox', 'SUCCESS', frames);
                      await expect(page.locator('body')).toContainText('Aegis QA Studio');
                      await snap(page, 'selftest_01_login_gate',
                        'Then the Aegis QA Studio Sign-In Gate is visible', 'SUCCESS', frames);
                    } catch (e) {
                      status = 'FAILURE';
                      await snap(page, 'selftest_01_login_gate', 'Failure state', 'FAILURE', frames);
                      throw e;
                    } finally {
                      saveStrip('selftest_01_login_gate',
                        'Studio Login Gate renders cleanly in Firefox', status, Date.now() - t0, frames);
                    }
                  });

                  test('#2 Practice Store trainee sign-in and category filter', async ({ page }) => {
                    const frames: any[] = [];
                    const t0 = Date.now();
                    let status = 'SUCCESS';
                    try {
                      await page.goto(ORIGIN + '/playground');
                      await snap(page, 'selftest_02_store_login',
                        'Given Trainee opens Aegis Training Store', 'SUCCESS', frames);
                      await page.locator('#username').fill('trainee');
                      await page.locator('#password').fill('practice123');
                      await page.getByRole('button', { name: 'Sign In' }).click();
                      await expect(page.locator('#shop-card')).toBeVisible();
                      await snap(page, 'selftest_02_store_login',
                        'When Trainee signs in with valid credentials', 'SUCCESS', frames);
                      await page.locator('#category').selectOption('Books');
                      await expect(page.locator('#catalog-grid')).toContainText('QA Automation Handbook');
                      await snap(page, 'selftest_02_store_login',
                        'Then filtering Books displays QA Automation Handbook', 'SUCCESS', frames);
                    } catch (e) {
                      status = 'FAILURE';
                      await snap(page, 'selftest_02_store_login', 'Failure state', 'FAILURE', frames);
                      throw e;
                    } finally {
                      saveStrip('selftest_02_store_login',
                        'Practice Store trainee sign-in and category filter', status, Date.now() - t0, frames);
                    }
                  });

                  test('#3 Practice Store cart checkout confirmation', async ({ page }) => {
                    const frames: any[] = [];
                    const t0 = Date.now();
                    let status = 'SUCCESS';
                    try {
                      await page.goto(ORIGIN + '/playground');
                      await page.locator('#username').fill('trainee');
                      await page.locator('#password').fill('practice123');
                      await page.getByRole('button', { name: 'Sign In' }).click();
                      await page.getByRole('button', { name: /Add Aegis Mechanical Keyboard/i }).click();
                      await snap(page, 'selftest_03_checkout',
                        'When Trainee adds Aegis Mechanical Keyboard to cart', 'SUCCESS', frames);
                      await page.getByRole('button', { name: 'Checkout' }).click();
                      await expect(page.locator('#order-msg')).toContainText('Order Confirmed');
                      await snap(page, 'selftest_03_checkout',
                        'Then Checkout displays Order Confirmed receipt', 'SUCCESS', frames);
                    } catch (e) {
                      status = 'FAILURE';
                      await snap(page, 'selftest_03_checkout', 'Failure state', 'FAILURE', frames);
                      throw e;
                    } finally {
                      saveStrip('selftest_03_checkout',
                        'Practice Store cart checkout confirmation', status, Date.now() - t0, frames);
                    }
                  });
                });
                """.replace("{{ORIGIN}}", safeOrigin);
    }

    private synchronized RunStatus startPolyglotUnifiedRun(RunRequest request, String engine) {
        if (running) {
            throw new IllegalStateException("A test run is already in progress.");
        }
        String engineLabel = polyglotEngineLabel(engine);
        String specFile = request == null || request.specFile() == null ? "" : request.specFile().trim();
        String mode = normalizeMode(request == null ? "runtime-auto" : request.analystMode());
        slaSeconds = request != null && request.autoCloneAfterSeconds() > 0
                ? Math.max(5, request.autoCloneAfterSeconds())
                : RuntimeAutoscaler.DEFAULT_SLA_SECONDS;
        int hardwareLimit = RuntimeAutoscaler.effectiveHardMax(isRemoteBrowser(request));
        activeHardwareLimit = hardwareLimit;
        int requestedMax = request != null && request.maxAnalysts() > 0
                ? request.maxAnalysts()
                : RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS;
        int initialAnalysts = parseInitialAnalysts(mode, hardwareLimit);
        runtimeCloningEnabled = !"1".equals(mode) && !"single".equals(mode);
        maxAnalysts = runtimeCloningEnabled
                ? Math.min(hardwareLimit, Math.max(initialAnalysts, requestedMax))
                : 1;

        logBuffer.clear();
        workerStates.clear();
        workerThreads.clear();
        scalingTimeline.clear();
        cloneTimestamps.clear();
        activeProcesses.clear();
        activeQueue = null;
        activeClasspath = "";
        activePolyglotQueue = null;
        activePolyglotResults.clear();
        activePolyglotEngine = engine;
        activePolyglotLabel = engineLabel;
        runningWorkers.set(0);
        workerProcessFailures.set(0);

        stopRequested = false;
        running = true;
        lastExitCode = null;
        startedInstant = Instant.now();
        executionPhaseStart = null;
        lastCloneInstant = null;
        finishedInstant = null;
        startedAt = startedInstant.toString();
        finishedAt = "";
        activeRequest = request;
        phase = "Autonomous Test Analyst: Sharding " + engineLabel + " Batches";
        progressPercent = 8;
        expectedScenarios = estimatePolyglotTests(engine, specFile);
        completedScenarios = 0;
        passedScenarios = 0;
        failedScenarios = 0;
        pendingScenarios = 0;
        currentScenario = "Booting " + engineLabel + " Elastic Analysts...";
        queueTotal = 1;
        clonesSpawned = 0;
        parallelThreads = initialAnalysts * THREADS_PER_ANALYST_WORKER;
        estimatedRemainingSeconds = Math.max(4L, expectedScenarios / 2L);
        includedStages = List.of("ready_in_qa", "shipped");
        excludedStages = List.of("in_dev");

        String initReason = runtimeCloningEnabled
                ? "Elastic " + engineLabel + " started with " + initialAnalysts
                + " Analyst(s) (auto-clones up to " + maxAnalysts + " if run/ETA > " + slaSeconds + "s)."
                : "Fixed 1 Analyst running " + engineLabel + ".";
        scalingDecision = new ScalingDecision(
                mode, initialAnalysts, Math.min(100, expectedScenarios * 6), false, initReason);
        lastCommand = engineLabel + " (" + initialAnalysts + " -> max " + maxAnalysts + " Elastic Analysts)";
        scalingTimeline.add("[00:00] " + initReason);
        appendLog("[AEGIS] Unified Elastic Runner started: " + engineLabel + " -> " + activeBaseUrl);
        appendLog("[ELASTIC-RUNTIME] " + initReason);
        synthesizeRuntimeTestData(engineLabel, request == null ? "" : request.tags());
        notifyListeners();

        int startCount = initialAnalysts;
        Thread runnerThread = new Thread(
                () -> executePolyglotUnified(request, engine, engineLabel, specFile, startCount),
                "aegis-unified-" + engine);
        runnerThread.setDaemon(true);
        runnerThread.start();
        return status();
    }

    private void synthesizeRuntimeTestData(String engineLabel, String tags) {
        TestDataGraphService service = this.testDataGraphService;
        if (service == null) {
            return;
        }
        try {
            TestDataGraphService.DataGraphResponse graph = service.synthesizeForWorkspaceTests(
                    "Runtime Execution (" + engineLabel + ")", activeBaseUrl, tags);
            if (graph != null && graph.nodeCount() > 0) {
                String msg = "Auto-synthesized " + graph.datasetId() + " (" + graph.domain()
                        + ", " + graph.nodeCount() + " nodes, "
                        + graph.savedFixtures().size() + " fixture file(s))";
                scalingTimeline.add("[00:00] " + msg);
                appendLog("[SYNTHETIC-DATA] " + msg);
            }
        } catch (RuntimeException ignored) {
            // Non-fatal synthetic data preparation
        }
    }

    private void executePolyglotUnified(
            RunRequest request,
            String engine,
            String engineLabel,
            String specFile,
            int initialAnalysts) {
        int exitCode = 1;
        try {
            cleanPreviousRunArtifacts();
            if ("cypress-js".equals(engine)) {
                cleanCypressScreenshots();
            }
            Path reportsDir = projectRoot.resolve("target/universal-reports");
            Files.createDirectories(reportsDir);
            boolean autoSynthesize = specFile == null || specFile.isBlank();

            ImportedReportSummary merged;
            if (autoSynthesize) {
                String tagFilter = request == null ? "" : request.tags();
                boolean incPending = request != null && request.includePending();
                ShardedCompilationResult sharded = AutonomousFeatureCompiler.compileShardedBatches(
                        projectRoot, engine, tagFilter, incPending, activeBaseUrl);
                List<PolyglotBatch> batches = sharded.batches();
                expectedScenarios = Math.max(1, sharded.totalScenarios());
                queueTotal = Math.max(1, batches.size());
                activePolyglotQueue = new ConcurrentLinkedQueue<>(batches);
                scalingTimeline.add("[" + formatElapsedStamp() + "] " + sharded.summary());
                appendLog("[AEGIS ANALYST] " + sharded.summary());

                if (batches.isEmpty()) {
                    appendLog("[AEGIS ANALYST] No matching scenarios found for filter '" + tagFilter + "'.");
                    exitCode = 0;
                    return;
                }

                executionPhaseStart = Instant.now();
                phase = "Executing " + expectedScenarios + " " + engineLabel + " test(s) across Elastic Analysts";
                progressPercent = 15;
                int toSpawn = Math.min(Math.max(1, initialAnalysts), batches.size());
                for (int i = 1; i <= toSpawn; i++) {
                    spawnPolyglotWorker(i, false, "Initial " + engineLabel + " Analyst #" + i);
                }
                notifyListeners();

                boolean simSurge = request != null && request.simulateSurge();
                while (runningWorkers.get() > 0) {
                    Thread.sleep(1000L);
                    if (stopRequested) {
                        break;
                    }
                    evaluatePolyglotAutoscaling(simSurge);
                }
                for (Thread t : workerThreads) {
                    try {
                        t.join(5000L);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        break;
                    }
                }
                merged = mergePolyglotSummaries(engineLabel, activePolyglotResults);
                exitCode = (workerProcessFailures.get() > 0 || (merged != null && merged.failed() > 0)) ? 1 : 0;
            } else {
                WorkerState solo = new WorkerState(1, false, "");
                solo.status = "Active (" + engineLabel + ")";
                solo.currentTask = "Executing " + specFile;
                workerStates.add(solo);
                runningWorkers.set(1);
                executionPhaseStart = Instant.now();
                merged = runSingleManualPolyglotSpec(engine, engineLabel, specFile, reportsDir, solo);
                exitCode = merged != null && merged.failed() == 0 ? 0 : 1;
            }

            if (merged != null && !stopRequested) {
                phase = "Generating Unified Interactive & Executive Reports";
                progressPercent = 92;
                notifyListeners();

                TestRunSummary unified = UnifiedHtmlReportGenerator.publishPolyglotReport(
                        projectRoot, engine, engineLabel, activeBaseUrl, merged);
                expectedScenarios = unified.total();
                completedScenarios = unified.total();
                passedScenarios = unified.passed();
                failedScenarios = unified.failed();
                pendingScenarios = unified.pending();
                scalingTimeline.add("[" + formatElapsedStamp() + "] Published Unified Reports: "
                        + unified.passed() + "/" + unified.total() + " passed ("
                        + workerStates.size() + " Analyst(s), " + clonesSpawned + " clone(s))");
                appendLog("[AEGIS] Unified HTML Report & Executive Summary published -> /reports/index.html");
                recordRunHistory(activeRequest);
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            exitCode = 1;
            appendLog("[AEGIS] Unified runner error: " + e.getMessage());
        } finally {
            activePolyglotQueue = null;
            runningWorkers.set(0);
            completeRun(stopRequested ? 130 : exitCode);
        }
    }

    private synchronized void spawnPolyglotWorker(int analystNumber, boolean isClone, String reason) {
        String elapsedStamp = formatElapsedStamp();
        WorkerState state = new WorkerState(analystNumber, isClone, isClone ? elapsedStamp : "");
        state.status = isClone ? "Cloning (" + activePolyglotLabel + ")..." : "Active (" + activePolyglotLabel + ")";
        state.currentTask = "Joining shared " + activePolyglotLabel + " batch queue...";
        workerStates.add(state);
        if (isClone) {
            clonesSpawned++;
            lastCloneInstant = Instant.now();
            cloneTimestamps.add(elapsedStamp);
            scalingTimeline.add("[" + elapsedStamp + "] CLONED Analyst " + analystNumber
                    + " (" + activePolyglotLabel + ") — " + reason);
            appendLog("[ELASTIC-RUNTIME] >>> CLONING Analyst " + analystNumber
                    + " on " + activePolyglotLabel + "! Reason: " + reason);
        }
        parallelThreads = workerStates.size() * THREADS_PER_ANALYST_WORKER;
        scalingDecision = new ScalingDecision(
                scalingDecision == null ? "runtime-auto" : scalingDecision.mode(),
                workerStates.size(),
                Math.min(100, expectedScenarios * 6),
                clonesSpawned > 0,
                reason
        );
        runningWorkers.incrementAndGet();
        Thread t = new Thread(() -> runPolyglotWorkerLoop(state), "aegis-poly-analyst-" + analystNumber);
        t.setDaemon(true);
        workerThreads.add(t);
        t.start();
        notifyListeners();
    }

    private void runPolyglotWorkerLoop(WorkerState worker) {
        String prefix = "[A" + worker.number + "] ";
        try {
            while (!stopRequested) {
                PolyglotBatch batch = activePolyglotQueue == null ? null : activePolyglotQueue.poll();
                if (batch == null) {
                    break;
                }
                worker.status = "Running " + batch.batchId();
                worker.currentTask = batch.label();
                appendLog(prefix + "Claimed " + batch.label() + " on " + activePolyglotLabel);
                notifyListeners();

                ImportedReportSummary batchReport = executePolyglotBatch(batch, worker, prefix);
                if (batchReport != null) {
                    activePolyglotResults.add(batchReport);
                    if (batchReport.failed() > 0) {
                        workerProcessFailures.incrementAndGet();
                    }
                }
            }
            worker.status = stopRequested ? "Stopped" : "Completed";
            worker.currentTask = stopRequested ? "Stopped by user"
                    : "Completed " + worker.completed.get() + " test(s)";
        } catch (Exception e) {
            workerProcessFailures.incrementAndGet();
            worker.status = "Error";
            worker.currentTask = e.getMessage();
            appendLog(prefix + "Worker error: " + e.getMessage());
        } finally {
            runningWorkers.decrementAndGet();
            notifyListeners();
        }
    }

    private ImportedReportSummary executePolyglotBatch(
            PolyglotBatch batch, WorkerState worker, String prefix) throws Exception {
        String engine = batch.engine();
        if ("karate-api".equals(engine)) {
            ImportedReportSummary imported = KarateDslExecutor.executeFeatureFiles(
                    batch.generatedFiles(), batch.junitXmlPath(), line -> {
                        appendLog(prefix + line);
                        updatePolyglotLineProgress(line, worker);
                    });
            return imported;
        }

        List<String> cmd = buildPolyglotBatchCommand(batch);
        Files.deleteIfExists(batch.junitXmlPath());
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        pb.environment().remove("ELECTRON_RUN_AS_NODE");
        pb.environment().put("BASE_URL", activeBaseUrl);
        OsCommandResolver.enrichProcessEnvironment(pb.environment());
        Process proc = pb.start();
        activeProcesses.add(proc);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                appendLog(prefix + line);
                updatePolyglotLineProgress(line, worker);
            }
        }
        int ec = proc.waitFor();
        activeProcesses.remove(proc);

        ImportedReportSummary imported = null;
        if (Files.isRegularFile(batch.junitXmlPath())) {
            String xml = Files.readString(batch.junitXmlPath(), StandardCharsets.UTF_8);
            imported = UniversalReportImporter.parseJunitXml(xml, activePolyglotLabel);
        }
        if ("cypress-js".equals(engine)) {
            FilmstripService.ingestCypressScreenshotsFrom(
                    projectRoot,
                    batch.cypressShotsDir(),
                    batch.batchDir().resolve("filmstrip-labels.json"),
                    imported);
        }
        if (imported == null && ec != 0) {
            workerProcessFailures.incrementAndGet();
        }
        return imported;
    }

    private List<String> buildPolyglotBatchCommand(PolyglotBatch batch) {
        return switch (batch.engine()) {
            case "playwright-ts" -> {
                Path bin = OsCommandResolver.resolveNodeBin(projectRoot, "playwright");
                if (!OsCommandResolver.isRunnableFile(bin)) {
                    throw new IllegalStateException(
                            "Playwright runtime not installed yet. Click 'Setup All Engines' first.");
                }
                yield OsCommandResolver.buildCommand(
                        bin.toString(), List.of("test", "--config=" + batch.configOrSpecPath()));
            }
            case "cypress-js" -> {
                Path bin = OsCommandResolver.resolveNodeBin(projectRoot, "cypress");
                if (!OsCommandResolver.isRunnableFile(bin)) {
                    throw new IllegalStateException(
                            "Cypress runtime not installed yet. Click 'Setup All Engines' first.");
                }
                String relSpec = batch.configOrSpecPath().startsWith(projectRoot)
                        ? projectRoot.relativize(batch.configOrSpecPath()).toString().replace('\\', '/')
                        : batch.configOrSpecPath().toString();
                yield OsCommandResolver.buildCommand(bin.toString(), List.of(
                        "run", "--browser", "firefox",
                        "--spec", relSpec,
                        "--reporter", "junit",
                        "--reporter-options", "mochaFile=" + batch.junitXmlPath(),
                        "--config", "screenshotsFolder=" + batch.cypressShotsDir()
                ));
            }
            case "pytest-playwright" -> {
                List<String> cmd = new ArrayList<>(resolvePytestBaseCommand());
                cmd.addAll(List.of(
                        "-v", "--browser", "firefox",
                        "--junitxml=" + batch.junitXmlPath(),
                        batch.configOrSpecPath().toString()
                ));
                yield cmd;
            }
            default -> throw new IllegalArgumentException("Unsupported batch engine: " + batch.engine());
        };
    }

    private List<String> resolvePytestBaseCommand() {
        return OsCommandResolver.resolvePytestBaseCommand(projectRoot, false)
                .orElseThrow(() -> new IllegalStateException(
                        "Python Pytest runtime not installed yet. Click 'Setup All Engines' first."));
    }

    private synchronized void evaluatePolyglotAutoscaling(boolean simulateSurge) {
        if (executionPhaseStart == null || activePolyglotQueue == null) {
            return;
        }
        long elapsed = Math.max(0L, Duration.between(executionPhaseStart, Instant.now()).toSeconds());
        long sinceClone = lastCloneInstant == null
                ? RuntimeAutoscaler.CLONE_COOLDOWN_SECONDS
                : Math.max(0L, Duration.between(lastCloneInstant, Instant.now()).toSeconds());
        int activeWorkers = workerStates.size();
        int queued = activePolyglotQueue.size();
        estimatedRemainingSeconds = RuntimeAutoscaler.estimateRemainingSeconds(
                elapsed, completedScenarios, Math.max(1, expectedScenarios), Math.max(1, activeWorkers));
        if (!runtimeCloningEnabled || queued == 0 || activeWorkers >= maxAnalysts) {
            notifyListeners();
            return;
        }
        RuntimeMetrics metrics = buildPolyglotRuntimeMetrics(
                elapsed, sinceClone, activeWorkers, maxAnalysts,
                completedScenarios, Math.max(1, expectedScenarios),
                queued, slaSeconds, simulateSurge);
        Optional<CloneTrigger> decision = RuntimeAutoscaler.evaluate(metrics);
        if (decision.isPresent()) {
            spawnPolyglotWorker(decision.get().newAnalystNumber(), true, decision.get().reason());
        } else {
            notifyListeners();
        }
    }

    static RuntimeMetrics buildPolyglotRuntimeMetrics(
            long elapsedSeconds,
            long secondsSinceLastClone,
            int activeAnalysts,
            int maxAnalysts,
            int completedScenarios,
            int totalScenarios,
            int remainingQueueBatches,
            int slaSeconds,
            boolean simulateSurge) {
        return new RuntimeMetrics(
                elapsedSeconds,
                secondsSinceLastClone,
                activeAnalysts,
                maxAnalysts,
                completedScenarios,
                totalScenarios,
                remainingQueueBatches,
                slaSeconds,
                simulateSurge
        );
    }

    private ImportedReportSummary runSingleManualPolyglotSpec(
            String engine, String engineLabel, String specFile, Path reportsDir, WorkerState worker) throws Exception {
        if ("karate-api".equals(engine)) {
            List<Path> files = resolveFeatureFiles(projectRoot.resolve("src/test/resources/karate"), specFile);
            Path junitOut = reportsDir.resolve("karate-junit.xml");
            return KarateDslExecutor.executeFeatureFiles(files, junitOut, line -> {
                appendLog(line);
                updatePolyglotLineProgress(line, worker);
            });
        }
        List<String> cmd = buildPolyglotCommand(engine, specFile, reportsDir, null);
        Path junitPath = reportsDir.resolve(polyglotJunitFilename(engine));
        Files.deleteIfExists(junitPath);
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        pb.environment().remove("ELECTRON_RUN_AS_NODE");
        pb.environment().put("BASE_URL", activeBaseUrl);
        Process proc = pb.start();
        activeProcesses.add(proc);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                appendLog(line);
                updatePolyglotLineProgress(line, worker);
            }
        }
        proc.waitFor();
        activeProcesses.remove(proc);
        worker.status = "Completed";
        if (Files.isRegularFile(junitPath)) {
            return UniversalReportImporter.parseJunitXml(
                    Files.readString(junitPath, StandardCharsets.UTF_8), engineLabel);
        }
        return null;
    }

    private static ImportedReportSummary mergePolyglotSummaries(
            String engineLabel, List<ImportedReportSummary> parts) {
        if (parts == null || parts.isEmpty()) {
            return null;
        }
        List<ImportedTestCase> allCases = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        double duration = 0.0;
        for (ImportedReportSummary p : parts) {
            if (p == null) {
                continue;
            }
            passed += p.passed();
            failed += p.failed();
            skipped += p.skipped();
            duration += p.totalDurationSeconds();
            if (p.cases() != null) {
                allCases.addAll(p.cases());
            }
        }
        int total = passed + failed + skipped;
        int pct = total > 0 ? (int) Math.round((passed * 100.0) / total) : 0;
        return new ImportedReportSummary(
                Instant.now().toString(),
                "Aegis Elastic Batch",
                engineLabel,
                total,
                passed,
                failed,
                skipped,
                pct,
                duration,
                passed + "/" + total + " passed (" + pct + "%)",
                allCases
        );
    }

    private List<String> buildPolyglotCommand(
            String engine, String specFile, Path reportsDir, CompilationResult compiled) {
        String safeSpec = specFile == null ? "" : specFile.trim().replaceAll(".*[/\\\\]", "");
        boolean useCompiled = compiled != null && !compiled.generatedFiles().isEmpty();
        return switch (engine) {
            case "playwright-ts" -> {
                Path bin = OsCommandResolver.resolveNodeBin(projectRoot, "playwright");
                if (!OsCommandResolver.isRunnableFile(bin)) {
                    throw new IllegalStateException(
                            "Playwright runtime not installed yet. Click 'Setup All Engines' first.");
                }
                if (useCompiled) {
                    yield OsCommandResolver.buildCommand(bin.toString(), List.of(
                            "test", "--config=target/aegis-generated/playwright.generated.config.ts"));
                }
                List<String> args = new ArrayList<>(List.of("test"));
                if (!safeSpec.isBlank()) {
                    args.add("playwright-tests/" + safeSpec);
                }
                yield OsCommandResolver.buildCommand(bin.toString(), args);
            }
            case "cypress-js" -> {
                Path bin = OsCommandResolver.resolveNodeBin(projectRoot, "cypress");
                if (!OsCommandResolver.isRunnableFile(bin)) {
                    throw new IllegalStateException(
                            "Cypress runtime not installed yet. Click 'Setup All Engines' first.");
                }
                List<String> args = new ArrayList<>(List.of("run", "--browser", "firefox"));
                if (useCompiled) {
                    args.add("--spec");
                    args.add("target/aegis-generated/cypress-js/aegis_compiled.cy.js");
                } else if (!safeSpec.isBlank()) {
                    args.add("--spec");
                    args.add("cypress/e2e/" + safeSpec);
                }
                yield OsCommandResolver.buildCommand(bin.toString(), args);
            }
            case "pytest-playwright" -> {
                Path junitOut = reportsDir.resolve("pytest-junit.xml");
                List<String> cmd = new ArrayList<>(resolvePytestBaseCommand());
                cmd.addAll(List.of("-v", "--browser", "firefox", "--junitxml=" + junitOut));
                if (useCompiled) {
                    cmd.add("target/aegis-generated/pytest-playwright/test_aegis_compiled.py");
                } else {
                    cmd.add(safeSpec.isBlank() ? "pytest-tests" : "pytest-tests/" + safeSpec);
                }
                yield cmd;
            }
            default -> throw new IllegalArgumentException("Unsupported engine: " + engine);
        };
    }

    private synchronized void updatePolyglotLineProgress(String rawLine, WorkerState worker) {
        String line = rawLine.trim();
        boolean sawPass = line.startsWith("✓") || line.contains("✔ PASS") || line.contains(" PASSED");
        boolean sawFail = line.startsWith("✘") || line.startsWith("×")
                || line.contains("✖ FAIL") || line.contains(" FAILED");
        if (sawPass) {
            passedScenarios++;
            completedScenarios++;
            worker.completed.incrementAndGet();
            currentScenario = line.length() > 90 ? line.substring(0, 87) + "..." : line;
            worker.currentTask = currentScenario;
            int denom = Math.max(expectedScenarios, completedScenarios);
            progressPercent = Math.min(88, 12 + (int) Math.round((completedScenarios * 76.0) / Math.max(1, denom)));
            notifyListeners();
        } else if (sawFail) {
            failedScenarios++;
            completedScenarios++;
            worker.completed.incrementAndGet();
            currentScenario = line.length() > 90 ? line.substring(0, 87) + "..." : line;
            worker.currentTask = currentScenario;
            int denom = Math.max(expectedScenarios, completedScenarios);
            progressPercent = Math.min(88, 12 + (int) Math.round((completedScenarios * 76.0) / Math.max(1, denom)));
            notifyListeners();
        }
    }

    private int estimatePolyglotTests(String engine, String specFile) {
        if ("playwright-ts".equals(engine)) {
            return specFile == null || specFile.isBlank() ? 30 : 5;
        }
        if ("karate-api".equals(engine)) {
            return 2;
        }
        return 4;
    }

    private static List<Path> resolveFeatureFiles(Path dir, String specFile) throws IOException {
        if (specFile != null && !specFile.isBlank()) {
            Path single = dir.resolve(specFile.replaceAll(".*[/\\\\]", "")).normalize();
            if (single.startsWith(dir) && Files.isRegularFile(single)) {
                return List.of(single);
            }
        }
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.list(dir)) {
            return walk.filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".feature"))
                    .sorted()
                    .toList();
        }
    }

    private static String normalizeEngine(String raw) {
        if (raw == null || raw.isBlank()) {
            return "java-bdd";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "playwright-ts", "playwright" -> "playwright-ts";
            case "cypress-js", "cypress" -> "cypress-js";
            case "pytest-playwright", "pytest", "python" -> "pytest-playwright";
            case "karate-api", "karate" -> "karate-api";
            default -> "java-bdd";
        };
    }

    private static String polyglotEngineLabel(String engine) {
        return switch (engine) {
            case "playwright-ts" -> "TypeScript • Playwright";
            case "cypress-js" -> "JavaScript • Cypress";
            case "pytest-playwright" -> "Python • Pytest + Playwright";
            case "karate-api" -> "Karate DSL • API";
            default -> "Java • BDD";
        };
    }

    private static String polyglotJunitFilename(String engine) {
        return switch (engine) {
            case "playwright-ts" -> "playwright-junit.xml";
            case "cypress-js" -> "cypress-junit.xml";
            case "pytest-playwright" -> "pytest-junit.xml";
            default -> "karate-junit.xml";
        };
    }

    public synchronized RunStatus startRerunFailed(RunRequest request) {
        TestRunSummary latest = scanner.scanTestOutcomes();
        List<String> failedNames = new ArrayList<>();
        for (OutcomeSummary outcome : latest.outcomes()) {
            if ("FAILURE".equalsIgnoreCase(outcome.result())
                    || "ERROR".equalsIgnoreCase(outcome.result())
                    || "COMPROMISED".equalsIgnoreCase(outcome.result())) {
                failedNames.add(outcome.name());
            }
        }
        if (failedNames.isEmpty()) {
            failedNames.addAll(historyStore.computeInsights().latestFailedScenarios());
        }
        if (failedNames.isEmpty()) {
            throw new IllegalStateException("No failed scenarios found from the latest run to re-run.");
        }

        List<WorkBatch> allBatches = scanner.buildExecutionQueue("", true);
        List<WorkBatch> failedBatches = new ArrayList<>();
        for (WorkBatch batch : allBatches) {
            String lowerLabel = batch.label().toLowerCase(Locale.ROOT);
            boolean matches = failedNames.stream()
                    .anyMatch(f -> lowerLabel.contains(f.toLowerCase(Locale.ROOT)));
            if (matches) {
                failedBatches.add(batch);
            }
        }
        if (failedBatches.isEmpty()) {
            throw new IllegalStateException("Could not match failed scenario names back to feature lines.");
        }
        return startWithBatches(
                request, failedBatches, "Re-run Failed Only (" + failedBatches.size() + " batch(es))", true);
    }

    public synchronized RunStatus startRerunScenarios(
            RunRequest request,
            List<String> scenarioNames,
            String customLabel) {
        List<String> targets = new ArrayList<>();
        if (scenarioNames != null) {
            for (String s : scenarioNames) {
                if (s != null && !s.isBlank()) {
                    targets.add(s.trim());
                }
            }
        }
        if (targets.isEmpty()) {
            for (RunHistoryStore.FlakyScenario f : historyStore.computeInsights().flakyScenarios()) {
                if (f != null && f.scenarioName() != null && !f.scenarioName().isBlank()) {
                    targets.add(f.scenarioName());
                }
            }
        }
        if (targets.isEmpty()) {
            throw new IllegalStateException("No matching flaky or selected scenarios found to re-run.");
        }
        List<WorkBatch> allBatches = scanner.buildExecutionQueue("", true);
        List<WorkBatch> matched = new ArrayList<>();
        for (WorkBatch batch : allBatches) {
            String batchNorm = UnifiedHtmlReportGenerator.normalizeName(batch.label());
            boolean hit = targets.stream().anyMatch(t -> {
                String tNorm = UnifiedHtmlReportGenerator.normalizeName(t);
                return !tNorm.isBlank() && UnifiedHtmlReportGenerator.namesMatch(batchNorm, tNorm);
            });
            if (hit) {
                matched.add(batch);
            }
        }
        if (matched.isEmpty()) {
            throw new IllegalStateException(
                    "Could not match selected scenario(s) back to executable feature lines.");
        }
        String label = (customLabel == null || customLabel.isBlank())
                ? "Targeted Flaky Re-run (" + matched.size() + " batch(es))"
                : customLabel;
        return startWithBatches(request, matched, label, true);
    }

    private synchronized RunStatus startWithBatches(
            RunRequest request,
            List<WorkBatch> batches,
            String customLabel) {
        return startWithBatches(request, batches, customLabel, false);
    }

    private synchronized RunStatus startWithBatches(
            RunRequest request,
            List<WorkBatch> batches,
            String customLabel,
            boolean isTargetedRerun) {
        if (running) {
            throw new IllegalStateException("A test run is already in progress.");
        }
        validateRequest(request);
        this.targetedRerun = isTargetedRerun;
        this.preRerunSummary = isTargetedRerun ? readPublishedRunSummary() : null;

        expectedScenarios = batches.stream().mapToInt(WorkBatch::scenarioCount).sum();
        queueTotal = batches.size();

        String mode = normalizeMode(request == null ? "runtime-auto" : request.analystMode());
        slaSeconds = request != null && request.autoCloneAfterSeconds() > 0
                ? Math.max(5, request.autoCloneAfterSeconds())
                : RuntimeAutoscaler.DEFAULT_SLA_SECONDS;
        int hardwareLimit = RuntimeAutoscaler.effectiveHardMax(isRemoteBrowser(request));
        activeHardwareLimit = hardwareLimit;
        int requestedMax = request != null && request.maxAnalysts() > 0
                ? request.maxAnalysts()
                : RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS;

        int initialAnalysts = parseInitialAnalysts(mode, hardwareLimit);
        runtimeCloningEnabled = !"1".equals(mode) && !"single".equals(mode);
        maxAnalysts = runtimeCloningEnabled
                ? Math.min(hardwareLimit, Math.max(initialAnalysts, requestedMax))
                : 1;

        logBuffer.clear();
        workerStates.clear();
        workerThreads.clear();
        scalingTimeline.clear();
        cloneTimestamps.clear();
        activeProcesses.clear();
        runningWorkers.set(0);
        workerProcessFailures.set(0);

        stopRequested = false;
        running = true;
        lastExitCode = null;
        startedInstant = Instant.now();
        executionPhaseStart = null;
        lastCloneInstant = null;
        finishedInstant = null;
        startedAt = startedInstant.toString();
        finishedAt = "";
        phase = "Checkstyle, Compile & Unit Tests";
        progressPercent = 5;
        completedScenarios = 0;
        passedScenarios = 0;
        failedScenarios = 0;
        pendingScenarios = 0;
        currentScenario = "";
        clonesSpawned = 0;
        parallelThreads = initialAnalysts * THREADS_PER_ANALYST_WORKER;
        estimatedRemainingSeconds = RuntimeAutoscaler.estimateRemainingSeconds(
                0L, 0, Math.max(1, expectedScenarios), initialAnalysts);
        activeRequest = request;
        activeClasspath = "";
        activeQueue = new ConcurrentLinkedQueue<>(batches);
        computeStageScope(request);

        String initReason = runtimeCloningEnabled
                ? "Started with " + initialAnalysts + " full-stack Analyst(s) (auto-clones up to "
                + maxAnalysts + " if run/ETA > " + slaSeconds + "s)."
                : "Fixed 1 full-stack Analyst mode (runtime cloning disabled).";
        scalingDecision = new ScalingDecision(
                mode,
                initialAnalysts,
                Math.min(100, expectedScenarios * 6),
                false,
                initReason
        );
        scalingTimeline.add("00:00 — " + initReason);
        lastCommand = (customLabel == null || customLabel.isBlank()
                ? "Elastic Runtime Orchestrator"
                : customLabel)
                + " (" + batches.size() + " queued batches, "
                + expectedScenarios + " scenarios, SLA " + slaSeconds + "s, max " + maxAnalysts + " analysts)";

        appendLog("[ELASTIC-RUNTIME] " + initReason);
        appendLog("[ELASTIC-RUNTIME] Queued " + batches.size() + " batch(es) covering "
                + expectedScenarios + " executable scenario(s).");
        synthesizeRuntimeTestData("Java • BDD", request == null ? "" : request.tags());

        int startCount = initialAnalysts;
        Thread orchestratorThread = new Thread(
                () -> orchestrateRun(request, startCount),
                "elastic-orchestrator"
        );
        orchestratorThread.setDaemon(true);
        orchestratorThread.start();
        notifyListeners();
        return status();
    }

    public synchronized RunStatus cloneAnalystNow() {
        if (!running) {
            throw new IllegalStateException("No active test run to clone an analyst into.");
        }
        if (workerStates.size() >= activeHardwareLimit) {
            throw new IllegalStateException(
                    "Hardware safety limit reached (" + activeHardwareLimit + " analysts on this host).");
        }
        if (activePolyglotQueue != null) {
            if (activePolyglotQueue.isEmpty()) {
                throw new IllegalStateException(
                        "Queue is already empty — remaining " + activePolyglotLabel + " tests are finishing up.");
            }
            int nextNumber = workerStates.size() + 1;
            maxAnalysts = Math.max(maxAnalysts, nextNumber);
            spawnPolyglotWorker(
                    nextNumber,
                    true,
                    "User clicked '+ Clone Analyst Now' mid-run — cloning Analyst "
                            + nextNumber + " on " + activePolyglotLabel
                            + " for remaining " + activePolyglotQueue.size() + " batch(es)!"
            );
            return status();
        }
        if (activeClasspath.isBlank() || activeQueue == null) {
            throw new IllegalStateException("Wait until compile completes and execution queue starts.");
        }
        if (activeQueue.isEmpty()) {
            throw new IllegalStateException("Queue is already empty — remaining scenarios are finishing up.");
        }

        int nextNumber = workerStates.size() + 1;
        maxAnalysts = Math.max(maxAnalysts, nextNumber);
        spawnAnalystWorker(
                nextNumber,
                true,
                "User clicked '+ Clone Analyst Now' mid-run — cloning Analyst "
                        + nextNumber + " to accelerate remaining " + activeQueue.size() + " batch(es)!"
        );
        return status();
    }

    public synchronized RunStatus stopRun() {
        stopRequested = true;
        if (running) {
            appendLog("[ELASTIC-RUNTIME] Stopping all active analyst clones...");
            phase = "Stopping";
            if (activeQueue != null) {
                activeQueue.clear();
            }
            if (activePolyglotQueue != null) {
                activePolyglotQueue.clear();
            }
            for (Process proc : activeProcesses) {
                destroyProcessTree(proc);
            }
        }
        return status();
    }

    private static void destroyProcessTree(Process proc) {
        if (proc == null) {
            return;
        }
        try {
            proc.descendants().forEach(ProcessHandle::destroy);
            proc.destroy();
            if (proc.isAlive() && !proc.waitFor(2, TimeUnit.SECONDS)) {
                proc.descendants().forEach(ProcessHandle::destroyForcibly);
                proc.destroyForcibly();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            proc.descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
        } catch (RuntimeException ignored) {
            // Best-effort cleanup
        }
    }

    public synchronized RunStatus status() {
        long elapsed = 0L;
        if (startedInstant != null) {
            Instant end = running || finishedInstant == null ? Instant.now() : finishedInstant;
            elapsed = Math.max(0L, Duration.between(startedInstant, end).toSeconds());
        }
        int remainingBatches = activePolyglotQueue != null
                ? activePolyglotQueue.size()
                : (activeQueue == null ? 0 : activeQueue.size());
        List<AnalystLane> lanes = new ArrayList<>();
        for (WorkerState w : workerStates) {
            lanes.add(w.toLane());
        }
        boolean queueReady = activePolyglotQueue != null || !activeClasspath.isBlank();
        boolean canClone = running
                && queueReady
                && remainingBatches > 0
                && workerStates.size() < activeHardwareLimit;

        return new RunStatus(
                running,
                lastExitCode,
                lastCommand,
                startedAt,
                finishedAt,
                elapsed,
                phase,
                progressPercent,
                expectedScenarios,
                completedScenarios,
                passedScenarios,
                failedScenarios,
                pendingScenarios,
                currentScenario,
                includedStages,
                excludedStages,
                scalingDecision,
                parallelThreads,
                queueTotal,
                remainingBatches,
                estimatedRemainingSeconds,
                workerStates.size(),
                maxAnalysts,
                clonesSpawned,
                canClone,
                List.copyOf(scalingTimeline),
                lanes,
                new ArrayList<>(logBuffer)
        );
    }

    private void orchestrateRun(RunRequest request, int initialAnalysts) {
        try {
            cleanPreviousRunArtifacts(targetedRerun);

            // Phase 1: Checkstyle, Compile & Export Test Classpath (without deleting target/classes)
            appendLog("[PREP] Compiling test sources & preparing runtime classpath...");
            notifyListeners(true);
            String mvnExec = resolveMavenExecutable();
            Path cpFile = projectRoot.resolve("target/test-classpath.txt");
            Path pomFile = projectRoot.resolve("pom.xml");
            boolean cpFresh = Files.isRegularFile(cpFile)
                    && Files.size(cpFile) > 0
                    && (!Files.isRegularFile(pomFile)
                            || Files.getLastModifiedTime(cpFile).compareTo(Files.getLastModifiedTime(pomFile)) >= 0);

            List<String> prepCmd = cpFresh
                    ? List.of(mvnExec, "--batch-mode", "-o", "test-compile")
                    : List.of(
                            mvnExec,
                            "--batch-mode",
                            "test-compile",
                            "dependency:build-classpath",
                            "-Dmdep.outputFile=target/test-classpath.txt",
                            "-DincludeScope=test"
                    );
            int prepCode = runSimpleProcess(prepCmd, "[PREP]");
            if (!stopRequested && prepCode != 0 && cpFresh) {
                appendLog("[PREP] Offline quick-compile failed — retrying full Maven compile & classpath export...");
                notifyListeners(true);
                prepCmd = List.of(
                        mvnExec,
                        "--batch-mode",
                        "test-compile",
                        "dependency:build-classpath",
                        "-Dmdep.outputFile=target/test-classpath.txt",
                        "-DincludeScope=test"
                );
                prepCode = runSimpleProcess(prepCmd, "[PREP]");
            }
            if (stopRequested || prepCode != 0) {
                completeRun(stopRequested ? -1 : prepCode);
                return;
            }

            if (!Files.isRegularFile(cpFile)) {
                appendLog("[ELASTIC-RUNTIME] Could not read target/test-classpath.txt");
                completeRun(-1);
                return;
            }
            String depsCp = Files.readString(cpFile, StandardCharsets.UTF_8).trim();
            String sep = File.pathSeparator;
            activeClasspath = projectRoot.resolve("target/test-classes") + sep
                    + projectRoot.resolve("target/classes") + sep + depsCp;

            if (activeQueue.isEmpty()) {
                appendLog("[ELASTIC-RUNTIME] No scenarios matched the selected tag filter.");
                completeRun(0);
                return;
            }

            // Phase 2: Start Base Analyst(s) & Runtime Autoscaler Watchdog
            synchronized (this) {
                executionPhaseStart = Instant.now();
                lastCloneInstant = null;
                phase = "Running Live Queue (" + initialAnalysts + " Analyst"
                        + (initialAnalysts > 1 ? "s" : "") + ")";
                progressPercent = 28;
            }
            notifyListeners(true);

            for (int i = 1; i <= initialAnalysts; i++) {
                spawnAnalystWorker(i, false, "Initial full-stack analyst started");
            }

            Thread watchdog = new Thread(() -> monitorAndAutoscale(request), "runtime-autoscaler");
            watchdog.setDaemon(true);
            watchdog.start();

            // Wait for all dynamically spawned worker threads to finish
            waitForAllWorkers();
            watchdog.interrupt();

            if (stopRequested) {
                completeRun(-1);
                return;
            }

            // Phase 3: Merge per-worker healing telemetry + Publish Unified Aegis Reports
            mergeWorkerHealingReports();

            synchronized (this) {
                phase = "Generating Unified Aegis Interactive & Executive Reports";
                progressPercent = 90;
                estimatedRemainingSeconds = 0L;
            }
            notifyListeners();

            Path junitDir = projectRoot.resolve("target/universal-reports");
            List<ImportedReportSummary> javaBatchReports = new ArrayList<>();
            if (Files.isDirectory(junitDir)) {
                try (var stream = Files.list(junitDir)) {
                    for (Path xml : stream.filter(p -> p.getFileName().toString().startsWith("java-bdd-")
                            && p.getFileName().toString().endsWith(".xml")).toList()) {
                        javaBatchReports.add(UniversalReportImporter.parseJunitXml(
                                Files.readString(xml, StandardCharsets.UTF_8), "Java • BDD"));
                    }
                }
            }
            TestRunSummary executedThisRun;
            FailureEvidenceStore evStore = new FailureEvidenceStore(projectRoot);
            if (!javaBatchReports.isEmpty()) {
                ImportedReportSummary mergedJava = mergePolyglotSummaries("Java • BDD", javaBatchReports);
                if (!stopRequested && !targetedRerun
                        && (request == null || request.effectiveRetryShippedFlakes())
                        && mergedJava != null && mergedJava.failed() > 0) {
                    mergedJava = retryFailedShippedScenariosOnce(request, mergedJava, junitDir, evStore);
                }
                executedThisRun = UnifiedHtmlReportGenerator.publishPolyglotReport(
                        projectRoot, "java-bdd", "Java • BDD", activeBaseUrl, mergedJava);
            } else {
                TestRunSummary javaRaw = scanner.scanTestOutcomes();
                List<FilmstripService.ScenarioFilmstrip> javaStrips =
                        new FilmstripService(projectRoot).scanFilmstrips();
                executedThisRun = UnifiedHtmlReportGenerator.publishJavaBddReport(
                        projectRoot, activeBaseUrl, javaRaw, javaStrips);
            }
            if (executedThisRun != null && executedThisRun.total() > 0) {
                expectedScenarios = executedThisRun.total();
                completedScenarios = executedThisRun.total();
                passedScenarios = executedThisRun.passed();
                failedScenarios = executedThisRun.failed() + executedThisRun.broken();
                pendingScenarios = executedThisRun.pending();
            }
            TestRunSummary activeTriageSummary = updateActiveTriageQueue(executedThisRun, targetedRerun, evStore);
            if (targetedRerun && executedThisRun != null) {
                int remainingFails = activeTriageSummary == null
                        ? (executedThisRun.failed() + executedThisRun.broken())
                        : (activeTriageSummary.failed() + activeTriageSummary.broken());
                scalingTimeline.add("[" + formatElapsedStamp() + "] Targeted re-run complete: "
                        + executedThisRun.passed() + "/" + executedThisRun.total()
                        + " passed (" + remainingFails + " active failure(s) left in Triage)");
            } else if (executedThisRun != null) {
                scalingTimeline.add("[" + formatElapsedStamp() + "] Published Unified Aegis Reports: "
                        + executedThisRun.passed() + "/" + executedThisRun.total() + " passed ("
                        + workerStates.size() + " Analyst(s), " + clonesSpawned + " clone(s))");
            }
            appendLog("[AEGIS] Unified Interactive Report & Executive Summary published -> /reports/index.html");

            int finalCode = (failedScenarios == 0 && workerProcessFailures.get() == 0) ? 0 : 1;
            recordRunHistory(request, executedThisRun);
            completeRun(finalCode);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            appendLog("[ELASTIC-RUNTIME] Orchestration error: " + e.getMessage());
            completeRun(-1);
        }
    }

    private ImportedReportSummary retryFailedShippedScenariosOnce(
            RunRequest request,
            ImportedReportSummary initialSummary,
            Path junitDir,
            FailureEvidenceStore evStore) {
        if (initialSummary == null || initialSummary.cases() == null || activeClasspath.isBlank()) {
            return initialSummary;
        }
        List<String> failedNames = new ArrayList<>();
        for (ImportedTestCase tc : initialSummary.cases()) {
            if (tc != null && "FAILED".equalsIgnoreCase(tc.status())) {
                failedNames.add(tc.name());
            }
        }
        List<String> shippedTargets = scanner.findShippedScenarioTargets(failedNames);
        if (shippedTargets.isEmpty()) {
            return initialSummary;
        }
        synchronized (this) {
            phase = "Flake Guard: Retrying " + shippedTargets.size()
                    + " failed Shipped Regression scenario(s) once...";
            progressPercent = 84;
        }
        notifyListeners(true);
        appendLog("[FLAKE-GUARD] Retrying " + shippedTargets.size()
                + " failed Shipped Regression scenario(s) once to distinguish real regression vs. transient flake...");
        scalingTimeline.add("[" + formatElapsedStamp() + "] Flake Guard retrying "
                + shippedTargets.size() + " failed Shipped Regression test(s) once");

        WorkBatch retryBatch = new WorkBatch(
                "RETRY-SHIPPED",
                "Flake Guard Retry (" + shippedTargets.size() + " Shipped)",
                shippedTargets,
                shippedTargets.size()
        );
        RunRequest retryReq = new RunRequest(
                request == null ? "firefox" : request.browser(),
                "",
                request == null ? "heuristic-first" : request.healingStrategy(),
                request == null || request.headless(),
                false,
                request != null && request.strictFeatures(),
                "1", false, 30, 1,
                request == null ? "desktop" : request.viewport(),
                "", "java-bdd", "", Boolean.FALSE
        );
        Path retryHealPath = projectRoot.resolve("target/healing-report-retry-shipped.json");
        Path retryXml = junitDir.resolve("java-bdd-retry-shipped.xml");
        try {
            Files.deleteIfExists(retryXml);
            List<String> cmd = buildWorkerJvmCommand(retryReq, activeClasspath, retryBatch, retryHealPath);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            OsCommandResolver.enrichProcessEnvironment(pb.environment());
            Process proc = pb.start();
            activeProcesses.add(proc);
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    appendLog("[FLAKE-GUARD] " + line);
                }
            }
            proc.waitFor();
            activeProcesses.remove(proc);

            if (!Files.isRegularFile(retryXml)) {
                return initialSummary;
            }
            ImportedReportSummary retryReport = UniversalReportImporter.parseJunitXml(
                    Files.readString(retryXml, StandardCharsets.UTF_8), "Java • BDD");
            List<String> passedOnRetry = new ArrayList<>();
            ImportedReportSummary reconciled = reconcileShippedRetryOutcomes(
                    initialSummary, retryReport, passedOnRetry);

            if (!passedOnRetry.isEmpty()) {
                // Record the initial FAILURE flip in RunHistoryStore so Flaky Radar tracks the flip
                Map<String, String> flipMap = new LinkedHashMap<>();
                for (String name : passedOnRetry) {
                    flipMap.put(name, "FAILURE");
                    if (evStore != null) {
                        evStore.deleteForScenario(name);
                    }
                    appendLog("[FLAKE-GUARD] PASSED ON RETRY (marked FLAKY on Stability Radar): " + name);
                }
                historyStore.recordRun(RunHistoryStore.createEntry(
                        request == null ? "firefox" : request.browser(),
                        "flake-guard-initial-attempt",
                        passedOnRetry.size(), 0, passedOnRetry.size(), 0, 1L,
                        1, 0, 0, passedOnRetry, flipMap));
                scalingTimeline.add("[" + formatElapsedStamp() + "] Flake Guard: "
                        + passedOnRetry.size() + " passed on retry (flagged FLAKY on Radar)");
            }
            int confirmed = reconciled.failed();
            if (confirmed > 0) {
                appendLog("[FLAKE-GUARD] CONFIRMED REGRESSION: " + confirmed
                        + " scenario(s) failed twice in a row (NO-GO).");
            }
            return reconciled;
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            appendLog("[FLAKE-GUARD] Retry error: " + ex.getMessage());
            return initialSummary;
        }
    }

    static ImportedReportSummary reconcileShippedRetryOutcomes(
            ImportedReportSummary initialSummary,
            ImportedReportSummary retrySummary,
            List<String> passedOnRetryOut) {
        if (initialSummary == null || retrySummary == null
                || initialSummary.cases() == null || retrySummary.cases() == null) {
            return initialSummary;
        }
        Map<String, ImportedTestCase> retryByNorm = new LinkedHashMap<>();
        for (ImportedTestCase rtc : retrySummary.cases()) {
            if (rtc != null && rtc.name() != null) {
                retryByNorm.put(UnifiedHtmlReportGenerator.normalizeName(rtc.name()), rtc);
            }
        }
        List<ImportedTestCase> updated = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int skipped = 0;
        double duration = 0.0;
        for (ImportedTestCase tc : initialSummary.cases()) {
            if (tc == null) {
                continue;
            }
            ImportedTestCase next = tc;
            if ("FAILED".equalsIgnoreCase(tc.status())) {
                String norm = UnifiedHtmlReportGenerator.normalizeName(tc.name());
                ImportedTestCase retried = retryByNorm.get(norm);
                if (retried == null) {
                    for (Map.Entry<String, ImportedTestCase> e : retryByNorm.entrySet()) {
                        if (UnifiedHtmlReportGenerator.namesMatch(norm, e.getKey())) {
                            retried = e.getValue();
                            break;
                        }
                    }
                }
                if (retried != null) {
                    if ("PASSED".equalsIgnoreCase(retried.status())) {
                        next = new ImportedTestCase(
                                tc.suite(),
                                tc.name(),
                                "PASSED",
                                tc.durationSeconds() + retried.durationSeconds(),
                                "[FLAKY — Passed on Retry 1/1]"
                        );
                        if (passedOnRetryOut != null) {
                            passedOnRetryOut.add(tc.name());
                        }
                    } else {
                        String msg = (retried.failureMessage() == null || retried.failureMessage().isBlank())
                                ? tc.failureMessage() : retried.failureMessage();
                        next = new ImportedTestCase(
                                tc.suite(),
                                tc.name(),
                                "FAILED",
                                tc.durationSeconds() + retried.durationSeconds(),
                                "[Confirmed Regression — Failed 2/2] " + (msg == null ? "" : msg)
                        );
                    }
                }
            }
            updated.add(next);
            duration += next.durationSeconds();
            if ("PASSED".equalsIgnoreCase(next.status())) {
                passed++;
            } else if ("FAILED".equalsIgnoreCase(next.status())) {
                failed++;
            } else {
                skipped++;
            }
        }
        int total = passed + failed + skipped;
        int pct = total > 0 ? (int) Math.round((passed * 100.0) / total) : 0;
        return new ImportedReportSummary(
                initialSummary.importedAt(),
                initialSummary.detectedFormat(),
                initialSummary.sourceLabel(),
                total,
                passed,
                failed,
                skipped,
                pct,
                duration,
                passed + "/" + total + " passed (" + pct + "%)",
                updated
        );
    }

    private void monitorAndAutoscale(RunRequest request) {
        boolean simulateSurge = request != null && request.simulateSurge();
        while (running && !stopRequested && !Thread.currentThread().isInterrupted()) {
            try {
                Thread.sleep(1000L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            synchronized (this) {
                if (!running || stopRequested || executionPhaseStart == null) {
                    return;
                }
                int remainingBatches = activeQueue == null ? 0 : activeQueue.size();
                if (remainingBatches == 0 && runningWorkers.get() == 0) {
                    return;
                }
                long execElapsed = Math.max(0L, Duration.between(executionPhaseStart, Instant.now()).toSeconds());
                long sinceLastClone = lastCloneInstant == null
                        ? RuntimeAutoscaler.CLONE_COOLDOWN_SECONDS
                        : Math.max(0L, Duration.between(lastCloneInstant, Instant.now()).toSeconds());

                estimatedRemainingSeconds = RuntimeAutoscaler.estimateRemainingSeconds(
                        execElapsed, completedScenarios, expectedScenarios, workerStates.size());

                if (!runtimeCloningEnabled) {
                    continue;
                }

                RuntimeMetrics metrics = new RuntimeMetrics(
                        execElapsed,
                        sinceLastClone,
                        workerStates.size(),
                        maxAnalysts,
                        completedScenarios,
                        expectedScenarios,
                        remainingBatches,
                        slaSeconds,
                        simulateSurge
                );
                Optional<CloneTrigger> trigger = RuntimeAutoscaler.evaluate(metrics);
                if (trigger.isPresent()) {
                    CloneTrigger t = trigger.get();
                    spawnAnalystWorker(t.newAnalystNumber(), true, t.reason());
                }
            }
        }
    }

    private synchronized void spawnAnalystWorker(int number, boolean clonedAtRuntime, String reason) {
        String elapsedStamp = formatElapsedStamp();
        WorkerState worker = new WorkerState(number, clonedAtRuntime, clonedAtRuntime ? elapsedStamp : "");
        workerStates.add(worker);
        parallelThreads = workerStates.size() * THREADS_PER_ANALYST_WORKER;

        if (clonedAtRuntime) {
            clonesSpawned++;
            lastCloneInstant = Instant.now();
            cloneTimestamps.add(elapsedStamp);
            scalingTimeline.add(elapsedStamp + " — " + reason);
            scalingDecision = new ScalingDecision(
                    "runtime-auto",
                    workerStates.size(),
                    Math.min(100, 60 + clonesSpawned * 20),
                    true,
                    reason
            );
            appendLog("[RUNTIME-CLONE] " + elapsedStamp + " | " + reason);
        }

        phase = "Running Live Queue (" + workerStates.size() + " Analyst"
                + (workerStates.size() > 1 ? "s" : "") + " / " + parallelThreads + " threads)";

        runningWorkers.incrementAndGet();
        Thread t = new Thread(() -> runWorkerLoop(worker), "analyst-worker-" + number);
        t.setDaemon(true);
        workerThreads.add(t);
        t.start();
        notifyListeners();
    }

    private void runWorkerLoop(WorkerState worker) {
        try {
            while (!stopRequested) {
                WorkBatch batch = activeQueue.poll();
                if (batch == null) {
                    break;
                }
                worker.currentTask = batch.label();
                if (!worker.clonedAtRuntime || !worker.status.startsWith("Cloned")) {
                    worker.status = "Active";
                }
                appendLog("[" + worker.analystId + "] Claimed batch " + batch.id()
                        + " (" + batch.scenarioCount() + " scenario(s)): " + batch.label());
                notifyListeners(false);

                int exit = executeBatchJvm(worker, batch, activeRequest, activeClasspath);
                if (exit != 0 && !stopRequested) {
                    workerProcessFailures.incrementAndGet();
                }
                recordJavaBatchProgress(worker, batch);
                if (worker.clonedAtRuntime && worker.completed.get() > 0) {
                    worker.status = "Active (Clone)";
                }
            }
        } finally {
            worker.status = "Completed";
            worker.currentTask = "Finished (" + worker.completed.get() + " scenario(s))";
            runningWorkers.decrementAndGet();
        }
    }

    private int executeBatchJvm(
            WorkerState worker,
            WorkBatch batch,
            RunRequest request,
            String classpath) {
        Path healingFile = projectRoot.resolve(
                "target/healing-worker-" + worker.analystId + "-" + batch.id() + ".json");
        List<String> cmd = buildWorkerJvmCommand(request, classpath, batch, healingFile);

        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        configureJavaEnv(pb);

        Process proc = null;
        try {
            proc = pb.start();
            activeProcesses.add(proc);
            final Process startedProc = proc;
            Thread readerThread = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(startedProc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        processWorkerLine(worker, line);
                    }
                } catch (IOException ignored) {
                    // Process output stream closed
                }
            }, "batch-log-" + worker.analystId + "-" + batch.id());
            readerThread.setDaemon(true);
            readerThread.start();

            long timeoutSec = Math.max(90L, batch.scenarioCount() * 45L);
            boolean finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!finished) {
                appendLog("[" + worker.analystId + "] Batch " + batch.id()
                        + " timed out after " + timeoutSec + "s — terminating stuck browser process.");
                destroyProcessTree(proc);
                readerThread.join(2000L);
                notifyListeners(true);
                return -1;
            }
            readerThread.join(3000L);
            return proc.exitValue();
        } catch (IOException e) {
            appendLog("[" + worker.analystId + "] Failed to run batch " + batch.id() + ": " + e.getMessage());
            return -1;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (proc != null) {
                destroyProcessTree(proc);
            }
            return -1;
        } finally {
            if (proc != null) {
                activeProcesses.remove(proc);
            }
        }
    }

    private synchronized void processWorkerLine(WorkerState worker, String line) {
        if (line.contains("Scenario:") || line.contains("Scenario Outline:")) {
            int idx = line.indexOf("Scenario");
            String name = line.substring(idx).replaceFirst("Scenario(?: Outline)?:\\s*", "");
            int hashIdx = name.indexOf(" #");
            String cleanName = (hashIdx > 0 ? name.substring(0, hashIdx) : name).trim();
            currentScenario = cleanName;
            worker.currentTask = cleanName;
            appendLog("[" + worker.analystId + "] " + line.trim());
            notifyListeners(false);
        } else if (line.contains("[SELF-HEALING]") || line.contains("[FEATURE-GUARD]")
                || line.contains("AssertionError") || line.contains("Exception:")) {
            appendLog("[" + worker.analystId + "] " + line);
            notifyListeners(false);
        } else if (line.contains("|  _/  / _ \\  \\__ \\ \\__ \\")) {
            passedScenarios++;
            completedScenarios++;
            worker.completed.incrementAndGet();
            recomputeScenarioProgress();
            notifyListeners();
        } else if (line.contains("|  _/ | _|  | .` | | |) |")) {
            pendingScenarios++;
            completedScenarios++;
            worker.completed.incrementAndGet();
            recomputeScenarioProgress();
            notifyListeners();
        } else if (line.contains("| _|  / _ \\  | |  | |   | _|") || line.contains("| _| | _ \\ | _ \\")) {
            failedScenarios++;
            completedScenarios++;
            worker.completed.incrementAndGet();
            recomputeScenarioProgress();
            notifyListeners();
        }
    }

    private synchronized void recordJavaBatchProgress(WorkerState worker, WorkBatch batch) {
        if (batch == null) {
            return;
        }
        Path batchXml = projectRoot.resolve("target/universal-reports")
                .resolve("java-bdd-" + batch.id().toLowerCase(Locale.ROOT) + ".xml");
        if (!Files.isRegularFile(batchXml)) {
            return;
        }
        try {
            String xml = Files.readString(batchXml, StandardCharsets.UTF_8);
            ImportedReportSummary summary = UniversalReportImporter.parseJunitXml(xml, "Java • BDD");
            if (summary != null && summary.total() > 0) {
                passedScenarios += summary.passed();
                failedScenarios += summary.failed();
                pendingScenarios += summary.skipped();
                completedScenarios += summary.total();
                worker.completed.addAndGet(summary.total());
                recomputeScenarioProgress();
                notifyListeners();
            }
        } catch (IOException | IllegalArgumentException ignored) {
            // Best-effort live progress update
        }
    }

    private void waitForAllWorkers() throws InterruptedException {
        int idx = 0;
        while (idx < workerThreads.size()) {
            workerThreads.get(idx).join();
            idx++;
        }
    }

    private int runSimpleProcess(List<String> command, String logPrefix)
            throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        configureJavaEnv(pb);

        Process proc = pb.start();
        activeProcesses.add(proc);
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                appendLog(logPrefix + " " + line);
                updatePrepOrReportProgress(line);
                notifyListeners(false);
            }
            return proc.waitFor();
        } finally {
            activeProcesses.remove(proc);
        }
    }

    private String resolveMavenExecutable() {
        return OsCommandResolver.resolveMavenExecutable(projectRoot);
    }

    private synchronized void updatePrepOrReportProgress(String line) {
        if (line.contains("--- checkstyle:") || line.contains("--- compiler:")) {
            phase = "Checkstyle & Compile";
            progressPercent = Math.max(progressPercent, 12);
        } else if (line.contains("--- surefire:")) {
            phase = "Running Unit Tests";
            progressPercent = Math.max(progressPercent, 20);
        } else if (line.contains("GENERATING REPORTS FOR:")) {
            phase = "Aggregating Aegis Reports";
            progressPercent = Math.max(progressPercent, 91);
        } else if (line.contains("Single Page HTML Summary:")) {
            progressPercent = Math.max(progressPercent, 96);
        }
    }

    private void cleanCypressScreenshots() {
        Path cyShots = projectRoot.resolve("cypress/screenshots");
        if (!Files.isDirectory(cyShots)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(cyShots)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // Best-effort cleanup
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup
        }
    }

    private void cleanPreviousRunArtifacts() {
        cleanPreviousRunArtifacts(false);
    }

    private void cleanPreviousRunArtifacts(boolean preservePreviousReportAndEvidence) {
        if (!preservePreviousReportAndEvidence) {
            Path aegisDir = projectRoot.resolve("target/site/aegis-reports");
            if (Files.isDirectory(aegisDir)) {
                try (Stream<Path> walk = Files.walk(aegisDir)) {
                    walk.sorted(Comparator.reverseOrder()).forEach(path -> {
                        try {
                            Files.deleteIfExists(path);
                        } catch (IOException ignored) {
                            // Best-effort cleanup
                        }
                    });
                } catch (IOException ignored) {
                    // Best-effort cleanup
                }
            }
        }
        Path universalDir = projectRoot.resolve("target/universal-reports");
        if (Files.isDirectory(universalDir)) {
            try (Stream<Path> files = Files.list(universalDir)) {
                files.filter(p -> {
                    String name = p.getFileName().toString();
                    return name.startsWith("java-bdd-") && name.endsWith(".xml");
                }).forEach(p -> {
                    try {
                        Files.deleteIfExists(p);
                    } catch (IOException ignored) {
                        // Best-effort cleanup
                    }
                });
            } catch (IOException ignored) {
                // Best-effort cleanup
            }
        }
        try {
            Files.createDirectories(universalDir);
        } catch (IOException ignored) {
            // Best-effort directory creation
        }
        Path targetDir = projectRoot.resolve("target");
        if (Files.isDirectory(targetDir)) {
            try (Stream<Path> files = Files.list(targetDir)) {
                files.filter(p -> p.getFileName().toString().startsWith("healing-worker-")
                        || "healing-report.json".equals(p.getFileName().toString()))
                        .forEach(p -> {
                            try {
                                Files.deleteIfExists(p);
                            } catch (IOException ignored) {
                                // Best-effort cleanup
                            }
                        });
            } catch (IOException ignored) {
                // Best-effort cleanup
            }
        }
    }

    private void mergeWorkerHealingReports() {
        Path targetDir = projectRoot.resolve("target");
        if (!Files.isDirectory(targetDir)) {
            return;
        }
        List<HealingRecord> merged = new ArrayList<>();
        Type listType = new TypeToken<List<HealingRecord>>() {
        }.getType();
        try (Stream<Path> files = Files.list(targetDir)) {
            List<Path> workerReports = files
                    .filter(p -> p.getFileName().toString().startsWith("healing-worker-")
                            && p.getFileName().toString().endsWith(".json"))
                    .toList();
            for (Path file : workerReports) {
                try {
                    String raw = Files.readString(file, StandardCharsets.UTF_8);
                    List<HealingRecord> items = GSON.fromJson(raw, listType);
                    if (items != null) {
                        merged.addAll(items);
                    }
                    Files.deleteIfExists(file);
                } catch (IOException | JsonParseException ignored) {
                    // Skip malformed worker fragment
                }
            }
            if (!merged.isEmpty()) {
                merged.sort(Comparator.comparing(r -> r.timestamp() == null ? "" : r.timestamp()));
                Path combined = targetDir.resolve("healing-report.json");
                Files.writeString(combined, GSON.toJson(merged) + System.lineSeparator(), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // Best-effort merge
        }
    }

    private List<String> buildWorkerJvmCommand(
            RunRequest request,
            String classpath,
            WorkBatch batch,
            Path healingReportPath) {
        String browser = request == null || request.browser() == null
                ? "firefox"
                : request.browser().trim().toLowerCase(Locale.ROOT);
        List<String> cmd = new ArrayList<>();
        cmd.add(resolveJavaExecutable());
        cmd.add("-cp");
        cmd.add(classpath);
        cmd.add("-Denvironment=" + browser);
        cmd.add("-Dwebdriver.base.url=" + activeBaseUrl);
        cmd.add("-Daegis.base.url=" + activeBaseUrl);
        cmd.add("-Dheadless.mode=" + (request == null || request.headless()));
        cmd.add("-Dtest.viewport=" + normalizeViewport(request == null ? "desktop" : request.viewport()));
        cmd.add("-Dself.healing.report.path=" + healingReportPath.toAbsolutePath());

        String strategy = request == null || request.healingStrategy() == null
                ? "heuristic-first"
                : request.healingStrategy().trim().toLowerCase(Locale.ROOT);
        if ("disabled".equals(strategy)) {
            cmd.add("-Dself.healing.enabled=false");
        } else if ("ai-first".equals(strategy)) {
            cmd.add("-Dself.healing.strategy=ai-first");
        } else {
            cmd.add("-Dself.healing.strategy=heuristic-first");
        }
        if (request != null && request.strictFeatures()) {
            cmd.add("-Dstrict.features=true");
        }

        cmd.add("io.cucumber.core.cli.Main");
        cmd.add("--glue");
        cmd.add("automation.stepdefinitions");
        String batchXmlRel = "target/universal-reports/java-bdd-"
                + batch.id().toLowerCase(Locale.ROOT) + ".xml";
        cmd.add("--plugin");
        cmd.add("junit:" + batchXmlRel);
        cmd.add("--plugin");
        cmd.add("pretty");
        cmd.add("--threads");
        cmd.add(String.valueOf(THREADS_PER_ANALYST_WORKER));

        String effectiveTags = resolveEffectiveTags(request);
        if (!effectiveTags.isBlank()) {
            cmd.add("--tags");
            cmd.add(effectiveTags);
        }
        cmd.addAll(batch.featureTargets());
        return cmd;
    }

    static List<String> buildCommand(RunRequest request) {
        return buildCommand(request, List.of(), null);
    }

    static List<String> buildCommand(RunRequest request, List<StageSummary> stages) {
        return buildCommand(request, stages, null);
    }

    static List<String> buildCommand(
            RunRequest request,
            List<StageSummary> stages,
            ScalingDecision decision) {
        validateRequest(request);
        String browser = request == null || request.browser() == null
                ? "firefox"
                : request.browser().trim().toLowerCase(Locale.ROOT);

        int analystsActive = decision == null ? 1 : decision.analystsActive();
        int threads = WorkloadEvaluator.threadsForAnalysts(analystsActive);

        List<String> cmd = new ArrayList<>();
        cmd.add("mvn");
        cmd.add("--batch-mode");
        cmd.add("clean");
        cmd.add("verify");
        cmd.add("-Denvironment=" + browser);
        cmd.add("-Dheadless.mode=" + (request == null || request.headless()));
        cmd.add("-Dcucumber.execution.parallel.config.fixed.parallelism=" + threads);
        cmd.add("-Dcucumber.filter.tags=" + resolveEffectiveTags(request));

        if (request != null && request.strictFeatures()) {
            cmd.add("-Dstrict.features=true");
        }
        cmd.add("-Dreport.customfields.Run_Scope=" + buildScopeSummary(request));

        String stageCountsSummary = formatStageCounts(stages);
        if (!stageCountsSummary.isBlank()) {
            cmd.add("-Dreport.customfields.Sprint_Stages=" + stageCountsSummary);
        }

        String analystSummary = analystsActive >= 2
                ? String.format("2 Analysts (%s, %d parallel threads)",
                        decision != null && decision.autoScaled() ? "Auto-Scaled" : "Manual", threads)
                : String.format("1 Analyst (%d parallel threads)", threads);
        cmd.add("-Dreport.customfields.Test_Analysts=" + analystSummary);
        String vp = normalizeViewport(request == null ? "desktop" : request.viewport());
        String vpLabel = switch (vp) {
            case "mobile" -> "Mobile (390x844)";
            case "tablet" -> "Tablet (768x1024)";
            default -> "Desktop (1440x900)";
        };
        cmd.add("-Dreport.customfields.Viewport=" + vpLabel);

        String strategy = request == null || request.healingStrategy() == null
                ? "heuristic-first"
                : request.healingStrategy().trim().toLowerCase(Locale.ROOT);
        if ("disabled".equals(strategy)) {
            cmd.add("-Dself.healing.enabled=false");
            cmd.add("-Dreport.customfields.Self_Healing=Disabled");
        } else if ("ai-first".equals(strategy)) {
            cmd.add("-Dself.healing.strategy=ai-first");
            cmd.add("-Dreport.customfields.Self_Healing=AI-first (Gemini Free Tier -> Local DOM)");
        } else {
            cmd.add("-Dself.healing.strategy=heuristic-first");
            cmd.add("-Dreport.customfields.Self_Healing=Heuristic-first (Local DOM -> Gemini Free Tier)");
        }
        return cmd;
    }

    private static void validateRequest(RunRequest request) {
        String browser = request == null || request.browser() == null
                ? "firefox"
                : request.browser().trim().toLowerCase(Locale.ROOT);
        if (!ALLOWED_BROWSERS.contains(browser)) {
            throw new IllegalArgumentException("Unsupported browser environment: " + browser);
        }
        String rawTags = request == null || request.tags() == null ? "" : request.tags().trim();
        if (!rawTags.isBlank() && !SAFE_TAG_EXPRESSION.matcher(rawTags).matches()) {
            throw new IllegalArgumentException("Invalid Cucumber tag filter: " + rawTags);
        }
    }

    private static String resolveEffectiveTags(RunRequest request) {
        boolean includePending = request != null && request.includePending();
        String rawTags = request == null || request.tags() == null ? "" : request.tags().trim();
        if (rawTags.isBlank()) {
            return includePending ? "" : "not @pending and not @wip";
        }
        String lowerTags = rawTags.toLowerCase(Locale.ROOT);
        if (!includePending && !lowerTags.contains("@pending") && !lowerTags.contains("@wip")) {
            return "(" + rawTags + ") and not @pending and not @wip";
        }
        return rawTags;
    }

    private static String buildScopeSummary(RunRequest request) {
        boolean includePending = request != null && request.includePending();
        String rawTags = request == null || request.tags() == null ? "" : request.tags().trim();
        String summary;
        if (rawTags.isBlank()) {
            summary = includePending
                    ? "All Sprint Stages (including In Dev Backlog)"
                    : "Ready in QA + Shipped Regression (In Dev Backlog excluded)";
        } else {
            String lowerTags = rawTags.toLowerCase(Locale.ROOT);
            summary = (!includePending && !lowerTags.contains("@pending") && !lowerTags.contains("@wip"))
                    ? "Filtered (" + rawTags + ") excluding In Dev Backlog"
                    : "Filtered (" + rawTags + ")";
        }
        if (request != null && request.strictFeatures()) {
            summary += " [Strict Release Gate]";
        }
        return summary;
    }

    static String formatStageCounts(List<StageSummary> stages) {
        if (stages == null || stages.isEmpty()) {
            return "";
        }
        int inDev = 0;
        int readyInQa = 0;
        int shipped = 0;
        int selfHealing = 0;
        for (StageSummary stage : stages) {
            switch (stage.key()) {
                case "in_dev" -> inDev = stage.totalScenarios();
                case "ready_in_qa" -> readyInQa = stage.totalScenarios();
                case "shipped" -> shipped = stage.totalScenarios();
                case "self_healing" -> selfHealing = stage.totalScenarios();
                default -> {
                    // Ignore unknown stage keys
                }
            }
        }
        return String.format(
                "In Dev Backlog: %d | Ready in QA: %d | Shipped Regression: %d | Self-Healing: %d",
                inDev, readyInQa, shipped, selfHealing
        );
    }

    private void computeStageScope(RunRequest request) {
        boolean includePending = request != null && request.includePending();
        String rawTags = request == null || request.tags() == null
                ? ""
                : request.tags().trim().toLowerCase(Locale.ROOT);
        boolean mentionsPending = rawTags.contains("@pending") || rawTags.contains("@wip")
                || rawTags.contains("in_dev");

        List<String> included = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        if (includePending || mentionsPending) {
            included.add("in_dev");
        } else {
            excluded.add("in_dev");
        }
        included.add("ready_in_qa");
        included.add("shipped");
        included.add("self_healing");
        this.includedStages = List.copyOf(included);
        this.excludedStages = List.copyOf(excluded);
    }

    private void recomputeScenarioProgress() {
        int denom = Math.max(expectedScenarios, completedScenarios);
        if (denom > 0) {
            int scenarioBand = (int) Math.round(((double) completedScenarios / denom) * 58.0);
            progressPercent = Math.min(86, Math.max(progressPercent, 28 + scenarioBand));
        }
    }

    private String formatElapsedStamp() {
        long secs = startedInstant == null
                ? 0L
                : Math.max(0L, Duration.between(startedInstant, Instant.now()).toSeconds());
        return String.format("%02d:%02d", secs / 60, secs % 60);
    }

    private static String resolveJavaExecutable() {
        return OsCommandResolver.resolveJavaBinary();
    }

    private static void configureJavaEnv(ProcessBuilder pb) {
        OsCommandResolver.enrichProcessEnvironment(pb.environment());
    }

    private static String normalizeViewport(String raw) {
        if (raw == null || raw.isBlank()) {
            return "desktop";
        }
        String lower = raw.trim().toLowerCase(Locale.ROOT);
        return ("mobile".equals(lower) || "tablet".equals(lower)) ? lower : "desktop";
    }

    private static boolean isRemoteBrowser(RunRequest request) {
        return request != null && request.browser() != null
                && "remote".equalsIgnoreCase(request.browser().trim());
    }

    private static int parseInitialAnalysts(String mode, int hardLimit) {
        if ("dual".equals(mode)) {
            return Math.min(2, hardLimit);
        }
        if ("runtime-auto".equals(mode) || "single".equals(mode) || "1".equals(mode)) {
            return 1;
        }
        try {
            int parsed = Integer.parseInt(mode);
            return Math.max(1, Math.min(parsed, hardLimit));
        } catch (NumberFormatException ignored) {
            return 1;
        }
    }

    private static String normalizeMode(String raw) {
        if (raw == null || raw.isBlank()) {
            return "runtime-auto";
        }
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    private synchronized void appendLog(String line) {
        if (logBuffer.size() >= MAX_LOG_LINES) {
            logBuffer.removeFirst();
        }
        logBuffer.addLast(line);
    }

    private void recordRunHistory(RunRequest request) {
        recordRunHistory(request, null);
    }

    private void recordRunHistory(RunRequest request, TestRunSummary scopedSummary) {
        long duration = startedInstant == null
                ? 0L
                : Math.max(1L, Duration.between(startedInstant, Instant.now()).toSeconds());
        TestRunSummary runSummary = (scopedSummary != null && scopedSummary.total() > 0)
                ? scopedSummary
                : scanner.scanTestOutcomes();
        List<String> failedNames = new ArrayList<>();
        Map<String, String> scenarioMap = new LinkedHashMap<>();
        for (OutcomeSummary o : runSummary.outcomes()) {
            scenarioMap.put(o.name(), o.result());
            if ("FAILURE".equalsIgnoreCase(o.result())
                    || "ERROR".equalsIgnoreCase(o.result())
                    || "COMPROMISED".equalsIgnoreCase(o.result())) {
                failedNames.add(o.name());
            }
        }
        int total = Math.max(runSummary.total(), completedScenarios);
        int passed = runSummary.total() > 0 ? runSummary.passed() : passedScenarios;
        int failed = runSummary.total() > 0 ? (runSummary.failed() + runSummary.broken()) : failedScenarios;
        int pending = runSummary.total() > 0 ? runSummary.pending() : pendingScenarios;
        int healings = scanner.readHealingEvents().size();

        RunHistoryEntry entry = RunHistoryStore.createEntry(
                request == null ? "firefox" : request.browser(),
                request == null ? "" : request.tags(),
                total,
                passed,
                failed,
                pending,
                duration,
                Math.max(1, workerStates.size()),
                clonesSpawned,
                healings,
                failedNames,
                scenarioMap
        );
        historyStore.recordRun(entry);
    }

    public synchronized boolean dismissActiveFailure(String scenarioName) throws IOException {
        if (scenarioName == null || scenarioName.isBlank()) {
            return false;
        }
        TestRunSummary current = readActiveTriageSummary();
        if (current == null || current.outcomes() == null || current.outcomes().isEmpty()) {
            current = readPublishedRunSummary();
        }
        if (current == null || current.outcomes() == null || current.outcomes().isEmpty()) {
            return false;
        }
        String targetNorm = UnifiedHtmlReportGenerator.normalizeName(scenarioName);
        List<OutcomeSummary> updated = new ArrayList<>();
        boolean matched = false;
        for (OutcomeSummary o : current.outcomes()) {
            String oNorm = UnifiedHtmlReportGenerator.normalizeName(o.name());
            if (UnifiedHtmlReportGenerator.namesMatch(targetNorm, oNorm) && isFailOutcome(o.result())) {
                matched = true;
                updated.add(new OutcomeSummary(
                        o.name(), o.featureName(), "SUCCESS", o.durationMs(),
                        "", o.tags(), o.exampleCount()));
            } else {
                updated.add(o);
            }
        }
        if (!matched) {
            return false;
        }
        new FailureEvidenceStore(projectRoot).deleteForScenario(scenarioName);
        TestRunSummary rebuilt = recomputeSummary(current, updated);
        writeActiveTriageSummary(rebuilt);
        return true;
    }

    private TestRunSummary updateActiveTriageQueue(
            TestRunSummary executedThisRun,
            boolean isTargeted,
            FailureEvidenceStore evStore) {
        if (executedThisRun == null) {
            return null;
        }
        TestRunSummary prev = isTargeted ? readActiveTriageSummary() : null;
        if (prev == null && isTargeted) {
            prev = preRerunSummary;
        }
        TestRunSummary next = isTargeted && prev != null
                ? mergeTargetedOutcomes(prev, executedThisRun, evStore)
                : executedThisRun;
        writeActiveTriageSummary(next);
        return next;
    }

    private Path activeTriageFile() {
        return projectRoot.resolve(".analyst-data/active-triage.json");
    }

    private TestRunSummary readActiveTriageSummary() {
        Path file = activeTriageFile();
        if (!Files.isRegularFile(file)) {
            return null;
        }
        try {
            return GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), TestRunSummary.class);
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private void writeActiveTriageSummary(TestRunSummary summary) {
        if (summary == null) {
            return;
        }
        Path file = activeTriageFile();
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling("active-triage.json.tmp");
            Files.writeString(tmp, GSON.toJson(summary) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Non-fatal triage queue persistence
        }
    }

    static TestRunSummary mergeTargetedOutcomes(
            TestRunSummary previous,
            TestRunSummary fresh,
            FailureEvidenceStore evidenceStore) {
        if (previous == null || previous.outcomes() == null || previous.outcomes().isEmpty()) {
            return fresh;
        }
        if (fresh == null || fresh.outcomes() == null || fresh.outcomes().isEmpty()) {
            return previous;
        }
        List<OutcomeSummary> merged = new ArrayList<>();
        for (OutcomeSummary prevOut : previous.outcomes()) {
            if (!isInternalSelfTestOutcome(prevOut)) {
                merged.add(prevOut);
            }
        }
        for (OutcomeSummary freshOut : fresh.outcomes()) {
            String fNorm = UnifiedHtmlReportGenerator.normalizeName(freshOut.name());
            boolean freshPassed = "SUCCESS".equalsIgnoreCase(freshOut.result());
            if (freshPassed && evidenceStore != null) {
                evidenceStore.deleteForScenario(freshOut.name());
            }
            int replaceIdx = -1;
            for (int i = 0; i < merged.size(); i++) {
                String pNorm = UnifiedHtmlReportGenerator.normalizeName(merged.get(i).name());
                if (UnifiedHtmlReportGenerator.namesMatch(pNorm, fNorm)) {
                    replaceIdx = i;
                    break;
                }
            }
            if (replaceIdx >= 0) {
                merged.set(replaceIdx, freshOut);
            } else {
                merged.add(freshOut);
            }
        }
        return recomputeSummary(previous, merged);
    }

    private static TestRunSummary buildSummaryFromImported(
            ImportedReportSummary imported,
            String engineLabel,
            String targetUrl) {
        List<OutcomeSummary> outcomes = new ArrayList<>();
        if (imported != null && imported.cases() != null) {
            for (UniversalReportImporter.ImportedTestCase tc : imported.cases()) {
                String res = "PASSED".equalsIgnoreCase(tc.status())
                        ? "SUCCESS" : ("FAILED".equalsIgnoreCase(tc.status()) ? "FAILURE" : "PENDING");
                long durMs = Math.max(1L, Math.round(tc.durationSeconds() * 1000.0));
                outcomes.add(new OutcomeSummary(
                        tc.name(), tc.suite(), res, durMs,
                        tc.failureMessage() == null ? "" : tc.failureMessage(),
                        List.of(), 1));
            }
        }
        return recomputeSummary(
                new TestRunSummary(0, 0, 0, 0, 0, true, true, List.of(),
                        engineLabel, targetUrl, Instant.now().toString()),
                outcomes);
    }

    private static TestRunSummary recomputeSummary(TestRunSummary template, List<OutcomeSummary> outcomes) {
        int passed = 0;
        int failed = 0;
        int pending = 0;
        for (OutcomeSummary o : outcomes) {
            if ("SUCCESS".equalsIgnoreCase(o.result())) {
                passed++;
            } else if (isFailOutcome(o.result())) {
                failed++;
            } else {
                pending++;
            }
        }
        int total = passed + failed + pending;
        return new TestRunSummary(
                total, passed, failed, 0, pending, true, true, outcomes,
                template.engine(), template.targetUrl(), Instant.now().toString());
    }

    private static boolean isFailOutcome(String result) {
        if (result == null) {
            return false;
        }
        String u = result.trim().toUpperCase(Locale.ROOT);
        return "FAILURE".equals(u) || "FAILED".equals(u) || "ERROR".equals(u) || "COMPROMISED".equals(u);
    }

    private static boolean isInternalSelfTestOutcome(OutcomeSummary outcome) {
        if (outcome == null) {
            return false;
        }
        String name = outcome.name() == null ? "" : outcome.name().toLowerCase(Locale.ROOT);
        String feat = outcome.featureName() == null ? "" : outcome.featureName().toLowerCase(Locale.ROOT);
        return feat.contains("studio_live_browser")
                || name.contains("aegis studio live browser self-test");
    }

    private TestRunSummary readPublishedRunSummary() {
        Path summaryFile = projectRoot.resolve("target/site/aegis-reports")
                .resolve(UnifiedHtmlReportGenerator.POLYGLOT_SUMMARY_JSON);
        if (!Files.isRegularFile(summaryFile)) {
            return null;
        }
        try {
            return GSON.fromJson(Files.readString(summaryFile, StandardCharsets.UTF_8), TestRunSummary.class);
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private synchronized void completeRun(int exitCode) {
        this.running = false;
        this.lastExitCode = exitCode;
        this.finishedInstant = Instant.now();
        this.finishedAt = this.finishedInstant.toString();
        this.progressPercent = 100;
        this.estimatedRemainingSeconds = 0L;
        this.phase = exitCode == 0 ? "Completed — Unified Reports Ready" : "Completed with Failures";
        notifyListeners();
        String perRunUrl = activeRequest == null ? "" : activeRequest.webhookUrl();
        TeamNotificationService notifier = new TeamNotificationService(projectRoot);
        TeamNotificationService.TeamWebhookConfig savedCfg = notifier.readConfig();
        boolean shouldDispatch = (perRunUrl != null && !perRunUrl.isBlank())
                || (!savedCfg.webhookUrl().isBlank() && savedCfg.notifyOnRunComplete());
        if (shouldDispatch) {
            int finalExit = exitCode;
            Thread hookThread = new Thread(() -> {
                try {
                    AnalystModels.WorkspaceSnapshot snap = scanner.scan(false, "Webhook");
                    RunHistoryStore.HistoryInsights insights = historyStore.computeInsights();
                    QualityGateService.QualitySnapshot quality = new QualityGateService(projectRoot).readSnapshot();
                    List<FailureEvidenceStore.ScenarioEvidence> evidences =
                            new FailureEvidenceStore(projectRoot).loadAll();
                    TeamNotificationService.RunSummaryContext ctx =
                            notifier.buildContext(snap, insights, quality, evidences);
                    notifier.notifyOnRunCompletionIfConfigured(perRunUrl, finalExit, ctx);
                } catch (RuntimeException ignored) {
                    // Best-effort post-run team alert
                }
            }, "webhook-notifier");
            hookThread.setDaemon(true);
            hookThread.start();
        }
    }
}
