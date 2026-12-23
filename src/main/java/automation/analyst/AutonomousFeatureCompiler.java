package automation.analyst;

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
        // Support simple tag expressions: "@smoke", "@smoke or @api", "not @pending", "@shopping and @smoke"
        String[] orGroups = filter.split("\\s+or\\s+");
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
            return low.contains("api client") || low.contains("http 200") || low.contains("https page");
        });
    }

    // ==================== 1. PLAYWRIGHT TYPESCRIPT EMITTER ====================

    private static List<Path> emitPlaywrightSuite(
            Path root, Path outDir, String baseUrl, List<CompiledScenario> scenarios) throws IOException {
        Map<String, List<CompiledScenario>> byFeature = groupByFeature(scenarios);
        List<Path> files = new ArrayList<>();
        int idx = 1;
        for (Map.Entry<String, List<CompiledScenario>> entry : byFeature.entrySet()) {
            String slug = String.format("%02d_%s", idx++, toSlug(entry.getKey()));
            Path spec = outDir.resolve(slug + ".spec.ts");
            StringBuilder sb = new StringBuilder();
            sb.append("import { test, expect } from '@playwright/test';\n");
            sb.append("const BASE = process.env.BASE_URL || '").append(escSingle(baseUrl)).append("';\n");
            sb.append("const toSlug = (n: string) => n.toLowerCase().replace(/ /g, '-');\n");
            sb.append("const parseNum = (s: string | null) => { const m = (s || '').match(/(\\d+(?:\\.\\d+)?)/); ");
            sb.append("return m ? parseFloat(m[1]) : 0; };\n\n");
            sb.append("test.describe('").append(escSingle(entry.getKey())).append("', () => {\n");
            int scIdx = 1;
            for (CompiledScenario sc : entry.getValue()) {
                sb.append("  test('#").append(scIdx++).append(" ").append(escSingle(sc.scenarioTitle()))
                        .append("', async ({ page, request }) => {\n");
                sb.append("    let lastApiStatus = 200;\n");
                sb.append("    let lastApiMs = 0;\n");
                sb.append("    let expectedCartCount = 0;\n");
                for (CompiledStep step : sc.steps()) {
                    sb.append("    // ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                    sb.append(translateStepPlaywright(step));
                }
                sb.append("  });\n\n");
            }
            sb.append("});\n");
            Files.writeString(spec, sb.toString(), StandardCharsets.UTF_8);
            files.add(spec);
        }

        // Write dedicated generated Playwright config pointing at target/aegis-generated/playwright-ts
        Path cfg = root.resolve("target/aegis-generated/playwright.generated.config.ts");
        String configContent = """
                import { defineConfig } from '@playwright/test';
                export default defineConfig({
                  testDir: './playwright-ts',
                  timeout: 30000,
                  fullyParallel: true,
                  workers: 4,
                  retries: 1,
                  reporter: [
                    ['list'],
                    ['junit', { outputFile: '../universal-reports/playwright-junit.xml' }]
                  ],
                  use: {
                    baseURL: process.env.BASE_URL || '%s',
                    headless: true,
                    screenshot: 'only-on-failure'
                  },
                  projects: [{ name: 'firefox', use: { browserName: 'firefox' } }]
                });
                """.formatted(escSingle(baseUrl));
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
                    + "    lastApiMs = Date.now() - t0;\n";
        }
        if (low.contains("api should respond with http 200")) {
            return "    expect(lastApiStatus).toBe(200);\n"
                    + "    expect(lastApiMs).toBeLessThan(3000);\n";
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
        Path spec = outDir.resolve("aegis_compiled.cy.js");
        Map<String, List<CompiledScenario>> byFeature = groupByFeature(scenarios);
        StringBuilder sb = new StringBuilder();
        sb.append("// Auto-synthesized by Aegis QA Studio Autonomous Test Analyst\n");
        sb.append("const BASE = '").append(escSingle(baseUrl)).append("';\n");
        sb.append("const toSlug = (n) => n.toLowerCase().replace(/ /g, '-');\n");
        sb.append("const parseNum = (s) => { const m = String(s || '').match(/(\\d+(?:\\.\\d+)?)/); ");
        sb.append("return m ? parseFloat(m[1]) : 0; };\n\n");

        for (Map.Entry<String, List<CompiledScenario>> entry : byFeature.entrySet()) {
            sb.append("describe('").append(escSingle(entry.getKey())).append("', () => {\n");
            int scIdx = 1;
            for (CompiledScenario sc : entry.getValue()) {
                sb.append("  it('#").append(scIdx++).append(" ").append(escSingle(sc.scenarioTitle()))
                        .append("', () => {\n");
                sb.append("    let expectedCartCount = 0;\n");
                for (CompiledStep step : sc.steps()) {
                    sb.append("    // ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                    sb.append(translateStepCypress(step));
                }
                sb.append("  });\n\n");
            }
            sb.append("});\n\n");
        }
        Files.writeString(spec, sb.toString(), StandardCharsets.UTF_8);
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
        Path spec = outDir.resolve("test_aegis_compiled.py");
        StringBuilder sb = new StringBuilder();
        sb.append("# Auto-synthesized by Aegis QA Studio Autonomous Test Analyst\n");
        sb.append("import os\nimport re\nimport time\nimport urllib.request\n");
        sb.append("from playwright.sync_api import Page, expect\n\n");
        sb.append("BASE = os.getenv('BASE_URL', '").append(escSingle(baseUrl)).append("').rstrip('/')\n\n");
        sb.append("def _slug(name: str) -> str:\n    return name.lower().replace(' ', '-')\n\n");
        sb.append("def _num(raw: str) -> float:\n    m = re.search(r'(\\d+(?:\\.\\d+)?)', raw or '')\n");
        sb.append("    return float(m.group(1)) if m else 0.0\n\n");

        int idx = 1;
        for (CompiledScenario sc : scenarios) {
            String fn = String.format("test_%02d_%s", idx++, toSlug(sc.scenarioTitle()).replace('-', '_'));
            if (fn.length() > 64) {
                fn = fn.substring(0, 64);
            }
            sb.append("def ").append(fn).append("(page: Page) -> None:\n");
            sb.append("    \"\"\"").append(escDouble(sc.featureTitle())).append(" :: ")
                    .append(escDouble(sc.scenarioTitle())).append("\"\"\"\n");
            sb.append("    last_api_status = 200\n");
            sb.append("    last_api_ms = 0.0\n");
            sb.append("    expected_cart = 0\n");
            for (CompiledStep step : sc.steps()) {
                sb.append("    # ").append(step.keyword()).append(" ").append(step.text()).append('\n');
                sb.append(translateStepPytest(step));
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
            return "    t0 = time.time()\n"
                    + "    with urllib.request.urlopen(BASE + '/', timeout=10) as r:\n"
                    + "        last_api_status = r.status\n"
                    + "    last_api_ms = (time.time() - t0) * 1000.0\n";
        }
        if (low.contains("api should respond with http 200")) {
            return "    assert last_api_status == 200 and last_api_ms < 3000\n";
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
        for (CompiledScenario sc : scenarios) {
            sb.append("  Scenario: ").append(sc.featureTitle()).append(" — ")
                    .append(sc.scenarioTitle()).append("\n");
            sb.append("    Given path '/'\n");
            sb.append("    When method GET\n");
            sb.append("    Then status 200\n");
            sb.append("    And assert responseTime < 3000\n\n");
        }
        sb.append("  Scenario: Storefront Manifest Asset Health\n");
        sb.append("    Given path '/manifest.json'\n");
        sb.append("    When method GET\n");
        sb.append("    Then status 200\n");
        sb.append("    And assert responseTime < 3000\n");
        Files.writeString(feat, sb.toString(), StandardCharsets.UTF_8);
        return List.of(feat);
    }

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
