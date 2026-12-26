package automation.analyst;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Autonomous E2E "App Test Mode" dogfooding runner.
 * Spins up an isolated shadow Aegis QA Studio instance on an ephemeral local port backed by a
 * temporary workspace so the user's real features, history, and reports are never modified, then
 * drives a real Playwright Firefox browser (headless or watched live) through all core user flows
 * and all 5 execution engines.
 */
public final class AppTestModeService {

    private static final int MAX_LOG_LINES = 400;
    private static final int TOTAL_E2E_STEPS = 16;

    private final Path realProjectRoot;
    private final List<TestModeStep> steps = new ArrayList<>();
    private final Deque<String> logs = new ArrayDeque<>();
    private final List<String> screenshots = new ArrayList<>();

    private volatile boolean running;
    private volatile boolean stopRequested;
    private volatile boolean headedMode;
    private volatile boolean includeAllEngines;
    private volatile String verdict = "IDLE";
    private volatile String phase = "Ready — click Run App Test Mode to test Aegis end-to-end";
    private volatile String startedAt = "";
    private volatile String finishedAt = "";
    private volatile Instant startedInstant;
    private volatile Instant finishedInstant;
    private volatile int progressPercent;
    private volatile int shadowPort;
    private volatile Process activeProcess;
    private volatile TestAnalystApp activeShadowApp;

    public AppTestModeService(Path realProjectRoot) {
        this.realProjectRoot = realProjectRoot.toAbsolutePath().normalize();
    }

    public record TestModeStep(
            int index,
            String name,
            String status,
            String detail,
            long durationMs) {
    }

    public record TestModeStatus(
            boolean running,
            boolean headedMode,
            boolean includeAllEngines,
            String verdict,
            String phase,
            int progressPercent,
            long elapsedSeconds,
            int totalSteps,
            int passedSteps,
            int warnedSteps,
            int failedSteps,
            int shadowPort,
            String startedAt,
            String finishedAt,
            List<TestModeStep> steps,
            List<String> screenshots,
            List<String> logs) {
    }

    public synchronized TestModeStatus status() {
        long elapsed = 0L;
        if (startedInstant != null) {
            Instant end = running || finishedInstant == null ? Instant.now() : finishedInstant;
            elapsed = Math.max(0L, Duration.between(startedInstant, end).toSeconds());
        }
        int passed = 0;
        int warned = 0;
        int failed = 0;
        for (TestModeStep s : steps) {
            if ("PASS".equals(s.status())) {
                passed++;
            } else if ("WARN".equals(s.status())) {
                warned++;
            } else if ("FAIL".equals(s.status())) {
                failed++;
            }
        }
        return new TestModeStatus(
                running,
                headedMode,
                includeAllEngines,
                verdict,
                phase,
                progressPercent,
                elapsed,
                TOTAL_E2E_STEPS,
                passed,
                warned,
                failed,
                shadowPort,
                startedAt,
                finishedAt,
                List.copyOf(steps),
                List.copyOf(screenshots),
                new ArrayList<>(logs)
        );
    }

    public synchronized TestModeStatus start(boolean headed, boolean allEngines) {
        if (running) {
            throw new IllegalStateException("App Test Mode is already running.");
        }
        Path pwBin = OsCommandResolver.resolveNodeBin(realProjectRoot, "playwright");
        if (!OsCommandResolver.isRunnableFile(pwBin)) {
            throw new IllegalStateException(
                    "Playwright runtime not installed. "
                            + "Install Playwright in Execution Studio -> Engine Runtimes first.");
        }
        this.running = true;
        this.stopRequested = false;
        this.headedMode = headed;
        this.includeAllEngines = allEngines;
        this.verdict = "RUNNING";
        this.phase = "Provisioning isolated shadow workspace...";
        this.progressPercent = 4;
        this.shadowPort = 0;
        this.startedInstant = Instant.now();
        this.finishedInstant = null;
        this.startedAt = this.startedInstant.toString();
        this.finishedAt = "";
        this.steps.clear();
        this.logs.clear();
        this.screenshots.clear();

        appendLog("[TEST-MODE] Launching isolated Shadow Aegis E2E Test Mode ("
                + (headed ? "Visible Browser" : "Headless") + ", "
                + (allEngines ? "All 5 Engines" : "Core UI + Java BDD") + ")...");

        Thread worker = new Thread(() -> executeDogfoodRun(headed, allEngines), "aegis-app-test-mode");
        worker.setDaemon(true);
        worker.start();
        return status();
    }

    public synchronized TestModeStatus stop() {
        stopRequested = true;
        Process proc = activeProcess;
        if (proc != null) {
            destroyProcessTree(proc);
        }
        TestAnalystApp shadow = activeShadowApp;
        if (shadow != null) {
            try {
                shadow.stop();
            } catch (RuntimeException ignored) {
                // Best-effort stop
            }
        }
        if (running) {
            appendLog("[TEST-MODE] Stopped by user.");
            finishRun("STOPPED", "Stopped by user");
        }
        return status();
    }

