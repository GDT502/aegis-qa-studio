package automation.analyst;

import automation.analyst.AnalystModels.StepPattern;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Enforces the strict test-only file sandbox for the Aegis Test Code Editor Add-On (:8081)
 * and provides pre-save validation (including live javac compilation for custom Java step
 * definitions) plus actionable Aegis fix suggestions.
 */
public final class TestCodeValidator {

    public static final String CUSTOM_STEPS_ROOT = "src/test/java/automation/stepdefinitions/custom";
    public static final String FEATURES_ROOT = "src/test/resources/features";
    public static final String KARATE_ROOT = "src/test/resources/karate";
    public static final String PLAYWRIGHT_ROOT = "playwright-tests";
    public static final String CYPRESS_ROOT = "cypress/e2e";
    public static final String PYTEST_ROOT = "pytest-tests";

    private static final Pattern SAFE_JAVA_CLASS = Pattern.compile("^[A-Z][A-Za-z0-9]{1,60}$");
    private static final Pattern PACKAGE_DECL = Pattern.compile("^\\s*package\\s+([a-zA-Z0-9_.]+)\\s*;");
    private static final Pattern PUBLIC_CLASS_DECL = Pattern.compile("\\bpublic\\s+class\\s+([A-Za-z0-9_]+)\\b");
    private static final Pattern STEP_ANNOTATION = Pattern.compile(
            "@(Given|When|Then|And|But)\\(\\s*\"([^\"]+)\"\\s*\\)");
    private static final Pattern GHERKIN_STEP = Pattern.compile(
            "^\\s*(Given|When|Then|And|But)\\s+(.+)$");
    private static final Pattern CANNOT_FIND_SYMBOL = Pattern.compile(
            "cannot find symbol[\\s\\S]*?symbol:\\s*(?:class|variable|method)\\s+([A-Za-z0-9_]+)");

    private static final Map<String, String> KNOWN_JAVA_IMPORTS = buildKnownImports();

    private final Path projectRoot;
    private final WorkspaceScanner scanner;

    public TestCodeValidator(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = new WorkspaceScanner(this.projectRoot);
    }

    public record AllowedRoot(
            String engine,
            String label,
            String directory,
            List<String> extensions,
            String language) {
    }

    public record EditableFileInfo(
            String relativePath,
            String fileName,
            String engine,
            String engineLabel,
            String language,
            boolean locked,
            long sizeBytes,
            String lastModified) {
    }

    public record DiagnosticItem(
            String severity,
            int line,
            String message,
            String hint) {
    }

    public record FixSuggestion(
            String title,
            String explanation,
            String patchedCode) {
    }

    public record ValidationResult(
            boolean valid,
            String engine,
            String summary,
            List<DiagnosticItem> diagnostics,
            List<FixSuggestion> suggestions,
            String suggestedCode) {
    }

    public static List<AllowedRoot> allowedRoots() {
        return List.of(
                new AllowedRoot("java-bdd", "Java BDD • Features", FEATURES_ROOT, List.of(".feature"), "gherkin"),
                new AllowedRoot("java-steps", "Java BDD • Custom Steps", CUSTOM_STEPS_ROOT, List.of(".java"), "java"),
                new AllowedRoot("playwright-ts", "TypeScript • Playwright",
                        PLAYWRIGHT_ROOT, List.of(".spec.ts", ".ts"), "typescript"),
                new AllowedRoot("cypress-js", "JavaScript • Cypress",
                        CYPRESS_ROOT, List.of(".cy.js", ".js"), "javascript"),
                new AllowedRoot("pytest-playwright", "Python • Pytest",
                        PYTEST_ROOT, List.of(".py"), "python"),
                new AllowedRoot("karate-api", "Karate DSL • API", KARATE_ROOT, List.of(".feature"), "gherkin")
        );
    }

    /**
     * Resolves and strictly validates that a relative path lies inside one of the 6 whitelisted
     * test-only directories with a permitted extension. Throws {@link SecurityException} on any
     * attempt to access Aegis core code (src/main, pom.xml, config, scripts, traversal, symlinks).
     */
    public Path resolveSandboxedTestPath(String rawRelativePath) {
        if (rawRelativePath == null || rawRelativePath.isBlank()) {
            throw new SecurityException("File path must not be blank.");
        }
        String cleaned = rawRelativePath.trim().replace('\\', '/');
        if (cleaned.contains("\0") || cleaned.contains("..") || cleaned.startsWith("/")) {
            throw new SecurityException("Access denied: path traversal or absolute path is forbidden.");
        }
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.substring(2);
        }

        AllowedRoot matchedRoot = matchAllowedRoot(cleaned);
        if (matchedRoot == null) {
            throw new SecurityException(
                    "Access denied: '" + cleaned + "' is outside the test-only editor sandbox. "
                            + "Aegis core code (src/main, pom.xml, scripts, config) is strictly protected.");
        }

        Path rootDir = projectRoot.resolve(matchedRoot.directory()).normalize();
        Path resolved = projectRoot.resolve(cleaned).normalize();
        if (!resolved.startsWith(rootDir) || resolved.equals(rootDir)) {
            throw new SecurityException("Access denied: resolved path escapes allowed test directory.");
        }

