package automation.analyst;

import automation.analyst.TestCodeValidator.EditableFileInfo;
import automation.analyst.TestCodeValidator.ValidationResult;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Optional standalone Aegis Test Code Editor Add-On (default port 8081).
 * Strictly sandboxed to test files only (features, custom Java step definitions, Playwright TS,
 * Cypress JS, Pytest, Karate) so engineers can fine-tune tests with live javac/syntax validation
 * and Aegis auto-fix suggestions without ever touching Aegis Studio engine code.
 */
public final class TestEditorAddOnApp {

    public static final int DEFAULT_PORT = 8081;
    private static final int MAX_BODY_BYTES = 2 * 1024 * 1024;
    private static final String BACKUPS_REL = ".analyst-data/editor-backups";
    private static final String TRASH_REL = ".analyst-data/editor-trash";
    private static final Pattern SCENARIO_HEADER = Pattern.compile(
            "^\\s*Scenario(?:\\s+Outline)?:\\s*(.+)$", Pattern.MULTILINE);
    private static final Pattern QUOTED_ARG = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern INT_ARG = Pattern.compile("\\b\\d+\\b");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path projectRoot;
    private final String studioUrl;
    private final TestCodeValidator validator;
    private final CustomTestLockStore lockStore;
    private final WorkspaceScanner scanner;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(4)).build();
    private HttpServer server;
    private ExecutorService executor;

    public TestEditorAddOnApp(Path projectRoot) {
        this(projectRoot, resolveStudioUrl());
    }

    public TestEditorAddOnApp(Path projectRoot, String studioUrl) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.studioUrl = (studioUrl == null || studioUrl.isBlank())
                ? "http://localhost:8080" : studioUrl.trim().replaceAll("/+$", "");
        this.validator = new TestCodeValidator(this.projectRoot);
        this.lockStore = new CustomTestLockStore(this.projectRoot);
        this.scanner = new WorkspaceScanner(this.projectRoot);
    }

    public static void main(String[] args) throws Exception {
        int port = resolvePort();
        Path root = Path.of("").toAbsolutePath().normalize();
        TestEditorAddOnApp app = new TestEditorAddOnApp(root);
        int actualPort = app.start(port);
        System.out.println("==================================================================");
        System.out.println("  Aegis Test Code Editor Add-On (" + AppInfo.VERSION + ")");
        System.out.println("  URL:          http://localhost:" + actualPort);
        System.out.println("  Aegis Studio: " + app.studioUrl);
        System.out.println("  Sandbox:      Test files ONLY (src/main & core config blocked)");
        System.out.println("==================================================================");
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop));
    }

    public synchronized int start(int port) throws IOException {
        if (server != null) {
            return server.getAddress().getPort();
        }
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);

        server.createContext("/api/editor/health", this::handleHealth);
        server.createContext("/api/editor/files", this::handleListFiles);
        server.createContext("/api/editor/file", this::handleReadFile);
        server.createContext("/api/editor/validate", this::handleValidate);
        server.createContext("/api/editor/save", this::handleSave);
        server.createContext("/api/editor/create", this::handleCreate);
        server.createContext("/api/editor/duplicate", this::handleDuplicate);
        server.createContext("/api/editor/rename", this::handleRename);
        server.createContext("/api/editor/generate-step", this::handleGenerateStep);
        server.createContext("/api/editor/run-status", this::handleRunStatus);
        server.createContext("/api/editor/run", this::handleRunFile);
        server.createContext("/api/editor/delete", this::handleDelete);
        server.createContext("/api/editor/trash/restore", this::handleTrashRestore);
        server.createContext("/api/editor/trash", this::handleTrashList);
        server.createContext("/api/editor/revert", this::handleRevert);
        server.createContext("/api/editor/lock", this::handleLock);
        server.createContext("/api/editor/steps", this::handleSteps);
        server.createContext("/", this::handleStaticUi);

        server.start();
        return server.getAddress().getPort();
    }

    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
        if (executor != null) {
            executor.shutdownNow();
            executor = null;
        }
    }

    public int port() {
        return server == null ? 0 : server.getAddress().getPort();
    }

    // ==================== API HANDLERS ====================

    private void handleHealth(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "UP");
        payload.put("app", "Aegis Test Code Editor Add-On");
        payload.put("version", AppInfo.VERSION);
        payload.put("port", port());
        payload.put("studioUrl", studioUrl);
        payload.put("lockedCount", lockStore.count());
        payload.put("allowedRoots", TestCodeValidator.allowedRoots());
        sendJson(ex, 200, payload);
    }

    private void handleListFiles(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        List<EditableFileInfo> files = validator.listEditableFiles(lockStore);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("files", files);
        payload.put("allowedRoots", TestCodeValidator.allowedRoots());
        payload.put("lockedCount", lockStore.count());
        payload.put("trashCount", listTrashRecords().size());
        payload.put("studioUrl", studioUrl);
        sendJson(ex, 200, payload);
    }

    private void handleReadFile(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        String rawPath = queryParam(ex, "path");
        try {
            Path resolved = validator.resolveSandboxedTestPath(rawPath);
            String rel = projectRoot.relativize(resolved).toString().replace('\\', '/');
            if (!Files.isRegularFile(resolved)) {
                sendJson(ex, 404, Map.of("error", "Test file not found: " + rel));
                return;
            }
            var root = validator.matchAllowedRoot(rel);
            String content = Files.readString(resolved, StandardCharsets.UTF_8);
            List<Path> backups = listBackups(rel);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("relativePath", rel);
            payload.put("fileName", resolved.getFileName().toString());
            payload.put("engine", root.engine());
            payload.put("engineLabel", root.label());
            payload.put("language", root.language());
            payload.put("locked", lockStore.isLocked(rel));
            payload.put("content", content);
            payload.put("hasBackup", !backups.isEmpty());
            payload.put("backupsCount", backups.size());
            payload.put("previousBackupContent", backups.isEmpty()
                    ? "" : Files.readString(backups.get(0), StandardCharsets.UTF_8));
            sendJson(ex, 200, payload);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        }
    }

    private void handleValidate(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            ValidateRequest req = readJson(ex, ValidateRequest.class);
            if (req == null || req.path() == null) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            ValidationResult result = validator.validate(req.path(), req.content());
            sendJson(ex, 200, result);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleSave(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            SaveRequest req = readJson(ex, SaveRequest.class);
            if (req == null || req.path() == null) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            Path target = validator.resolveSandboxedTestPath(req.path());
            String rel = projectRoot.relativize(target).toString().replace('\\', '/');
            String content = req.content() == null ? "" : req.content();
            ValidationResult validation = validator.validate(rel, content);
            boolean force = Boolean.TRUE.equals(req.forceSave());
            if (!validation.valid() && !force) {
                Map<String, Object> err = new LinkedHashMap<>();
                err.put("saved", false);
                err.put("error", validation.summary());
                err.put("validation", validation);
                sendJson(ex, 422, err);
                return;
            }

            if (Files.isRegularFile(target)) {
                saveBackup(rel, Files.readString(target, StandardCharsets.UTF_8));
            }
            Files.createDirectories(target.getParent());
            String normalized = content.endsWith("\n") ? content : content + System.lineSeparator();
            Path tmp = target.resolveSibling(target.getFileName() + ".aegis-tmp");
            Files.writeString(tmp, normalized, StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

            boolean autoLock = req.autoLock() == null || req.autoLock();
            if (autoLock) {
                lockStore.lock(rel, "Edited in Aegis Test Code Editor (:8081)", "QA Engineer");
            }

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("saved", true);
            res.put("relativePath", rel);
            res.put("locked", lockStore.isLocked(rel));
            res.put("hasBackup", !listBackups(rel).isEmpty());
            res.put("validation", validation);
            res.put("message", "Saved " + rel + (lockStore.isLocked(rel) ? " (Locked & Protected)" : ""));
            sendJson(ex, 200, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleCreate(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            CreateRequest req = readJson(ex, CreateRequest.class);
            if (req == null || req.engine() == null || req.engine().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing engine"));
                return;
            }
            String rel = validator.suggestNewRelativePath(req.engine(), req.name());
            Path target = validator.resolveSandboxedTestPath(rel);
            if (Files.exists(target)) {
                sendJson(ex, 409, Map.of("error", "File already exists: " + rel));
                return;
            }
            String template = validator.buildTemplate(req.engine(), req.name());
            Files.createDirectories(target.getParent());
            Files.writeString(target, template, StandardCharsets.UTF_8);
            boolean autoLock = req.autoLock() == null || req.autoLock();
            if (autoLock) {
                lockStore.lock(rel, "Created in Aegis Test Code Editor (:8081)", "QA Engineer");
            }
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("created", true);
            res.put("relativePath", rel);
            res.put("content", template);
            res.put("locked", lockStore.isLocked(rel));
            sendJson(ex, 201, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleRevert(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            RevertRequest req = readJson(ex, RevertRequest.class);
            if (req == null || req.path() == null) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            Path target = validator.resolveSandboxedTestPath(req.path());
            String rel = projectRoot.relativize(target).toString().replace('\\', '/');
            List<Path> backups = listBackups(rel);
            if (backups.isEmpty()) {
                sendJson(ex, 404, Map.of("error", "No backup snapshot available for " + rel));
                return;
            }
            Path latest = backups.get(0);
            String previousContent = Files.readString(latest, StandardCharsets.UTF_8);
            Files.writeString(target, previousContent, StandardCharsets.UTF_8);
            Files.deleteIfExists(latest);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("reverted", true);
            res.put("relativePath", rel);
            res.put("content", previousContent);
            res.put("remainingBackups", listBackups(rel).size());
            res.put("message", "Restored previous snapshot for " + rel);
            sendJson(ex, 200, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleLock(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            LockRequest req = readJson(ex, LockRequest.class);
            if (req == null || req.path() == null) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            String rel = validator.normalizeSandboxedRelative(req.path());
            boolean locked;
            if (req.locked() == null) {
                locked = lockStore.toggle(rel, req.reason(), "QA Engineer").locked();
            } else if (req.locked()) {
                lockStore.lock(rel, req.reason(), "QA Engineer");
                locked = true;
            } else {
                lockStore.unlock(rel);
                locked = false;
            }
            sendJson(ex, 200, Map.of(
                    "relativePath", rel,
                    "locked", locked,
                    "totalLocked", lockStore.count()
            ));
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleDuplicate(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            RenameOrDupRequest req = readJson(ex, RenameOrDupRequest.class);
            if (req == null || req.path() == null || req.path().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            Path src = validator.resolveSandboxedTestPath(req.path());
            String srcRel = projectRoot.relativize(src).toString().replace('\\', '/');
            if (!Files.isRegularFile(src)) {
                sendJson(ex, 404, Map.of("error", "Source file not found: " + srcRel));
                return;
            }
            String destRel = buildSiblingRelativePath(srcRel, req.newName(), true);
            Path dest = validator.resolveSandboxedTestPath(destRel);
            if (Files.exists(dest)) {
                sendJson(ex, 409, Map.of("error", "Destination already exists: " + destRel));
                return;
            }
            String content = Files.readString(src, StandardCharsets.UTF_8);
            if (destRel.endsWith(".java")) {
                String oldCls = src.getFileName().toString().replaceAll("\\.java$", "");
                String newCls = dest.getFileName().toString().replaceAll("\\.java$", "");
                content = content.replace("public class " + oldCls, "public class " + newCls);
                // Prevent Cucumber DuplicateStepDefinitionException on duplicated step classes
                content = content.replaceAll(
                        "(@(?:Given|When|Then|And|But)\\(\"[^\"]+)(\"\\))", "$1 (copy)$2");
            }
            Files.createDirectories(dest.getParent());
            Files.writeString(dest, content, StandardCharsets.UTF_8);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("duplicated", true);
            res.put("relativePath", destRel);
            res.put("message", "Duplicated to " + destRel);
            sendJson(ex, 201, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleRename(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            RenameOrDupRequest req = readJson(ex, RenameOrDupRequest.class);
            if (req == null || req.path() == null || req.newName() == null || req.newName().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing path or newName"));
                return;
            }
            Path src = validator.resolveSandboxedTestPath(req.path());
            String srcRel = projectRoot.relativize(src).toString().replace('\\', '/');
            if (lockStore.isLocked(srcRel)) {
                sendJson(ex, 409, Map.of("error", "Cannot rename locked custom test. Unlock it first."));
                return;
            }
            if (!Files.isRegularFile(src)) {
                sendJson(ex, 404, Map.of("error", "Source file not found: " + srcRel));
                return;
            }
            String destRel = buildSiblingRelativePath(srcRel, req.newName(), false);
            Path dest = validator.resolveSandboxedTestPath(destRel);
            if (Files.exists(dest)) {
                sendJson(ex, 409, Map.of("error", "Destination already exists: " + destRel));
                return;
            }
            String content = Files.readString(src, StandardCharsets.UTF_8);
            if (destRel.endsWith(".java")) {
                String oldCls = src.getFileName().toString().replaceAll("\\.java$", "");
                String newCls = dest.getFileName().toString().replaceAll("\\.java$", "");
                content = content.replace("public class " + oldCls, "public class " + newCls);
            }
            Files.createDirectories(dest.getParent());
            Files.writeString(dest, content, StandardCharsets.UTF_8);
            Files.deleteIfExists(src);
            Map<String, Object> res = new LinkedHashMap<>();
            res.put("renamed", true);
            res.put("oldPath", srcRel);
            res.put("relativePath", destRel);
            res.put("message", "Renamed to " + destRel);
            sendJson(ex, 200, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleGenerateStep(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            GenerateStepRequest req = readJson(ex, GenerateStepRequest.class);
            if (req == null || req.stepText() == null || req.stepText().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing stepText"));
                return;
            }
            String kw = normalizeCucumberKeyword(req.keyword());
            String className = sanitizePascalStepsName(req.targetClass());
            String rel = TestCodeValidator.CUSTOM_STEPS_ROOT + "/" + className + ".java";
            Path target = validator.resolveSandboxedTestPath(rel);

            // Convert "quoted" -> {string} and standalone numbers -> {int}
            List<String> paramDecls = new ArrayList<>();
            int strIdx = 1;
            int intIdx = 1;
            StringBuffer exprBuf = new StringBuffer();
            Matcher qm = QUOTED_ARG.matcher(req.stepText().trim());
            while (qm.find()) {
                paramDecls.add("String arg" + strIdx++);
                qm.appendReplacement(exprBuf, "{string}");
            }
            qm.appendTail(exprBuf);
            String expr = exprBuf.toString();
            StringBuffer numBuf = new StringBuffer();
            Matcher nm = INT_ARG.matcher(expr);
            while (nm.find()) {
                paramDecls.add("int count" + intIdx++);
                nm.appendReplacement(numBuf, "{int}");
            }
            nm.appendTail(numBuf);
            expr = numBuf.toString();

            String methodName = buildMethodName(expr);
            String params = String.join(", ", paramDecls);
            String importLine = "import io.cucumber.java.en." + kw + ";";
            String methodSnippet = "    @" + kw + "(\"" + expr.replace("\\", "\\\\").replace("\"", "\\\"") + "\")\n"
                    + "    public void " + methodName + "(" + params + ") {\n"
                    + "        // Implement custom verification logic\n"
                    + "        Assertions.assertTrue(true);\n"
                    + "    }\n";

            String updatedSource;
            if (Files.isRegularFile(target)) {
                String existing = Files.readString(target, StandardCharsets.UTF_8);
                saveBackup(rel, existing);
                if (existing.contains("public void " + methodName + "(")) {
                    methodName = methodName + System.currentTimeMillis() % 1000;
                    methodSnippet = methodSnippet.replaceFirst("public void [A-Za-z0-9_]+\\(",
                            "public void " + methodName + "(");
                }
                if (!existing.contains(importLine)) {
                    existing = existing.replaceFirst(
                            "(package\\s+[a-zA-Z0-9_.]+\\s*;\\s*\\n)",
                            "$1\n" + importLine + "\n");
                }
                if (!existing.contains("import org.junit.jupiter.api.Assertions;")) {
                    existing = existing.replaceFirst(
                            "(package\\s+[a-zA-Z0-9_.]+\\s*;\\s*\\n)",
                            "$1\nimport org.junit.jupiter.api.Assertions;\n");
                }
                int lastBrace = existing.lastIndexOf('}');
                if (lastBrace > 0) {
                    updatedSource = existing.substring(0, lastBrace).stripTrailing()
                            + "\n\n" + methodSnippet + "}\n";
                } else {
                    updatedSource = existing + "\n" + methodSnippet;
                }
            } else {
                updatedSource = "package automation.stepdefinitions.custom;\n\n"
                        + importLine + "\n"
                        + "import org.junit.jupiter.api.Assertions;\n\n"
                        + "public class " + className + " {\n\n"
                        + methodSnippet
                        + "}\n";
            }

            Files.createDirectories(target.getParent());
            Files.writeString(target, updatedSource, StandardCharsets.UTF_8);
            lockStore.lock(rel, "Generated custom Java step from editor", "QA Engineer");
            ValidationResult val = validator.validate(rel, updatedSource);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("created", true);
            res.put("relativePath", rel);
            res.put("expression", expr);
            res.put("methodName", methodName);
            res.put("valid", val.valid());
            res.put("diagnostics", val.diagnostics());
            res.put("content", updatedSource);
            res.put("message", "Generated @" + kw + " step in " + rel);
            sendJson(ex, 201, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleRunFile(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            RevertRequest req = readJson(ex, RevertRequest.class);
            if (req == null || req.path() == null || req.path().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            Path target = validator.resolveSandboxedTestPath(req.path());
            String rel = projectRoot.relativize(target).toString().replace('\\', '/');
            if (!Files.isRegularFile(target)) {
                sendJson(ex, 404, Map.of("error", "File not found: " + rel));
                return;
            }
            var root = validator.matchAllowedRoot(rel);
            String content = Files.readString(target, StandardCharsets.UTF_8);

            if ("java-steps".equals(root.engine())) {
                ValidationResult val = validator.validate(rel, content);
                Map<String, Object> res = new LinkedHashMap<>();
                res.put("started", false);
                res.put("mode", "javac");
                res.put("passed", val.valid());
                res.put("summary", val.summary());
                res.put("logs", List.of("[JAVAC] " + rel + " -> " + val.summary()));
                sendJson(ex, 200, res);
                return;
            }

            if ("java-bdd".equals(root.engine())) {
                List<String> scenarios = new ArrayList<>();
                Matcher m = SCENARIO_HEADER.matcher(content);
                while (m.find()) {
                    String title = m.group(1).trim();
                    if (!title.isBlank()) {
                        scenarios.add(title);
                    }
                }
                if (scenarios.isEmpty()) {
                    sendJson(ex, 400, Map.of("error", "No Scenario: blocks found in " + rel));
                    return;
                }
                String payload = GSON.toJson(Map.of(
                        "scenarioNames", scenarios,
                        "browser", "firefox",
                        "viewport", "desktop"));
                HttpResponse<String> resp = httpClient.send(
                        HttpRequest.newBuilder(URI.create(studioUrl + "/api/runs/rerun-scenarios"))
                                .header("Content-Type", "application/json")
                                .timeout(Duration.ofSeconds(10))
                                .POST(HttpRequest.BodyPublishers.ofString(payload))
                                .build(),
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (resp.statusCode() >= 400) {
                    sendJson(ex, resp.statusCode(), Map.of("error",
                            "Aegis Studio rejected run: " + resp.body()));
                    return;
                }
                sendJson(ex, 200, Map.of(
                        "started", true,
                        "mode", "studio",
                        "engine", "java-bdd",
                        "target", rel,
                        "scenarios", scenarios,
                        "message", "Running " + scenarios.size() + " scenario(s) in Aegis QA Studio..."));
                return;
            }

            // Polyglot engines (Playwright TS, Cypress JS, Pytest, Karate)
            String specFile = target.getFileName().toString();
            String payload = GSON.toJson(Map.of("framework", root.engine(), "specFile", specFile));
            HttpResponse<String> resp = httpClient.send(
                    HttpRequest.newBuilder(URI.create(studioUrl + "/api/polyglot/run"))
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(10))
                            .POST(HttpRequest.BodyPublishers.ofString(payload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (resp.statusCode() >= 400) {
                sendJson(ex, resp.statusCode(), Map.of("error",
                        "Aegis Studio polyglot runner error: " + resp.body()));
                return;
            }
            sendJson(ex, 200, Map.of(
                    "started", true,
                    "mode", "polyglot",
                    "engine", root.engine(),
                    "target", specFile,
                    "message", "Running " + specFile + " on " + root.label() + "..."));
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            sendJson(ex, 500, Map.of("error", "Run request interrupted."));
        } catch (IOException ioe) {
            sendJson(ex, 502, Map.of("error",
                    "Cannot reach Aegis QA Studio at " + studioUrl + " — start ./start-analyst-app.sh first."));
        }
    }

    private void handleRunStatus(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        String mode = queryParam(ex, "mode");
        String endpoint = "polyglot".equalsIgnoreCase(mode) ? "/api/polyglot/status" : "/api/runs/status";
        try {
            HttpResponse<String> resp = httpClient.send(
                    HttpRequest.newBuilder(URI.create(studioUrl + endpoint))
                            .timeout(Duration.ofSeconds(5))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            addCorsHeaders(ex);
            byte[] body = resp.body().getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            ex.getResponseHeaders().set("Cache-Control", "no-store");
            ex.sendResponseHeaders(resp.statusCode(), body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            sendJson(ex, 500, Map.of("error", "Status poll interrupted."));
        } catch (IOException ioe) {
            sendJson(ex, 502, Map.of("error", "Aegis QA Studio unreachable at " + studioUrl));
        }
    }

    private void handleDelete(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            RevertRequest req = readJson(ex, RevertRequest.class);
            if (req == null || req.path() == null || req.path().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing path"));
                return;
            }
            Path target = validator.resolveSandboxedTestPath(req.path());
            String rel = projectRoot.relativize(target).toString().replace('\\', '/');
            if (lockStore.isLocked(rel)) {
                sendJson(ex, 409, Map.of(
                        "error", "Cannot delete locked custom test '" + rel + "'. Unlock it first."));
                return;
            }
            if (!Files.isRegularFile(target)) {
                sendJson(ex, 404, Map.of("error", "Test file not found: " + rel));
                return;
            }
            String content = Files.readString(target, StandardCharsets.UTF_8);
            TrashRecord saved = saveToTrash(rel, content);
            Files.deleteIfExists(target);
            pruneEmptyParentUpToRoot(target.getParent(), rel);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("deleted", true);
            res.put("relativePath", rel);
            res.put("trashId", saved.id());
            res.put("trashCount", listTrashRecords().size());
            res.put("message", "Deleted " + rel + " (recovery copy saved in Trash)");
            sendJson(ex, 200, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleTrashList(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        List<TrashSummary> items = listTrashRecords().stream()
                .map(r -> new TrashSummary(
                        r.id(),
                        r.relativePath(),
                        Path.of(r.relativePath()).getFileName().toString(),
                        r.deletedAt(),
                        r.sizeBytes()))
                .toList();
        sendJson(ex, 200, Map.of("count", items.size(), "items", items));
    }

    private void handleTrashRestore(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            sendJson(ex, 405, Map.of("error", "Use POST"));
            return;
        }
        try {
            TrashRestoreRequest req = readJson(ex, TrashRestoreRequest.class);
            if (req == null || req.id() == null || req.id().isBlank()) {
                sendJson(ex, 400, Map.of("error", "Missing trash id"));
                return;
            }
            String safeId = req.id().trim().replaceAll("[^A-Za-z0-9._-]", "");
            Path trashFile = projectRoot.resolve(TRASH_REL).resolve(safeId + ".json").normalize();
            Path trashRoot = projectRoot.resolve(TRASH_REL).normalize();
            if (!trashFile.startsWith(trashRoot) || !Files.isRegularFile(trashFile)) {
                sendJson(ex, 404, Map.of("error", "Trash item not found."));
                return;
            }
            TrashRecord rec = GSON.fromJson(Files.readString(trashFile, StandardCharsets.UTF_8), TrashRecord.class);
            if (rec == null || rec.relativePath() == null) {
                sendJson(ex, 400, Map.of("error", "Corrupt trash item."));
                return;
            }
            Path target = validator.resolveSandboxedTestPath(rec.relativePath());
            String rel = projectRoot.relativize(target).toString().replace('\\', '/');
            Files.createDirectories(target.getParent());
            Files.writeString(target, rec.content() == null ? "" : rec.content(), StandardCharsets.UTF_8);
            Files.deleteIfExists(trashFile);

            Map<String, Object> res = new LinkedHashMap<>();
            res.put("restored", true);
            res.put("relativePath", rel);
            res.put("trashCount", listTrashRecords().size());
            res.put("message", "Restored " + rel + " from Trash");
            sendJson(ex, 200, res);
        } catch (SecurityException se) {
            sendJson(ex, 403, Map.of("error", se.getMessage()));
        } catch (IllegalArgumentException | JsonParseException e) {
            sendJson(ex, 400, Map.of("error", e.getMessage()));
        }
    }

    private void handleSteps(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        sendJson(ex, 200, Map.of("steps", scanner.scanStepDefinitions()));
    }

    private void handleStaticUi(HttpExchange ex) throws IOException {
        if (handleCorsPreflight(ex)) {
            return;
        }
        byte[] html = loadUiResource("index.html");
        if (html == null) {
            sendJson(ex, 404, Map.of("error", "Editor UI asset not found."));
            return;
        }
        addCorsHeaders(ex);
        ex.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.sendResponseHeaders(200, html.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(html);
        }
    }

    // ==================== BACKUP & HTTP HELPERS ====================

    private void saveBackup(String relPath, String previousContent) throws IOException {
        Path dir = backupDirFor(relPath);
        Files.createDirectories(dir);
        String ts = Instant.now().toString().replace(':', '-').replace('.', '-');
        Files.writeString(dir.resolve(ts + ".bak"), previousContent, StandardCharsets.UTF_8);
        // Keep last 15 snapshots per file
        List<Path> all = listBackups(relPath);
        for (int i = 15; i < all.size(); i++) {
            Files.deleteIfExists(all.get(i));
        }
    }

    private List<Path> listBackups(String relPath) {
        Path dir = backupDirFor(relPath);
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(dir)) {
            return s.filter(Files::isRegularFile)
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private TrashRecord saveToTrash(String relPath, String content) throws IOException {
        Path trashDir = projectRoot.resolve(TRASH_REL);
        Files.createDirectories(trashDir);
        String ts = Instant.now().toString().replace(':', '-').replace('.', '-');
        String id = ts + "_" + Math.abs(relPath.hashCode());
        TrashRecord rec = new TrashRecord(
                id,
                relPath,
                Instant.now().toString(),
                content.getBytes(StandardCharsets.UTF_8).length,
                content
        );
        Files.writeString(trashDir.resolve(id + ".json"), GSON.toJson(rec), StandardCharsets.UTF_8);
        // Keep last 25 deleted files
        try (Stream<Path> s = Files.list(trashDir)) {
            List<Path> all = s.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .toList();
            for (int i = 25; i < all.size(); i++) {
                Files.deleteIfExists(all.get(i));
            }
        }
        return rec;
    }

    private List<TrashRecord> listTrashRecords() {
        Path trashDir = projectRoot.resolve(TRASH_REL);
        if (!Files.isDirectory(trashDir)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(trashDir)) {
            return s.filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing((Path p) -> p.getFileName().toString()).reversed())
                    .map(p -> {
                        try {
                            return GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), TrashRecord.class);
                        } catch (IOException | JsonParseException ignored) {
                            return null;
                        }
                    })
                    .filter(r -> r != null && r.relativePath() != null)
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private void pruneEmptyParentUpToRoot(Path dir, String relPath) {
        var matched = validator.matchAllowedRoot(relPath);
        if (matched == null || dir == null) {
            return;
        }
        Path stopRoot = projectRoot.resolve(matched.directory()).normalize();
        Path cur = dir.normalize();
        while (cur.startsWith(stopRoot) && !cur.equals(stopRoot)) {
            try (Stream<Path> entries = Files.list(cur)) {
                if (entries.findAny().isPresent()) {
                    break;
                }
                Files.deleteIfExists(cur);
                cur = cur.getParent();
            } catch (IOException ignored) {
                break;
            }
        }
    }

    private Path backupDirFor(String relPath) {
        String safeKey = relPath.replaceAll("[^A-Za-z0-9._-]", "_");
        return projectRoot.resolve(BACKUPS_REL).resolve(safeKey);
    }

    private byte[] loadUiResource(String name) throws IOException {
        Path devPath = projectRoot.resolve("src/main/resources/editor-webapp").resolve(name).normalize();
        if (Files.isRegularFile(devPath)) {
            return Files.readAllBytes(devPath);
        }
        try (InputStream is = getClass().getClassLoader().getResourceAsStream("editor-webapp/" + name)) {
            return is == null ? null : is.readAllBytes();
        }
    }

    private boolean handleCorsPreflight(HttpExchange ex) throws IOException {
        addCorsHeaders(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return true;
        }
        return false;
    }

    private void addCorsHeaders(HttpExchange ex) {
        String origin = ex.getRequestHeaders().getFirst("Origin");
        if (origin != null && (origin.startsWith("http://localhost:") || origin.startsWith("http://127.0.0.1:"))) {
            ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
            ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
            ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type");
        }
    }

    private <T> T readJson(HttpExchange ex, Class<T> type) throws IOException {
        byte[] bytes = ex.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
        if (bytes.length > MAX_BODY_BYTES) {
            throw new IllegalArgumentException("Payload exceeds 2 MB limit.");
        }
        String raw = new String(bytes, StandardCharsets.UTF_8);
        return GSON.fromJson(raw, type);
    }

    private void sendJson(HttpExchange ex, int status, Object payload) throws IOException {
        addCorsHeaders(ex);
        byte[] body = GSON.toJson(payload).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.sendResponseHeaders(status, body.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(body);
        }
    }

    private static String queryParam(HttpExchange ex, String key) {
        String query = ex.getRequestURI().getRawQuery();
        if (query == null || query.isBlank()) {
            return "";
        }
        for (String pair : query.split("&")) {
            int eq = pair.indexOf('=');
            String k = eq >= 0 ? pair.substring(0, eq) : pair;
            if (key.equals(URLDecoder.decode(k, StandardCharsets.UTF_8))) {
                return eq >= 0 ? URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8) : "";
            }
        }
        return "";
    }

    private static int resolvePort() {
        String prop = System.getProperty("editor.port");
        String env = System.getenv("EDITOR_PORT");
        String chosen = (prop != null && !prop.isBlank()) ? prop : env;
        if (chosen != null && !chosen.isBlank()) {
            try {
                int p = Integer.parseInt(chosen.trim());
                if (p >= 1024 && p <= 65535) {
                    return p;
                }
            } catch (NumberFormatException ignored) {
                // Fall back to default
            }
        }
        return DEFAULT_PORT;
    }

    private static String resolveStudioUrl() {
        String env = System.getenv("AEGIS_STUDIO_URL");
        String prop = System.getProperty("aegis.studio.url");
        if (prop != null && !prop.isBlank()) {
            return prop.trim();
        }
        if (env != null && !env.isBlank()) {
            return env.trim();
        }
        return "http://localhost:8080";
    }

    private record ValidateRequest(String path, String content) {
    }

    private record SaveRequest(String path, String content, Boolean autoLock, Boolean forceSave) {
    }

    private record CreateRequest(String engine, String name, Boolean autoLock) {
    }

    private record RevertRequest(String path) {
    }

    private record LockRequest(String path, Boolean locked, String reason) {
    }

    private String buildSiblingRelativePath(String srcRel, String requestedName, boolean isDuplicate) {
        int slash = srcRel.lastIndexOf('/');
        String parentDir = slash >= 0 ? srcRel.substring(0, slash) : "";
        String srcName = slash >= 0 ? srcRel.substring(slash + 1) : srcRel;
        String ext = detectExtension(srcName);
        String base;
        if (requestedName == null || requestedName.isBlank()) {
            String stem = srcName.substring(0, srcName.length() - ext.length());
            base = isDuplicate ? stem + "_copy" : stem;
        } else {
            String trimmed = requestedName.trim();
            if (trimmed.contains("/") || trimmed.contains("\\") || trimmed.contains("..")) {
                throw new IllegalArgumentException("File name must not contain path separators.");
            }
            base = trimmed.endsWith(ext) ? trimmed.substring(0, trimmed.length() - ext.length()) : trimmed;
        }
        String finalName;
        if (".java".equals(ext)) {
            finalName = sanitizePascalStepsName(base) + ".java";
        } else {
            String slug = base.toLowerCase(Locale.ROOT)
                    .replaceAll("[^a-z0-9_\\-]+", "_").replaceAll("^_+|_+$", "");
            if (slug.isBlank()) {
                slug = "custom_test";
            }
            if (".py".equals(ext) && !slug.startsWith("test_")) {
                slug = "test_" + slug;
            }
            finalName = slug + ext;
        }
        return parentDir.isEmpty() ? finalName : parentDir + "/" + finalName;
    }

    private static String detectExtension(String fileName) {
        String low = fileName.toLowerCase(Locale.ROOT);
        for (String ext : List.of(".spec.ts", ".cy.js", ".feature", ".java", ".ts", ".js", ".py")) {
            if (low.endsWith(ext)) {
                return ext;
            }
        }
        int dot = fileName.lastIndexOf('.');
        return dot >= 0 ? fileName.substring(dot) : "";
    }

    private static String normalizeCucumberKeyword(String raw) {
        if (raw == null) {
            return "When";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "given" -> "Given";
            case "then" -> "Then";
            case "and" -> "And";
            case "but" -> "But";
            default -> "When";
        };
    }

    private static String sanitizePascalStepsName(String raw) {
        String cleaned = raw == null ? "" : raw.trim().replaceAll("\\.java$", "");
        String[] parts = cleaned.split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (!p.isEmpty()) {
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            }
        }
        if (sb.isEmpty()) {
            sb.append("CustomFeature");
        }
        if (!sb.toString().endsWith("Steps")) {
            sb.append("Steps");
        }
        return sb.toString();
    }

    private static String buildMethodName(String expr) {
        String[] words = expr.replaceAll("\\{[^}]+}", " ")
                .replaceAll("[^A-Za-z0-9\\s]", " ").trim().split("\\s+");
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String w : words) {
            if (w.isBlank() || count >= 6) {
                continue;
            }
            String low = w.toLowerCase(Locale.ROOT);
            if (sb.isEmpty()) {
                sb.append(low);
            } else {
                sb.append(Character.toUpperCase(low.charAt(0))).append(low.substring(1));
            }
            count++;
        }
        String out = sb.toString();
        if (out.isEmpty() || Character.isDigit(out.charAt(0))) {
            return "customStepAction";
        }
        return out;
    }

    private record RenameOrDupRequest(String path, String newName) {
    }

    private record GenerateStepRequest(String keyword, String stepText, String targetClass) {
    }

    private record TrashRestoreRequest(String id) {
    }

    private record TrashRecord(
            String id,
            String relativePath,
            String deletedAt,
            long sizeBytes,
            String content) {
    }

    private record TrashSummary(
            String id,
            String relativePath,
            String fileName,
            String deletedAt,
            long sizeBytes) {
    }
}
