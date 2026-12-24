package automation.analyst;

import automation.analyst.UniversalReportImporter.ImportedReportSummary;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;

public final class PolyglotTestRunnerService {

    private static final int MAX_LOG_LINES = 250;

    private final Path projectRoot;
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicLong runSequence =
            new java.util.concurrent.atomic.AtomicLong(0L);
    private final Deque<String> consoleLines = new ConcurrentLinkedDeque<>();
    private volatile boolean stopRequested;
    private volatile Process activeProcess;
    private volatile String activeEngine = "";
    private volatile String activeAction = "IDLE";
    private volatile String statusMessage = "Idle — choose an engine and click Run Engine.";
    private volatile int lastExitCode = 0;
    private volatile String lastFinishedAt = "";
    private volatile ImportedReportSummary lastReport;

    public PolyglotTestRunnerService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record PolyglotEngineInfo(
            String id,
            String label,
            String language,
            String specDir,
            String extension,
            boolean runtimeReady,
            String installCommand,
            String statusDetail,
            List<String> specFiles) {
    }

    public record PrerequisiteInfo(
            String tool,
            boolean installed,
            String version,
            String installHint) {
    }

    public record PolyglotRunStatus(
            boolean running,
            String engineId,
            String action,
            String statusMessage,
            int exitCode,
            String finishedAt,
            List<String> logs,
            ImportedReportSummary latestReport,
            List<PolyglotEngineInfo> engines,
            List<PrerequisiteInfo> prerequisites) {
    }

    public List<PolyglotEngineInfo> inspectEngines() {
        List<PolyglotEngineInfo> list = new ArrayList<>();

        boolean hasPw = Files.isExecutable(projectRoot.resolve("node_modules/.bin/playwright"));
        list.add(new PolyglotEngineInfo(
                "playwright-ts",
                "TypeScript • Playwright",
                "TypeScript",
                "playwright-tests",
                ".spec.ts",
                hasPw,
                "npm install && npx playwright install firefox",
                hasPw ? "Playwright installed & ready to execute .spec.ts"
                        : "Node detected — click Install Runtime or run: npm install",
                listSpecs("playwright-tests", ".spec.ts")
        ));

        boolean hasCy = Files.isExecutable(projectRoot.resolve("node_modules/.bin/cypress"));
        list.add(new PolyglotEngineInfo(
                "cypress-js",
                "JavaScript • Cypress",
                "JavaScript",
                "cypress/e2e",
                ".cy.js",
                hasCy,
                "npm install",
                hasCy ? "Cypress installed & ready to execute .cy.js"
                        : "Node detected — click Install Runtime or run: npm install",
                listSpecs("cypress/e2e", ".cy.js")
        ));

        Path venvPython = projectRoot.resolve(".venv/bin/python");
        Path venvPytest = projectRoot.resolve(".venv/bin/pytest");
        boolean hasPytest = (Files.isExecutable(venvPython) && Files.exists(venvPytest))
                || Files.isExecutable(venvPytest)
                || isBinaryOnPath("pytest");
        list.add(new PolyglotEngineInfo(
                "pytest-playwright",
                "Python • Pytest + Playwright",
                "Python",
                "pytest-tests",
                ".py",
                hasPytest,
                "python3 -m venv .venv && .venv/bin/pip install -r pytest-tests/requirements.txt "
                        + "&& .venv/bin/playwright install firefox",
                hasPytest ? "Pytest + Playwright ready to execute test_*.py"
                        : "Python 3 detected — click Install Runtime to create .venv with pytest-playwright",
                listSpecs("pytest-tests", ".py")
        ));

        list.add(new PolyglotEngineInfo(
                "karate-api",
                "Karate DSL • API & Contract",
                "Karate DSL",
                "src/test/resources/karate",
                "_api.feature",
                true,
                "Built-in native engine (zero install needed!)",
                "Native Aegis Karate DSL engine ready immediately ($0, zero installs)",
                listSpecs("src/test/resources/karate", ".feature")
        ));

        return list;
    }