        // Prevent symlink escape if any parent or target already exists
        try {
            if (Files.exists(rootDir)) {
                Path realRoot = rootDir.toRealPath();
                Path probe = resolved;
                while (probe != null && !Files.exists(probe)) {
                    probe = probe.getParent();
                }
                if (probe != null) {
                    Path realProbe = probe.toRealPath();
                    if (!realProbe.startsWith(realRoot)) {
                        throw new SecurityException("Access denied: symlink target escapes test sandbox.");
                    }
                }
            }
        } catch (IOException e) {
            throw new SecurityException("Access denied: unable to verify sandbox path safety.");
        }
        return resolved;
    }

    public String normalizeSandboxedRelative(String rawRelativePath) {
        Path resolved = resolveSandboxedTestPath(rawRelativePath);
        return projectRoot.relativize(resolved).toString().replace('\\', '/');
    }

    public AllowedRoot matchAllowedRoot(String relativePosix) {
        String low = relativePosix.toLowerCase(Locale.ROOT);
        for (AllowedRoot root : allowedRoots()) {
            String prefix = root.directory() + "/";
            if (relativePosix.startsWith(prefix)) {
                boolean extOk = root.extensions().stream().anyMatch(low::endsWith);
                if (extOk) {
                    return root;
                }
            }
        }
        return null;
    }

    public List<EditableFileInfo> listEditableFiles(CustomTestLockStore lockStore) {
        Set<String> locked = lockStore == null ? Set.of() : lockStore.lockedPaths();
        List<EditableFileInfo> out = new ArrayList<>();
        for (AllowedRoot root : allowedRoots()) {
            Path dir = projectRoot.resolve(root.directory());
            if (!Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> walk = Files.walk(dir)) {
                walk.filter(Files::isRegularFile)
                        .sorted(Comparator.comparing(Path::toString))
                        .forEach(p -> {
                            String rel = projectRoot.relativize(p).toString().replace('\\', '/');
                            String low = rel.toLowerCase(Locale.ROOT);
                            boolean extOk = root.extensions().stream().anyMatch(low::endsWith);
                            if (!extOk) {
                                return;
                            }
                            long size = 0L;
                            String mod = "";
                            try {
                                size = Files.size(p);
                                mod = Files.getLastModifiedTime(p).toInstant().toString();
                            } catch (IOException ignored) {
                                // Best-effort metadata
                            }
                            out.add(new EditableFileInfo(
                                    rel,
                                    p.getFileName().toString(),
                                    root.engine(),
                                    root.label(),
                                    root.language(),
                                    locked.contains(rel),
                                    size,
                                    mod
                            ));
                        });
            } catch (IOException ignored) {
                // Skip unreadable dir
            }
        }
        return out;
    }

    public String buildTemplate(String engine, String rawName) {
        String safeSlug = rawName == null ? "custom_test"
                : rawName.trim().replaceAll("[^A-Za-z0-9_\\-]", "_").replaceAll("_+", "_");
        if (safeSlug.isBlank()) {
            safeSlug = "custom_test";
        }
        return switch (engine) {
            case "java-steps" -> {
                String cls = toPascalStepsClass(rawName);
                String topic = cls.replaceAll("Steps$", "")
                        .replaceAll("([a-z])([A-Z])", "$1 $2")
                        .toLowerCase(Locale.ROOT).trim();
                if (topic.isBlank()) {
                    topic = "custom";
                }
                yield """
                        package automation.stepdefinitions.custom;

                        import io.cucumber.java.en.Given;
                        import io.cucumber.java.en.Then;
                        import io.cucumber.java.en.When;
                        import org.junit.jupiter.api.Assertions;

                        public class %s {

                            private String customState = "";

                            @Given("%s context {string} is prepared")
                            public void customContextPrepared(String value) {
                                this.customState = value;
                            }

                            @When("the %s verification runs")
                            public void runCustomVerification() {
                                Assertions.assertNotNull(this.customState);
                            }

                            @Then("the %s context should equal {string}")
                            public void verifyCustomContext(String expected) {
                                Assertions.assertEquals(expected, this.customState);
                            }
                        }
                        """.formatted(cls, topic, topic, topic);
            }
            case "java-bdd" -> """
                    @custom @stage:Ready_in_QA
                    Feature: Custom Scenario - %s

                      Scenario: Custom user journey verification
                        Given the user opens the training playground
                        When the user logs in to the playground as "trainee" with password "aegis-qa"
                        Then the user should see "QA Practice Store" on the page
                    """.formatted(safeSlug);
            case "playwright-ts" -> """
                    import { test, expect } from '@playwright/test';

                    const BASE = process.env.BASE_URL || 'http://localhost:8080/playground';

                    test('Custom Playwright test - %s', async ({ page }) => {
                      await page.goto(BASE);
                      await expect(page.locator('body')).toBeVisible();
                    });
                    """.formatted(safeSlug);
            case "cypress-js" -> """
                    describe('Custom Cypress test - %s', () => {
                      it('loads the target page cleanly', () => {
                        cy.visit(Cypress.config('baseUrl') || 'https://www.saucedemo.com');
                        cy.get('body').should('be.visible');
                      });
                    });
                    """.formatted(safeSlug);
            case "pytest-playwright" -> """
                    import os
                    from playwright.sync_api import Page, expect

                    BASE = os.getenv('BASE_URL', 'https://www.saucedemo.com').rstrip('/')


                    def test_%s(page: Page) -> None:
                        page.goto(BASE + '/')
                        expect(page.locator('body')).to_be_visible()
                    """.formatted(safeSlug.toLowerCase(Locale.ROOT));
            case "karate-api" -> """
                    Feature: Custom Karate API Check - %s

                      Background:
                        * url 'http://localhost:8080'
                        * header Accept = 'application/json'

                      Scenario: Playground products catalog responds 200
                        Given path '/api/playground/products'
                        When method GET
                        Then status 200
                        And assert responseTime < 2000
                    """.formatted(safeSlug);
            default -> throw new IllegalArgumentException("Unsupported engine template: " + engine);
        };
    }

    public String suggestNewRelativePath(String engine, String rawName) {
        String base = rawName == null ? "" : rawName.trim();
        return switch (engine) {
            case "java-steps" -> CUSTOM_STEPS_ROOT + "/" + toPascalStepsClass(base) + ".java";
            case "java-bdd" -> {
                String slug = sanitizeSlug(base, "custom_scenario");
                if (slug.endsWith("_feature")) {
                    slug = slug.substring(0, slug.length() - 8);
                }
                yield FEATURES_ROOT + "/custom/" + slug + ".feature";
            }
            case "playwright-ts" -> {
                String slug = sanitizeSlug(base, "custom_flow");
                yield PLAYWRIGHT_ROOT + "/" + slug + ".spec.ts";
            }
            case "cypress-js" -> {
                String slug = sanitizeSlug(base, "custom_flow");
                yield CYPRESS_ROOT + "/" + slug + ".cy.js";
            }
            case "pytest-playwright" -> {
                String slug = sanitizeSlug(base, "custom_flow");
                if (!slug.startsWith("test_")) {
                    slug = "test_" + slug;
                }
                yield PYTEST_ROOT + "/" + slug + ".py";
            }
            case "karate-api" -> {
                String slug = sanitizeSlug(base, "custom_api");
                if (!slug.endsWith("_api")) {
                    slug = slug + "_api";
                }
                yield KARATE_ROOT + "/" + slug + ".feature";
            }
            default -> throw new IllegalArgumentException("Unsupported engine: " + engine);
        };
    }

    public ValidationResult validate(String rawRelativePath, String content) {
        String rel = normalizeSandboxedRelative(rawRelativePath);
        AllowedRoot root = matchAllowedRoot(rel);
        String source = content == null ? "" : content;
        if (source.isBlank()) {
            return new ValidationResult(
                    false,
                    root.engine(),
                    "File content is empty.",
                    List.of(new DiagnosticItem("ERROR", 1, "File content must not be blank.",
                            "Add at least one test or step definition before saving.")),
                    List.of(),
                    ""
            );
        }
        return switch (root.engine()) {
            case "java-steps" -> validateJavaCustomSteps(rel, source);
            case "java-bdd" -> validateGherkinFeature(source);
            case "pytest-playwright" -> validatePythonTest(source);
            case "cypress-js" -> validateCypressTest(source);
            case "playwright-ts" -> validatePlaywrightTs(source);
            case "karate-api" -> validateKarateFeature(source);
            default -> new ValidationResult(true, root.engine(), "Syntax check passed.",
                    List.of(), List.of(), "");
        };
    }

    // ==================== JAVA CUSTOM STEP DEFINITIONS VALIDATOR ====================

    private ValidationResult validateJavaCustomSteps(String relPath, String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        List<FixSuggestion> suggestions = new ArrayList<>();
        String fileName = Path.of(relPath).getFileName().toString();
        String expectedClass = fileName.replaceAll("\\.java$", "");
        String workingPatch = source;
        boolean patchChanged = false;

        if (!SAFE_JAVA_CLASS.matcher(expectedClass).matches()) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Invalid Java class file name '" + fileName + "'.",
                    "Use PascalCase class names such as CustomCheckoutSteps.java."));
        }

        // 1. Package declaration check
        Matcher pkgM = PACKAGE_DECL.matcher(source);
        if (!pkgM.find()) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Missing package declaration.",
                    "Custom step definitions must declare: package automation.stepdefinitions.custom;"));
            workingPatch = "package automation.stepdefinitions.custom;\n\n" + workingPatch;
            patchChanged = true;
            suggestions.add(new FixSuggestion(
                    "Add custom stepdefinitions package declaration",
                    "Cucumber automatically discovers glue classes inside automation.stepdefinitions.custom.",
                    workingPatch));
        } else if (!"automation.stepdefinitions.custom".equals(pkgM.group(1))) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Wrong package '" + pkgM.group(1) + "'. Expected 'automation.stepdefinitions.custom'.",
                    "Change package line to: package automation.stepdefinitions.custom;"));
            workingPatch = PACKAGE_DECL.matcher(workingPatch)
                    .replaceFirst("package automation.stepdefinitions.custom;");
            patchChanged = true;
            suggestions.add(new FixSuggestion(
                    "Fix package declaration to automation.stepdefinitions.custom",
                    "Matches the sandboxed custom step definitions folder so javac and Cucumber load it.",
                    workingPatch));
        }

        // 2. Public class name check
        Matcher clsM = PUBLIC_CLASS_DECL.matcher(source);
        if (!clsM.find()) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Missing 'public class " + expectedClass + "' declaration.",
                    "Declare: public class " + expectedClass + " { ... }"));
        } else if (!expectedClass.equals(clsM.group(1))) {
            diagnostics.add(new DiagnosticItem("ERROR", findLineNumber(source, clsM.start()),
                    "Public class '" + clsM.group(1) + "' does not match file name '" + fileName + "'.",
                    "Rename the class to 'public class " + expectedClass + "'."));
            workingPatch = PUBLIC_CLASS_DECL.matcher(workingPatch)
                    .replaceFirst("public class " + expectedClass);
            patchChanged = true;
            suggestions.add(new FixSuggestion(
                    "Rename public class to " + expectedClass,
                    "Java requires the public class name to match the .java file name.",
                    workingPatch));
        }

        // 3. Duplicate Cucumber step expression conflict check
        List<StepPattern> existingOthers = scanner.scanStepDefinitions().stream()
                .filter(p -> !p.sourceFile().equals(fileName))
                .toList();
        Matcher stepM = STEP_ANNOTATION.matcher(source);
        while (stepM.find()) {
            String expr = stepM.group(2).trim();
            int line = findLineNumber(source, stepM.start());
            for (StepPattern existing : existingOthers) {
                if (StepDefinitionScaffolder.matchesExistingPattern(expr, existing.expression())) {
                    diagnostics.add(new DiagnosticItem("ERROR", line,
                            "Ambiguous duplicate Cucumber step \"" + expr + "\" conflicts with "
                                    + existing.sourceFile() + " (\"" + existing.expression() + "\").",
                            "Make the step wording unique or reuse the existing step directly in your .feature file."));
                    break;
                }
            }
        }

        // 4. Real javac compilation check + surgical offset-aware auto-fixer
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        String syntaxPatchedOriginal = source;
        boolean syntaxPatched = false;
        Set<String> missingImports = new LinkedHashSet<>();

        if (compiler != null) {
            Path tempCompileDir = null;
            try {
                tempCompileDir = Files.createTempDirectory("aegis-step-javac-");
                Path pkgDir = tempCompileDir.resolve("src/automation/stepdefinitions/custom");
                Path outDir = tempCompileDir.resolve("out");
                Files.createDirectories(pkgDir);
                Files.createDirectories(outDir);
                Path javaFile = pkgDir.resolve(fileName);
                Files.writeString(javaFile, source, StandardCharsets.UTF_8);

                DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
                try (StandardJavaFileManager fm = compiler.getStandardFileManager(
                        collector, Locale.ROOT, StandardCharsets.UTF_8)) {
                    Iterable<? extends JavaFileObject> units = fm.getJavaFileObjectsFromFiles(
                            List.of(javaFile.toFile()));
                    List<String> options = List.of(
                            "-d", outDir.toString(),
                            "-cp", buildJavaCompileClasspath(),
                            "-Xlint:none"
                    );
                    boolean ok = Boolean.TRUE.equals(
                            compiler.getTask(null, fm, collector, options, null, units).call());

                    List<Integer> semicolonOffsets = new ArrayList<>();
                    for (Diagnostic<? extends JavaFileObject> d : collector.getDiagnostics()) {
                        if (d.getKind() != Diagnostic.Kind.ERROR) {
                            continue;
                        }
                        int line = (int) Math.max(1, d.getLineNumber());
                        String msg = d.getMessage(Locale.ROOT);
                        String hint = suggestHintForJavacError(msg, missingImports);
                        diagnostics.add(new DiagnosticItem("ERROR", line, msg, hint));
                        if (msg.contains("';' expected") && d.getPosition() >= 0
                                && d.getPosition() <= source.length()) {
                            semicolonOffsets.add((int) d.getPosition());
                        }
                    }

                    if (!ok && !semicolonOffsets.isEmpty()) {
                        syntaxPatchedOriginal = insertSemicolonsAtOffsets(syntaxPatchedOriginal, semicolonOffsets);
                        syntaxPatched = !syntaxPatchedOriginal.equals(source);
                    }
                    if (!ok && diagnostics.stream().anyMatch(
                            d -> d.message().contains("reached end of file while parsing"))) {
                        String braced = tryBalanceBraces(syntaxPatchedOriginal);
                        if (!braced.equals(syntaxPatchedOriginal)) {
                            syntaxPatchedOriginal = braced;
                            syntaxPatched = true;
                        }
                    }
                }
            } catch (IOException e) {
                diagnostics.add(new DiagnosticItem("WARN", 1,
                        "Could not run javac check: " + e.getMessage(),
                        "Save will still verify via Maven compile during test execution."));
            } finally {
                deleteQuietly(tempCompileDir);
            }
        }

        // Rebuild unified workingPatch starting from syntax-fixed source so line numbers never collide
        workingPatch = syntaxPatchedOriginal;
        if (syntaxPatched) {
            patchChanged = true;
        }
        Matcher patchPkg = PACKAGE_DECL.matcher(workingPatch);
        if (!patchPkg.find()) {
            workingPatch = "package automation.stepdefinitions.custom;\n\n" + workingPatch;
            patchChanged = true;
        } else if (!"automation.stepdefinitions.custom".equals(patchPkg.group(1))) {
            workingPatch = PACKAGE_DECL.matcher(workingPatch)
                    .replaceFirst("package automation.stepdefinitions.custom;");
            patchChanged = true;
        }
        Matcher patchCls = PUBLIC_CLASS_DECL.matcher(workingPatch);
        if (patchCls.find() && !expectedClass.equals(patchCls.group(1))) {
            workingPatch = PUBLIC_CLASS_DECL.matcher(workingPatch)
                    .replaceFirst("public class " + expectedClass);
            patchChanged = true;
        }
        // Proactively detect missing Cucumber / JUnit / Selenium imports (even when javac stopped at syntax phase)
        collectProactiveJavaImports(workingPatch, missingImports);
        if (!missingImports.isEmpty()) {
            String withImports = insertMissingImports(workingPatch, missingImports);
            if (!withImports.equals(workingPatch)) {
                workingPatch = withImports;
                patchChanged = true;
            }
        }

        // Refresh suggestions list with clean unified patch
        if (patchChanged) {
            suggestions.clear();
            List<String> fixesApplied = new ArrayList<>();
            if (!PACKAGE_DECL.matcher(source).find()
                    || (PACKAGE_DECL.matcher(source).find()
                    && !"automation.stepdefinitions.custom".equals(
                            PACKAGE_DECL.matcher(source).results().findFirst().map(r -> r.group(1)).orElse("")))) {
                fixesApplied.add("package declaration");
            }
            if (!missingImports.isEmpty()) {
                fixesApplied.add(missingImports.size() + " missing import(s)");
            }
            if (syntaxPatched) {
                fixesApplied.add("missing semicolon(s) / brace(s)");
            }
            if (fixesApplied.isEmpty()) {
                fixesApplied.add("class / structure fix");
            }
            suggestions.add(new FixSuggestion(
                    "Apply Aegis Auto-Fix (" + String.join(" + ", fixesApplied) + ")",
                    "Fixes detected compilation issues so this custom step class compiles cleanly with javac.",
                    workingPatch));
        }

        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        String summary = hasErrors
                ? "Java compilation / validation failed with "
                + diagnostics.stream().filter(d -> "ERROR".equals(d.severity())).count() + " error(s)."
                : "Compiled cleanly with javac (0 errors) — ready for Cucumber execution!";
        return new ValidationResult(
                !hasErrors,
                "java-steps",
                summary,
                diagnostics,
                suggestions,
                patchChanged ? workingPatch : ""
        );
    }

    private String buildJavaCompileClasspath() {
        Set<String> entries = new LinkedHashSet<>();
        Path classes = projectRoot.resolve("target/classes");
        Path testClasses = projectRoot.resolve("target/test-classes");
        if (Files.isDirectory(classes)) {
            entries.add(classes.toString());
        }
        if (Files.isDirectory(testClasses)) {
            entries.add(testClasses.toString());
        }
        // Include URLClassLoader entries so javac finds Cucumber/JUnit/Selenium even under mvn exec:java
        ClassLoader cl = TestCodeValidator.class.getClassLoader();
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
            for (String item : jvmCp.split(Pattern.quote(sep))) {
                if (!item.isBlank()) {
                    entries.add(item);
                }
            }
        }
        for (String rel : List.of("target/aegis-test-classpath.txt", "target/test-classpath.txt")) {
            Path cachedCp = projectRoot.resolve(rel);
            if (Files.isRegularFile(cachedCp)) {
                try {
                    String cp = Files.readString(cachedCp, StandardCharsets.UTF_8).trim();
                    for (String item : cp.split(Pattern.quote(sep))) {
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

    private static String suggestHintForJavacError(String msg, Set<String> missingImports) {
        Matcher sym = CANNOT_FIND_SYMBOL.matcher(msg);
        if (sym.find()) {
            String symbol = sym.group(1);
            String imp = KNOWN_JAVA_IMPORTS.get(symbol);
            if (imp != null) {
                missingImports.add(imp);
                return "Add missing import: " + imp;
            }
            return "Check spelling or add an import / field declaration for '" + symbol + "'.";
        }
        if (msg.contains("';' expected")) {
            return "Add a missing semicolon ';' at the end of the statement.";
        }
        if (msg.contains("reached end of file while parsing")) {
            return "You are missing one or more closing '}' braces.";
        }
        if (msg.contains("class, interface, enum, or record expected")) {
            return "Extra '}' brace or code placed outside the class body.";
        }
        if (msg.contains("missing return statement")) {
            return "Ensure the method returns a value on all code paths or change its return type to void.";
        }
        if (msg.contains("incompatible types")) {
            return "Check variable/argument types — convert or cast to the expected type.";
        }
        return "Review the flagged line and verify method signatures and imports.";
    }

    private static String insertMissingImports(String source, Set<String> imports) {
        StringBuilder block = new StringBuilder();
        for (String imp : imports) {
            String stmt = imp.startsWith("import ") ? imp : "import " + imp + ";";
            if (!source.contains(stmt)) {
                block.append(stmt).append('\n');
            }
        }
        if (block.isEmpty()) {
            return source;
        }
        Matcher pkgM = PACKAGE_DECL.matcher(source);
        if (pkgM.find()) {
            int pos = pkgM.end();
            return source.substring(0, pos) + "\n\n" + block + source.substring(pos).replaceFirst("^\\n+", "");
        }
        return block + "\n" + source;
    }

    private static String insertSemicolonsAtOffsets(String source, List<Integer> offsets) {
        List<Integer> sorted = offsets.stream().distinct()
                .sorted(Comparator.reverseOrder()).toList();
        StringBuilder sb = new StringBuilder(source);
        for (int pos : sorted) {
            int p = Math.min(Math.max(0, pos), sb.length());
            while (p > 0 && (sb.charAt(p - 1) == ' ' || sb.charAt(p - 1) == '\t' || sb.charAt(p - 1) == '\r')) {
                p--;
            }
            if (p > 0 && sb.charAt(p - 1) != ';' && sb.charAt(p - 1) != '{') {
                sb.insert(p, ';');
            }
        }
        return sb.toString();
    }

    private static void collectProactiveJavaImports(String source, Set<String> out) {
        for (Map.Entry<String, String> entry : KNOWN_JAVA_IMPORTS.entrySet()) {
            String sym = entry.getKey();
            String imp = entry.getValue();
            if (source.contains("import " + imp + ";")) {
                continue;
            }
            Pattern usage = Pattern.compile("(?<![A-Za-z0-9_.])(?:@)?" + Pattern.quote(sym) + "\\b");
            if (usage.matcher(source).find()) {
                out.add(imp);
            }
        }
    }

    private static String tryBalanceBraces(String source) {
        int balance = 0;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '{') {
                balance++;
            } else if (c == '}') {
                balance--;
            }
        }
        if (balance <= 0 || balance > 4) {
            return source;
        }
        StringBuilder sb = new StringBuilder(source);
        if (!source.endsWith("\n")) {
            sb.append('\n');
        }
        for (int i = 0; i < balance; i++) {
            sb.append("}\n");
        }
        return sb.toString();
    }

    // ==================== GHERKIN FEATURE VALIDATOR ====================

    private ValidationResult validateGherkinFeature(String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        List<FixSuggestion> suggestions = new ArrayList<>();
        String[] lines = source.split("\n", -1);
        boolean hasFeature = false;
        boolean hasScenario = false;
        List<StepPattern> knownSteps = scanner.scanStepDefinitions();
        String[] patchedLines = lines.clone();
        boolean patchChanged = false;

        for (int i = 0; i < lines.length; i++) {
            String raw = lines[i];
            String trimmed = raw.trim();
            int lineNo = i + 1;
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("|") || trimmed.startsWith("@")) {
                continue;
            }
            if (trimmed.startsWith("Feature:")) {
                hasFeature = true;
                continue;
            }
            if (trimmed.startsWith("Scenario:") || trimmed.startsWith("Scenario Outline:")
                    || trimmed.startsWith("Background:")) {
                if (!trimmed.startsWith("Background:")) {
                    hasScenario = true;
                }
                continue;
            }
            // Check unbalanced quotes on step lines
            long quoteCount = trimmed.chars().filter(ch -> ch == '"').count();
            if (quoteCount % 2 != 0) {
                diagnostics.add(new DiagnosticItem("ERROR", lineNo,
                        "Unbalanced double quotes on line " + lineNo + ".",
                        "Close the quoted parameter with a matching '\"'."));
            }
            Matcher stepM = GHERKIN_STEP.matcher(raw);
            if (stepM.matches() && !knownSteps.isEmpty()) {
                String kw = stepM.group(1);
                String text = stepM.group(2).trim();
                boolean matched = knownSteps.stream()
                        .anyMatch(p -> StepDefinitionScaffolder.matchesExistingPattern(text, p.expression()));
                if (!matched) {
                    StepPattern closest = findClosestStep(text, knownSteps);
                    String hint = closest != null
                            ? "Closest existing step: " + kw + " " + closest.expression()
                            + " (" + closest.sourceFile() + ") — or create a Custom Java Step in custom/."
                            : "No matching step definition yet. Create one under Java BDD • Custom Steps.";
                    diagnostics.add(new DiagnosticItem("WARN", lineNo,
                            "Unmatched step: \"" + kw + " " + text + "\"", hint));
                    if (closest != null && !closest.expression().contains("{")) {
                        String indent = raw.substring(0, raw.indexOf(kw));
                        patchedLines[i] = indent + kw + " " + closest.expression();
                        patchChanged = true;
                    }
                }
            }
        }

        if (!hasFeature) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Missing 'Feature:' header.",
                    "Add 'Feature: Your Feature Title' at the top of the file."));
            suggestions.add(new FixSuggestion(
                    "Add Feature: header",
                    "Prepends a valid Gherkin Feature header.",
                    "Feature: Custom Feature\n\n" + source));
        }
        if (!hasScenario) {
            diagnostics.add(new DiagnosticItem("ERROR", Math.max(1, lines.length),
                    "Missing 'Scenario:' or 'Scenario Outline:' block.",
                    "Add at least one Scenario with Given / When / Then steps."));
        }
        if (patchChanged) {
            String fixed = String.join("\n", patchedLines);
            suggestions.add(new FixSuggestion(
                    "Replace unmatched step(s) with closest existing Step Definitions",
                    "Updates unmatched Gherkin lines to match reusable step definitions in this workspace.",
                    fixed));
        }

        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        long warns = diagnostics.stream().filter(d -> "WARN".equals(d.severity())).count();
        String summary = hasErrors
                ? "Gherkin syntax error(s) found."
                : (warns > 0
                ? "Gherkin syntax valid (" + warns + " unmatched step warning(s) — see suggestions)."
                : "Valid Gherkin feature — all steps matched!");
        String suggestedCode = suggestions.isEmpty() ? "" : suggestions.get(0).patchedCode();
        return new ValidationResult(!hasErrors, "java-bdd", summary, diagnostics, suggestions, suggestedCode);
    }

    private static StepPattern findClosestStep(String stepText, List<StepPattern> patterns) {
        Set<String> targetTokens = tokenize(stepText);
        if (targetTokens.isEmpty()) {
            return null;
        }
        StepPattern best = null;
        double bestScore = 0.34;
        for (StepPattern p : patterns) {
            Set<String> cand = tokenize(p.expression());
            if (cand.isEmpty()) {
                continue;
            }
            long overlap = targetTokens.stream().filter(cand::contains).count();
            double score = (2.0 * overlap) / (targetTokens.size() + cand.size());
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return best;
    }

    private static Set<String> tokenize(String s) {
        Set<String> out = new LinkedHashSet<>();
        for (String tok : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9\\s]", " ").split("\\s+")) {
            if (tok.length() >= 3) {
                out.add(tok);
            }
        }
        return out;
    }

    // ==================== PYTHON PYTEST VALIDATOR ====================

    private ValidationResult validatePythonTest(String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        List<FixSuggestion> suggestions = new ArrayList<>();
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("aegis-py-check-", ".py");
            Files.writeString(tempFile, source, StandardCharsets.UTF_8);
            Path venvPy = projectRoot.resolve(".venv/bin/python");
            String pyBin = Files.isExecutable(venvPy) ? venvPy.toString() : "python3";
            Process proc = new ProcessBuilder(pyBin, "-m", "py_compile", tempFile.toString())
                    .redirectErrorStream(true).start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            proc.waitFor(10, TimeUnit.SECONDS);
            if (proc.exitValue() != 0) {
                int line = extractNumber(output, Pattern.compile("line\\s+(\\d+)"), 1);
                String hint = output.contains("expected ':'")
                        ? "Add a colon ':' at the end of your def / if / for / class header."
                        : (output.contains("IndentationError")
                        ? "Use consistent 4-space indentation for Python blocks."
                        : "Fix the Python syntax error reported by py_compile.");
                diagnostics.add(new DiagnosticItem("ERROR", line,
                        output.isBlank() ? "Python syntax error." : output, hint));
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            diagnostics.add(new DiagnosticItem("WARN", 1,
                    "Python compiler check unavailable: " + e.getMessage(),
                    "Ensure Python 3 / .venv is installed."));
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Best-effort
                }
            }
        }
        if (diagnostics.isEmpty() && !source.contains("def test_")) {
            diagnostics.add(new DiagnosticItem("WARN", 1,
                    "No 'def test_...' function found.",
                    "Pytest only collects functions whose names start with 'test_'."));
        }
        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        String summary = hasErrors ? "Python syntax error detected by py_compile."
                : "Python syntax verified cleanly via py_compile.";
        return new ValidationResult(!hasErrors, "pytest-playwright", summary, diagnostics, suggestions, "");
    }

    // ==================== CYPRESS JS VALIDATOR ====================

    private ValidationResult validateCypressTest(String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        List<FixSuggestion> suggestions = new ArrayList<>();
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("aegis-cy-check-", ".js");
            Files.writeString(tempFile, source, StandardCharsets.UTF_8);
            Process proc = new ProcessBuilder("node", "--check", tempFile.toString())
                    .redirectErrorStream(true).start();
            String output = new String(proc.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            proc.waitFor(10, TimeUnit.SECONDS);
            if (proc.exitValue() != 0) {
                int line = extractNumber(output, Pattern.compile(":(\\d+)"), 1);
                diagnostics.add(new DiagnosticItem("ERROR", line,
                        output.isBlank() ? "JavaScript syntax error." : output,
                        "Check matching parentheses, braces '});', and quotes."));
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            diagnostics.add(new DiagnosticItem("WARN", 1,
                    "Node syntax check unavailable: " + e.getMessage(),
                    "Verify Node.js is installed on PATH."));
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Best-effort
                }
            }
        }
        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        String summary = hasErrors ? "JavaScript syntax error detected by node --check."
                : "Cypress JavaScript syntax verified cleanly via node --check.";
        return new ValidationResult(!hasErrors, "cypress-js", summary, diagnostics, suggestions, "");
    }

    // ==================== PLAYWRIGHT TS VALIDATOR ====================

    private ValidationResult validatePlaywrightTs(String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        List<FixSuggestion> suggestions = new ArrayList<>();
        String patch = source;
        boolean patchChanged = false;

        if (!source.contains("@playwright/test")) {
            diagnostics.add(new DiagnosticItem("WARN", 1,
                    "Missing import from '@playwright/test'.",
                    "Add: import { test, expect } from '@playwright/test';"));
            patch = "import { test, expect } from '@playwright/test';\n\n" + patch;
            patchChanged = true;
            suggestions.add(new FixSuggestion(
                    "Add @playwright/test import",
                    "Imports test and expect helpers required by Playwright Test.",
                    patch));
        }
        int braceBalance = countBalance(source, '{', '}');
        if (braceBalance != 0) {
            diagnostics.add(new DiagnosticItem("ERROR", Math.max(1, source.split("\n").length),
                    "Unbalanced curly braces (delta=" + braceBalance + ").",
                    "Ensure every '{' has a matching '}'."));
        }
        int parenBalance = countBalance(source, '(', ')');
        if (parenBalance != 0) {
            diagnostics.add(new DiagnosticItem("ERROR", Math.max(1, source.split("\n").length),
                    "Unbalanced parentheses (delta=" + parenBalance + ").",
                    "Ensure every '(' has a matching ')'."));
        }
        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        String summary = hasErrors ? "Playwright TypeScript syntax issue(s) detected."
                : "Playwright TypeScript structure validated cleanly.";
        return new ValidationResult(!hasErrors, "playwright-ts", summary, diagnostics,
                suggestions, patchChanged ? patch : "");
    }

    // ==================== KARATE API VALIDATOR ====================

    private ValidationResult validateKarateFeature(String source) {
        List<DiagnosticItem> diagnostics = new ArrayList<>();
        String low = source.toLowerCase(Locale.ROOT);
        if (!low.contains("feature:")) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Missing 'Feature:' header.", "Add 'Feature: API Suite Name' at the top."));
        }
        if (!low.contains("scenario:")) {
            diagnostics.add(new DiagnosticItem("ERROR", 1,
                    "Missing 'Scenario:' block.", "Add at least one 'Scenario:' entry."));
        }
        if (!low.contains("method ")) {
            diagnostics.add(new DiagnosticItem("WARN", 1,
                    "No 'When method GET/POST/...' step found.",
                    "Karate API scenarios typically execute an HTTP method and assert 'Then status 200'."));
        }
        boolean hasErrors = diagnostics.stream().anyMatch(d -> "ERROR".equals(d.severity()));
        String summary = hasErrors ? "Karate feature validation failed."
                : "Karate API feature validated cleanly.";
        return new ValidationResult(!hasErrors, "karate-api", summary, diagnostics, List.of(), "");
    }

    // ==================== HELPERS ====================

    private static String toPascalStepsClass(String raw) {
        String cleaned = raw == null ? "" : raw.trim().replaceAll("\\.java$", "");
        String[] parts = cleaned.split("[^A-Za-z0-9]+");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (!p.isEmpty()) {
                sb.append(Character.toUpperCase(p.charAt(0))).append(p.substring(1));
            }
        }
        if (sb.isEmpty()) {
            sb.append("CustomTest");
        }
        if (!sb.toString().endsWith("Steps")) {
            sb.append("Steps");
        }
        return sb.toString();
    }

    private static String sanitizeSlug(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String s = raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("\\.(feature|spec\\.ts|ts|cy\\.js|js|py|java)$", "")
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        return s.isBlank() ? fallback : s;
    }

    private static int findLineNumber(String text, int offset) {
        int line = 1;
        for (int i = 0; i < Math.min(offset, text.length()); i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private static int extractNumber(String text, Pattern pat, int fallback) {
        Matcher m = pat.matcher(text == null ? "" : text);
        if (m.find()) {
            try {
                return Integer.parseInt(m.group(1));
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        return fallback;
    }

    private static int countBalance(String s, char open, char close) {
        int balance = 0;
        boolean inSingle = false;
        boolean inDouble = false;
        boolean inBacktick = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            char prev = i > 0 ? s.charAt(i - 1) : 0;
            if (c == '\'' && !inDouble && !inBacktick && prev != '\\') {
                inSingle = !inSingle;
            } else if (c == '"' && !inSingle && !inBacktick && prev != '\\') {
                inDouble = !inDouble;
            } else if (c == '`' && !inSingle && !inDouble && prev != '\\') {
                inBacktick = !inBacktick;
            } else if (!inSingle && !inDouble && !inBacktick) {
                if (c == open) {
                    balance++;
                } else if (c == close) {
                    balance--;
                }
            }
        }
        return balance;
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        } catch (IOException ignored) {
            // Best-effort cleanup
        }
    }

    private static Map<String, String> buildKnownImports() {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("Given", "io.cucumber.java.en.Given");
        map.put("When", "io.cucumber.java.en.When");
        map.put("Then", "io.cucumber.java.en.Then");
        map.put("And", "io.cucumber.java.en.And");
        map.put("But", "io.cucumber.java.en.But");
        map.put("Before", "io.cucumber.java.Before");
        map.put("After", "io.cucumber.java.After");
        map.put("DataTable", "io.cucumber.datatable.DataTable");
        map.put("Assertions", "org.junit.jupiter.api.Assertions");
        map.put("By", "org.openqa.selenium.By");
        map.put("WebDriver", "org.openqa.selenium.WebDriver");
        map.put("WebElement", "org.openqa.selenium.WebElement");
        map.put("WebDriverWait", "org.openqa.selenium.support.ui.WebDriverWait");
        map.put("ExpectedConditions", "org.openqa.selenium.support.ui.ExpectedConditions");
        map.put("DriverManager", "automation.driver.DriverManager");
        map.put("SelfHealingBy", "automation.healing.SelfHealingBy");
        map.put("Duration", "java.time.Duration");
        map.put("List", "java.util.List");
        map.put("Map", "java.util.Map");
        return map;
    }
}