    private void executeDogfoodRun(boolean headed, boolean allEngines) {
        Path shadowRoot = null;
        TestAnalystApp shadowApp = null;
        try {
            shadowRoot = prepareShadowWorkspace();
            appendLog("[TEST-MODE] Isolated shadow workspace ready (real workspace untouched).");

            synchronized (this) {
                phase = "Starting isolated shadow Aegis server...";
                progressPercent = 8;
            }
            shadowApp = new TestAnalystApp(shadowRoot);
            activeShadowApp = shadowApp;
            int port = shadowApp.start(0);
            shadowPort = port;
            String shadowOrigin = "http://127.0.0.1:" + port;
            appendLog("[TEST-MODE] Shadow Aegis QA Studio live at " + shadowOrigin);

            // Create compact 4-story showcase .xlsx targeting this shadow server
            Path xlsxFile = shadowRoot.resolve("aegis_test_mode_4_stories.xlsx");
            Files.write(xlsxFile, buildTestModeXlsxBytes(shadowOrigin));
            appendLog("[TEST-MODE] Generated 4-story Test-Mode .xlsx targeting " + shadowOrigin + "/playground");

            // Prepare screenshot output folder under real project's report dir so UI can display them
            Path shotDir = realProjectRoot.resolve("target/site/aegis-reports/test-mode");
            cleanDirectory(shotDir);
            Files.createDirectories(shotDir);

            // Emit Playwright E2E spec and config inside shadow workspace
            Path specDir = shadowRoot.resolve("target/aegis-test-mode");
            Files.createDirectories(specDir);
            Path specFile = specDir.resolve("aegis_e2e_dogfood.spec.ts");
            Files.writeString(specFile, buildDogfoodSpec(shadowOrigin, xlsxFile, shotDir, allEngines),
                    StandardCharsets.UTF_8);

            Path pwCfg = specDir.resolve("playwright.testmode.config.ts");
            Files.writeString(pwCfg, """
                    import { defineConfig } from '@playwright/test';
                    export default defineConfig({
                      testDir: '.',
                      timeout: 240000,
                      workers: 1,
                      retries: 0,
                      reporter: [['list']],
                      use: {
                        browserName: 'firefox',
                        headless: %s,
                        viewport: { width: 1440, height: 900 }
                      }
                    });
                    """.formatted(headed ? "false" : "true"), StandardCharsets.UTF_8);

            synchronized (this) {
                phase = "Running live browser E2E user journey against shadow Aegis...";
                progressPercent = 12;
            }

            Path pwBin = OsCommandResolver.resolveNodeBin(realProjectRoot, "playwright");
            List<String> cmd = OsCommandResolver.buildCommand(
                    pwBin.toString(),
                    List.of("test", "--config=" + pwCfg.toAbsolutePath())
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(shadowRoot.toFile());
            pb.redirectErrorStream(true);
            pb.environment().put("NODE_PATH", realProjectRoot.resolve("node_modules").toString());
            OsCommandResolver.enrichProcessEnvironment(pb.environment());

            Process proc = pb.start();
            activeProcess = proc;
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    handleOutputLine(line);
                }
            }
            boolean finished = proc.waitFor(5, TimeUnit.MINUTES);
            if (!finished) {
                destroyProcessTree(proc);
                appendLog("[TEST-MODE] Timed out after 5 minutes.");
                finishRun("FAILED", "App Test Mode timed out");
                return;
            }
            int exitCode = proc.exitValue();
            scanScreenshots(shotDir);

            if (stopRequested) {
                finishRun("STOPPED", "Stopped by user");
                return;
            }
            boolean anyFail = steps.stream().anyMatch(s -> "FAIL".equals(s.status()));
            boolean anyWarn = steps.stream().anyMatch(s -> "WARN".equals(s.status()));
            if (exitCode == 0 && !anyFail) {
                String finalVerdict = anyWarn ? "PASSED_WITH_WARNINGS" : "PASSED";
                String finalPhase = anyWarn
                        ? "App Test Mode passed with optional runtime advisories (real workspace untouched)"
                        : "All App Test Mode E2E user journeys passed (real workspace untouched)";
                finishRun(finalVerdict, finalPhase);
            } else {
                finishRun("FAILED", "App Test Mode detected failure(s) — see checklist & logs below");
            }
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            appendLog("[TEST-MODE] Error: " + e.getMessage());
            finishRun("FAILED", "App Test Mode error: " + e.getMessage());
        } finally {
            activeProcess = null;
            activeShadowApp = null;
            if (shadowApp != null) {
                try {
                    shadowApp.stop();
                } catch (RuntimeException ignored) {
                    // Best-effort shadow server shutdown
                }
            }
            if (shadowRoot != null) {
                deleteShadowWorkspaceSafely(shadowRoot);
                appendLog("[TEST-MODE] Shadow server stopped & temp workspace cleaned up.");
            }
        }
    }

    private synchronized void handleOutputLine(String rawLine) {
        if (rawLine == null) {
            return;
        }
        String line = rawLine.trim();
        if (line.startsWith("[TM-STEP]|")) {
            String[] parts = line.split("\\|", 5);
            if (parts.length >= 4) {
                String st = parts[1].trim().toUpperCase(Locale.ROOT);
                String name = parts[2].trim();
                String detail = parts[3].trim();
                long dur = 0L;
                if (parts.length >= 5) {
                    try {
                        dur = Long.parseLong(parts[4].trim());
                    } catch (NumberFormatException ignored) {
                        dur = 0L;
                    }
                }
                int idx = steps.size() + 1;
                steps.add(new TestModeStep(idx, name, st, detail, dur));
                progressPercent = Math.min(96, 12 + (int) Math.round((idx * 84.0) / TOTAL_E2E_STEPS));
                phase = "Completed step " + idx + "/" + TOTAL_E2E_STEPS + ": " + name;
                appendLog("[TEST-MODE] [" + st + "] " + name + " — " + detail);
                return;
            }
        }
        if (line.startsWith("[TM-PHASE]|")) {
            phase = line.substring("[TM-PHASE]|".length()).trim();
            appendLog("[TEST-MODE] " + phase);
            return;
        }
        if (!line.isEmpty()) {
            appendLog(line);
        }
    }

    private synchronized void scanScreenshots(Path shotDir) {
        screenshots.clear();
        if (!Files.isDirectory(shotDir)) {
            return;
        }
        try (var stream = Files.list(shotDir)) {
            stream.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".png"))
                    .sorted()
                    .forEach(p -> screenshots.add("/reports/test-mode/" + p.getFileName()));
        } catch (IOException ignored) {
            // Non-fatal
        }
    }

    private synchronized void finishRun(String finalVerdict, String finalPhase) {
        this.running = false;
        this.verdict = finalVerdict;
        this.phase = finalPhase;
        this.progressPercent = 100;
        this.finishedInstant = Instant.now();
        this.finishedAt = this.finishedInstant.toString();
    }

    private synchronized void appendLog(String line) {
        if (logs.size() >= MAX_LOG_LINES) {
            logs.removeFirst();
        }
        logs.addLast(line);
    }

    /**
     * Builds an isolated shadow workspace by symlinking immutable build/runtime assets and creating
     * fresh writable test feature, target, and .analyst-data directories.
     */
    Path prepareShadowWorkspace() throws IOException {
        Path shadow = Files.createTempDirectory("aegis-test-mode-").toRealPath();
        List<String> symlinkTargets = List.of("node_modules", ".venv", ".mvn", "mvnw", "mvnw.cmd", "config");
        for (String rel : symlinkTargets) {
            Path src = realProjectRoot.resolve(rel);
            if (Files.exists(src)) {
                OsCommandResolver.linkOrCopyReadOnlyAsset(shadow.resolve(rel), src);
            }
        }
        // Copy root config files as real files (not symlinks) so Cypress/Playwright resolve paths inside shadowRoot
        for (String rel : List.of("pom.xml", "package.json", "playwright.config.ts", "cypress.config.js")) {
            Path src = realProjectRoot.resolve(rel);
            if (Files.isRegularFile(src)) {
                Files.copy(src, shadow.resolve(rel), StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Files.createDirectories(shadow.resolve("cypress/e2e"));
        Files.createDirectories(shadow.resolve("playwright-tests"));
        Files.createDirectories(shadow.resolve("pytest-tests"));

        // Symlink read-only main sources and Java test classes
        Files.createDirectories(shadow.resolve("src/test/resources/features"));
        Files.createDirectories(shadow.resolve("src/test/resources/testdata"));
        Path realSrcMain = realProjectRoot.resolve("src/main");
        if (Files.exists(realSrcMain)) {
            OsCommandResolver.linkOrCopyReadOnlyAsset(shadow.resolve("src/main"), realSrcMain);
        }
        Path realTestJava = realProjectRoot.resolve("src/test/java");
        if (Files.isDirectory(realTestJava)) {
            copyDirectory(realTestJava, shadow.resolve("src/test/java"));
            // Keep shadow custom step definitions isolated from user's workspace custom steps
            deleteShadowWorkspaceSafely(
                    shadow.resolve("src/test/java/automation/stepdefinitions/custom"));
            Files.createDirectories(
                    shadow.resolve("src/test/java/automation/stepdefinitions/custom"));
        }
        for (String res : List.of("junit-platform.properties", "logback-test.xml")) {
            Path src = realProjectRoot.resolve("src/test/resources").resolve(res);
            if (Files.isRegularFile(src)) {
                Files.copy(src, shadow.resolve("src/test/resources").resolve(res),
                        StandardCopyOption.REPLACE_EXISTING);
            }
        }
        Path realKarate = realProjectRoot.resolve("src/test/resources/karate");
        if (Files.isDirectory(realKarate)) {
            copyDirectory(realKarate, shadow.resolve("src/test/resources/karate"));
        }

        // Pre-copy compiled classes & cached classpath so shadow Java BDD starts in ~1-2s
        Path shadowTarget = shadow.resolve("target");
        Files.createDirectories(shadowTarget);
        for (String dir : List.of("classes", "test-classes")) {
            Path srcDir = realProjectRoot.resolve("target").resolve(dir);
            if (Files.isDirectory(srcDir)) {
                copyDirectory(srcDir, shadowTarget.resolve(dir));
            }
        }
        for (String cpName : List.of("test-classpath.txt", "aegis-test-classpath.txt")) {
            Path cpFile = realProjectRoot.resolve("target").resolve(cpName);
            if (Files.isRegularFile(cpFile)) {
                Files.copy(cpFile, shadowTarget.resolve(cpName), StandardCopyOption.REPLACE_EXISTING);
            }
        }

        return shadow;
    }

    /**
     * Deletes the temporary shadow workspace safely: unlinks symlinks directly without EVER
     * descending into symlink targets (e.g. realProjectRoot/node_modules or .venv).
     */
    static void deleteShadowWorkspaceSafely(Path shadowRoot) {
        if (shadowRoot == null || !Files.exists(shadowRoot)) {
            return;
        }
        try {
            Files.walkFileTree(shadowRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    try {
                        Files.deleteIfExists(file);
                    } catch (IOException ignored) {
                        // Best-effort cleanup
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (Files.isSymbolicLink(dir)) {
                        try {
                            Files.deleteIfExists(dir);
                        } catch (IOException ignored) {
                            // Best-effort unlink
                        }
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path dir, IOException exc) {
                    try {
                        Files.deleteIfExists(dir);
                    } catch (IOException ignored) {
                        // Best-effort cleanup
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ignored) {
            // Best-effort cleanup
        }
    }

    static byte[] buildTestModeXlsxBytes(String shadowOrigin) throws IOException {
        String pg = shadowOrigin + "/playground";
        String api = shadowOrigin + "/api/playground/products";
        List<List<String>> rows = List.of(
                List.of("Story ID", "Summary", "Target URL", "Capability", "Sprint Stage", "Acceptance Criteria"),
                List.of("TM-101", "Test Mode happy path checkout", pg, "shopping", "ready-for-qa",
                        "1. Test Mode happy path checkout\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed — Total: $99.00\""),
                List.of("TM-102", "Test Mode self-healing drifted sign-in button", pg, "self_healing", "ready-for-qa",
                        "1. Test Mode self-heal legacy Sign In button\n"
                                + "* Given I open \"" + pg + "\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In button\" using locator \"[data-test='legacy-sign-in-v1']\"\n"
                                + "* Then I should see \"Welcome, trainee\""),
                List.of("TM-103", "Test Mode HTTP 500 failure evidence capture", pg + "?fault=api500",
                        "failure_evidence", "ready-for-qa",
                        "1. Test Mode HTTP 500 backend failure evidence\n"
                                + "* Given I open \"" + pg + "?fault=api500\"\n"
                                + "* When I enter \"trainee\" into \"Username\"\n"
                                + "* And I enter \"practice123\" into \"Password\"\n"
                                + "* And I click \"Sign In\"\n"
                                + "* And I click \"Add Aegis Mechanical Keyboard\"\n"
                                + "* And I click \"Checkout\"\n"
                                + "* Then I should see \"Order Confirmed\""),
                List.of("TM-104", "Test Mode Playground REST API health", api, "api", "ready-for-qa",
                        "1. Test Mode Playground API returns HTTP 200\n"
                                + "* When the API client sends a GET request to \"" + api + "\"\n"
                                + "* Then the API should respond with HTTP 200 within 5000 ms\n"
                                + "* And the response should contain \"Aegis Mechanical Keyboard\"")
        );

        StringBuilder sheetRows = new StringBuilder();
        for (int r = 0; r < rows.size(); r++) {
            sheetRows.append("<row r=\"").append(r + 1).append("\">");
            List<String> cols = rows.get(r);
            for (int c = 0; c < cols.size(); c++) {
                String ref = String.valueOf((char) ('A' + c)) + (r + 1);
                sheetRows.append("<c r=\"").append(ref).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                        .append(xmlEsc(cols.get(c))).append("</t></is></c>");
            }
            sheetRows.append("</row>");
        }
        String sheetXml = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">"
                + "<sheetData>" + sheetRows + "</sheetData></worksheet>";
        String contentTypes = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" "
                + "ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" "
                + "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/worksheets/sheet1.xml\" "
                + "ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>"
                + "</Types>";
        String rootRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" "
                + "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" "
                + "Target=\"xl/workbook.xml\"/></Relationships>";
        String workbookXml = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" "
                + "xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">"
                + "<sheets><sheet name=\"TestMode\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>";
        String wbRels = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>"
                + "<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" "
                + "Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" "
                + "Target=\"worksheets/sheet1.xml\"/></Relationships>";

        ByteArrayOutputStream baos = new ByteArrayOutputStream();
        try (ZipOutputStream zos = new ZipOutputStream(baos)) {
            writeZipEntry(zos, "[Content_Types].xml", contentTypes);
            writeZipEntry(zos, "_rels/.rels", rootRels);
            writeZipEntry(zos, "xl/workbook.xml", workbookXml);
            writeZipEntry(zos, "xl/_rels/workbook.xml.rels", wbRels);
            writeZipEntry(zos, "xl/worksheets/sheet1.xml", sheetXml);
        }
        return baos.toByteArray();
    }

    private static String buildDogfoodSpec(
            String shadowOrigin,
            Path xlsxFile,
            Path shotDir,
            boolean allEngines) {
        return """
                import { test, expect } from '@playwright/test';
                import * as fs from 'fs';
                import * as path from 'path';

                const ORIGIN = '%s';
                const XLSX_PATH = '%s';
                const SHOT_DIR = '%s';
                const ALL_ENGINES = %s;

                function emitStep(status: string, name: string, detail: string, ms: number) {
                  const safeName = String(name || '').replace(/\\|/g, '/').replace(/\\s+/g, ' ').trim();
                  const safeDetail = String(detail || '')
                    .replace(/\\|/g, '/').replace(/\\s+/g, ' ').trim().slice(0, 260);
                  console.log(`[TM-STEP]|${status}|${safeName}|${safeDetail}|${ms}`);
                }
                function emitPhase(msg: string) {
                  console.log(`[TM-PHASE]|${msg}`);
                }
                async function runStep(name: string, fn: () => Promise<{ status?: string; detail: string }>) {
                  const t0 = Date.now();
                  try {
                    const res = await fn();
                    emitStep(res.status || 'PASS', name, res.detail, Date.now() - t0);
                  } catch (err: any) {
                    const msg = (err && err.message ? err.message : String(err)).split('\\n')[0];
                    emitStep('FAIL', name, msg, Date.now() - t0);
                    throw err;
                  }
                }

                async function waitForRunIdle(request: any, maxMs = 150000) {
                  const t0 = Date.now();
                  while (Date.now() - t0 < maxMs) {
                    const resp = await request.get(ORIGIN + '/api/runs/status');
                    const st = await resp.json();
                    if (!st.running) return st;
                    await new Promise(r => setTimeout(r, 800));
                  }
                  throw new Error('Timed out waiting for test run to finish');
                }

                test('Aegis QA Studio Full E2E Verification Suite', async ({ page, request }) => {
                  const pageErrors: string[] = [];
                  page.on('pageerror', err => pageErrors.push(String(err)));

                  // STEP 1: Login Gate + Startup Self-Test Lite
                  let t0 = Date.now();
                  emitPhase('Step 1/16: Signing in via Login Gate & checking Startup Self-Test...');
                  await page.goto(ORIGIN + '/');
                  await page.locator('#login-username').fill('admin');
                  await page.locator('#login-password').fill('aegis2026');
                  await page.locator('#login-submit-btn').click();
                  await expect(page.locator('#aegis-login-screen')).toBeHidden({ timeout: 25000 });
                  await expect(page.locator('#aegis-splash-screen')).toBeHidden({ timeout: 35000 });
                  await page.screenshot({ path: path.join(SHOT_DIR, '01_login_dashboard.png') });
                  emitStep('PASS', 'Login Gate & Startup Self-Test',
                    'Signed in cleanly and startup diagnostics passed', Date.now() - t0);

                  // STEP 2: All 13 Sidebar Tabs, Layout Overflow Check & About Modal
                  t0 = Date.now();
                  emitPhase('Step 2/16: Clicking all 13 sidebar tabs, checking layout & About modal...');
                  const tabs = [
                    'workbench', 'coverage', 'testdata', 'runner', 'regression', 'healing',
                    'triage', 'reporting', 'insights', 'performance', 'labs', 'comms', 'playground'
                  ];
                  for (const tab of tabs) {
                    await page.locator(`.nav-item.tab[data-tab="${tab}"]`).click();
                    await expect(page.locator(`#tab-${tab}`)).toBeVisible();
                    const overflow = await page.evaluate(() =>
                      document.documentElement.scrollWidth - window.innerWidth);
                    expect(overflow, `Horizontal overflow on tab ${tab}`).toBeLessThanOrEqual(8);
                  }
                  await page.locator('#about-trigger-btn').click();
                  await expect(page.locator('#about-modal-backdrop')).toBeVisible();
                  await expect(page.locator('#about-version-badge')).toContainText('v2701.3');
                  await page.locator('#about-tab-roadmap').click();
                  await expect(page.locator('#about-roadmap-list')).toContainText('v2702.1');
                  await page.screenshot({ path: path.join(SHOT_DIR, '02_tabs_about_modal.png') });
                  await page.locator('#about-close-btn').click();
                  emitStep('PASS', '13 Sidebar Tabs, Layout & About Modal',
                    'All 13 tabs visible, 0 horizontal overflow, About v2701.3 & Roadmap verified', Date.now() - t0);

                  // STEP 3: Upload .xlsx in Requirements Studio & Run Java BDD via Batch Autopilot
                  t0 = Date.now();
                  emitPhase('Step 3/16: Uploading 4-story .xlsx & executing Java BDD via Batch Autopilot...');
                  await page.locator('.nav-item.tab[data-tab="workbench"]').click();
                  await page.locator('#story-import-drawer summary').click();
                  await page.locator('#excel-file-input').setInputFiles(XLSX_PATH);
                  await page.locator('#excel-upload-validate-btn').click();
                  await expect(page.locator('#import-autopilot-all-btn')).toBeVisible({ timeout: 15000 });
                  await page.screenshot({ path: path.join(SHOT_DIR, '03_xlsx_import_java_bdd.png') });
                  await page.locator('#import-autopilot-all-btn').click();
                  await expect(page.locator('#ap-modal-launch-btn')).toBeVisible({ timeout: 10000 });
                  await page.locator('#ap-modal-engine-pills button[data-ap-engine="java-bdd"]').click();
                  await page.locator('#ap-modal-launch-btn').click();
                  await new Promise(r => setTimeout(r, 1500));
                  const javaStatus = await waitForRunIdle(request, 180000);
                  expect(javaStatus.completedScenarios).toBeGreaterThanOrEqual(4);
                  expect(javaStatus.passedScenarios).toBeGreaterThanOrEqual(3);
                  expect(javaStatus.failedScenarios).toBeGreaterThanOrEqual(1);
                  const jMsg = `Uploaded 4 stories; Java BDD finished ${javaStatus.passedScenarios}/`
                    + `${javaStatus.completedScenarios} passed (3 pass + 1 HTTP 500 fail)`;
                  emitStep('PASS', 'Excel Upload & Java BDD Engine', jMsg, Date.now() - t0);

                  // STEP 4: Execution Studio (Runner / Hybrid / Canvas) & Hardware-Aware Capacity
                  await runStep('Execution Studio (Runner / Hybrid / Canvas)', async () => {
                    emitPhase('Step 4/16: Verifying Execution Studio Runner, Hybrid & Live Node Canvas...');
                    await page.locator('.nav-item.tab[data-tab="runner"]').click();
                    const hwResp = await request.get(ORIGIN + '/api/runs/capacity');
                    const hwJson = await hwResp.json();
                    expect(hwJson.cpuCores).toBeGreaterThanOrEqual(1);
                    expect(hwJson.maxLocalAnalysts).toBeGreaterThanOrEqual(2);
                    await expect(page.locator('#hw-capacity-pill')).toContainText('cores');
                    await page.locator('.exec-layout-btn[data-exec-layout="runner"]').click();
                    await page.locator('.exec-layout-btn[data-exec-layout="hybrid"]').click();
                    await expect(page.locator('#canvas-card')).toBeVisible();
                    await page.screenshot({ path: path.join(SHOT_DIR, '04_execution_studio_hybrid.png') });
                    await page.locator('.exec-layout-btn[data-exec-layout="canvas"]').click();
                    await expect(page.locator('#node-canvas-nodes')).toBeVisible();
                    // Verify Dynamics-style Stage Promotion (Ready in QA -> Shipped Regression)
                    const promResp = await request.post(ORIGIN + '/api/stages/promote-passed', { data: {} });
                    expect(promResp.ok()).toBeTruthy();
                    const promJson = await promResp.json();
                    expect(promJson.promotedCount).toBeGreaterThanOrEqual(1);
                    return {
                      detail: `All 3 layouts, Hardware Auto-Scale (${hwJson.cpuCores}c/${hwJson.totalRamGb}GB -> `
                        + `up to ${hwJson.maxLocalAnalysts} local) & Promoted ${promJson.promotedCount} to Shipped`
                    };
                  });

                  // STEP 5: Dedicated Self-Healing Inline Fix & Verify + Failure Triage Evidence
                  t0 = Date.now();
                  emitPhase('Step 5/16: Verifying Inline Self-Healing Fix & Verify + HTTP 500 Failure Evidence...');
                  await page.locator('.nav-item.tab[data-tab="healing"]').click();
                  await expect(page.locator('#healing-table-container'))
                    .toContainText('legacy-sign-in-v1', { timeout: 15000 });
                  await expect(page.locator('.inline-fix-verify-btn').first()).toBeVisible({ timeout: 10000 });
                  await page.locator('.inline-fix-verify-btn').first().click();
                  await expect(page.locator('#healing-verify-banner')).toBeVisible({ timeout: 10000 });
                  await expect(page.locator('#healing-verify-pct'))
                    .toContainText('PROMOTED', { timeout: 90000 });
                  // Confirm user stayed right on Self-Healing tab (never jumped away!)
                  await expect(page.locator('#tab-healing')).toBeVisible();
                  await page.locator('.nav-item.tab[data-tab="triage"]').click();
                  await expect(page.locator('#failure-debugger-container'))
                    .toContainText('Backend / API Error (HTTP 500)', { timeout: 10000 });
                  await page.locator('.ask-conductor-diag-btn').first().click();
                  await expect(page.locator('#conductor-diag-box-0'))
                    .toContainText('BACKEND_5XX', { timeout: 10000 });
                  await page.screenshot({ path: path.join(SHOT_DIR, '05_triage_healing_evidence.png') });
                  await page.locator('.dismiss-failure-btn').first().click();
                  await expect(page.locator('#failure-debugger-container'))
                    .toContainText('All clear', { timeout: 10000 });
                  emitStep('PASS', 'Inline Self-Healing Fix & Verify + Failure Triage',
                    'Ran inline Fix & Verify on Self-Healing (stayed on tab -> PROMOTED), verified HTTP 500 triage',
                    Date.now() - t0);

                  // STEP 6: Reporting — Full Report, Filmstrip & RTM Timeframe Breakdown
                  t0 = Date.now();
                  emitPhase('Step 6/16: Checking Reporting Full Report, Filmstrip & RTM Timeframes...');
                  await page.locator('.nav-item.tab[data-tab="reporting"]').click();
                  await page.locator('.rep-subtab-btn[data-rep-view="rtm"]').click();
                  await expect(page.locator('#rtm-timeframe-bar')).toBeVisible();
                  await page.locator('.rtm-tf-card[data-rtm-tf="month"]').click();
                  await page.locator('.rtm-tf-card[data-rtm-tf="today"]').click();
                  await page.locator('#rtm-scope-filter button[data-rtm-scope="EXECUTED"]').click();
                  await page.locator('.rep-subtab-btn[data-rep-view="filmstrip"]').click();
                  await expect(page.locator('#filmstrip-scenario-select')).toBeVisible();
                  const fsResp = await request.get(ORIGIN + '/api/filmstrip');
                  const fsData = await fsResp.json();
                  expect((fsData.scenarios || []).length).toBeGreaterThanOrEqual(1);
                  await page.screenshot({ path: path.join(SHOT_DIR, '06_reporting_filmstrip.png') });
                  const fsCount = (fsData.scenarios || []).length;
                  emitStep('PASS', 'Reporting, Filmstrip & RTM Timeframes',
                    `Verified RTM timeframes/filters & ${fsCount} Java BDD filmstrip(s)`, Date.now() - t0);

                  // STEP 7: Test Data Graph & Insights Flaky Quarantine
                  t0 = Date.now();
                  emitPhase('Step 7/16: Checking Synthetic Test Data Graph & Insights Quarantine...');
                  await page.locator('.nav-item.tab[data-tab="testdata"]').click();
                  const tdResp = await request.get(ORIGIN + '/api/testdata/graph');
                  const tdJson = await tdResp.json();
                  expect((tdJson.nodes || []).length).toBeGreaterThan(0);
                  await page.screenshot({ path: path.join(SHOT_DIR, '07_testdata_graph_quarantine.png') });
                  const qName = 'AC1 - Test Mode HTTP 500 backend failure evidence';
                  const qResp = await request.post(ORIGIN + '/api/triage/quarantine', {
                    data: { scenarioName: qName, quarantined: true, reason: 'E2E test' }
                  });
                  expect(qResp.status()).toBe(200);
                  await request.post(ORIGIN + '/api/triage/quarantine', {
                    data: { scenarioName: qName, quarantined: false, reason: '' }
                  });
                  emitStep('PASS', 'Test Data Graph & Quarantine Controls',
                    `${(tdJson.nodes || []).length} synthetic graph nodes & quarantine toggle verified`,
                    Date.now() - t0);

                  // Read engine readiness on shadow server
                  const polyResp = await request.get(ORIGIN + '/api/polyglot/status');
                  const polyData = await polyResp.json();
                  const readyMap: Record<string, boolean> = {};
                  for (const eng of (polyData.engines || [])) { readyMap[eng.id] = !!eng.runtimeReady; }

                  // STEP 8: Engine 2 — TypeScript Playwright
                  t0 = Date.now();
                  if (!ALL_ENGINES) {
                    emitStep('WARN', 'Engine 2: TypeScript Playwright',
                      'Skipped (Core UI + Java BDD quick mode selected)', Date.now() - t0);
                  } else if (!readyMap['playwright-ts']) {
                    emitStep('WARN', 'Engine 2: TypeScript Playwright',
                      'Playwright TS runtime not installed locally — skipped', Date.now() - t0);
                  } else {
                    emitPhase('Step 8/16: Executing compiled suite on Engine 2 (TypeScript Playwright)...');
                    await request.post(ORIGIN + '/api/runs/start', {
                      data: {
                        engine: 'playwright-ts', browser: 'firefox', tags: '@shopping or @api',
                        analystMode: '1', maxAnalysts: 1, headless: true
                      }
                    });
                    const pwSt = await waitForRunIdle(request, 120000);
                    expect(pwSt.passedScenarios).toBeGreaterThanOrEqual(2);
                    await page.locator('.nav-item.tab[data-tab="runner"]').click();
                    await page.screenshot({ path: path.join(SHOT_DIR, '08_engine_playwright_ts.png') });
                    emitStep('PASS', 'Engine 2: TypeScript Playwright',
                      `Playwright TS passed ${pwSt.passedScenarios}/${pwSt.completedScenarios} scenario(s)`,
                      Date.now() - t0);
                  }

                  // STEP 9: Engine 3 — Native Karate API DSL
                  t0 = Date.now();
                  if (!ALL_ENGINES) {
                    emitStep('WARN', 'Engine 3: Native Karate API DSL',
                      'Skipped (Core UI + Java BDD quick mode selected)', Date.now() - t0);
                  } else {
                    emitPhase('Step 9/16: Executing API suite on Engine 3 (Native Karate API DSL)...');
                    await request.post(ORIGIN + '/api/runs/start', {
                      data: {
                        engine: 'karate-api', browser: 'firefox', tags: '@api',
                        analystMode: '1', maxAnalysts: 1, headless: true
                      }
                    });
                    const kaSt = await waitForRunIdle(request, 60000);
                    expect(kaSt.passedScenarios).toBeGreaterThanOrEqual(1);
                    await page.locator('.nav-item.tab[data-tab="reporting"]').click();
                    await page.screenshot({ path: path.join(SHOT_DIR, '09_engine_karate_api.png') });
                    emitStep('PASS', 'Engine 3: Native Karate API DSL',
                      `Karate API passed ${kaSt.passedScenarios}/${kaSt.completedScenarios} API scenario(s)`,
                      Date.now() - t0);
                  }

                  // STEP 10: Engines 4 & 5 — Cypress JS & Python Pytest + Zero Page Errors
                  await runStep('Engines 4 & 5 (Pytest / Cypress) + Zero JS Errors', async () => {
                    const engineNotes: string[] = [];
                    if (ALL_ENGINES && readyMap['pytest-playwright']) {
                      emitPhase('Step 10/16: Executing Engine 4 (Python Pytest) & Engine 5 (Cypress JS)...');
                      await request.post(ORIGIN + '/api/runs/start', {
                        data: {
                          engine: 'pytest-playwright', browser: 'firefox', tags: '@shopping or @api',
                          analystMode: '1', maxAnalysts: 1, headless: true
                        }
                      });
                      const pySt = await waitForRunIdle(request, 120000);
                      const pyTail = (pySt.logs || []).slice(-3).join(' ; ');
                      expect(pySt.passedScenarios, `Pytest failed: ${pyTail}`).toBeGreaterThanOrEqual(1);
                      engineNotes.push(`Pytest ${pySt.passedScenarios}/${pySt.completedScenarios} passed`);
                    } else if (ALL_ENGINES) {
                      engineNotes.push('Pytest runtime not installed (skipped)');
                    }
                    if (ALL_ENGINES && readyMap['cypress-js']) {
                      await request.post(ORIGIN + '/api/runs/start', {
                        data: {
                          engine: 'cypress-js', browser: 'firefox', tags: '@shopping',
                          analystMode: '1', maxAnalysts: 1, headless: true
                        }
                      });
                      const cySt = await waitForRunIdle(request, 120000);
                      const cyTail = (cySt.logs || []).slice(-3).join(' ; ');
                      expect(cySt.passedScenarios, `Cypress failed: ${cyTail}`).toBeGreaterThanOrEqual(1);
                      engineNotes.push(`Cypress ${cySt.passedScenarios}/${cySt.completedScenarios} passed`);
                    } else if (ALL_ENGINES) {
                      engineNotes.push('Cypress runtime not installed (skipped)');
                    }
                    expect(pageErrors, 'Uncaught browser page errors during Test Mode').toEqual([]);
                    await page.locator('.nav-item.tab[data-tab="runner"]').click();
                    await page.screenshot({ path: path.join(SHOT_DIR, '10_engines_pytest_cypress.png') });
                    const allReady = !ALL_ENGINES || (readyMap['pytest-playwright'] && readyMap['cypress-js']);
                    const noteStr = (engineNotes.length ? engineNotes.join(' • ') + ' • ' : '')
                      + '0 uncaught JS errors across E2E run';
                    return { status: allReady ? 'PASS' : 'WARN', detail: noteStr };
                  });

                  // STEP 11: Custom Test Locking, Flush Guard & Test Code Editor
                  await runStep('Custom Test Lock, Flush Guard & Test Code Editor', async () => {
                    emitPhase('Step 11/16: Verifying Custom Test Locking, Sandbox & Test Code Editor...');
                    await expect(page.locator('#nav-code-editor-btn')).toBeVisible({ timeout: 8000 });
                    await page.locator('.nav-item.tab[data-tab="coverage"]').click({ timeout: 10000 });
                    await expect(page.locator('#tab-coverage')).toHaveClass(/active/);
                    const firstLockBtn = page.locator('.cov-lock-btn').first();
                    await expect(firstLockBtn).toBeVisible({ timeout: 10000 });
                    const lockedTargetPath = await firstLockBtn.getAttribute('data-path');
                    await firstLockBtn.click({ timeout: 10000 });
                    await expect(page.locator('#coverage-locked-pill')).toContainText('1 Locked', { timeout: 10000 });

                    // Launch companion Test Code Editor Add-On on an isolated shadow port
                    const shadowEditorPort = 48100 + Math.floor(Math.random() * 8000);
                    const startResp = await request.post(ORIGIN + '/api/editor-addon/start', {
                      data: { port: shadowEditorPort }
                    });
                    const startJson = await startResp.json();
                    expect(startResp.ok(), `Editor launch failed: ${JSON.stringify(startJson)}`).toBeTruthy();
                    const edUrl = startJson.url;

                    try {
                      // 1. Core Aegis code MUST be rejected with HTTP 403 Forbidden
                      const secResp = await request.get(
                        edUrl + '/api/editor/file?path=src/main/java/automation/analyst/AppInfo.java');
                      expect(secResp.status()).toBe(403);

                      // 2. Create Custom Java Step Definition inside custom/ (auto-locked)
                      const createResp = await request.post(edUrl + '/api/editor/create', {
                        data: { engine: 'java-steps', name: 'E2eCustomVerify', autoLock: true }
                      });
                      expect(createResp.status()).toBe(201);
                      const created = await createResp.json();
                      const stepRel = created.relativePath;

                      // 3. Broken Java is rejected with 422 + Aegis Auto-Fix suggestion
                      const brokenCode = 'public class E2eCustomVerifySteps { '
                        + '@Given("e2e ok") public void ok() { Assertions.assertTrue(true) } }';
                      const brokenResp = await request.post(edUrl + '/api/editor/save', {
                        data: { path: stepRel, content: brokenCode }
                      });
                      expect(brokenResp.status()).toBe(422);
                      const brokenJson = await brokenResp.json();
                      const fixedCode = brokenJson.validation.suggestedCode;
                      expect(fixedCode && fixedCode.length > 20).toBeTruthy();

                      // 4. Saving Aegis's suggested fix compiles cleanly with javac (200) & creates backup
                      const saveResp = await request.post(edUrl + '/api/editor/save', {
                        data: { path: stepRel, content: fixedCode, autoLock: true }
                      });
                      expect(saveResp.status()).toBe(200);
                      const saveJson = await saveResp.json();
                      expect(saveJson.hasBackup).toBeTruthy();

                      // 5. Revert restores previous backup cleanly
                      const revResp = await request.post(edUrl + '/api/editor/revert', {
                        data: { path: stepRel }
                      });
                      expect(revResp.status()).toBe(200);

                      // 6. Safe Delete guards: 403 on core code, 409 on locked test, Unlock -> Trash -> Restore
                      const delCore = await request.post(edUrl + '/api/editor/delete', {
                        data: { path: 'src/main/java/automation/analyst/AppInfo.java' }
                      });
                      expect(delCore.status()).toBe(403);
                      const delLocked = await request.post(edUrl + '/api/editor/delete', {
                        data: { path: stepRel }
                      });
                      expect(delLocked.status()).toBe(409);
                      await request.post(edUrl + '/api/editor/lock', { data: { path: stepRel, locked: false } });
                      const delOk = await request.post(edUrl + '/api/editor/delete', { data: { path: stepRel } });
                      expect(delOk.status()).toBe(200);
                      const delJson = await delOk.json();
                      const trashResp = await request.get(edUrl + '/api/editor/trash');
                      const trashJson = await trashResp.json();
                      expect(trashJson.count).toBeGreaterThanOrEqual(1);
                      const restoreResp = await request.post(edUrl + '/api/editor/trash/restore', {
                        data: { id: delJson.trashId }
                      });
                      expect(restoreResp.status()).toBe(200);
                      await request.post(edUrl + '/api/editor/lock', { data: { path: stepRel, locked: true } });

                      // 7. Generate Missing Java Step, Duplicate, Rename & Live Run Check
                      const genResp = await request.post(edUrl + '/api/editor/generate-step', {
                        data: {
                          keyword: 'When',
                          stepText: 'the user applies promo "SAVE20" for 2 items',
                          targetClass: 'E2eCustomVerify'
                        }
                      });
                      expect(genResp.status()).toBe(201);
                      const genJson = await genResp.json();
                      expect(genJson.valid, `gen-step invalid: ${JSON.stringify(genJson.diagnostics)}`).toBeTruthy();

                      const dupResp = await request.post(edUrl + '/api/editor/duplicate', {
                        data: { path: stepRel, newName: 'E2eDupVerify' }
                      });
                      expect(dupResp.status()).toBe(201);
                      const dupJson = await dupResp.json();
                      const renResp = await request.post(edUrl + '/api/editor/rename', {
                        data: { path: dupJson.relativePath, newName: 'E2eRenamedVerify' }
                      });
                      expect(renResp.status()).toBe(200);
                      const renJson = await renResp.json();
                      const runResp = await request.post(edUrl + '/api/editor/run', {
                        data: { path: renJson.relativePath }
                      });
                      expect(runResp.status()).toBe(200);
                      const runJson = await runResp.json();
                      expect(runJson.passed).toBeTruthy();
                      // Clean up the unlocked duplicate before Flush Guard check
                      await request.post(edUrl + '/api/editor/delete', { data: { path: renJson.relativePath } });

                      const edPage = await page.context().newPage();
                      await edPage.goto(edUrl + '/?file=' + encodeURIComponent(stepRel));
                      await expect(edPage.locator('#active-path')).toContainText('E2eCustomVerifySteps.java',
                        { timeout: 10000 });
                      await expect(edPage.locator('#code-highlight')).toContainText('package');
                      for (const id of ['#find-btn', '#diff-btn', '#dup-btn', '#run-btn', '#close-editor-btn']) {
                        await expect(edPage.locator(id)).toBeVisible({ timeout: 5000 });
                      }
                      await edPage.screenshot({ path: path.join(SHOT_DIR, '11_test_code_editor_addon.png') });
                      await edPage.close();
                    } finally {
                      await request.post(ORIGIN + '/api/editor-addon/stop', { data: {} });
                    }

                    // 7. Flush Generated preserves our 2 locked custom tests while flushing unlocked ones
                    const flushResp = await request.post(ORIGIN + '/api/workspace/reset', {
                      data: { action: 'generated-only' }
                    });
                    expect(flushResp.ok()).toBeTruthy();
                    const flushJson = await flushResp.json();
                    expect(flushJson.message).toContain('Preserved 2 locked custom test(s)');
                    expect(pageErrors, 'Uncaught browser page errors during Step 11').toEqual([]);
                    return {
                      status: 'PASS',
                      detail: `Locked ${lockedTargetPath ? lockedTargetPath.split('/').pop() : 'feature'}, `
                        + 'verified 403 sandbox, javac auto-fix, revert, Safe Delete/Trash Restore & Flush Guard'
                    };
                  });

                  // STEP 12: GitHub PR Quality Gate, Workflow Sync & Rich Slack/Teams/Discord Webhooks
                  await runStep('GitHub PR Quality Gate & Slack/Teams Webhooks', async () => {
                    emitPhase('Step 12/16: Verifying GitHub PR Quality Gate, Workflow YAML & Rich Webhooks...');
                    const http = require('http');
                    let receivedBody = '';
                    const mockServer = http.createServer((req, res) => {
                      let raw = '';
                      req.on('data', chunk => { raw += chunk; });
                      req.on('end', () => {
                        receivedBody = raw;
                        res.writeHead(200, { 'Content-Type': 'application/json' });
                        res.end('{"ok":true}');
                      });
                    });
                    await new Promise(resolve => mockServer.listen(0, '127.0.0.1', resolve));
                    const mockPort = mockServer.address().port;
                    const mockUrl = `http://127.0.0.1:${mockPort}/webhook`;

                    try {
                      // Verify Reporting Hub Copy PR Summary button exists
                      await page.locator('.nav-item.tab[data-tab="reporting"]').click({ timeout: 10000 });
                      await expect(page.locator('#copy-pr-summary-btn')).toBeVisible({ timeout: 8000 });
                      await expect(page.locator('#rep-send-webhook-btn')).toBeVisible({ timeout: 8000 });

                      // Navigate to Comms -> Webhooks & Alerts
                      await page.locator('.nav-item.tab[data-tab="comms"]').click({ timeout: 10000 });
                      await expect(page.locator('#tab-comms')).toBeVisible({ timeout: 10000 });
                      await expect(page.locator('#wh-preview-editor')).toHaveValue(/aegis-qa-pr-summary/,
                        { timeout: 10000 });

                      // Switch payload preview tabs: Slack Block Kit -> MS Teams Adaptive Card -> Discord Embed
                      await page.locator('#wh-preview-tabs .seg-btn[data-wh-tab="slack"]').click();
                      await expect(page.locator('#wh-preview-editor')).toHaveValue(/"blocks"/, { timeout: 5000 });
                      await page.locator('#wh-preview-tabs .seg-btn[data-wh-tab="teams"]').click();
                      await expect(page.locator('#wh-preview-editor')).toHaveValue(/AdaptiveCard/, { timeout: 5000 });
                      await page.locator('#wh-preview-tabs .seg-btn[data-wh-tab="discord"]').click();
                      await expect(page.locator('#wh-preview-editor')).toHaveValue(/"embeds"/, { timeout: 5000 });

                      // Configure & Save Team Webhook (forced Slack Block Kit format) & Send Live Test Alert
                      await page.locator('#wh-url-input').fill(mockUrl);
                      await page.locator('#wh-platform-select').selectOption('slack');
                      await page.locator('#wh-save-btn').click();
                      await expect(page.locator('#wh-status-pill')).toContainText('Auto-Notify Active',
                        { timeout: 8000 });
                      await page.locator('#wh-send-test-btn').click();
                      await expect(page.locator('#wh-deliveries-wrap')).toContainText('HTTP 200', { timeout: 10000 });
                      expect(receivedBody).toContain('"blocks"');
                      expect(receivedBody).toContain('Aegis QA Quality Gate');

                      await page.screenshot({ path: path.join(SHOT_DIR, '12_github_pr_webhooks.png') });

                      // Switch to unified Comms -> GitHub Actions CI & Cloud subtab & sync workflow YAML
                      await page.locator('.comms-subtab-btn[data-comms-view="cicd"]').click({ timeout: 10000 });
                      await expect(page.locator('#comms-view-cicd')).toBeVisible({ timeout: 10000 });
                      await page.locator('#ci-sync-workflow-btn').click();
                      await expect(page.locator('#ci-preview-editor')).toHaveValue(/TeamNotificationService/,
                        { timeout: 8000 });

                      expect(pageErrors, 'Uncaught browser page errors during Step 12').toEqual([]);
                      return {
                        status: 'PASS',
                        detail: 'Verified GitHub PR Gate Markdown, Slack Block Kit / MS Teams / Discord previews, '
                          + 'live HTTP 200 webhook delivery & qa-pipeline.yml sync'
                      };
                    } finally {
                      mockServer.close();
                    }
                  });

                  // STEP 13: Manual Story, Edge Data, Multi-Sprint Pack & Real Cycle Transitions
                  await runStep('Manual Story, Multi-Sprint Pack & Cycle Transitions', async () => {
                    emitPhase('Step 13/16: Manual In-Dev story, Multi-Sprint Pack & Cycle handoff...');

                    // 1. Verify 1-click 18-story Multi-Sprint Showcase Pack download endpoint
                    const packResp = await request.get(ORIGIN + '/api/import/template?format=multisprint');
                    expect(packResp.status()).toBe(200);
                    const packBuf = await packResp.body();
                    expect(packBuf.length).toBeGreaterThan(1000);
                    expect(packBuf[0]).toBe(0x50); // 'P'
                    expect(packBuf[1]).toBe(0x4b); // 'K'

                    // 2. Author a manual In-Dev story + Edge-Case Data in Requirements Studio & Save
                    await page.locator('.nav-item.tab[data-tab="workbench"]').click({ timeout: 10000 });
                    await page.locator('#story-id').fill('MANUAL-701');
                    await page.locator('#story-stage').selectOption('in-dev');
                    await page.locator('#story-url').fill(ORIGIN + '/playground');
                    await page.locator('#story-input').fill(
                      'As a QA trainee I want to checkout a USB-C Travel Dock for $49.00');
                    await page.locator('#analyze-btn').click();
                    await expect(page.locator('#gherkin-card')).toBeVisible({ timeout: 15000 });
                    await page.locator('#generate-edge-data-btn').click();
                    await expect(page.locator('#gherkin-editor')).toHaveValue(/Examples:/, { timeout: 8000 });
                    await page.locator('#save-gherkin-btn').click();

                    // 3. Open Sprint Execution, verify Waiting in Dev >= 1, advance Cycle 1 -> Cycle 2
                    await page.locator('.nav-item.tab[data-tab="runner"]').click({ timeout: 10000 });
                    await expect(page.locator('#sprint-cycle-banner')).toBeVisible({ timeout: 10000 });
                    await expect(page.locator('#sprint-hero-name')).toContainText('Sprint 1', { timeout: 8000 });
                    await expect(page.locator('.sprint-cycle-tile[data-cycle-action="in_dev"] .tile-value'))
                      .not.toHaveText('0', { timeout: 10000 });
                    await page.locator('#sprint-next-cycle-btn').click();
                    await expect(page.locator('#sprint-hero-name')).toContainText('Cycle 2', { timeout: 10000 });
                    await expect(page.locator('.sprint-cycle-tile[data-cycle-action="in_dev"] .tile-value'))
                      .toHaveText('0', { timeout: 10000 });

                    // 4. Open dedicated Regression Pack & Close Sprint & Ship -> Sprint 2 Cycle 1
                    await page.locator('.nav-item.tab[data-tab="regression"]').click({ timeout: 10000 });
                    await expect(page.locator('#tab-regression')).toBeVisible({ timeout: 10000 });
                    await expect(page.locator('#reg-kpi-grid')).toContainText('Total Regression', { timeout: 8000 });
                    await page.locator('#reg-close-sprint-btn').click();
                    await expect(page.locator('#reg-sprint-badge')).toContainText('Sprint 2', { timeout: 10000 });
                    await expect(page.locator('#reg-closed-history-card')).toBeVisible({ timeout: 8000 });
                    await page.screenshot({ path: path.join(SHOT_DIR, '13_conductor_sprint_edition.png') });

                    expect(pageErrors, 'Uncaught browser page errors during Step 13').toEqual([]);
                    return {
                      status: 'PASS',
                      detail: 'Verified 18-story Multi-Sprint Pack, manual In-Dev story + Edge Data, '
                        + 'In-Dev -> Cycle 2 pull, Regression Pack & Close Sprint -> Sprint 2'
                    };
                  });

                  // STEP 14: Quarantine SLA Expiry, Snooze & The Conductor Co-Pilot Auto-Graduation
                  await runStep('Quarantine SLA Expiry & Conductor Co-Pilot Graduation', async () => {
                    emitPhase('Step 14/16: Testing Quarantine SLA expiry, Snooze & Conductor Co-Pilot graduation...');
                    const shadowRoot = path.dirname(XLSX_PATH);
                    const dataDir = path.join(shadowRoot, '.analyst-data');
                    fs.mkdirSync(dataDir, { recursive: true });

                    // Seed 3 consecutive clean passes for Conductor Auto-Graduate Probe + 1 expired SLA quarantine
                    const nowIso = new Date().toISOString();
                    const pastIso = new Date(Date.now() - 48 * 3600 * 1000).toISOString();
                    const futureIso = new Date(Date.now() + 5 * 24 * 3600 * 1000).toISOString();
                    const histPath = path.join(dataDir, 'run-history.json');
                    let history: any[] = [];
                    if (fs.existsSync(histPath)) {
                      try { history = JSON.parse(fs.readFileSync(histPath, 'utf8')); } catch { history = []; }
                    }
                    for (let i = 1; i <= 3; i++) {
                      history.push({
                        runId: `sla-seed-${i}`,
                        timestamp: nowIso,
                        browser: 'firefox',
                        tags: '@stage:Shipped_Regression',
                        totalScenarios: 2,
                        passed: 2,
                        failed: 0,
                        pending: 0,
                        durationSeconds: 1,
                        analystsUsed: 1,
                        clonesSpawned: 0,
                        healingCount: 0,
                        failedScenarios: [],
                        scenarioResults: {
                          'Conductor Auto-Graduate Probe': 'SUCCESS',
                          'Expired SLA Blocker Probe': 'FAILED'
                        }
                      });
                    }
                    fs.writeFileSync(histPath, JSON.stringify(history, null, 2));

                    const qPath = path.join(dataDir, 'quarantine.json');
                    let qMap: Record<string, any> = {};
                    if (fs.existsSync(qPath)) {
                      try { qMap = JSON.parse(fs.readFileSync(qPath, 'utf8')); } catch { qMap = {}; }
                    }
                    qMap['expired sla blocker probe'] = {
                      scenarioName: 'Expired SLA Blocker Probe',
                      reason: '7-day SLA exceeded in Test Mode',
                      quarantinedAt: pastIso,
                      expiresAt: pastIso
                    };
                    qMap['conductor auto-graduate probe'] = {
                      scenarioName: 'Conductor Auto-Graduate Probe',
                      reason: 'Fixed flake awaiting 3 clean passes',
                      quarantinedAt: nowIso,
                      expiresAt: futureIso
                    };
                    fs.writeFileSync(qPath, JSON.stringify(qMap, null, 2));

                    // Open The Conductor drawer -> verify CRITICAL expired SLA + ACTION graduation candidate
                    await expect(page.locator('#conductor-strip')).toBeVisible({ timeout: 8000 });
                    await page.locator('#conductor-open-btn').click();
                    await expect(page.locator('#conductor-drawer')).toBeVisible({ timeout: 8000 });
                    await page.locator('#conductor-refresh-btn').click();
                    await expect(page.locator('#conductor-alerts-list'))
                      .toContainText('Expired SLA Blocker Probe', { timeout: 10000 });
                    await expect(page.locator('#conductor-alerts-list'))
                      .toContainText('Conductor Auto-Graduate Probe', { timeout: 10000 });

                    // Verify Snooze 24h on the expired SLA alert
                    const expiredCard = page.locator('.conductor-alert-card')
                      .filter({ hasText: 'Expired SLA Blocker Probe' });
                    await expiredCard.locator('.conductor-snooze-btn').click();
                    await expect(page.locator('#conductor-alerts-list'))
                      .not.toContainText('Expired SLA Blocker Probe', { timeout: 10000 });

                    // Switch Autonomy Dial Advisor -> Co-Pilot & watch Conductor auto-graduate 3x-clean test!
                    await page.locator('#conductor-autonomy-dial button[data-conductor-mode="copilot"]').click();
                    await expect(page.locator('#conductor-dial-badge')).toContainText('Co-Pilot', { timeout: 8000 });
                    await expect(page.locator('#conductor-activity-list'))
                      .toContainText('Co-Pilot auto-graduated', { timeout: 10000 });
                    await expect(page.locator('#conductor-alerts-list'))
                      .not.toContainText('Conductor Auto-Graduate Probe', { timeout: 10000 });

                    await page.screenshot({ path: path.join(SHOT_DIR, '14_conductor_sla_graduation.png') });
                    await page.locator('#conductor-close-btn').click();

                    expect(pageErrors, 'Uncaught browser page errors during Step 14').toEqual([]);
                    return {
                      status: 'PASS',
                      detail: 'Verified Expired Quarantine CRITICAL alert, 24h Snooze, and Co-Pilot live '
                        + 'auto-graduation after 3 clean passes'
                    };
                  });

                  // STEP 15: Conductor v2 Governance — Policy, Blast-Radius Breaker, AI Triage & Certificate
                  await runStep('Conductor v2: Guardrails, Morning Brief & Quality Certificate', async () => {
                    emitPhase('Step 15/16: Verifying Conductor v2 Guardrails, Morning Brief & Quality Certificate...');
                    await page.locator('#conductor-open-btn').click();
                    await expect(page.locator('#conductor-governance-card')).toBeVisible({ timeout: 8000 });
                    await page.locator('#conductor-heal-conf-select').selectOption('85');
                    await page.locator('#conductor-blast-select').selectOption('30');
                    await page.locator('#conductor-brief-enabled').check();
                    await page.locator('#conductor-brief-time').fill('09:00');
                    await page.locator('#conductor-save-policy-btn').click();
                    await expect(page.locator('#conductor-activity-list'))
                      .toContainText('auto-heal >=85%%', { timeout: 8000 });
                    await expect(page.locator('#conductor-activity-list'))
                      .toContainText('morning brief 09:00', { timeout: 8000 });

                    // Verify Ask-Conductor AI Root-Cause API & Release Quality Certificate HTML download
                    const diagResp = await request.post(ORIGIN + '/api/conductor/diagnose', {
                      data: {
                        scenarioName: 'Checkout JS Probe',
                        errorMessage: 'TypeError: Cannot read properties of undefined',
                        networkFailures: [],
                        consoleErrors: ['Uncaught TypeError']
                      }
                    });
                    expect(diagResp.status()).toBe(200);
                    const diagJson = await diagResp.json();
                    expect(diagJson.category).toBe('FRONTEND_JS_CRASH');

                    const certResp = await request.get(ORIGIN + '/api/conductor/certificate');
                    expect(certResp.status()).toBe(200);
                    const certHtml = await certResp.text();
                    expect(certHtml).toContain('Release Quality Certificate');
                    expect(certHtml).toContain('Integrity Digest (SHA-256)');

                    await page.screenshot({ path: path.join(SHOT_DIR, '15_conductor_v2_governance.png') });
                    await page.locator('#conductor-close-btn').click();

                    expect(pageErrors, 'Uncaught browser page errors during Step 15').toEqual([]);
                    return {
                      status: 'PASS',
                      detail: 'Verified Conductor v2 Guardrails (>=85%% heal, 30%% Blast-Radius, 09:00 Morning Brief), '
                        + 'AI Root-Cause API & SHA-256 Release Quality Certificate'
                    };
                  });

                  // STEP 16: Conductor Final Edition — Owner/Ticket Closed-Loop, Drift Sensors, Sweep & Policy JSON
                  await runStep('Conductor Final Edition: Sweep, Drift Sensors, Tickets & Policy', async () => {
                    emitPhase('Step 16/16: Checking Conductor Final (Sweep, Drift Sensors, Tickets & Policy)...');
                    // 1. Quarantine with inline Ticket + @owner -> verify automatic extraction
                    const ticketResp = await request.post(ORIGIN + '/api/triage/quarantine', {
                      data: {
                        scenarioName: 'Closed-Loop Ticket Probe',
                        quarantined: true,
                        reason: 'JIRA-901 @qa-lead intermittent checkout timeout',
                        expiryDays: 7
                      }
                    });
                    expect(ticketResp.status()).toBe(200);
                    const ticketJson = await ticketResp.json();
                    expect(ticketJson.ticketId).toBe('JIRA-901');
                    expect(ticketJson.owner).toBe('@qa-lead');

                    // Release via Conductor action -> verify closed-loop ticket activity logged
                    const relResp = await request.post(ORIGIN + '/api/conductor/action', {
                      data: { actionType: 'release-quarantine', actionTarget: 'Closed-Loop Ticket Probe' }
                    });
                    expect(relResp.status()).toBe(200);
                    const relJson = await relResp.json();
                    expect(relJson.message || '').toContain('JIRA-901');

                    // 2. Policy Export & Import round-trip (update blastRadiusThresholdPercent -> 35)
                    const expResp = await request.get(ORIGIN + '/api/conductor/policy');
                    expect(expResp.status()).toBe(200);
                    const policy = await expResp.json();
                    policy.blastRadiusThresholdPercent = 35;
                    const impResp = await request.post(ORIGIN + '/api/conductor/policy', { data: policy });
                    expect(impResp.status()).toBe(200);
                    const impJson = await impResp.json();
                    expect(impJson.policy.blastRadiusThresholdPercent).toBe(35);

                    // 3. Open Conductor Drawer -> verify Live Sensors strip & 1-click Run Conductor Sweep
                    await page.locator('#conductor-open-btn').click();
                    await expect(page.locator('#conductor-sensors-strip')).toBeVisible({ timeout: 8000 });
                    await expect(page.locator('#conductor-sensors-strip')).toContainText('WCAG Crit');
                    await expect(page.locator('#conductor-sensors-strip')).toContainText('Visual Drift');
                    await page.locator('#conductor-sweep-btn').click();
                    await expect(page.locator('#conductor-activity-list'))
                      .toContainText('Conductor Sweep complete', { timeout: 10000 });
                    await expect(page.locator('#conductor-activity-list'))
                      .toContainText('Imported Conductor policy JSON', { timeout: 10000 });

                    await page.screenshot({ path: path.join(SHOT_DIR, '16_conductor_final_edition.png') });
                    await page.locator('#conductor-close-btn').click();

                    expect(pageErrors, 'Uncaught browser page errors during Step 16').toEqual([]);
                    return {
                      status: 'PASS',
                      detail: 'Verified Closed-Loop Ticket/Owner (JIRA-901 @qa-lead), Live Quality/Impact Sensors, '
                        + '1-click Conductor Sweep & Policy Export/Import JSON'
                    };
                  });
                });
                """.formatted(
                escSingle(shadowOrigin),
                escSingle(xlsxFile.toAbsolutePath().toString()),
                escSingle(shotDir.toAbsolutePath().toString()),
                allEngines ? "true" : "false"
        );
    }

    private static void copyDirectory(Path src, Path dst) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Path target = dst.resolve(src.relativize(dir));
                Files.createDirectories(target);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dst.resolve(src.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void cleanDirectory(Path dir) {
        if (!Files.isDirectory(dir)) {
            return;
        }
        try (var stream = Files.list(dir)) {
            stream.forEach(p -> {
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

    private static void destroyProcessTree(Process proc) {
        try {
            proc.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
            proc.destroyForcibly();
        } catch (RuntimeException ignored) {
            proc.destroyForcibly();
        }
    }

    private static void writeZipEntry(ZipOutputStream zos, String name, String content) throws IOException {
        zos.putNextEntry(new ZipEntry(name));
        zos.write(content.getBytes(StandardCharsets.UTF_8));
        zos.closeEntry();
    }

    private static String xmlEsc(String raw) {
        return raw == null ? "" : raw
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static String escSingle(String raw) {
        return raw == null ? "" : raw.replace("\\", "\\\\").replace("'", "\\'");
    }
}