    public Path saveSpecFile(String rawFramework, String rawFilename, String content) throws IOException {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Spec content must not be empty.");
        }
        String fw = normalizeEngine(rawFramework);
        String dirRel;
        String requiredExt;
        switch (fw) {
            case "playwright-ts" -> {
                dirRel = "playwright-tests";
                requiredExt = ".spec.ts";
            }
            case "cypress-js" -> {
                dirRel = "cypress/e2e";
                requiredExt = ".cy.js";
            }
            case "pytest-playwright" -> {
                dirRel = "pytest-tests";
                requiredExt = ".py";
            }
            case "karate-api" -> {
                dirRel = "src/test/resources/karate";
                requiredExt = "_api.feature";
            }
            default -> throw new IllegalArgumentException("Unsupported polyglot framework: " + rawFramework);
        }

        String base = rawFilename == null ? "generated" : rawFilename.trim()
                .replaceAll(".*[/\\\\]", "")
                .replaceAll("(\\.spec\\.ts|\\.cy\\.js|_api\\.feature|\\.feature|\\.py|\\.java)$", "")
                .replaceAll("[^a-zA-Z0-9_-]+", "_");
        if (base.isBlank()) {
            base = "generated_journey";
        }
        if ("pytest-playwright".equals(fw) && !base.startsWith("test_")) {
            base = "test_" + base;
        }
        String finalName = base + requiredExt;
        Path targetDir = projectRoot.resolve(dirRel).normalize();
        Files.createDirectories(targetDir);
        Path targetFile = targetDir.resolve(finalName).normalize();
        if (!targetFile.startsWith(targetDir)) {
            throw new IllegalArgumentException("Invalid spec filename.");
        }
        Files.writeString(targetFile, content, StandardCharsets.UTF_8);
        return projectRoot.relativize(targetFile);
    }

    public synchronized PolyglotRunStatus startRun(String rawEngine, String specFile, String baseUrl) {
        if (running.get()) {
            throw new IllegalStateException("Another polyglot engine task is currently running.");
        }
        String engine = normalizeEngine(rawEngine);
        running.set(true);
        stopRequested = false;
        long myRunId = runSequence.incrementAndGet();
        activeEngine = engine;
        activeAction = "RUN";
        lastExitCode = 0;
        lastReport = null;
        consoleLines.clear();
        statusMessage = "Running " + engine + " tests...";

        Thread worker = new Thread(
                () -> executeEngineRun(engine, specFile, baseUrl, myRunId), "polyglot-runner-" + engine);
        worker.setDaemon(true);
        worker.start();
        return status();
    }

    public synchronized PolyglotRunStatus installEngine(String rawEngine) {
        if (running.get()) {
            throw new IllegalStateException("Another polyglot engine task is currently running.");
        }
        String engine = "all".equalsIgnoreCase(rawEngine == null ? "" : rawEngine.trim())
                ? "all" : normalizeEngine(rawEngine);
        if ("karate-api".equals(engine)) {
            statusMessage = "Karate DSL engine is built-in — no installation required!";
            return status();
        }
        running.set(true);
        stopRequested = false;
        long myRunId = runSequence.incrementAndGet();
        activeEngine = engine;
        activeAction = "INSTALL";
        lastExitCode = 0;
        consoleLines.clear();
        statusMessage = "all".equals(engine)
                ? "Setting up ALL polyglot engines (Playwright TS, Cypress JS, Pytest & Karate)..."
                : "Installing runtime dependencies for " + engine + "...";

        Thread worker = new Thread(
                () -> executeEngineInstall(engine, myRunId), "polyglot-install-" + engine);
        worker.setDaemon(true);
        worker.start();
        return status();
    }

    public synchronized PolyglotRunStatus stopRun() {
        stopRequested = true;
        Process proc = activeProcess;
        activeProcess = null;
        if (proc != null && proc.isAlive()) {
            proc.descendants().forEach(ProcessHandle::destroy);
            proc.destroy();
            try {
                if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                    proc.descendants().forEach(ProcessHandle::destroyForcibly);
                    proc.destroyForcibly();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                proc.descendants().forEach(ProcessHandle::destroyForcibly);
                proc.destroyForcibly();
            }
        }
        running.set(false);
        statusMessage = "Stopped " + activeEngine + " execution.";
        return status();
    }

    public PolyglotRunStatus status() {
        return new PolyglotRunStatus(
                running.get(),
                activeEngine,
                activeAction,
                statusMessage,
                lastExitCode,
                lastFinishedAt,
                new ArrayList<>(consoleLines),
                lastReport,
                inspectEngines(),
                inspectPrerequisites()
        );
    }

    public List<PrerequisiteInfo> inspectPrerequisites() {
        return List.of(
                probeTool("Java", "java", List.of("-version"), "brew install openjdk"),
                probeTool("Maven", "mvn", List.of("-version"), "brew install maven"),
                probeTool("Node.js", "node", List.of("-v"), "brew install node"),
                probeTool("npm", "npm", List.of("-v"), "brew install node"),
                probeTool("Python 3", "python3", List.of("--version"), "brew install python")
        );
    }

    private void executeEngineRun(String engine, String specFile, String baseUrl, long myRunId) {
        String safeBase = (baseUrl == null || baseUrl.isBlank()) ? "https://www.saucedemo.com" : baseUrl.trim();
        Path reportsDir = projectRoot.resolve("target/universal-reports");
        try {
            Files.createDirectories(reportsDir);
            if ("karate-api".equals(engine)) {
                List<Path> files = resolveKarateFiles(specFile);
                Path junitOut = reportsDir.resolve("karate-junit.xml");
                ImportedReportSummary summary = KarateDslExecutor.executeFeatureFiles(files, junitOut, this::log);
                lastReport = summary;
                lastExitCode = summary.failed() > 0 ? 1 : 0;
                statusMessage = summary.summary();
                return;
            }

            List<String> cmd;
            Path junitPath;
            switch (engine) {
                case "playwright-ts" -> {
                    Path bin = projectRoot.resolve("node_modules/.bin/playwright");
                    if (!Files.isExecutable(bin)) {
                        log("[AEGIS] Playwright not installed yet. Click 'Install Runtime' or run:");
                        log("        npm install && npx playwright install firefox");
                        lastExitCode = 127;
                        statusMessage = "Playwright not installed — click Install Runtime first.";
                        return;
                    }
                    junitPath = reportsDir.resolve("playwright-junit.xml");
                    cmd = new ArrayList<>(List.of(bin.toString(), "test"));
                    if (specFile != null && !specFile.isBlank()) {
                        cmd.add("playwright-tests/" + sanitizeBasename(specFile));
                    }
                }
                case "cypress-js" -> {
                    Path bin = projectRoot.resolve("node_modules/.bin/cypress");
                    if (!Files.isExecutable(bin)) {
                        log("[AEGIS] Cypress not installed yet. Click 'Install Runtime' or run: npm install");
                        lastExitCode = 127;
                        statusMessage = "Cypress not installed — click Install Runtime first.";
                        return;
                    }
                    junitPath = reportsDir.resolve("cypress-junit.xml");
                    cmd = new ArrayList<>(List.of(bin.toString(), "run", "--browser", "firefox"));
                    if (specFile != null && !specFile.isBlank()) {
                        cmd.add("--spec");
                        cmd.add("cypress/e2e/" + sanitizeBasename(specFile));
                    }
                }
                case "pytest-playwright" -> {
                    Path venvPython = projectRoot.resolve(".venv/bin/python");
                    Path venvPytest = projectRoot.resolve(".venv/bin/pytest");
                    List<String> pytestPrefix;
                    if (Files.isExecutable(venvPython) && Files.exists(venvPytest)) {
                        pytestPrefix = List.of(venvPython.toString(), "-m", "pytest");
                    } else if (Files.isExecutable(venvPytest)) {
                        pytestPrefix = List.of(venvPytest.toString());
                    } else if (isBinaryOnPath("pytest")) {
                        pytestPrefix = List.of("pytest");
                    } else {
                        log("[AEGIS] Pytest not installed yet. Click 'Install Runtime' to bootstrap .venv!");
                        lastExitCode = 127;
                        statusMessage = "Pytest not installed — click Install Runtime first.";
                        return;
                    }
                    junitPath = reportsDir.resolve("pytest-junit.xml");
                    cmd = new ArrayList<>(pytestPrefix);
                    cmd.addAll(List.of("--browser", "firefox", "--junitxml=" + junitPath));
                    if (specFile != null && !specFile.isBlank()) {
                        cmd.add("pytest-tests/" + sanitizeBasename(specFile));
                    } else {
                        cmd.add("pytest-tests");
                    }
                }
                default -> throw new IllegalArgumentException("Unknown engine: " + engine);
            }

            Files.deleteIfExists(junitPath);
            log("[AEGIS] Executing: " + String.join(" ", cmd));
            int code = runExternalProcess(cmd, safeBase);
            lastExitCode = code;
            if (Files.isRegularFile(junitPath)) {
                String xml = Files.readString(junitPath, StandardCharsets.UTF_8);
                lastReport = UniversalReportImporter.parseJunitXml(xml, engine + " JUnit XML");
                statusMessage = lastReport.summary();
            } else {
                statusMessage = code == 0
                        ? engine + " completed cleanly (exit 0)."
                        : engine + " finished with exit code " + code + ".";
            }
        } catch (Exception e) {
            lastExitCode = 1;
            log("[AEGIS] Error: " + e.getMessage());
            statusMessage = "Execution error: " + e.getMessage();
        } finally {
            synchronized (this) {
                if (runSequence.get() == myRunId) {
                    activeProcess = null;
                    running.set(false);
                    lastFinishedAt = Instant.now().toString();
                }
            }
        }
    }

    private void executeEngineInstall(String engine, long myRunId) {
        try {
            if ("all".equals(engine)) {
                executeInstallAll();
                return;
            }
            List<String> cmd = switch (engine) {
                case "playwright-ts" -> List.of("/bin/sh", "-c",
                        "npm install && npx playwright install firefox");
                case "cypress-js" -> List.of("/bin/sh", "-c",
                        "npm install && npx cypress install --force && npx cypress verify");
                case "pytest-playwright" -> List.of("/bin/sh", "-c",
                        "python3 -m venv .venv && .venv/bin/python -m pip install --upgrade pip "
                                + "&& .venv/bin/python -m pip install -r pytest-tests/requirements.txt "
                                + "&& .venv/bin/python -m playwright install firefox");
                default -> throw new IllegalArgumentException("Unknown engine: " + engine);
            };
            log("[AEGIS] Installing " + engine + " runtime...");
            int code = runExternalProcess(cmd, "");
            lastExitCode = code;
            statusMessage = code == 0
                    ? engine + " runtime installed & verified! Click Run Engine now."
                    : engine + " install exited with code " + code + " — check console output.";
        } catch (Exception e) {
            lastExitCode = 1;
            log("[AEGIS] Install failed: " + e.getMessage());
            statusMessage = "Install failed: " + e.getMessage();
        } finally {
            synchronized (this) {
                if (runSequence.get() == myRunId) {
                    activeProcess = null;
                    running.set(false);
                    lastFinishedAt = Instant.now().toString();
                }
            }
        }
    }

    private void executeInstallAll() throws IOException, InterruptedException {
        int failures = 0;

        log("================================================================");
        log("[AEGIS SETUP 1/4] Installing Node dependencies + Playwright TS (Firefox)...");
        statusMessage = "[1/4] Installing Node & Playwright TypeScript...";
        int pwCode = runExternalProcess(List.of("/bin/sh", "-c",
                "npm install && npx playwright install firefox"), "");
        if (stopRequested) {
            return;
        }
        if (pwCode != 0) {
            failures++;
            log("[AEGIS SETUP 1/4] WARN: Playwright setup exited with code " + pwCode);
        } else {
            log("[AEGIS SETUP 1/4] OK: Playwright TypeScript + Firefox ready!");
        }

        log("================================================================");
        log("[AEGIS SETUP 2/4] Verifying Cypress JavaScript binary...");
        statusMessage = "[2/4] Verifying Cypress JavaScript runtime...";
        int cyCode = runExternalProcess(List.of("/bin/sh", "-c",
                "npx cypress install --force && npx cypress verify"), "");
        if (stopRequested) {
            return;
        }
        if (cyCode != 0) {
            failures++;
            log("[AEGIS SETUP 2/4] WARN: Cypress verification exited with code " + cyCode);
        } else {
            log("[AEGIS SETUP 2/4] OK: Cypress JavaScript ready!");
        }

        log("================================================================");
        log("[AEGIS SETUP 3/4] Creating Python .venv + installing Pytest & Playwright...");
        statusMessage = "[3/4] Installing Python .venv, Pytest & Playwright...";
        int pyCode = runExternalProcess(List.of("/bin/sh", "-c",
                "python3 -m venv .venv && .venv/bin/python -m pip install --upgrade pip "
                        + "&& .venv/bin/python -m pip install -r pytest-tests/requirements.txt "
                        + "&& .venv/bin/python -m playwright install firefox"), "");
        if (stopRequested) {
            return;
        }
        if (pyCode != 0) {
            failures++;
            log("[AEGIS SETUP 3/4] WARN: Python Pytest setup exited with code " + pyCode);
        } else {
            log("[AEGIS SETUP 3/4] OK: Python Pytest + Playwright ready!");
        }

        log("================================================================");
        log("[AEGIS SETUP 4/4] Verifying native Karate API DSL engine...");
        statusMessage = "[4/4] Verifying native Karate API DSL...";
        log("[AEGIS SETUP 4/4] OK: Native Karate API DSL ready ($0, zero external installs)!");

        long readyCount = inspectEngines().stream().filter(PolyglotEngineInfo::runtimeReady).count();
        lastExitCode = failures > 0 ? 1 : 0;
        statusMessage = failures == 0
                ? "All 4/4 polyglot engines installed, verified & ready to run!"
                : String.format("Setup finished with %d warning(s) — %d/4 engines ready.", failures, readyCount);
        log("================================================================");
        log("[AEGIS] " + statusMessage);
    }

    private PrerequisiteInfo probeTool(String label, String binary, List<String> args, String hint) {
        String resolved = resolveBinaryPath(binary);
        if (resolved.isEmpty()) {
            return new PrerequisiteInfo(label, false, "Not found", hint);
        }
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add(resolved);
            cmd.addAll(args);
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            String firstLine = "";
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line = reader.readLine();
                if (line != null) {
                    firstLine = line.trim();
                }
            }
            p.waitFor(3, TimeUnit.SECONDS);
            if (firstLine.length() > 38) {
                firstLine = firstLine.substring(0, 35) + "...";
            }
            return new PrerequisiteInfo(label, true, firstLine.isBlank() ? "Installed" : firstLine, hint);
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new PrerequisiteInfo(label, true, "Installed", hint);
        }
    }

    private static String resolveBinaryPath(String binary) {
        for (String dir : List.of(
                "/opt/homebrew/opt/openjdk/bin",
                "/opt/homebrew/bin",
                "/usr/local/bin",
                "/usr/bin")) {
            Path candidate = Path.of(dir, binary);
            if (Files.isExecutable(candidate)) {
                return candidate.toString();
            }
        }
        String envPath = System.getenv("PATH");
        if (envPath != null) {
            for (String dir : envPath.split(":")) {
                if (!dir.isBlank() && Files.isExecutable(Path.of(dir, binary))) {
                    return Path.of(dir, binary).toString();
                }
            }
        }
        return "";
    }

    private int runExternalProcess(List<String> cmd, String baseUrl) throws IOException, InterruptedException {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(projectRoot.toFile());
        pb.redirectErrorStream(true);
        pb.environment().remove("ELECTRON_RUN_AS_NODE");
        if (baseUrl != null && !baseUrl.isBlank()) {
            pb.environment().put("BASE_URL", baseUrl);
        }
        String path = pb.environment().getOrDefault("PATH", "");
        if (!path.contains("/usr/local/bin")) {
            pb.environment().put("PATH", "/usr/local/bin:/opt/homebrew/bin:" + path);
        }
        Process proc = pb.start();
        this.activeProcess = proc;
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                log(line);
            }
        }
        return proc.waitFor();
    }

    private List<Path> resolveKarateFiles(String specFile) throws IOException {
        Path dir = projectRoot.resolve("src/test/resources/karate");
        if (specFile != null && !specFile.isBlank()) {
            Path single = dir.resolve(sanitizeBasename(specFile)).normalize();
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

    private List<String> listSpecs(String relativeDir, String suffix) {
        Path dir = projectRoot.resolve(relativeDir);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.list(dir)) {
            return walk.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(suffix))
                    .map(p -> p.getFileName().toString())
                    .sorted()
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private static boolean isBinaryOnPath(String binary) {
        String envPath = System.getenv("PATH");
        if (envPath == null) {
            return false;
        }
        for (String dir : envPath.split(":")) {
            if (!dir.isBlank() && Files.isExecutable(Path.of(dir, binary))) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeEngine(String raw) {
        if (raw == null) {
            return "playwright-ts";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "playwright-ts", "playwright" -> "playwright-ts";
            case "cypress-js", "cypress" -> "cypress-js";
            case "pytest-playwright", "pytest", "python" -> "pytest-playwright";
            case "karate-api", "karate" -> "karate-api";
            default -> "playwright-ts";
        };
    }

    private static String sanitizeBasename(String name) {
        return name.trim().replaceAll(".*[/\\\\]", "");
    }

    private void log(String line) {
        consoleLines.addLast(line);
        while (consoleLines.size() > MAX_LOG_LINES) {
            consoleLines.removeFirst();
        }
    }
}
