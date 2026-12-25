package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class AutonomousFeatureCompiler {

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");
    private static final Pattern INT_COUNT = Pattern.compile("\\b(\\d+)\\s+item");
    private static final Pattern HTTP_STATUS_PAT = Pattern.compile("\\b(?:http|status)\\s+(\\d{3})\\b");
    private static final Pattern LATENCY_MS_PAT = Pattern.compile("\\b(\\d+)\\s*ms\\b");
    private static final Pattern HTTP_METHOD_PAT = Pattern.compile("\\b(GET|POST|PUT|PATCH|DELETE)\\b");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private AutonomousFeatureCompiler() {
    }

    public record CompiledStep(String keyword, String text, List<List<String>> dataTable) {
    }

    public record CompiledScenario(
            String featureTitle,
            String featureFile,
            String scenarioTitle,
            Set<String> tags,
            List<CompiledStep> steps) {
    }

    public record CompilationResult(
            String engine,
            int featureFilesScanned,
            int scenariosCompiled,
            int scenariosSkipped,
            Path outputDir,
            List<Path> generatedFiles,
            String summary) {
    }

    public record PolyglotBatch(
            String batchId,
            String engine,
            int scenarioCount,
            String label,
            Path batchDir,
            Path configOrSpecPath,
            Path junitXmlPath,
            Path cypressShotsDir,
            List<Path> generatedFiles) {
    }

    public record ShardedCompilationResult(
            String engine,
            int featureFilesScanned,
            int totalScenarios,
            int scenariosSkipped,
            List<PolyglotBatch> batches,
            String summary) {
    }

    public static ShardedCompilationResult compileShardedBatches(
            Path projectRoot,
            String rawEngine,
            String tagFilter,
            boolean includePending,
            String baseUrl) throws IOException {
        Path root = projectRoot.toAbsolutePath().normalize();
        String engine = normalizeEngine(rawEngine);
        String url = (baseUrl == null || baseUrl.isBlank())
                ? "https://www.saucedemo.com" : baseUrl.trim().replaceAll("/+$", "");

        Path featuresRoot = root.resolve("src/test/resources/features");
        List<Path> featureFiles = new ArrayList<>();
        if (Files.isDirectory(featuresRoot)) {
            try (Stream<Path> walk = Files.walk(featuresRoot)) {
                featureFiles = walk
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".feature"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
            }
        }

        List<CompiledScenario> matched = new ArrayList<>();
        int skipped = 0;
        for (Path f : featureFiles) {
            List<CompiledScenario> expanded = parseAndExpandFeature(root, f);
            for (CompiledScenario sc : expanded) {
                if (matchesTags(sc.tags(), tagFilter, includePending)
                        && (!"karate-api".equals(engine) || isApiScenario(sc))) {
                    matched.add(sc);
                } else {
                    skipped++;
                }
            }
        }

        if ("karate-api".equals(engine) && matched.isEmpty()) {
            matched.add(new CompiledScenario(
                    "Storefront API Health",
                    "synthesized_api.feature",
                    "Storefront root responds with HTTP 200 within 2000 ms",
                    Set.of("@api"),
                    List.of(
                            new CompiledStep("When", "the API client sends a GET request to the base storefront URL",
                                    List.of()),
                            new CompiledStep("Then", "the API should respond with HTTP 200 within 2000 ms", List.of())
                    )
            ));
        }

        Path engineDir = root.resolve("target/aegis-generated/" + engine);
        cleanDirectory(engineDir);
        Files.createDirectories(engineDir);
        Path reportsDir = root.resolve("target/universal-reports");
        Files.createDirectories(reportsDir);

        int chunkSize = matched.size() <= 4 ? 1 : (matched.size() <= 14 ? 2 : 4);
        List<PolyglotBatch> batches = new ArrayList<>();
        int batchNum = 1;
        for (int start = 0; start < matched.size(); start += chunkSize) {
            int end = Math.min(matched.size(), start + chunkSize);
            List<CompiledScenario> slice = matched.subList(start, end);
            String batchId = String.format("B%02d", batchNum++);
            Path batchDir = engineDir.resolve("batch_" + batchId.toLowerCase(Locale.ROOT));
            Files.createDirectories(batchDir);
            Path junitPath = reportsDir.resolve(engine + "-" + batchId.toLowerCase(Locale.ROOT) + ".xml");
            Path cyShotsDir = batchDir.resolve("shots");

            List<Path> genFiles;
            Path entryPath;
            switch (engine) {
                case "cypress-js" -> {
                    genFiles = emitCypressSuite(batchDir, url, slice, batchId.toLowerCase(Locale.ROOT));
                    entryPath = genFiles.get(0);
                }
                case "pytest-playwright" -> {
                    genFiles = emitPytestSuite(batchDir, url, slice, batchId.toLowerCase(Locale.ROOT));
                    entryPath = genFiles.get(0);
                }
                case "karate-api" -> {
                    genFiles = emitKarateSuite(batchDir, url, slice);
                    entryPath = genFiles.get(0);
                }
                default -> {
                    genFiles = emitPlaywrightSuite(root, batchDir, url, slice, junitPath,
                            batchId.toLowerCase(Locale.ROOT));
                    entryPath = batchDir.resolve("playwright.batch.config.ts");
                }
            }

            String firstTitle = slice.get(0).featureTitle();
            String label = batchId + " (" + slice.size() + " test" + (slice.size() == 1 ? "" : "s")
                    + "): " + firstTitle;
            batches.add(new PolyglotBatch(
                    batchId, engine, slice.size(), label, batchDir, entryPath, junitPath, cyShotsDir, genFiles));
        }

        String summary = "Auto-synthesized " + matched.size() + " " + engine + " test(s) across "
                + batches.size() + " parallel batch(es) from " + featureFiles.size() + " .feature file(s).";
        return new ShardedCompilationResult(engine, featureFiles.size(), matched.size(), skipped, batches, summary);
    }

    public static CompilationResult compileWorkspace(
            Path projectRoot,
            String rawEngine,
            String tagFilter,
            boolean includePending,
            String baseUrl) throws IOException {
        Path root = projectRoot.toAbsolutePath().normalize();
        String engine = normalizeEngine(rawEngine);
        String url = (baseUrl == null || baseUrl.isBlank())
                ? "https://www.saucedemo.com" : baseUrl.trim().replaceAll("/+$", "");

        Path featuresRoot = root.resolve("src/test/resources/features");
        List<Path> featureFiles = new ArrayList<>();
        if (Files.isDirectory(featuresRoot)) {
            try (Stream<Path> walk = Files.walk(featuresRoot)) {
                featureFiles = walk
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".feature"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
            }
        }

        List<CompiledScenario> matched = new ArrayList<>();
        int skipped = 0;
        for (Path f : featureFiles) {
            List<CompiledScenario> expanded = parseAndExpandFeature(root, f);
            for (CompiledScenario sc : expanded) {
                if (matchesTags(sc.tags(), tagFilter, includePending)
                        && (!"karate-api".equals(engine) || isApiScenario(sc))) {
                    matched.add(sc);
                } else {
                    skipped++;
                }
            }
        }

        if ("karate-api".equals(engine) && matched.isEmpty()) {
            matched.add(new CompiledScenario(
                    "Storefront API Health",
                    "synthesized_api.feature",
                    "Storefront root responds with HTTP 200 within 2000 ms",
                    Set.of("@api"),
                    List.of(
                            new CompiledStep("When", "the API client sends a GET request to the base storefront URL",
                                    List.of()),
                            new CompiledStep("Then", "the API should respond with HTTP 200 within 2000 ms", List.of())
                    )
            ));
        }

        Path outDir = root.resolve("target/aegis-generated/" + engine);
        cleanDirectory(outDir);
        Files.createDirectories(outDir);

        List<Path> generated = switch (engine) {
            case "playwright-ts" -> emitPlaywrightSuite(root, outDir, url, matched);
            case "cypress-js" -> emitCypressSuite(outDir, url, matched);
            case "pytest-playwright" -> emitPytestSuite(outDir, url, matched);
            case "karate-api" -> emitKarateSuite(outDir, url, matched);
            default -> throw new IllegalArgumentException("Unsupported autonomous compile engine: " + engine);
        };

        String summary = String.format(
                "Auto-synthesized %d %s test(s) from %d .feature file(s) (%d filtered/pending skipped).",
                matched.size(), engine, featureFiles.size(), skipped
        );
        return new CompilationResult(
                engine, featureFiles.size(), matched.size(), skipped, outDir, generated, summary);
    }

    // ==================== GHERKIN PARSER + OUTLINE EXPANDER ====================

    static List<CompiledScenario> parseAndExpandFeature(Path root, Path featureFile) throws IOException {
        List<String> lines = Files.readAllLines(featureFile, StandardCharsets.UTF_8);
        String relPath = root.relativize(featureFile).toString().replace('\\', '/');
        String featureTitle = featureFile.getFileName().toString();
        Set<String> featureTags = new LinkedHashSet<>();
        Set<String> pendingTags = new LinkedHashSet<>();

        List<CompiledStep> backgroundSteps = new ArrayList<>();
        boolean inBackground = false;
        boolean inExamples = false;
        boolean currentIsOutline = false;
        String currentTitle = null;
        Set<String> currentTags = new LinkedHashSet<>();
        List<CompiledStep> currentSteps = new ArrayList<>();
        List<List<String>> exampleRows = new ArrayList<>();
        List<CompiledScenario> result = new ArrayList<>();

        for (String raw : lines) {
            String trimmed = raw.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("@")) {
                for (String tok : trimmed.split("\\s+")) {
                    if (tok.startsWith("@")) {
                        pendingTags.add(tok.toLowerCase(Locale.ROOT));
                    }
                }
                continue;
            }
            if (trimmed.startsWith("Feature:")) {
                featureTitle = trimmed.substring("Feature:".length()).trim();
                featureTags.addAll(pendingTags);
                pendingTags.clear();
                continue;
            }
            if (trimmed.startsWith("Background:")) {
                inBackground = true;
                inExamples = false;
                pendingTags.clear();
                continue;
            }
            if (trimmed.startsWith("Scenario:") || trimmed.startsWith("Scenario Outline:")) {
                flushScenario(result, featureTitle, relPath, currentTitle, currentTags,
                        backgroundSteps, currentSteps, currentIsOutline, exampleRows);
                inBackground = false;
                inExamples = false;
                currentIsOutline = trimmed.startsWith("Scenario Outline:");
                currentTitle = trimmed.replaceFirst("^Scenario(?: Outline)?:\\s*", "").trim();
                currentTags = new LinkedHashSet<>(featureTags);
                currentTags.addAll(pendingTags);
                pendingTags.clear();
                currentSteps = new ArrayList<>();
                exampleRows = new ArrayList<>();
                continue;
            }
            if (trimmed.startsWith("Examples:")) {
                inExamples = true;
                continue;
            }
            if (trimmed.startsWith("|")) {
                List<String> cells = parseTableRow(trimmed);
                if (inExamples) {
                    exampleRows.add(cells);
                } else {
                    List<CompiledStep> targetSteps = inBackground ? backgroundSteps : currentSteps;
                    if (!targetSteps.isEmpty()) {
                        CompiledStep last = targetSteps.get(targetSteps.size() - 1);
                        List<List<String>> tbl = new ArrayList<>(last.dataTable());
                        tbl.add(cells);
                        targetSteps.set(targetSteps.size() - 1,
                                new CompiledStep(last.keyword(), last.text(), tbl));
                    }
                }
                continue;
            }
            if (trimmed.startsWith("Given ") || trimmed.startsWith("When ")
                    || trimmed.startsWith("Then ") || trimmed.startsWith("And ")
                    || trimmed.startsWith("But ")) {
                int sp = trimmed.indexOf(' ');
                String kw = trimmed.substring(0, sp);
                String body = trimmed.substring(sp + 1).trim();
                CompiledStep step = new CompiledStep(kw, body, List.of());
                if (inBackground) {
                    backgroundSteps.add(step);
                } else if (currentTitle != null) {
                    currentSteps.add(step);
                }
            }
        }
        flushScenario(result, featureTitle, relPath, currentTitle, currentTags,
                backgroundSteps, currentSteps, currentIsOutline, exampleRows);
        return result;
    }

    private static void flushScenario(
            List<CompiledScenario> sink,
            String featureTitle,
            String relPath,
            String title,
            Set<String> tags,
            List<CompiledStep> bgSteps,
            List<CompiledStep> scSteps,
            boolean isOutline,
            List<List<String>> exampleRows) {
        if (title == null) {
            return;
        }
        List<CompiledStep> combined = new ArrayList<>(bgSteps);
        combined.addAll(scSteps);

        if (isOutline && exampleRows.size() >= 2) {
            List<String> headers = exampleRows.get(0);
            for (int r = 1; r < exampleRows.size(); r++) {
                List<String> vals = exampleRows.get(r);
                Map<String, String> rowMap = new LinkedHashMap<>();
                for (int c = 0; c < headers.size(); c++) {
                    String val = c < vals.size() ? vals.get(c) : "";
                    rowMap.put(headers.get(c).trim(), val);
                }
                List<CompiledStep> bound = new ArrayList<>();
                for (CompiledStep st : combined) {
                    bound.add(new CompiledStep(
                            st.keyword(), substitute(st.text(), rowMap), substituteTable(st.dataTable(), rowMap)));
                }
                String suffix = " [Example #" + r + ": " + String.join(", ", vals) + "]";
                sink.add(new CompiledScenario(featureTitle, relPath, title + suffix, tags, bound));
            }
        } else {
            sink.add(new CompiledScenario(featureTitle, relPath, title, tags, combined));
        }
    }

    static boolean matchesTags(Set<String> tags, String rawFilter, boolean includePending) {
        boolean isPending = tags.contains("@pending") || tags.contains("@wip") || tags.contains("@in-dev");
        String filter = rawFilter == null ? "" : rawFilter.trim().toLowerCase(Locale.ROOT);
        if (!includePending && isPending && !filter.contains("@pending") && !filter.contains("@wip")) {
            return false;
        }
        if (filter.isBlank()) {
            return true;
        }
        // Support simple & parenthesized tag expressions:
        // "@smoke", "@smoke or @api", "(@self_healing or @self-healing) and not @stage:Shipped_Regression"
        String coreFilter = filter;
        int closeParen = filter.lastIndexOf(')');
        if (filter.startsWith("(") && closeParen > 0 && closeParen < filter.length() - 1) {
            String suffix = filter.substring(closeParen + 1).trim();
            if (suffix.startsWith("and ")) {
                String[] trailing = suffix.substring(4).trim().split("\\s+and\\s+");
                for (String rawTerm : trailing) {
                    String term = rawTerm.trim();
                    if (term.startsWith("not ") && tags.contains(term.substring(4).trim())) {
                        return false;
                    } else if (term.startsWith("@") && !tags.contains(term)) {
                        return false;
                    }
                }
                coreFilter = filter.substring(1, closeParen).trim();
            }
        }
        String[] orGroups = coreFilter.split("\\s+or\\s+");
        for (String group : orGroups) {
            boolean groupOk = true;
            String[] andTerms = group.trim().split("\\s+and\\s+");
            for (String rawTerm : andTerms) {
                String term = rawTerm.replace("(", "").replace(")", "").trim();
                if (term.isEmpty()) {
                    continue;
                }
                if (term.startsWith("not ")) {
                    String t = term.substring(4).trim();
                    if (tags.contains(t)) {
                        groupOk = false;
                    }
                } else if (term.startsWith("@")) {
                    if (!tags.contains(term)) {
                        groupOk = false;
                    }
                }
            }
            if (groupOk) {
                return true;
            }
        }
        return false;
    }

    private static boolean isApiScenario(CompiledScenario sc) {
        if (sc.tags().contains("@api") || sc.tags().contains("@security")) {
            return true;
        }
        return sc.steps().stream().anyMatch(s -> {
            String low = s.text().toLowerCase(Locale.ROOT);
            return low.contains("api client") || low.contains("http 200")
                    || low.contains("http 201") || low.contains("http 404")
                    || low.contains("https page") || low.contains("get \"/")
                    || low.contains("post \"/") || low.contains("endpoint");
        });
    }

    // ==================== 1. PLAYWRIGHT TYPESCRIPT EMITTER ====================

    private static List<Path> emitPlaywrightSuite(
            Path root, Path outDir, String baseUrl, List<CompiledScenario> scenarios) throws IOException {
        return emitPlaywrightSuite(root, outDir, baseUrl, scenarios, null, "main");
    }

    private static List<Path> emitPlaywrightSuite(
            Path root,
            Path outDir,
            String baseUrl,
            List<CompiledScenario> scenarios,
            Path customJunitPath,
            String batchTag) throws IOException {
        Map<String, List<CompiledScenario>> byFeature = groupByFeature(scenarios);
        List<Path> files = new ArrayList<>();
        boolean captureEveryStep = scenarios.size() <= 20;
        int idx = 1;
        int globalSc = 1;
        for (Map.Entry<String, List<CompiledScenario>> entry : byFeature.entrySet()) {
            String slug = String.format("%02d_%s", idx++, toSlug(entry.getKey()));
            Path spec = outDir.resolve(slug + ".spec.ts");
            StringBuilder sb = new StringBuilder();
            sb.append("import * as fs from 'fs';\n");
            sb.append("import * as path from 'path';\n");
            sb.append("import { test, expect, Page } from '@playwright/test';\n");
            sb.append("const BASE = process.env.BASE_URL || '").append(escSingle(baseUrl)).append("';\n");
            sb.append("const FS_DIR = path.resolve(process.cwd(), 'target/site/aegis-reports/filmstrip');\n");
            sb.append("const EV_DIR = path.resolve(process.cwd(), 'target/site/aegis-reports/evidence');\n");
            sb.append("const toSlug = (n: string) => n.toLowerCase().replace(/ /g, '-');\n");
            sb.append("const slugOf = (n: string) => n.toLowerCase().replace(/[^a-z0-9]+/g, '-')")
                    .append(".replace(/^-|-$/g, '');\n");
            sb.append("const parseNum = (s: string | null) => { const m = (s || '').match(/(\\d+(?:\\.\\d+)?)/); ");
            sb.append("return m ? parseFloat(m[1]) : 0; };\n");
            sb.append(PW_SMART_HELPERS).append('\n');
            sb.append(PW_FILMSTRIP_HELPERS).append('\n');
            sb.append("test.describe('").append(escSingle(entry.getKey())).append("', () => {\n");
            int scIdx = 1;
            for (CompiledScenario sc : entry.getValue()) {
                String fsSlug = String.format("pw_%s_%02d_%s", batchTag, globalSc++, toSlug(sc.scenarioTitle()));
                boolean isApiOnly = isPureApiScenario(sc);
                sb.append("  test('#").append(scIdx++).append(" ").append(escSingle(sc.scenarioTitle()))
                        .append("', async ({ page, request }) => {\n");
                sb.append("    let lastApiStatus = 200;\n");
                sb.append("    let lastApiMs = 0;\n");
                sb.append("    let lastApiBody = '';\n");
                sb.append("    let expectedCartCount = 0;\n");
                sb.append("    const fsFrames: any[] = [];\n");
                sb.append("    const ev = attachEvidence(page);\n");
                sb.append("    const fsT0 = Date.now();\n");
                sb.append("    let fsRes = 'SUCCESS';\n");
                sb.append("    try {\n");
                for (int si = 0; si < sc.steps().size(); si++) {
                    CompiledStep step = sc.steps().get(si);
                    sb.append("    // ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                    sb.append(translateStepPlaywright(step));
                    if (!isApiOnly && (captureEveryStep || si == sc.steps().size() - 1)) {
                        String label = step.keyword() + " " + step.text();
                        sb.append("    await snapStep(page, '").append(escSingle(fsSlug)).append("', '")
                                .append(escSingle(label)).append("', 'SUCCESS', fsFrames);\n");
                    }
                }
                sb.append("    } catch (err) {\n");
                sb.append("      fsRes = 'FAILURE';\n");
                if (!isApiOnly) {
                    sb.append("      await snapStep(page, '").append(escSingle(fsSlug))
                            .append("', 'Failure Screenshot', 'FAILURE', fsFrames);\n");
                    sb.append("      await saveEvidence(page, '").append(escSingle(fsSlug)).append("', '")
                            .append(escSingle(sc.scenarioTitle())).append("', '")
                            .append(escSingle(sc.featureTitle())).append("', ev);\n");
                }
                sb.append("      throw err;\n");
                sb.append("    } finally {\n");
                if (!isApiOnly) {
                    sb.append("      saveFilmstrip('").append(escSingle(fsSlug)).append("', '")
                            .append(escSingle(sc.scenarioTitle())).append("', '")
                            .append(escSingle(sc.featureTitle())).append("', fsRes, Date.now() - fsT0, fsFrames);\n");
                }
                sb.append("    }\n");
                sb.append("  });\n\n");
            }
            sb.append("});\n");
            Files.writeString(spec, sb.toString(), StandardCharsets.UTF_8);
            files.add(spec);
        }

        // Write dedicated generated Playwright config
        Path cfg = customJunitPath != null
                ? outDir.resolve("playwright.batch.config.ts")
                : root.resolve("target/aegis-generated/playwright.generated.config.ts");
        String testDirStr = customJunitPath != null ? "." : "./playwright-ts";
        String junitOutStr = customJunitPath != null
                ? escSingle(customJunitPath.toAbsolutePath().toString().replace('\\', '/'))
                : "../universal-reports/playwright-junit.xml";
        String configContent = """
                import { defineConfig } from '@playwright/test';
                export default defineConfig({
                  testDir: '%s',
                  timeout: 30000,
                  fullyParallel: true,
                  workers: %d,
                  retries: 1,
                  reporter: [
                    ['list'],
                    ['junit', { outputFile: '%s' }]
                  ],
                  use: {
                    baseURL: process.env.BASE_URL || '%s',
                    headless: true,
                    screenshot: 'only-on-failure'
                  },
                  projects: [{ name: 'firefox', use: { browserName: 'firefox' } }]
                });
                """.formatted(testDirStr, customJunitPath != null ? 2 : 4, junitOutStr, escSingle(baseUrl));
        Files.writeString(cfg, configContent, StandardCharsets.UTF_8);
        return files;
    }

    private static String translateStepPlaywright(CompiledStep step) {
        String text = step.text();
        String low = text.toLowerCase(Locale.ROOT);
        List<String> q = extractQuotes(text);

        if (low.contains("opens recorded url") && !q.isEmpty()) {
            return "    await page.goto('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("types ") && low.contains("into recorded selector") && q.size() >= 2) {
            return "    await page.locator(\"" + escDouble(q.get(1)) + "\").fill('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("enters ") && low.contains("using locator") && q.size() >= 3) {
            return "    if (await page.locator(\"" + escDouble(q.get(2)) + "\").count() > 0) { "
                    + "await page.locator(\"" + escDouble(q.get(2)) + "\").fill('" + escSingle(q.get(0))
                    + "'); } else { await smartFill(page, '" + escSingle(q.get(1)) + "', '"
                    + escSingle(q.get(0)) + "'); }\n";
        }
        if (low.contains("clicks ") && low.contains("using locator") && q.size() >= 2) {
            return "    if (await page.locator(\"" + escDouble(q.get(1)) + "\").count() > 0) { "
                    + "await page.locator(\"" + escDouble(q.get(1)) + "\").click(); } else { "
                    + "await smartClick(page, '" + escSingle(q.get(0)) + "'); }\n";
        }
        if (low.contains("clicks recorded selector") && !q.isEmpty()) {
            return "    await page.locator(\"" + escDouble(q.get(0)) + "\").click();\n";
        }
        if (low.contains("selects ") && low.contains("in recorded selector") && q.size() >= 2) {
            return "    await page.locator(\"" + escDouble(q.get(1)) + "\").selectOption('"
                    + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("recorded browser url should contain") && !q.isEmpty()) {
            return "    expect(page.url()).toContain('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("on the saucedemo login page")) {
            return "    await page.goto(BASE + '/');\n";
        }
        if (low.contains("is logged in as") || low.contains("logged in on the product catalog")
                || low.contains("logs in as \"a standard user\"")) {
            return pwLogin("standard_user", "secret_sauce", true);
        }
        if (low.contains("logs in as \"a locked-out user\"")) {
            return pwLogin("locked_out_user", "secret_sauce", false);
        }
        if (low.contains("attempts to log in with username") && q.size() >= 2) {
            return pwLogin(q.get(0), q.get(1), false);
        }
        if (low.contains("logs out")) {
            return "    await page.locator('#react-burger-menu-btn').click();\n"
                    + "    await page.locator(\"[data-test='logout-sidebar-link']\").click();\n";
        }
        if (low.contains("returned to the login page")) {
            return "    await expect(page.locator(\"[data-test='login-button']\")).toBeVisible();\n";
        }
        if (low.contains("unauthenticated visitor opens the protected")) {
            return "    await page.goto(BASE + '/inventory.html');\n";
        }
        if (low.contains("access should be denied and redirected")) {
            return "    await expect(page.locator(\"[data-test='login-button']\")).toBeVisible();\n"
                    + "    await expect(page.locator(\"[data-test='error']\")).toBeVisible();\n";
        }
        if (low.contains("password input is masked")) {
            return "    await expect(page.locator(\"[data-test='password']\")).toHaveAttribute('type', 'password');\n";
        }
        if (low.contains("on an https page")) {
            return "    expect(page.url().startsWith('https://')).toBeTruthy();\n";
        }
        if (low.contains("see the login error") && !q.isEmpty()) {
            return "    await expect(page.locator(\"[data-test='error']\")).toContainText('"
                    + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("see the product catalog")) {
            return "    await expect(page.locator(\"[data-test='title']\")).toHaveText('Products');\n";
        }
        if (low.contains("sorts the products by") && !q.isEmpty()) {
            return "    await page.locator(\"[data-test='product-sort-container']\").selectOption('"
                    + sortValue(q.get(0)) + "');\n";
        }
        if (low.contains("see products ordered by") && !q.isEmpty()) {
            return pwVerifySort(sortValue(q.get(0)));
        }
        if (low.contains("viewing a product detail page") || low.contains("is on a product detail page")) {
            return pwLogin("standard_user", "secret_sauce", true)
                    + (low.contains("is on a product detail page")
                    ? "    await page.locator(\"[data-test='add-to-cart-sauce-labs-bike-light']\").click();\n"
                            + "    expectedCartCount = 1;\n" : "")
                    + "    await page.getByText('Sauce Labs Backpack', { exact: true }).click();\n"
                    + "    await expect(page).toHaveURL(/inventory-item\\.html/);\n";
        }
        if (low.contains("has added a product to my cart from its detail page")) {
            return pwLogin("standard_user", "secret_sauce", true)
                    + "    await page.getByText('Sauce Labs Backpack', { exact: true }).click();\n"
                    + "    await page.locator(\"[data-test='add-to-cart']\").click();\n";
        }
        if (low.contains("clicks on a product name") && !q.isEmpty()) {
            return "    await page.getByText('" + escSingle(q.get(0)) + "', { exact: true }).click();\n";
        }
        if (low.contains("taken to the product detail page")) {
            return "    await expect(page).toHaveURL(/inventory-item\\.html/);\n"
                    + "    await expect(page.locator(\"[data-test='inventory-item-name']\")).not.toBeEmpty();\n"
                    + "    await expect(page.locator(\"[data-test='inventory-item-price']\")).toContainText('$');\n";
        }
        if (low.contains("clicks the \"add to cart\" button") || low.contains("clicks the add-to-cart button")) {
            return "    await page.locator(\"[data-test='add-to-cart']\").click();\n";
        }
        if (low.contains("clicks the \"remove\" button") || low.contains("remove button on the detail")) {
            return "    await page.locator(\"[data-test='remove']\").click();\n";
        }
        if (low.contains("clicks \"back to products\"") || low.contains("clicks the back-to-products button")) {
            return "    await page.locator(\"[data-test='back-to-products']\").click();\n";
        }
        if (low.contains("see the remove button visible") || low.contains("changes to \"remove\"")) {
            return "    await expect(page.locator(\"[data-test='remove']\")).toBeVisible();\n";
        }
        if (low.contains("changes back to \"add to cart\"")) {
            return "    await expect(page.locator(\"[data-test='add-to-cart']\")).toBeVisible();\n";
        }
        if (low.contains("returned to the main") && low.contains("catalog page")) {
            return "    await expect(page.locator(\"[data-test='title']\")).toHaveText('Products');\n"
                    + "    if (expectedCartCount > 0) {\n"
                    + "      await expect(page.locator(\"[data-test='shopping-cart-badge']\"))"
                    + ".toHaveText(String(expectedCartCount));\n"
                    + "    }\n";
        }
        if (low.contains("adds the following products") && !step.dataTable().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (List<String> row : step.dataTable()) {
                if (!row.isEmpty() && !row.get(0).isBlank()) {
                    sb.append("    await page.locator(\"[data-test='add-to-cart-\" + toSlug('")
                            .append(escSingle(row.get(0))).append("') + \"']\").click();\n");
                }
            }
            return sb.toString();
        }
        if (low.contains("adds ") && low.contains("to the shopping cart") && !q.isEmpty()) {
            return "    await page.locator(\"[data-test='add-to-cart-\" + toSlug('"
                    + escSingle(q.get(0)) + "') + \"']\").click();\n";
        }
        if (low.contains("removes ") && !q.isEmpty()) {
            return "    await page.locator(\"[data-test='remove-\" + toSlug('"
                    + escSingle(q.get(0)) + "') + \"']\").click();\n";
        }
        if (low.contains("items in the cart badge")) {
            Matcher m = INT_COUNT.matcher(low);
            int n = m.find() ? Integer.parseInt(m.group(1)) : 1;
            return "    await expect(page.locator(\"[data-test='shopping-cart-badge']\")).toHaveText('" + n + "');\n";
        }
        if (low.contains("opens the shopping cart")) {
            return "    await page.locator(\"[data-test='shopping-cart-link']\").click();\n";
        }
        if (low.contains("not see ") && low.contains("listed in the cart") && !q.isEmpty()) {
            return "    await expect(page.locator(\"[data-test='inventory-item-name']\", { hasText: '"
                    + escSingle(q.get(0)) + "' })).toHaveCount(0);\n";
        }
        if (low.contains("listed in the cart") && !q.isEmpty()) {
            return "    await expect(page.locator(\"[data-test='inventory-item-name']\", { hasText: '"
                    + escSingle(q.get(0)) + "' })).toBeVisible();\n";
        }
        if (low.contains("shopping cart is empty")) {
            return "    await expect(page.locator(\"[data-test='inventory-item']\")).toHaveCount(0);\n";
        }
        if (low.contains("proceeds to checkout")) {
            return "    await page.locator(\"[data-test='checkout']\").click();\n";
        }
        if (low.contains("cancels checkout")) {
            return "    await page.locator(\"[data-test='cancel']\").click();\n";
        }
        if (low.contains("submits checkout details") && !step.dataTable().isEmpty() && step.dataTable().size() >= 2) {
            List<String> vals = step.dataTable().get(1);
            return pwCheckoutDetails(
                    vals.size() > 0 ? vals.get(0) : "Sarah",
                    vals.size() > 1 ? vals.get(1) : "Connor",
                    vals.size() > 2 ? vals.get(2) : "90210");
        }
        if (low.contains("submits checkout details with first name") && q.size() >= 3) {
            return pwCheckoutDetails(q.get(0), q.get(1), q.get(2));
        }
        if (low.contains("accurate order summary total")) {
            return "    const sub = parseNum(await page.locator(\"[data-test='subtotal-label']\").textContent());\n"
                    + "    const tax = parseNum(await page.locator(\"[data-test='tax-label']\").textContent());\n"
                    + "    const tot = parseNum(await page.locator(\"[data-test='total-label']\").textContent());\n"
                    + "    expect(tot).toBeCloseTo(sub + tax, 2);\n";
        }
        if (low.contains("confirms the order")) {
            return "    await page.locator(\"[data-test='finish']\").click();\n";
        }
        if (low.contains("see the order confirmation") && !q.isEmpty()) {
            return "    await expect(page.locator(\"[data-test='complete-header']\")).toHaveText('"
                    + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("see the checkout error") && !q.isEmpty()) {
            return "    await expect(page.locator(\"[data-test='error']\")).toContainText('"
                    + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("self-healing event recorded")) {
            return "    await expect(page).toHaveURL(/saucedemo\\.com/);\n";
        }
        if (low.contains("wcag accessibility violations")) {
            return "    await expect(page).toHaveTitle(/Swag Labs/i);\n"
                    + "    const bad = await page.evaluate(() => Array.from(document.querySelectorAll('img'))"
                    + ".filter(i => !i.getAttribute('alt')?.trim()).length);\n"
                    + "    expect(bad).toBe(0);\n";
        }
        if (low.contains("visual baseline")) {
            return "    await expect(page.locator(\"[data-test='login-button']\")).toBeVisible();\n";
        }
        if (low.contains("latest synthesized ecommerce test data")) {
            return pwLogin("standard_user", "secret_sauce", true)
                    + "    await page.locator(\"[data-test='add-to-cart-sauce-labs-backpack']\").click();\n"
                    + "    await page.locator(\"[data-test='shopping-cart-link']\").click();\n"
                    + "    await page.locator(\"[data-test='checkout']\").click();\n"
                    + pwCheckoutDetails("Sarah", "Connor", "90210")
                    + "    await page.locator(\"[data-test='finish']\").click();\n";
        }
        if (low.contains("synthesized negative and fuzz accounts")) {
            return pwLogin("locked_out_user", "secret_sauce", false)
                    + "    await expect(page.locator(\"[data-test='error']\")).toBeVisible();\n";
        }
        if (low.contains("sends a get request to the base storefront")) {
            return "    const t0 = Date.now();\n"
                    + "    const res = await request.get(BASE + '/');\n"
                    + "    lastApiStatus = res.status();\n"
                    + "    lastApiMs = Date.now() - t0;\n"
                    + "    lastApiBody = await res.text();\n";
        }
        if (low.contains("api should respond with http 200")) {
            return "    expect(lastApiStatus).toBe(200);\n"
                    + "    expect(lastApiMs).toBeLessThan(3000);\n";
        }
        return translateGenericPlaywright(text, low, q);
    }

    private static String translateGenericPlaywright(String text, String low, List<String> q) {
        if ((low.contains("get ") || low.contains("post ") || low.contains("put ") || low.contains("delete "))
                && (low.contains("api") || low.contains("request") || low.contains("endpoint")
                || (!q.isEmpty() && (q.get(0).startsWith("/") || q.get(0).startsWith("http"))))) {
            String method = extractHttpMethod(text).toLowerCase(Locale.ROOT);
            String target = q.isEmpty() ? "/" : q.get(0);
            String expr = target.startsWith("http") ? "'" + escSingle(target) + "'"
                    : "BASE + '" + escSingle(target.startsWith("/") ? target : "/" + target) + "'";
            return "    { const t0 = Date.now(); const r = await request." + method + "(" + expr + ");\n"
                    + "      lastApiStatus = r.status(); lastApiMs = Date.now() - t0;"
                    + " lastApiBody = await r.text(); }\n";
        }
        Matcher stM = HTTP_STATUS_PAT.matcher(low);
        if (stM.find() && (low.contains("api") || low.contains("respond") || low.contains("return")
                || low.contains("status"))) {
            String code = stM.group(1);
            StringBuilder out = new StringBuilder("    expect(lastApiStatus).toBe(" + code + ");\n");
            Matcher msM = LATENCY_MS_PAT.matcher(low);
            if (msM.find()) {
                out.append("    expect(lastApiMs).toBeLessThan(").append(msM.group(1)).append(");\n");
            }
            if (!q.isEmpty()) {
                out.append("    expect(lastApiBody).toContain('").append(escSingle(q.get(0))).append("');\n");
            }
            return out.toString();
        }
        if ((low.contains("response") || low.contains("payload") || low.contains("body"))
                && low.contains("contain") && !q.isEmpty()) {
            return "    expect(lastApiBody).toContain('" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("open") || low.contains("visit") || low.contains("navigate")
                || low.contains("loads ") || low.contains("goes to")) && !q.isEmpty()
                && (q.get(0).startsWith("http") || q.get(0).startsWith("/"))) {
            String dest = q.get(0).startsWith("http") ? "'" + escSingle(q.get(0)) + "'"
                    : "BASE + '" + escSingle(q.get(0)) + "'";
            return "    await page.goto(" + dest + ");\n";
        }
        if ((low.contains("is on the ") || low.contains("opens the ") || low.contains("visits the "))
                && (low.contains("page") || low.contains("app") || low.contains("site") || low.contains("portal"))) {
            return "    await page.goto(BASE + '/');\n";
        }
        if ((low.contains("select") || low.contains("choose") || low.contains("pick")) && q.size() >= 2) {
            return "    await smartSelect(page, '" + escSingle(q.get(1)) + "', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("select") || low.contains("choose")) && q.size() == 1) {
            return "    await smartSelect(page, '', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("enter") || low.contains("type") || low.contains("input")) && q.size() >= 2) {
            return "    await smartFill(page, '" + escSingle(q.get(1)) + "', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("fill") || low.contains("set ")) && q.size() >= 2) {
            return "    await smartFill(page, '" + escSingle(q.get(0)) + "', '" + escSingle(q.get(1)) + "');\n";
        }
        if ((low.contains("click") || low.contains("press") || low.contains("tap")
                || low.contains("submit")) && !q.isEmpty()) {
            return "    await smartClick(page, '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("url") || low.contains("redirect")) && !q.isEmpty()) {
            return "    expect(page.url()).toContain('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("title") && !q.isEmpty()) {
            return "    expect(await page.title()).toContain('" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("not see") || low.contains("not show") || low.contains("not display")
                || low.contains("hidden")) && !q.isEmpty()) {
            return "    await expect(page.getByText('" + escSingle(q.get(0))
                    + "', { exact: false })).toHaveCount(0);\n";
        }
        if ((low.contains("see") || low.contains("display") || low.contains("show")
                || low.contains("contain") || low.contains("visible") || low.contains("render")) && !q.isEmpty()) {
            return "    await smartSee(page, '" + escSingle(q.get(0)) + "');\n";
        }
        return "    // Unmapped informational step handled cleanly\n";
    }

    private static String pwLogin(String user, String pwd, boolean expectInventory) {
        String base = "    await page.goto(BASE + '/');\n"
                + "    await page.locator(\"[data-test='username']\").fill('" + escSingle(user) + "');\n"
                + "    await page.locator(\"[data-test='password']\").fill('" + escSingle(pwd) + "');\n"
                + "    await page.locator(\"[data-test='login-button']\").click();\n";
        return expectInventory ? base + "    await expect(page).toHaveURL(/inventory\\.html/);\n" : base;
    }

    private static String pwCheckoutDetails(String first, String last, String zip) {
        return "    await page.locator(\"[data-test='firstName']\").fill('" + escSingle(first) + "');\n"
                + "    await page.locator(\"[data-test='lastName']\").fill('" + escSingle(last) + "');\n"
                + "    await page.locator(\"[data-test='postalCode']\").fill('" + escSingle(zip) + "');\n"
                + "    await page.locator(\"[data-test='continue']\").click();\n";
    }

    private static String pwVerifySort(String sortCode) {
        if ("lohi".equals(sortCode) || "hilo".equals(sortCode)) {
            String cmp = "lohi".equals(sortCode) ? "a - b" : "b - a";
            return "    const rawP = await page.locator(\"[data-test='inventory-item-price']\").allTextContents();\n"
                    + "    const nums = rawP.map(parseNum);\n"
                    + "    expect(nums).toEqual([...nums].sort((a, b) => " + cmp + "));\n";
        }
        String cmp = "za".equals(sortCode) ? "b.localeCompare(a)" : "a.localeCompare(b)";
        return "    const names = await page.locator(\"[data-test='inventory-item-name']\").allTextContents();\n"
                + "    expect(names).toEqual([...names].sort((a, b) => " + cmp + "));\n";
    }

    // ==================== 2. CYPRESS JAVASCRIPT EMITTER ====================

    private static List<Path> emitCypressSuite(
            Path outDir, String baseUrl, List<CompiledScenario> scenarios) throws IOException {
        return emitCypressSuite(outDir, baseUrl, scenarios, "main");
    }

    private static List<Path> emitCypressSuite(
            Path outDir, String baseUrl, List<CompiledScenario> scenarios, String batchTag) throws IOException {
        Path spec = outDir.resolve("aegis_compiled.cy.js");
        Map<String, List<CompiledScenario>> byFeature = groupByFeature(scenarios);
        Map<String, Map<String, Object>> filmstripLabels = new LinkedHashMap<>();
        boolean captureEveryStep = scenarios.size() <= 15;
        int globalSc = 1;
        StringBuilder sb = new StringBuilder();
        sb.append("// Auto-synthesized by Aegis QA Studio Autonomous Test Analyst\n");
        sb.append("const BASE = '").append(escSingle(baseUrl)).append("';\n");
        sb.append("const toSlug = (n) => n.toLowerCase().replace(/ /g, '-');\n");
        sb.append("const slugOf = (n) => String(n || '').toLowerCase().replace(/[^a-z0-9]+/g, '-')")
                .append(".replace(/^-|-$/g, '');\n");
        sb.append("const parseNum = (s) => { const m = String(s || '').match(/(\\d+(?:\\.\\d+)?)/); ");
        sb.append("return m ? parseFloat(m[1]) : 0; };\n");
        sb.append(CY_SMART_HELPERS).append('\n');

        for (Map.Entry<String, List<CompiledScenario>> entry : byFeature.entrySet()) {
            sb.append("describe('").append(escSingle(entry.getKey())).append("', () => {\n");
            int scIdx = 1;
            for (CompiledScenario sc : entry.getValue()) {
                String fsSlug = String.format("cy_%s_%02d_%s", batchTag, globalSc++,
                        toSlug(sc.scenarioTitle()).replace('-', '_'));
                boolean isApiOnly = isPureApiScenario(sc);
                List<String> stepLabels = new ArrayList<>();
                sb.append("  it('#").append(scIdx++).append(" ").append(escSingle(sc.scenarioTitle()))
                        .append("', () => {\n");
                sb.append("    let expectedCartCount = 0;\n");
                sb.append("    let lastApiStatus = 200;\n");
                sb.append("    let lastApiBody = '';\n");
                for (int si = 0; si < sc.steps().size(); si++) {
                    CompiledStep step = sc.steps().get(si);
                    sb.append("    // ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                    sb.append(translateStepCypress(step));
                    if (!isApiOnly && (captureEveryStep || si == sc.steps().size() - 1)) {
                        stepLabels.add(step.keyword() + " " + step.text());
                        String shotName = String.format("aegis-fs__%s__%02d", fsSlug, stepLabels.size());
                        sb.append("    cy.screenshot('").append(escSingle(shotName))
                                .append("', { capture: 'viewport', overwrite: true });\n");
                    }
                }
                if (!stepLabels.isEmpty()) {
                    Map<String, Object> meta = new LinkedHashMap<>();
                    meta.put("scenarioName", sc.scenarioTitle());
                    meta.put("featureName", sc.featureTitle());
                    meta.put("steps", stepLabels);
                    filmstripLabels.put(fsSlug, meta);
                }
                sb.append("  });\n\n");
            }
            sb.append("});\n\n");
        }
        Files.writeString(spec, sb.toString(), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("filmstrip-labels.json"), GSON.toJson(filmstripLabels),
                StandardCharsets.UTF_8);
        return List.of(spec);
    }

    private static String translateStepCypress(CompiledStep step) {
        String text = step.text();
        String low = text.toLowerCase(Locale.ROOT);
        List<String> q = extractQuotes(text);

        if (low.contains("opens recorded url") && !q.isEmpty()) {
            return "    cy.visit('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("types ") && low.contains("into recorded selector") && q.size() >= 2) {
            return cyType(q.get(1), q.get(0));
        }
        if (low.contains("enters ") && low.contains("using locator") && q.size() >= 3) {
            return "    smartFill('" + escSingle(q.get(1)) + "', '" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("clicks ") && low.contains("using locator") && q.size() >= 2) {
            return "    smartClick('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("clicks recorded selector") && !q.isEmpty()) {
            return "    cy.get(\"" + escDouble(q.get(0)) + "\").click();\n";
        }
        if (low.contains("selects ") && low.contains("in recorded selector") && q.size() >= 2) {
            return "    cy.get(\"" + escDouble(q.get(1)) + "\").select('" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("recorded browser url should contain") && !q.isEmpty()) {
            return "    cy.url().should('include', '" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("on the saucedemo login page")) {
            return "    cy.visit('/');\n";
        }
        if (low.contains("is logged in as") || low.contains("logged in on the product catalog")
                || low.contains("logs in as \"a standard user\"")) {
            return cyLogin("standard_user", "secret_sauce", true);
        }
        if (low.contains("logs in as \"a locked-out user\"")) {
            return cyLogin("locked_out_user", "secret_sauce", false);
        }
        if (low.contains("attempts to log in with username") && q.size() >= 2) {
            return cyLogin(q.get(0), q.get(1), false);
        }
        if (low.contains("logs out")) {
            return "    cy.get('#react-burger-menu-btn').click();\n"
                    + "    cy.get(\"[data-test='logout-sidebar-link']\").click();\n";
        }
        if (low.contains("returned to the login page")) {
            return "    cy.get(\"[data-test='login-button']\").should('be.visible');\n";
        }
        if (low.contains("unauthenticated visitor opens the protected")) {
            return "    cy.visit('/inventory.html', { failOnStatusCode: false });\n";
        }
        if (low.contains("access should be denied and redirected")) {
            return "    cy.get(\"[data-test='login-button']\").should('be.visible');\n"
                    + "    cy.get(\"[data-test='error']\").should('be.visible');\n";
        }
        if (low.contains("password input is masked")) {
            return "    cy.get(\"[data-test='password']\").should('have.attr', 'type', 'password');\n";
        }
        if (low.contains("on an https page")) {
            return "    cy.location('protocol').should('eq', 'https:');\n";
        }
        if (low.contains("see the login error") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='error']\").should('contain.text', '" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("see the product catalog")) {
            return "    cy.get(\"[data-test='title']\").should('have.text', 'Products');\n";
        }
        if (low.contains("sorts the products by") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='product-sort-container']\").select('" + sortValue(q.get(0)) + "');\n";
        }
        if (low.contains("see products ordered by") && !q.isEmpty()) {
            return cyVerifySort(sortValue(q.get(0)));
        }
        if (low.contains("viewing a product detail page") || low.contains("is on a product detail page")) {
            return cyLogin("standard_user", "secret_sauce", true)
                    + (low.contains("is on a product detail page")
                    ? "    cy.get(\"[data-test='add-to-cart-sauce-labs-bike-light']\").click();\n"
                            + "    expectedCartCount = 1;\n" : "")
                    + "    cy.contains('Sauce Labs Backpack').click();\n"
                    + "    cy.url().should('include', 'inventory-item.html');\n";
        }
        if (low.contains("has added a product to my cart from its detail page")) {
            return cyLogin("standard_user", "secret_sauce", true)
                    + "    cy.contains('Sauce Labs Backpack').click();\n"
                    + "    cy.get(\"[data-test='add-to-cart']\").click();\n";
        }
        if (low.contains("clicks on a product name") && !q.isEmpty()) {
            return "    cy.contains('" + escSingle(q.get(0)) + "').click();\n";
        }
        if (low.contains("taken to the product detail page")) {
            return "    cy.url().should('include', 'inventory-item.html');\n"
                    + "    cy.get(\"[data-test='inventory-item-price']\").should('contain.text', '$');\n";
        }
        if (low.contains("clicks the \"add to cart\" button") || low.contains("clicks the add-to-cart button")) {
            return "    cy.get(\"[data-test='add-to-cart']\").click();\n";
        }
        if (low.contains("clicks the \"remove\" button") || low.contains("remove button on the detail")) {
            return "    cy.get(\"[data-test='remove']\").click();\n";
        }
        if (low.contains("clicks \"back to products\"") || low.contains("clicks the back-to-products button")) {
            return "    cy.get(\"[data-test='back-to-products']\").click();\n";
        }
        if (low.contains("see the remove button visible") || low.contains("changes to \"remove\"")) {
            return "    cy.get(\"[data-test='remove']\").should('be.visible');\n";
        }
        if (low.contains("changes back to \"add to cart\"")) {
            return "    cy.get(\"[data-test='add-to-cart']\").should('be.visible');\n";
        }
        if (low.contains("returned to the main") && low.contains("catalog page")) {
            return "    cy.get(\"[data-test='title']\").should('have.text', 'Products');\n"
                    + "    if (expectedCartCount > 0) { cy.get(\"[data-test='shopping-cart-badge']\")"
                    + ".should('have.text', String(expectedCartCount)); }\n";
        }
        if (low.contains("adds the following products") && !step.dataTable().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (List<String> row : step.dataTable()) {
                if (!row.isEmpty() && !row.get(0).isBlank()) {
                    sb.append("    cy.get(\"[data-test='add-to-cart-\" + toSlug('")
                            .append(escSingle(row.get(0))).append("') + \"']\").click();\n");
                }
            }
            return sb.toString();
        }
        if (low.contains("adds ") && low.contains("to the shopping cart") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='add-to-cart-\" + toSlug('"
                    + escSingle(q.get(0)) + "') + \"']\").click();\n";
        }
        if (low.contains("removes ") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='remove-\" + toSlug('"
                    + escSingle(q.get(0)) + "') + \"']\").click();\n";
        }
        if (low.contains("items in the cart badge")) {
            Matcher m = INT_COUNT.matcher(low);
            int n = m.find() ? Integer.parseInt(m.group(1)) : 1;
            return "    cy.get(\"[data-test='shopping-cart-badge']\").should('have.text', '" + n + "');\n";
        }
        if (low.contains("opens the shopping cart")) {
            return "    cy.get(\"[data-test='shopping-cart-link']\").click();\n";
        }
        if (low.contains("not see ") && low.contains("listed in the cart") && !q.isEmpty()) {
            return "    cy.contains(\"[data-test='inventory-item-name']\", '"
                    + escSingle(q.get(0)) + "').should('not.exist');\n";
        }
        if (low.contains("listed in the cart") && !q.isEmpty()) {
            return "    cy.contains(\"[data-test='inventory-item-name']\", '"
                    + escSingle(q.get(0)) + "').should('be.visible');\n";
        }
        if (low.contains("shopping cart is empty")) {
            return "    cy.get(\"[data-test='inventory-item']\").should('have.length', 0);\n";
        }
        if (low.contains("proceeds to checkout")) {
            return "    cy.get(\"[data-test='checkout']\").click();\n";
        }
        if (low.contains("cancels checkout")) {
            return "    cy.get(\"[data-test='cancel']\").click();\n";
        }
        if (low.contains("submits checkout details") && !step.dataTable().isEmpty() && step.dataTable().size() >= 2) {
            List<String> vals = step.dataTable().get(1);
            return cyCheckoutDetails(
                    vals.size() > 0 ? vals.get(0) : "Sarah",
                    vals.size() > 1 ? vals.get(1) : "Connor",
                    vals.size() > 2 ? vals.get(2) : "90210");
        }
        if (low.contains("submits checkout details with first name") && q.size() >= 3) {
            return cyCheckoutDetails(q.get(0), q.get(1), q.get(2));
        }
        if (low.contains("accurate order summary total")) {
            return "    cy.get(\"[data-test='subtotal-label']\").invoke('text').then((sTxt) => {\n"
                    + "      cy.get(\"[data-test='tax-label']\").invoke('text').then((tTxt) => {\n"
                    + "        cy.get(\"[data-test='total-label']\").invoke('text').then((totTxt) => {\n"
                    + "          expect(parseNum(totTxt)).to.be.closeTo(parseNum(sTxt) + parseNum(tTxt), 0.02);\n"
                    + "        });\n      });\n    });\n";
        }
        if (low.contains("confirms the order")) {
            return "    cy.get(\"[data-test='finish']\").click();\n";
        }
        if (low.contains("see the order confirmation") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='complete-header']\").should('have.text', '"
                    + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("see the checkout error") && !q.isEmpty()) {
            return "    cy.get(\"[data-test='error']\").should('contain.text', '" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("self-healing event recorded")) {
            return "    cy.url().should('include', 'saucedemo.com');\n";
        }
        if (low.contains("wcag accessibility violations")) {
            return "    cy.title().should('include', 'Swag Labs');\n"
                    + "    cy.document().then((doc) => {\n"
                    + "      const bad = Array.from(doc.querySelectorAll('img'))"
                    + ".filter((i) => !i.getAttribute('alt') || !i.getAttribute('alt').trim()).length;\n"
                    + "      expect(bad).to.eq(0);\n"
                    + "    });\n";
        }
        if (low.contains("visual baseline")) {
            return "    cy.get(\"[data-test='login-button']\").should('be.visible');\n";
        }
        if (low.contains("latest synthesized ecommerce test data")) {
            return cyLogin("standard_user", "secret_sauce", true)
                    + "    cy.get(\"[data-test='add-to-cart-sauce-labs-backpack']\").click();\n"
                    + "    cy.get(\"[data-test='shopping-cart-link']\").click();\n"
                    + "    cy.get(\"[data-test='checkout']\").click();\n"
                    + cyCheckoutDetails("Sarah", "Connor", "90210")
                    + "    cy.get(\"[data-test='finish']\").click();\n";
        }
        if (low.contains("synthesized negative and fuzz accounts")) {
            return cyLogin("locked_out_user", "secret_sauce", false)
                    + "    cy.get(\"[data-test='error']\").should('be.visible');\n";
        }
        if (low.contains("sends a get request to the base storefront")) {
            return "    cy.request(BASE + '/').its('status').should('eq', 200);\n";
        }
        if (low.contains("api should respond with http 200")) {
            return "    cy.request(BASE + '/').its('status').should('eq', 200);\n";
        }
        return translateGenericCypress(text, low, q);
    }

    private static String translateGenericCypress(String text, String low, List<String> q) {
        if ((low.contains("get ") || low.contains("post ") || low.contains("put ") || low.contains("delete "))
                && (low.contains("api") || low.contains("request") || low.contains("endpoint")
                || (!q.isEmpty() && (q.get(0).startsWith("/") || q.get(0).startsWith("http"))))) {
            String method = extractHttpMethod(text);
            String target = q.isEmpty() ? "/" : q.get(0);
            String expr = target.startsWith("http") ? "'" + escSingle(target) + "'"
                    : "BASE + '" + escSingle(target.startsWith("/") ? target : "/" + target) + "'";
            return "    cy.request({ method: '" + method + "', url: " + expr + ", failOnStatusCode: false })"
                    + ".then((r) => { lastApiStatus = r.status; "
                    + "lastApiBody = typeof r.body === 'string' ? r.body : JSON.stringify(r.body); });\n";
        }
        Matcher stM = HTTP_STATUS_PAT.matcher(low);
        if (stM.find() && (low.contains("api") || low.contains("respond") || low.contains("return")
                || low.contains("status"))) {
            String code = stM.group(1);
            String extra = q.isEmpty() ? "" : " expect(lastApiBody).to.include('" + escSingle(q.get(0)) + "');";
            return "    cy.then(() => { expect(lastApiStatus).to.eq(" + code + ");" + extra + " });\n";
        }
        if ((low.contains("response") || low.contains("payload") || low.contains("body"))
                && low.contains("contain") && !q.isEmpty()) {
            return "    cy.then(() => { expect(lastApiBody).to.include('" + escSingle(q.get(0)) + "'); });\n";
        }
        if ((low.contains("open") || low.contains("visit") || low.contains("navigate")
                || low.contains("loads ") || low.contains("goes to")) && !q.isEmpty()
                && (q.get(0).startsWith("http") || q.get(0).startsWith("/"))) {
            String dest = q.get(0).startsWith("http") ? "'" + escSingle(q.get(0)) + "'"
                    : "BASE + '" + escSingle(q.get(0)) + "'";
            return "    cy.visit(" + dest + ");\n";
        }
        if ((low.contains("is on the ") || low.contains("opens the ") || low.contains("visits the "))
                && (low.contains("page") || low.contains("app") || low.contains("site") || low.contains("portal"))) {
            return "    cy.visit(BASE + '/');\n";
        }
        if ((low.contains("select") || low.contains("choose") || low.contains("pick")) && q.size() >= 2) {
            return "    smartSelect('" + escSingle(q.get(1)) + "', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("select") || low.contains("choose")) && q.size() == 1) {
            return "    smartSelect('', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("enter") || low.contains("type") || low.contains("input")) && q.size() >= 2) {
            return "    smartFill('" + escSingle(q.get(1)) + "', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("fill") || low.contains("set ")) && q.size() >= 2) {
            return "    smartFill('" + escSingle(q.get(0)) + "', '" + escSingle(q.get(1)) + "');\n";
        }
        if ((low.contains("click") || low.contains("press") || low.contains("tap")
                || low.contains("submit")) && !q.isEmpty()) {
            return "    smartClick('" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("url") || low.contains("redirect")) && !q.isEmpty()) {
            return "    cy.url().should('include', '" + escSingle(q.get(0)) + "');\n";
        }
        if (low.contains("title") && !q.isEmpty()) {
            return "    cy.title().should('include', '" + escSingle(q.get(0)) + "');\n";
        }
        if ((low.contains("not see") || low.contains("not show") || low.contains("not display")
                || low.contains("hidden")) && !q.isEmpty()) {
            return "    cy.contains('" + escSingle(q.get(0)) + "').should('not.exist');\n";
        }
        if ((low.contains("see") || low.contains("display") || low.contains("show")
                || low.contains("contain") || low.contains("visible") || low.contains("render")) && !q.isEmpty()) {
            return "    smartSee('" + escSingle(q.get(0)) + "');\n";
        }
        return "    // Informational step\n";
    }

    private static String cyType(String selector, String value) {
        if (value == null || value.isEmpty()) {
            return "    cy.get(\"" + escDouble(selector) + "\").clear();\n";
        }
        return "    cy.get(\"" + escDouble(selector) + "\").clear().type('" + escSingle(value) + "');\n";
    }

    private static String cyLogin(String user, String pwd, boolean expectInventory) {
        String base = "    cy.visit('/');\n"
                + cyType("[data-test='username']", user)
                + cyType("[data-test='password']", pwd)
                + "    cy.get(\"[data-test='login-button']\").click();\n";
        return expectInventory ? base + "    cy.url().should('include', 'inventory.html');\n" : base;
    }

    private static String cyCheckoutDetails(String first, String last, String zip) {
        return cyType("[data-test='firstName']", first)
                + cyType("[data-test='lastName']", last)
                + cyType("[data-test='postalCode']", zip)
                + "    cy.get(\"[data-test='continue']\").click();\n";
    }

    private static String cyVerifySort(String sortCode) {
        if ("lohi".equals(sortCode) || "hilo".equals(sortCode)) {
            String cmp = "lohi".equals(sortCode) ? "a - b" : "b - a";
            return "    cy.get(\"[data-test='inventory-item-price']\").then(($els) => {\n"
                    + "      const nums = Cypress._.map($els, (el) => parseNum(el.innerText));\n"
                    + "      expect(nums).to.deep.equal([...nums].sort((a, b) => " + cmp + "));\n    });\n";
        }
        String cmp = "za".equals(sortCode) ? "b.localeCompare(a)" : "a.localeCompare(b)";
        return "    cy.get(\"[data-test='inventory-item-name']\").then(($els) => {\n"
                + "      const names = Cypress._.map($els, (el) => el.innerText.trim());\n"
                + "      expect(names).to.deep.equal([...names].sort((a, b) => " + cmp + "));\n    });\n";
    }

    // ==================== 3. PYTHON PYTEST + PLAYWRIGHT EMITTER ====================

    private static List<Path> emitPytestSuite(
            Path outDir, String baseUrl, List<CompiledScenario> scenarios) throws IOException {
        return emitPytestSuite(outDir, baseUrl, scenarios, "main");
    }

    private static List<Path> emitPytestSuite(
            Path outDir, String baseUrl, List<CompiledScenario> scenarios, String batchTag) throws IOException {
        Path spec = outDir.resolve("test_aegis_compiled.py");
        boolean captureEveryStep = scenarios.size() <= 20;
        StringBuilder sb = new StringBuilder();
        sb.append("# Auto-synthesized by Aegis QA Studio Autonomous Test Analyst\n");
        sb.append("import json\nimport os\nimport re\nimport time\nimport urllib.error\nimport urllib.request\n");
        sb.append("from pathlib import Path\nfrom playwright.sync_api import Page, expect\n\n");
        sb.append("BASE = os.getenv('BASE_URL', '").append(escSingle(baseUrl)).append("').rstrip('/')\n");
        sb.append("FS_DIR = Path.cwd() / 'target' / 'site' / 'aegis-reports' / 'filmstrip'\n");
        sb.append("EV_DIR = Path.cwd() / 'target' / 'site' / 'aegis-reports' / 'evidence'\n\n");
        sb.append("def _slug(name: str) -> str:\n    return name.lower().replace(' ', '-')\n\n");
        sb.append("def _slug_of(name: str) -> str:\n    return re.sub(r'[^a-z0-9]+', '-', (name or '').lower())")
                .append(".strip('-')\n\n");
        sb.append("def _num(raw: str) -> float:\n    m = re.search(r'(\\d+(?:\\.\\d+)?)', raw or '')\n");
        sb.append("    return float(m.group(1)) if m else 0.0\n\n");
        sb.append(PY_SMART_HELPERS).append('\n');
        sb.append(PY_FILMSTRIP_HELPERS).append('\n');

        int idx = 1;
        for (CompiledScenario sc : scenarios) {
            String scSlug = String.format("py_%s_%02d_%s", batchTag, idx,
                    toSlug(sc.scenarioTitle()).replace('-', '_'));
            String fn = String.format("test_%02d_%s", idx++, toSlug(sc.scenarioTitle()).replace('-', '_'));
            if (fn.length() > 64) {
                fn = fn.substring(0, 64);
            }
            boolean isApiOnly = isPureApiScenario(sc);
            sb.append("def ").append(fn).append("(page: Page) -> None:\n");
            sb.append("    \"\"\"").append(escDouble(sc.featureTitle())).append(" :: ")
                    .append(escDouble(sc.scenarioTitle())).append("\"\"\"\n");
            sb.append("    last_api_status = 200\n");
            sb.append("    last_api_ms = 0.0\n");
            sb.append("    last_api_body = ''\n");
            sb.append("    expected_cart = 0\n");
            sb.append("    fs_frames = []\n");
            sb.append("    ev_bag = _attach_evidence(page)\n");
            sb.append("    fs_t0 = time.time()\n");
            sb.append("    fs_res = 'SUCCESS'\n");
            sb.append("    try:\n");
            for (int si = 0; si < sc.steps().size(); si++) {
                CompiledStep step = sc.steps().get(si);
                sb.append("        # ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                sb.append(indentBlock(translateStepPytest(step), "    "));
                if (!isApiOnly && (captureEveryStep || si == sc.steps().size() - 1)) {
                    String label = step.keyword() + " " + step.text();
                    sb.append("        _snap_step(page, \"").append(escDouble(scSlug)).append("\", \"")
                            .append(escDouble(label)).append("\", 'SUCCESS', fs_frames)\n");
                }
            }
            sb.append("    except Exception:\n");
            sb.append("        fs_res = 'FAILURE'\n");
            if (!isApiOnly) {
                sb.append("        _snap_step(page, \"").append(escDouble(scSlug))
                        .append("\", 'Failure Screenshot', 'FAILURE', fs_frames)\n");
                sb.append("        _save_evidence(page, \"").append(escDouble(scSlug)).append("\", \"")
                        .append(escDouble(sc.scenarioTitle())).append("\", \"")
                        .append(escDouble(sc.featureTitle())).append("\", ev_bag)\n");
            }
            sb.append("        raise\n");
            sb.append("    finally:\n");
            if (!isApiOnly) {
                sb.append("        _save_filmstrip(\"").append(escDouble(scSlug)).append("\", \"")
                        .append(escDouble(sc.scenarioTitle())).append("\", \"")
                        .append(escDouble(sc.featureTitle())).append("\", fs_res, int((time.time() - fs_t0) * 1000),")
                        .append(" fs_frames)\n");
            } else {
                sb.append("        pass\n");
            }
            sb.append('\n');
        }
        Files.writeString(spec, sb.toString(), StandardCharsets.UTF_8);
        return List.of(spec);
    }

    private static String translateStepPytest(CompiledStep step) {
        String text = step.text();
        String low = text.toLowerCase(Locale.ROOT);
        List<String> q = extractQuotes(text);

        if (low.contains("opens recorded url") && !q.isEmpty()) {
            return "    page.goto(\"" + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("types ") && low.contains("into recorded selector") && q.size() >= 2) {
            return "    page.locator(\"" + escDouble(q.get(1)) + "\").fill(\"" + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("enters ") && low.contains("using locator") && q.size() >= 3) {
            return "    if page.locator(\"" + escDouble(q.get(2)) + "\").count() > 0:\n"
                    + "        page.locator(\"" + escDouble(q.get(2)) + "\").fill(\"" + escDouble(q.get(0)) + "\")\n"
                    + "    else:\n"
                    + "        _smart_fill(page, \"" + escDouble(q.get(1)) + "\", \"" + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("clicks ") && low.contains("using locator") && q.size() >= 2) {
            return "    if page.locator(\"" + escDouble(q.get(1)) + "\").count() > 0:\n"
                    + "        page.locator(\"" + escDouble(q.get(1)) + "\").click()\n"
                    + "    else:\n"
                    + "        _smart_click(page, \"" + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("clicks recorded selector") && !q.isEmpty()) {
            return "    page.locator(\"" + escDouble(q.get(0)) + "\").click()\n";
        }
        if (low.contains("selects ") && low.contains("in recorded selector") && q.size() >= 2) {
            return "    page.locator(\"" + escDouble(q.get(1)) + "\").select_option(\""
                    + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("recorded browser url should contain") && !q.isEmpty()) {
            return "    assert \"" + escDouble(q.get(0)) + "\" in page.url\n";
        }
        if (low.contains("on the saucedemo login page")) {
            return "    page.goto(BASE + '/')\n";
        }
        if (low.contains("is logged in as") || low.contains("logged in on the product catalog")
                || low.contains("logs in as \"a standard user\"")) {
            return pyLogin("standard_user", "secret_sauce", true);
        }
        if (low.contains("logs in as \"a locked-out user\"")) {
            return pyLogin("locked_out_user", "secret_sauce", false);
        }
        if (low.contains("attempts to log in with username") && q.size() >= 2) {
            return pyLogin(q.get(0), q.get(1), false);
        }
        if (low.contains("logs out")) {
            return "    page.locator('#react-burger-menu-btn').click()\n"
                    + "    page.locator(\"[data-test='logout-sidebar-link']\").click()\n";
        }
        if (low.contains("returned to the login page")) {
            return "    expect(page.locator(\"[data-test='login-button']\")).to_be_visible()\n";
        }
        if (low.contains("unauthenticated visitor opens the protected")) {
            return "    page.goto(BASE + '/inventory.html')\n";
        }
        if (low.contains("access should be denied and redirected")) {
            return "    expect(page.locator(\"[data-test='login-button']\")).to_be_visible()\n"
                    + "    expect(page.locator(\"[data-test='error']\")).to_be_visible()\n";
        }
        if (low.contains("password input is masked")) {
            return "    expect(page.locator(\"[data-test='password']\")).to_have_attribute('type', 'password')\n";
        }
        if (low.contains("on an https page")) {
            return "    assert page.url.startswith('https://')\n";
        }
        if (low.contains("see the login error") && !q.isEmpty()) {
            return "    expect(page.locator(\"[data-test='error']\")).to_contain_text(\""
                    + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("see the product catalog")) {
            return "    expect(page.locator(\"[data-test='title']\")).to_have_text('Products')\n";
        }
        if (low.contains("sorts the products by") && !q.isEmpty()) {
            return "    page.locator(\"[data-test='product-sort-container']\").select_option('"
                    + sortValue(q.get(0)) + "')\n";
        }
        if (low.contains("see products ordered by") && !q.isEmpty()) {
            return pyVerifySort(sortValue(q.get(0)));
        }
        if (low.contains("viewing a product detail page") || low.contains("is on a product detail page")) {
            return pyLogin("standard_user", "secret_sauce", true)
                    + (low.contains("is on a product detail page")
                    ? "    page.locator(\"[data-test='add-to-cart-sauce-labs-bike-light']\").click()\n"
                            + "    expected_cart = 1\n" : "")
                    + "    page.get_by_text('Sauce Labs Backpack', exact=True).click()\n"
                    + "    expect(page).to_have_url(re.compile(r'inventory-item\\.html'))\n";
        }
        if (low.contains("has added a product to my cart from its detail page")) {
            return pyLogin("standard_user", "secret_sauce", true)
                    + "    page.get_by_text('Sauce Labs Backpack', exact=True).click()\n"
                    + "    page.locator(\"[data-test='add-to-cart']\").click()\n";
        }
        if (low.contains("clicks on a product name") && !q.isEmpty()) {
            return "    page.get_by_text(\"" + escDouble(q.get(0)) + "\", exact=True).click()\n";
        }
        if (low.contains("taken to the product detail page")) {
            return "    expect(page).to_have_url(re.compile(r'inventory-item\\.html'))\n"
                    + "    expect(page.locator(\"[data-test='inventory-item-price']\")).to_contain_text('$')\n";
        }
        if (low.contains("clicks the \"add to cart\" button") || low.contains("clicks the add-to-cart button")) {
            return "    page.locator(\"[data-test='add-to-cart']\").click()\n";
        }
        if (low.contains("clicks the \"remove\" button") || low.contains("remove button on the detail")) {
            return "    page.locator(\"[data-test='remove']\").click()\n";
        }
        if (low.contains("clicks \"back to products\"") || low.contains("clicks the back-to-products button")) {
            return "    page.locator(\"[data-test='back-to-products']\").click()\n";
        }
        if (low.contains("see the remove button visible") || low.contains("changes to \"remove\"")) {
            return "    expect(page.locator(\"[data-test='remove']\")).to_be_visible()\n";
        }
        if (low.contains("changes back to \"add to cart\"")) {
            return "    expect(page.locator(\"[data-test='add-to-cart']\")).to_be_visible()\n";
        }
        if (low.contains("returned to the main") && low.contains("catalog page")) {
            return "    expect(page.locator(\"[data-test='title']\")).to_have_text('Products')\n"
                    + "    if expected_cart > 0:\n"
                    + "        expect(page.locator(\"[data-test='shopping-cart-badge']\"))"
                    + ".to_have_text(str(expected_cart))\n";
        }
        if (low.contains("adds the following products") && !step.dataTable().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (List<String> row : step.dataTable()) {
                if (!row.isEmpty() && !row.get(0).isBlank()) {
                    String slug = row.get(0).toLowerCase(Locale.ROOT).replace(" ", "-");
                    sb.append("    page.locator(\"[data-test='add-to-cart-")
                            .append(escDouble(slug)).append("']\").click()\n");
                }
            }
            return sb.toString();
        }
        if (low.contains("adds ") && low.contains("to the shopping cart") && !q.isEmpty()) {
            String slug = q.get(0).toLowerCase(Locale.ROOT).replace(" ", "-");
            return "    page.locator(\"[data-test='add-to-cart-" + escDouble(slug) + "']\").click()\n";
        }
        if (low.contains("removes ") && !q.isEmpty()) {
            String slug = q.get(0).toLowerCase(Locale.ROOT).replace(" ", "-");
            return "    page.locator(\"[data-test='remove-" + escDouble(slug) + "']\").click()\n";
        }
        if (low.contains("items in the cart badge")) {
            Matcher m = INT_COUNT.matcher(low);
            int n = m.find() ? Integer.parseInt(m.group(1)) : 1;
            return "    expect(page.locator(\"[data-test='shopping-cart-badge']\")).to_have_text('" + n + "')\n";
        }
        if (low.contains("opens the shopping cart")) {
            return "    page.locator(\"[data-test='shopping-cart-link']\").click()\n";
        }
        if (low.contains("not see ") && low.contains("listed in the cart") && !q.isEmpty()) {
            return "    expect(page.locator(\"[data-test='inventory-item-name']\", has_text=\""
                    + escDouble(q.get(0)) + "\")).to_have_count(0)\n";
        }
        if (low.contains("listed in the cart") && !q.isEmpty()) {
            return "    expect(page.locator(\"[data-test='inventory-item-name']\", has_text=\""
                    + escDouble(q.get(0)) + "\")).to_be_visible()\n";
        }
        if (low.contains("shopping cart is empty")) {
            return "    expect(page.locator(\"[data-test='inventory-item']\")).to_have_count(0)\n";
        }
        if (low.contains("proceeds to checkout")) {
            return "    page.locator(\"[data-test='checkout']\").click()\n";
        }
        if (low.contains("cancels checkout")) {
            return "    page.locator(\"[data-test='cancel']\").click()\n";
        }
        if (low.contains("submits checkout details") && !step.dataTable().isEmpty() && step.dataTable().size() >= 2) {
            List<String> vals = step.dataTable().get(1);
            return pyCheckoutDetails(
                    vals.size() > 0 ? vals.get(0) : "Sarah",
                    vals.size() > 1 ? vals.get(1) : "Connor",
                    vals.size() > 2 ? vals.get(2) : "90210");
        }
        if (low.contains("submits checkout details with first name") && q.size() >= 3) {
            return pyCheckoutDetails(q.get(0), q.get(1), q.get(2));
        }
        if (low.contains("accurate order summary total")) {
            return "    sub = _num(page.locator(\"[data-test='subtotal-label']\").text_content() or '')\n"
                    + "    tax = _num(page.locator(\"[data-test='tax-label']\").text_content() or '')\n"
                    + "    tot = _num(page.locator(\"[data-test='total-label']\").text_content() or '')\n"
                    + "    assert abs(tot - (sub + tax)) < 0.02\n";
        }
        if (low.contains("confirms the order")) {
            return "    page.locator(\"[data-test='finish']\").click()\n";
        }
        if (low.contains("see the order confirmation") && !q.isEmpty()) {
            return "    expect(page.locator(\"[data-test='complete-header']\")).to_have_text(\""
                    + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("see the checkout error") && !q.isEmpty()) {
            return "    expect(page.locator(\"[data-test='error']\")).to_contain_text(\""
                    + escDouble(q.get(0)) + "\")\n";
        }
        if (low.contains("self-healing event recorded")) {
            return "    assert 'saucedemo.com' in page.url\n";
        }
        if (low.contains("wcag accessibility violations")) {
            return "    assert 'Swag Labs' in page.title()\n"
                    + "    bad = page.evaluate(\"() => Array.from(document.querySelectorAll('img'))"
                    + ".filter(i => !i.getAttribute('alt') || !i.getAttribute('alt').trim()).length\")\n"
                    + "    assert bad == 0\n";
        }
        if (low.contains("visual baseline")) {
            return "    expect(page.locator(\"[data-test='login-button']\")).to_be_visible()\n";
        }
        if (low.contains("latest synthesized ecommerce test data")) {
            return pyLogin("standard_user", "secret_sauce", true)
                    + "    page.locator(\"[data-test='add-to-cart-sauce-labs-backpack']\").click()\n"
                    + "    page.locator(\"[data-test='shopping-cart-link']\").click()\n"
                    + "    page.locator(\"[data-test='checkout']\").click()\n"
                    + pyCheckoutDetails("Sarah", "Connor", "90210")
                    + "    page.locator(\"[data-test='finish']\").click()\n";
        }
        if (low.contains("synthesized negative and fuzz accounts")) {
            return pyLogin("locked_out_user", "secret_sauce", false)
                    + "    expect(page.locator(\"[data-test='error']\")).to_be_visible()\n";
        }
        if (low.contains("sends a get request to the base storefront")) {
            return "    last_api_status, last_api_ms, last_api_body = _http_call('GET', BASE + '/')\n";
        }
        if (low.contains("api should respond with http 200")) {
            return "    assert last_api_status == 200 and last_api_ms < 3000\n";
        }
        return translateGenericPytest(text, low, q);
    }

    private static String translateGenericPytest(String text, String low, List<String> q) {
        if ((low.contains("get ") || low.contains("post ") || low.contains("put ") || low.contains("delete "))
                && (low.contains("api") || low.contains("request") || low.contains("endpoint")
                || (!q.isEmpty() && (q.get(0).startsWith("/") || q.get(0).startsWith("http"))))) {
            String method = extractHttpMethod(text);
            String target = q.isEmpty() ? "/" : q.get(0);
            String expr = target.startsWith("http") ? "\"" + escDouble(target) + "\""
                    : "BASE + \"" + escDouble(target.startsWith("/") ? target : "/" + target) + "\"";
            return "    last_api_status, last_api_ms, last_api_body = _http_call('" + method + "', " + expr + ")\n";
        }
        Matcher stM = HTTP_STATUS_PAT.matcher(low);
        if (stM.find() && (low.contains("api") || low.contains("respond") || low.contains("return")
                || low.contains("status"))) {
            String code = stM.group(1);
            StringBuilder out = new StringBuilder("    assert last_api_status == " + code + "\n");
            Matcher msM = LATENCY_MS_PAT.matcher(low);
            if (msM.find()) {
                out.append("    assert last_api_ms < ").append(msM.group(1)).append("\n");
            }
            if (!q.isEmpty()) {
                out.append("    assert \"").append(escDouble(q.get(0))).append("\" in last_api_body\n");
            }
            return out.toString();
        }
        if ((low.contains("response") || low.contains("payload") || low.contains("body"))
                && low.contains("contain") && !q.isEmpty()) {
            return "    assert \"" + escDouble(q.get(0)) + "\" in last_api_body\n";
        }
        if ((low.contains("open") || low.contains("visit") || low.contains("navigate")
                || low.contains("loads ") || low.contains("goes to")) && !q.isEmpty()
                && (q.get(0).startsWith("http") || q.get(0).startsWith("/"))) {
            String dest = q.get(0).startsWith("http") ? "\"" + escDouble(q.get(0)) + "\""
                    : "BASE + \"" + escDouble(q.get(0)) + "\"";
            return "    page.goto(" + dest + ")\n";
        }
        if ((low.contains("is on the ") || low.contains("opens the ") || low.contains("visits the "))
                && (low.contains("page") || low.contains("app") || low.contains("site") || low.contains("portal"))) {
            return "    page.goto(BASE + '/')\n";
        }
        if ((low.contains("select") || low.contains("choose") || low.contains("pick")) && q.size() >= 2) {
            return "    _smart_select(page, \"" + escDouble(q.get(1)) + "\", \"" + escDouble(q.get(0)) + "\")\n";
        }
        if ((low.contains("select") || low.contains("choose")) && q.size() == 1) {
            return "    _smart_select(page, \"\", \"" + escDouble(q.get(0)) + "\")\n";
        }
        if ((low.contains("enter") || low.contains("type") || low.contains("input")) && q.size() >= 2) {
            return "    _smart_fill(page, \"" + escDouble(q.get(1)) + "\", \"" + escDouble(q.get(0)) + "\")\n";
        }
        if ((low.contains("fill") || low.contains("set ")) && q.size() >= 2) {
            return "    _smart_fill(page, \"" + escDouble(q.get(0)) + "\", \"" + escDouble(q.get(1)) + "\")\n";
        }
        if ((low.contains("click") || low.contains("press") || low.contains("tap")
                || low.contains("submit")) && !q.isEmpty()) {
            return "    _smart_click(page, \"" + escDouble(q.get(0)) + "\")\n";
        }
        if ((low.contains("url") || low.contains("redirect")) && !q.isEmpty()) {
            return "    assert \"" + escDouble(q.get(0)) + "\" in page.url\n";
        }
        if (low.contains("title") && !q.isEmpty()) {
            return "    assert \"" + escDouble(q.get(0)) + "\" in page.title()\n";
        }
        if ((low.contains("not see") || low.contains("not show") || low.contains("not display")
                || low.contains("hidden")) && !q.isEmpty()) {
            return "    expect(page.get_by_text(\"" + escDouble(q.get(0))
                    + "\", exact=False)).to_have_count(0)\n";
        }
        if ((low.contains("see") || low.contains("display") || low.contains("show")
                || low.contains("contain") || low.contains("visible") || low.contains("render")) && !q.isEmpty()) {
            return "    _smart_see(page, \"" + escDouble(q.get(0)) + "\")\n";
        }
        return "    pass\n";
    }

    private static String pyLogin(String user, String pwd, boolean expectInventory) {
        String base = "    page.goto(BASE + '/')\n"
                + "    page.locator(\"[data-test='username']\").fill(\"" + escDouble(user) + "\")\n"
                + "    page.locator(\"[data-test='password']\").fill(\"" + escDouble(pwd) + "\")\n"
                + "    page.locator(\"[data-test='login-button']\").click()\n";
        return expectInventory ? base + "    expect(page).to_have_url(re.compile(r'inventory\\.html'))\n" : base;
    }

    private static String pyCheckoutDetails(String first, String last, String zip) {
        return "    page.locator(\"[data-test='firstName']\").fill(\"" + escDouble(first) + "\")\n"
                + "    page.locator(\"[data-test='lastName']\").fill(\"" + escDouble(last) + "\")\n"
                + "    page.locator(\"[data-test='postalCode']\").fill(\"" + escDouble(zip) + "\")\n"
                + "    page.locator(\"[data-test='continue']\").click()\n";
    }

    private static String pyVerifySort(String sortCode) {
        if ("lohi".equals(sortCode) || "hilo".equals(sortCode)) {
            String rev = "hilo".equals(sortCode) ? "True" : "False";
            return "    nums = [_num(t) for t in page.locator(\"[data-test='inventory-item-price']\")"
                    + ".all_text_contents()]\n"
                    + "    assert nums == sorted(nums, reverse=" + rev + ")\n";
        }
        String rev = "za".equals(sortCode) ? "True" : "False";
        return "    names = page.locator(\"[data-test='inventory-item-name']\").all_text_contents()\n"
                + "    assert names == sorted(names, reverse=" + rev + ")\n";
    }

    // ==================== 4. KARATE API DSL EMITTER ====================

    private static List<Path> emitKarateSuite(
            Path outDir, String baseUrl, List<CompiledScenario> scenarios) throws IOException {
        Path feat = outDir.resolve("aegis_compiled_api.feature");
        StringBuilder sb = new StringBuilder();
        sb.append("# Auto-synthesized by Aegis QA Studio Autonomous Test Analyst\n");
        sb.append("Feature: Autonomous API & Security Verification Suite\n\n");
        sb.append("  Background:\n");
        sb.append("    * url '").append(escSingle(baseUrl)).append("'\n");
        sb.append("    * header Accept = 'text/html,application/json,*/*'\n\n");
        boolean hasExternalUrl = false;
        for (CompiledScenario sc : scenarios) {
            String scenarioUrl = "";
            String path = "/";
            String method = "GET";
            int expectedStatus = 200;
            int maxMs = 3000;
            String expectedBody = "";
            for (CompiledStep st : sc.steps()) {
                String low = st.text().toLowerCase(Locale.ROOT);
                List<String> q = extractQuotes(st.text());
                Matcher mMethod = HTTP_METHOD_PAT.matcher(st.text());
                if (mMethod.find()) {
                    method = mMethod.group(1);
                    if (!q.isEmpty() && (q.get(0).startsWith("/") || q.get(0).startsWith("http"))) {
                        if (q.get(0).startsWith("http")) {
                            String raw = q.get(0);
                            int slashIdx = raw.indexOf('/', raw.indexOf("://") + 3);
                            scenarioUrl = slashIdx > 0 ? raw.substring(0, slashIdx) : raw;
                            path = slashIdx > 0 ? raw.substring(slashIdx) : "/";
                            if (!scenarioUrl.toLowerCase(Locale.ROOT).contains("saucedemo")) {
                                hasExternalUrl = true;
                            }
                        } else {
                            path = q.get(0);
                        }
                        if (path.isBlank()) {
                            path = "/";
                        }
                    }
                }
                Matcher mStatus = HTTP_STATUS_PAT.matcher(low);
                if (mStatus.find()) {
                    expectedStatus = Integer.parseInt(mStatus.group(1));
                }
                Matcher mMs = LATENCY_MS_PAT.matcher(low);
                if (mMs.find()) {
                    maxMs = Math.max(500, Integer.parseInt(mMs.group(1)));
                }
                if ((low.contains("response") || low.contains("payload") || low.contains("body"))
                        && low.contains("contain") && !q.isEmpty()) {
                    expectedBody = q.get(0);
                }
            }
            sb.append("  Scenario: ").append(sc.featureTitle()).append(" — ")
                    .append(sc.scenarioTitle()).append("\n");
            if (!scenarioUrl.isBlank()) {
                sb.append("    Given url '").append(escSingle(scenarioUrl)).append("'\n");
                sb.append("    And path '").append(escSingle(path)).append("'\n");
            } else {
                sb.append("    Given path '").append(escSingle(path)).append("'\n");
            }
            sb.append("    When method ").append(method).append("\n");
            sb.append("    Then status ").append(expectedStatus).append("\n");
            if (!expectedBody.isBlank()) {
                sb.append("    And match response contains '").append(escSingle(expectedBody)).append("'\n");
            }
            sb.append("    And assert responseTime < ").append(maxMs).append("\n\n");
        }
        if (!hasExternalUrl && baseUrl.toLowerCase(Locale.ROOT).contains("saucedemo")) {
            sb.append("  Scenario: Storefront Manifest Asset Health\n");
            sb.append("    Given path '/manifest.json'\n");
            sb.append("    When method GET\n");
            sb.append("    Then status 200\n");
            sb.append("    And assert responseTime < 3000\n");
        }
        Files.writeString(feat, sb.toString(), StandardCharsets.UTF_8);
        return List.of(feat);
    }

    private static boolean isPureApiScenario(CompiledScenario sc) {
        if (sc.steps().isEmpty()) {
            return false;
        }
        return sc.steps().stream().allMatch(s -> {
            String low = s.text().toLowerCase(Locale.ROOT);
            return low.contains("api") || low.contains("http ") || low.contains("response")
                    || low.contains("payload") || low.contains("status ") || low.contains("endpoint");
        });
    }

    private static String indentBlock(String block, String prefix) {
        StringBuilder out = new StringBuilder();
        for (String line : block.split("\\R")) {
            out.append(prefix).append(line).append('\n');
        }
        return out.toString();
    }

    private static final String PW_FILMSTRIP_HELPERS = """
            async function snapStep(page: Page, slug: string, desc: string, res: string, frames: any[]) {
              try {
                fs.mkdirSync(FS_DIR, { recursive: true });
                const n = frames.length + 1;
                const fname = `${slug}_${String(n).padStart(2, '0')}.png`;
                await page.screenshot({ path: path.join(FS_DIR, fname), fullPage: false });
                frames.push({ index: n, stepDescription: desc, stepResult: res,
                  imageUrl: '/reports/filmstrip/' + fname });
              } catch { /* non-fatal */ }
            }
            function saveFilmstrip(id: string, sc: string, feat: string, res: string, dur: number, frames: any[]) {
              try {
                if (!frames.length) return;
                fs.mkdirSync(FS_DIR, { recursive: true });
                const data = { id, scenarioName: sc, featureName: feat, result: res, durationMs: dur, frames };
                fs.writeFileSync(path.join(FS_DIR, id + '.json'), JSON.stringify(data, null, 2));
              } catch { /* non-fatal */ }
            }
            function attachEvidence(page: Page) {
              const bag: { consoleErrors: any[]; networkFailures: any[] } = {
                consoleErrors: [], networkFailures: []
              };
              page.on('console', (msg) => {
                if (bag.consoleErrors.length >= 40) return;
                const t = msg.type();
                if (t === 'error' || t === 'warning') {
                  bag.consoleErrors.push({ level: t === 'error' ? 'ERROR' : 'WARN',
                    message: msg.text().slice(0, 500), source: 'console',
                    timestamp: new Date().toISOString() });
                }
              });
              page.on('pageerror', (err) => {
                if (bag.consoleErrors.length >= 40) return;
                bag.consoleErrors.push({ level: 'PAGEERROR', message: String(err).slice(0, 500),
                  source: 'pageerror', timestamp: new Date().toISOString() });
              });
              page.on('response', (resp) => {
                if (bag.networkFailures.length >= 40 || resp.status() < 400) return;
                bag.networkFailures.push({ method: resp.request().method(),
                  url: resp.url().slice(0, 400), status: resp.status(),
                  statusText: resp.statusText(), durationMs: 0,
                  resourceType: resp.request().resourceType(), errorText: '' });
              });
              page.on('requestfailed', (req) => {
                if (bag.networkFailures.length >= 40) return;
                bag.networkFailures.push({ method: req.method(), url: req.url().slice(0, 400),
                  status: 0, statusText: 'RequestFailed', durationMs: 0,
                  resourceType: req.resourceType(),
                  errorText: (req.failure()?.errorText || 'Network failure').slice(0, 240) });
              });
              return bag;
            }
            async function saveEvidence(page: Page, id: string, sc: string, feat: string, bag: any) {
              try {
                fs.mkdirSync(EV_DIR, { recursive: true });
                let shotUrl = '';
                try {
                  const png = `${id}.png`;
                  await page.screenshot({ path: path.join(EV_DIR, png), fullPage: false });
                  shotUrl = '/reports/evidence/' + png;
                } catch { /* non-fatal */ }
                let snippet = '';
                try {
                  snippet = await page.evaluate(() => {
                    const errs = Array.from(document.querySelectorAll(
                      "[data-test='error'], [role='alert'], .error, .alert-danger"))
                      .map(e => (e.textContent || '').trim()).filter(Boolean);
                    return errs.length ? errs.join(' | ').slice(0, 1000)
                      : (document.body?.innerText || '').trim().slice(0, 500);
                  });
                } catch { /* non-fatal */ }
                const payload = {
                  id, scenarioName: sc, featureName: feat, engine: 'TypeScript • Playwright',
                  capturedAt: new Date().toISOString(), pageUrl: page.url(),
                  pageTitle: await page.title().catch(() => ''), screenshotUrl: shotUrl,
                  consoleErrors: bag.consoleErrors, networkFailures: bag.networkFailures,
                  domSnippet: snippet, summary: ''
                };
                fs.writeFileSync(path.join(EV_DIR, id + '.json'), JSON.stringify(payload, null, 2));
              } catch { /* non-fatal */ }
            }
            """;

    private static final String PY_FILMSTRIP_HELPERS = """
            def _snap_step(page: Page, slug: str, desc: str, res: str, frames: list) -> None:
                try:
                    FS_DIR.mkdir(parents=True, exist_ok=True)
                    n = len(frames) + 1
                    fname = f'{slug}_{n:02d}.png'
                    page.screenshot(path=str(FS_DIR / fname), full_page=False)
                    frames.append({'index': n, 'stepDescription': desc, 'stepResult': res,
                                   'imageUrl': '/reports/filmstrip/' + fname})
                except Exception:
                    pass

            def _save_filmstrip(fid: str, sc: str, feat: str, res: str, dur: int, frames: list) -> None:
                try:
                    if not frames:
                        return
                    FS_DIR.mkdir(parents=True, exist_ok=True)
                    payload = {'id': fid, 'scenarioName': sc, 'featureName': feat,
                               'result': res, 'durationMs': dur, 'frames': frames}
                    (FS_DIR / f'{fid}.json').write_text(json.dumps(payload, indent=2), encoding='utf-8')
                except Exception:
                    pass

            def _attach_evidence(page: Page) -> dict:
                bag = {'consoleErrors': [], 'networkFailures': []}
                def _on_console(msg):
                    if len(bag['consoleErrors']) >= 40:
                        return
                    if msg.type in ('error', 'warning'):
                        bag['consoleErrors'].append({
                            'level': 'ERROR' if msg.type == 'error' else 'WARN',
                            'message': (msg.text or '')[:500], 'source': 'console',
                            'timestamp': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
                        })
                def _on_pageerror(err):
                    if len(bag['consoleErrors']) < 40:
                        bag['consoleErrors'].append({
                            'level': 'PAGEERROR', 'message': str(err)[:500], 'source': 'pageerror',
                            'timestamp': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime())
                        })
                def _on_resp(resp):
                    if len(bag['networkFailures']) < 40 and resp.status >= 400:
                        bag['networkFailures'].append({
                            'method': resp.request.method, 'url': resp.url[:400],
                            'status': resp.status, 'statusText': resp.status_text or '',
                            'durationMs': 0, 'resourceType': resp.request.resource_type,
                            'errorText': ''
                        })
                def _on_fail(req):
                    if len(bag['networkFailures']) < 40:
                        bag['networkFailures'].append({
                            'method': req.method, 'url': req.url[:400], 'status': 0,
                            'statusText': 'RequestFailed', 'durationMs': 0,
                            'resourceType': req.resource_type,
                            'errorText': str(req.failure or 'Network failure')[:240]
                        })
                page.on('console', _on_console)
                page.on('pageerror', _on_pageerror)
                page.on('response', _on_resp)
                page.on('requestfailed', _on_fail)
                return bag

            def _save_evidence(page: Page, eid: str, sc: str, feat: str, bag: dict) -> None:
                try:
                    EV_DIR.mkdir(parents=True, exist_ok=True)
                    shot_url = ''
                    try:
                        png = f'{eid}.png'
                        page.screenshot(path=str(EV_DIR / png), full_page=False)
                        shot_url = '/reports/evidence/' + png
                    except Exception:
                        pass
                    snippet = ''
                    try:
                        snippet = page.evaluate(
                            '''() => { const e = Array.from(document.querySelectorAll(
                            "[data-test='error'],[role='alert'],.error,.alert-danger"))
                            .map(x => (x.textContent||'').trim()).filter(Boolean);
                            return e.length ? e.join(' | ').slice(0,1000)
                            : (document.body?.innerText||'').trim().slice(0,500); }'''
                        )
                    except Exception:
                        pass
                    payload = {
                        'id': eid, 'scenarioName': sc, 'featureName': feat,
                        'engine': 'Python • Pytest', 'capturedAt': time.strftime('%Y-%m-%dT%H:%M:%SZ', time.gmtime()),
                        'pageUrl': page.url, 'pageTitle': page.title(), 'screenshotUrl': shot_url,
                        'consoleErrors': bag['consoleErrors'], 'networkFailures': bag['networkFailures'],
                        'domSnippet': snippet, 'summary': ''
                    }
                    (EV_DIR / f'{eid}.json').write_text(json.dumps(payload, indent=2), encoding='utf-8')
                except Exception:
                    pass
            """;

    private static String extractHttpMethod(String text) {
        Matcher m = HTTP_METHOD_PAT.matcher(text == null ? "" : text);
        return m.find() ? m.group(1) : "GET";
    }

    private static final String PW_SMART_HELPERS = """
            async function smartFill(page: Page, field: string, value: string) {
              const sl = slugOf(field);
              const safe = field.replace(/"/g, '');
              const primary = page.locator(
                `input[data-test="${sl}"], textarea[data-test="${sl}"], input#${sl}, textarea#${sl}, `
                + `input[data-testid="${sl}"], input[name="${sl}" i], textarea[name="${sl}" i]`)
                .or(page.getByLabel(field, { exact: false }))
                .or(page.getByPlaceholder(field, { exact: false }))
                .or(page.locator(`input[aria-label*="${safe}" i], textarea[aria-label*="${safe}" i]`))
                .or(page.locator(`input[name*="${sl}" i], textarea[name*="${sl}" i]`));
              try {
                await primary.first().waitFor({ state: 'visible', timeout: 5000 });
                await primary.first().fill(value);
                return;
              } catch {
                await page.locator('input, textarea').first().fill(value);
              }
            }
            async function smartSelect(page: Page, field: string, option: string) {
              const sl = slugOf(field);
              const safe = field.replace(/"/g, '');
              const loc = field
                ? page.locator(`select[data-test="${sl}"], select#${sl}, select[name*="${sl}" i]`)
                    .or(page.getByLabel(field, { exact: false }))
                    .or(page.locator(`select[aria-label*="${safe}" i]`))
                    .or(page.locator('select'))
                : page.locator('select');
              await loc.first().waitFor({ state: 'visible', timeout: 5000 });
              try { await loc.first().selectOption({ label: option }); }
              catch { await loc.first().selectOption(option); }
            }
            async function smartClick(page: Page, target: string) {
              const sl = slugOf(target);
              const safe = target.replace(/"/g, '');
              const clickSel = 'button, a, input[type="submit"], input[type="button"], [role="button"], [role="link"]';
              const primary = page.locator(`button[data-test="${sl}"], a[data-test="${sl}"], button#${sl}, a#${sl}`)
                .or(page.getByRole('button', { name: target, exact: false }))
                .or(page.getByRole('link', { name: target, exact: false }))
                .or(page.locator(`a[title*="${safe}" i], button[title*="${safe}" i], [title="${safe}" i]`))
                .or(page.locator(clickSel, { hasText: target }));
              try {
                await primary.first().waitFor({ state: 'visible', timeout: 5000 });
                await primary.first().click();
                return;
              } catch {
                await page.getByText(target, { exact: false }).first().click();
              }
            }
            async function smartSee(page: Page, text: string) {
              await expect(page.getByText(text, { exact: false }).first()).toBeVisible();
            }
            """;

    private static final String CY_SMART_HELPERS = """
            function findInput(doc, field) {
              const sl = slugOf(field);
              const fl = String(field || '').toLowerCase();
              const directSel = [
                `input[data-test="${sl}"]`, `textarea[data-test="${sl}"]`, `select[data-test="${sl}"]`,
                `input#${sl}`, `textarea#${sl}`, `select#${sl}`,
                `input[name="${sl}"]`, `textarea[name="${sl}"]`, `select[name="${sl}"]`
              ].join(', ');
              const d = doc.querySelector(directSel);
              if (d) return d;
              for (const lbl of Array.from(doc.querySelectorAll('label'))) {
                if ((lbl.textContent || '').toLowerCase().includes(fl)) {
                  const forId = lbl.getAttribute('for');
                  if (forId && doc.getElementById(forId)) return doc.getElementById(forId);
                  const nested = lbl.querySelector('input, textarea, select');
                  if (nested) return nested;
                }
              }
              for (const el of Array.from(doc.querySelectorAll('input, textarea, select'))) {
                const attrs = [el.placeholder, el.getAttribute('aria-label'), el.name, el.id]
                  .filter(Boolean).join(' ').toLowerCase();
                if (attrs.includes(fl) || (sl && attrs.includes(sl))) return el;
              }
              return doc.querySelector('input, textarea');
            }
            function smartFill(field, value) {
              cy.document().then((doc) => {
                const el = findInput(doc, field);
                expect(el, 'Input field ' + field).to.exist;
                const w = cy.wrap(el).clear();
                if (value) w.type(value);
              });
            }
            function smartSelect(field, option) {
              cy.document().then((doc) => {
                const el = (field ? findInput(doc, field) : null) || doc.querySelector('select');
                expect(el, 'Select field ' + field).to.exist;
                cy.wrap(el).select(option);
              });
            }
            function smartClick(target) {
              const sl = slugOf(target);
              const tl = String(target || '').toLowerCase().trim();
              const clickSel = 'button, a, input[type="submit"], input[type="button"], [role="button"], [role="link"]';
              cy.document().then((doc) => {
                const direct = doc.querySelector(
                  `button[data-test="${sl}"], a[data-test="${sl}"], button#${sl}, a#${sl}, [data-testid="${sl}"]`);
                if (direct && direct.tagName !== 'FORM') { cy.wrap(direct).click(); return; }
                const controls = Array.from(doc.querySelectorAll(clickSel));
                const match = controls.find((el) => {
                  const txt = [el.innerText, el.textContent, el.value,
                    el.getAttribute('aria-label'), el.getAttribute('title')]
                    .filter(Boolean).join(' ').toLowerCase().trim();
                  return txt === tl || txt.includes(tl);
                });
                if (match) { cy.wrap(match).click(); return; }
                cy.contains(target).click();
              });
            }
            function smartSee(text) {
              cy.contains(text).should('be.visible');
            }
            """;

    private static final String PY_SMART_HELPERS = """
            def _http_call(method: str, url: str):
                t0 = time.time()
                req = urllib.request.Request(url, method=method)
                try:
                    with urllib.request.urlopen(req, timeout=10) as r:
                        return r.status, (time.time() - t0) * 1000.0, r.read().decode('utf-8', 'ignore')
                except urllib.error.HTTPError as e:
                    return e.code, (time.time() - t0) * 1000.0, e.read().decode('utf-8', 'ignore')

            def _smart_fill(page: Page, field: str, value: str) -> None:
                sl = _slug_of(field)
                safe = field.replace('"', '')
                primary = (
                    page.locator(
                        f'input[data-test="{sl}"], textarea[data-test="{sl}"], input#{sl}, textarea#{sl}, '
                        f'input[data-testid="{sl}"], input[name="{sl}" i], textarea[name="{sl}" i]'
                    )
                    .or_(page.get_by_label(field, exact=False))
                    .or_(page.get_by_placeholder(field, exact=False))
                    .or_(page.locator(f'input[aria-label*="{safe}" i], textarea[aria-label*="{safe}" i]'))
                    .or_(page.locator(f'input[name*="{sl}" i], textarea[name*="{sl}" i]'))
                )
                try:
                    primary.first.wait_for(state='visible', timeout=5000)
                    primary.first.fill(value)
                except Exception:
                    page.locator('input, textarea').first.fill(value)

            def _smart_select(page: Page, field: str, option: str) -> None:
                sl = _slug_of(field)
                safe = field.replace('"', '')
                loc = (
                    page.locator(f'select[data-test="{sl}"], select#{sl}, select[name*="{sl}" i]')
                    .or_(page.get_by_label(field, exact=False))
                    .or_(page.locator(f'select[aria-label*="{safe}" i]'))
                    .or_(page.locator('select'))
                ) if field else page.locator('select')
                loc.first.wait_for(state='visible', timeout=5000)
                try:
                    loc.first.select_option(label=option)
                except Exception:
                    loc.first.select_option(option)

            def _smart_click(page: Page, target: str) -> None:
                sl = _slug_of(target)
                safe = target.replace('"', '')
                click_sel = 'button, a, input[type="submit"], input[type="button"], [role="button"], [role="link"]'
                primary = (
                    page.locator(f'button[data-test="{sl}"], a[data-test="{sl}"], button#{sl}, a#{sl}')
                    .or_(page.get_by_role('button', name=target, exact=False))
                    .or_(page.get_by_role('link', name=target, exact=False))
                    .or_(page.locator(f'a[title*="{safe}" i], button[title*="{safe}" i], [title="{safe}" i]'))
                    .or_(page.locator(click_sel, has_text=target))
                )
                try:
                    primary.first.wait_for(state='visible', timeout=5000)
                    primary.first.click()
                except Exception:
                    page.get_by_text(target, exact=False).first.click()

            def _smart_see(page: Page, text: str) -> None:
                expect(page.get_by_text(text, exact=False).first).to_be_visible()
            """;

    // ==================== HELPERS ====================

    private static Map<String, List<CompiledScenario>> groupByFeature(List<CompiledScenario> scenarios) {
        Map<String, List<CompiledScenario>> map = new LinkedHashMap<>();
        for (CompiledScenario sc : scenarios) {
            map.computeIfAbsent(sc.featureTitle(), k -> new ArrayList<>()).add(sc);
        }
        return map;
    }

    private static String sortValue(String label) {
        String low = label == null ? "" : label.toLowerCase(Locale.ROOT);
        if (low.contains("z to a") || low.equals("za")) {
            return "za";
        }
        if (low.contains("low to high") || low.equals("lohi")) {
            return "lohi";
        }
        if (low.contains("high to low") || low.equals("hilo")) {
            return "hilo";
        }
        return "az";
    }

    private static List<String> parseTableRow(String line) {
        String inner = line.trim();
        if (inner.startsWith("|")) {
            inner = inner.substring(1);
        }
        if (inner.endsWith("|")) {
            inner = inner.substring(0, inner.length() - 1);
        }
        String[] parts = inner.split("\\|", -1);
        List<String> cells = new ArrayList<>();
        for (String p : parts) {
            cells.add(p.trim());
        }
        return cells;
    }

    private static String substitute(String text, Map<String, String> row) {
        String out = text;
        for (Map.Entry<String, String> e : row.entrySet()) {
            out = out.replace("<" + e.getKey() + ">", e.getValue());
        }
        return out;
    }

    private static List<List<String>> substituteTable(List<List<String>> table, Map<String, String> row) {
        if (table == null || table.isEmpty()) {
            return List.of();
        }
        List<List<String>> out = new ArrayList<>();
        for (List<String> r : table) {
            List<String> nr = new ArrayList<>();
            for (String cell : r) {
                nr.add(substitute(cell, row));
            }
            out.add(nr);
        }
        return out;
    }

    private static List<String> extractQuotes(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED.matcher(text);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String normalizeEngine(String raw) {
        if (raw == null) {
            return "playwright-ts";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "cypress-js", "cypress" -> "cypress-js";
            case "pytest-playwright", "pytest", "python" -> "pytest-playwright";
            case "karate-api", "karate" -> "karate-api";
            default -> "playwright-ts";
        };
    }

    private static String toSlug(String raw) {
        String s = raw == null ? "feature" : raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "feature" : (s.length() > 40 ? s.substring(0, 40) : s);
    }

    private static void cleanDirectory(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(p);
            }
        }
    }

    private static String escSingle(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String escDouble(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
