package automation.analyst;

import automation.analyst.BrowserRecorderService.RecordedAction;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class MultiFrameworkCodegenService {

    private static final Pattern QUOTED = Pattern.compile("\"([^\"]+)\"");
    private static final Pattern DATA_TEST = Pattern.compile("data-test=['\"]([^'\"]+)['\"]");

    private MultiFrameworkCodegenService() {
    }

    public record FrameworkOption(
            String id,
            String label,
            String language,
            String fileExtension,
            String runCommand) {
    }

    public record GeneratedCodeArtifact(
            String frameworkId,
            String frameworkLabel,
            String language,
            String filename,
            String runCommand,
            String code) {
    }

    public static List<FrameworkOption> supportedFrameworks() {
        return List.of(
                new FrameworkOption("java-screenplay", "Java • BDD", "java", ".java",
                        "mvn clean verify -Denvironment=firefox"),
                new FrameworkOption("playwright-ts", "TypeScript • Playwright", "typescript", ".spec.ts",
                        "npx playwright test"),
                new FrameworkOption("cypress-js", "JavaScript • Cypress", "javascript", ".cy.js",
                        "npx cypress run"),
                new FrameworkOption("pytest-playwright", "Python • Pytest + Playwright", "python", ".py",
                        "pytest --browser firefox"),
                new FrameworkOption("karate-api", "Karate DSL • API & Contract", "gherkin", ".feature",
                        "mvn test -Dtest=KarateRunner")
        );
    }

    public static GeneratedCodeArtifact generateFromGherkin(
            String rawFramework,
            String gherkinContent,
            String targetUrl,
            String devContext) {
        String fw = normalizeFramework(rawFramework);
        String url = (targetUrl == null || targetUrl.isBlank()) ? "https://www.saucedemo.com" : targetUrl.trim();
        String featureTitle = extractFeatureTitle(gherkinContent);
        List<ScenarioBlock> scenarios = parseScenarios(gherkinContent);
        List<String> hooks = extractDataTestHooks(devContext);
        String slug = toSlug(featureTitle);

        return switch (fw) {
            case "playwright-ts" -> new GeneratedCodeArtifact(
                    fw, "TypeScript • Playwright", "typescript", slug + ".spec.ts",
                    "npx playwright test tests/" + slug + ".spec.ts",
                    renderPlaywrightTs(featureTitle, url, scenarios, hooks));
            case "cypress-js" -> new GeneratedCodeArtifact(
                    fw, "JavaScript • Cypress", "javascript", slug + ".cy.js",
                    "npx cypress run --spec cypress/e2e/" + slug + ".cy.js",
                    renderCypressJs(featureTitle, url, scenarios, hooks));
            case "pytest-playwright" -> new GeneratedCodeArtifact(
                    fw, "Python • Pytest + Playwright", "python", "test_" + slug.replace('-', '_') + ".py",
                    "pytest tests/test_" + slug.replace('-', '_') + ".py",
                    renderPytestPlaywright(featureTitle, url, scenarios, hooks));
            case "karate-api" -> new GeneratedCodeArtifact(
                    fw, "Karate DSL • API & Contract", "gherkin", slug + "_api.feature",
                    "mvn test -Dkarate.options=classpath:api/" + slug + "_api.feature",
                    renderKarateApi(featureTitle, url, scenarios));
            default -> new GeneratedCodeArtifact(
                    "java-screenplay", "Java • BDD", "java", toClassName(featureTitle) + "Steps.java",
                    "mvn clean verify -Denvironment=firefox",
                    renderJavaSummary(featureTitle, url, scenarios));
        };
    }

    public static GeneratedCodeArtifact generateFromRecordedActions(
            String rawFramework,
            String startUrl,
            List<RecordedAction> actions) {
        String fw = normalizeFramework(rawFramework);
        String url = (startUrl == null || startUrl.isBlank()) ? "https://www.saucedemo.com" : startUrl.trim();
        List<RecordedAction> steps = actions == null ? List.of() : actions;

        return switch (fw) {
            case "playwright-ts" -> new GeneratedCodeArtifact(
                    fw, "TypeScript • Playwright", "typescript", "recorded_journey.spec.ts",
                    "npx playwright test tests/recorded_journey.spec.ts",
                    renderRecordedPlaywrightTs(url, steps));
            case "cypress-js" -> new GeneratedCodeArtifact(
                    fw, "JavaScript • Cypress", "javascript", "recorded_journey.cy.js",
                    "npx cypress run --spec cypress/e2e/recorded_journey.cy.js",
                    renderRecordedCypressJs(url, steps));
            case "pytest-playwright" -> new GeneratedCodeArtifact(
                    fw, "Python • Pytest + Playwright", "python", "test_recorded_journey.py",
                    "pytest tests/test_recorded_journey.py",
                    renderRecordedPytest(url, steps));
            case "karate-api" -> new GeneratedCodeArtifact(
                    fw, "Karate DSL • API & Contract", "gherkin", "recorded_journey_api.feature",
                    "mvn test -Dkarate.options=classpath:api/recorded_journey_api.feature",
                    renderKarateApi("Recorded API Journey", url, List.of(
                            new ScenarioBlock("Verify recorded endpoint health", List.of("GET " + url)))));
            default -> new GeneratedCodeArtifact(
                    "java-screenplay", "Java • BDD", "java", "RecordedJourneyPage.java",
                    "mvn clean verify -Denvironment=firefox",
                    BrowserRecorderService.generateScreenplayJava(steps));
        };
    }

    private static String renderPlaywrightTs(
            String title, String url, List<ScenarioBlock> scenarios, List<String> hooks) {
        StringBuilder sb = new StringBuilder();
        sb.append("import { test, expect } from '@playwright/test';\n\n");
        sb.append("// Generated by Aegis QA Studio — Multi-Framework Codegen\n");
        sb.append("test.describe('").append(escSingle(title)).append("', () => {\n");
        if (!hooks.isEmpty()) {
            sb.append("  const selectors = {\n");
            for (String h : hooks) {
                sb.append("    ").append(toCamel(h)).append(": '[data-test=\"").append(h).append("\"]',")
                        .append('\n');
            }
            sb.append("  };\n\n");
        }
        for (ScenarioBlock sc : scenarios) {
            sb.append("  test('").append(escSingle(sc.title())).append("', async ({ page }) => {\n");
            sb.append("    await page.goto('").append(escSingle(url)).append("');\n");
            for (String step : sc.steps()) {
                sb.append("    // ").append(step).append('\n');
                sb.append(translateStepPlaywright(step));
            }
            sb.append("    await expect(page).toHaveURL(/.+/);\n");
            sb.append("  });\n\n");
        }
        sb.append("});\n");
        return sb.toString();
    }

    private static String renderCypressJs(
            String title, String url, List<ScenarioBlock> scenarios, List<String> hooks) {
        StringBuilder sb = new StringBuilder();
        sb.append("// Generated by Aegis QA Studio — Multi-Framework Codegen\n");
        sb.append("describe('").append(escSingle(title)).append("', () => {\n");
        if (!hooks.isEmpty()) {
            sb.append("  const hooks = {\n");
            for (String h : hooks) {
                sb.append("    ").append(toCamel(h)).append(": '[data-test=\"").append(h).append("\"]',")
                        .append('\n');
            }
            sb.append("  };\n\n");
        }
        for (ScenarioBlock sc : scenarios) {
            sb.append("  it('").append(escSingle(sc.title())).append("', () => {\n");
            sb.append("    cy.visit('").append(escSingle(url)).append("');\n");
            for (String step : sc.steps()) {
                sb.append("    // ").append(step).append('\n');
                sb.append(translateStepCypress(step));
            }
            sb.append("    cy.url().should('include', '").append(shortHost(url)).append("');\n");
            sb.append("  });\n\n");
        }
        sb.append("});\n");
        return sb.toString();
    }

    private static String renderPytestPlaywright(
            String title, String url, List<ScenarioBlock> scenarios, List<String> hooks) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Generated by Aegis QA Studio — Multi-Framework Codegen\n");
        sb.append("import re\n");
        sb.append("from playwright.sync_api import Page, expect\n\n");
        if (!hooks.isEmpty()) {
            sb.append("SELECTORS = {\n");
            for (String h : hooks) {
                sb.append("    \"").append(h).append("\": \"[data-test='").append(h).append("']\",\n");
            }
            sb.append("}\n\n");
        }
        int idx = 1;
        for (ScenarioBlock sc : scenarios) {
            String fn = "test_" + toSlug(sc.title()).replace('-', '_');
            if (fn.length() > 48) {
                fn = fn.substring(0, 48) + "_" + idx;
            }
            idx++;
            sb.append("def ").append(fn).append("(page: Page) -> None:\n");
            sb.append("    \"\"\"").append(title).append(" — ").append(sc.title()).append("\"\"\"\n");
            sb.append("    page.goto(\"").append(url).append("\")\n");
            for (String step : sc.steps()) {
                sb.append("    # ").append(step).append('\n');
                sb.append(translateStepPytest(step));
            }
            sb.append("    expect(page).to_have_url(re.compile(r\"https?://\"))\n\n");
        }
        return sb.toString();
    }

    private static String renderKarateApi(String title, String url, List<ScenarioBlock> scenarios) {
        StringBuilder sb = new StringBuilder();
        sb.append("# Generated by Aegis QA Studio — Karate API DSL\n");
        sb.append("Feature: ").append(title).append("\n\n");
        sb.append("  Background:\n");
        sb.append("    * url '").append(escSingle(url)).append("'\n");
        sb.append("    * header Accept = 'application/json'\n\n");
        for (ScenarioBlock sc : scenarios) {
            sb.append("  Scenario: ").append(sc.title()).append("\n");
            sb.append("    Given path '/'\n");
            sb.append("    When method GET\n");
            sb.append("    Then status 200\n");
            sb.append("    And assert responseTime < 2000\n\n");
        }
        return sb.toString();
    }

    private static String renderJavaSummary(String title, String url, List<ScenarioBlock> scenarios) {
        String className = toClassName(title) + "Steps";
        StringBuilder sb = new StringBuilder();
        sb.append("package automation.stepdefinitions;\n\n");
        sb.append("import io.cucumber.java.en.Given;\n");
        sb.append("import io.cucumber.java.en.Then;\n");
        sb.append("import io.cucumber.java.en.When;\n");
        sb.append("import org.openqa.selenium.By;\n");
        sb.append("import org.openqa.selenium.WebDriver;\n");
        sb.append("import static org.junit.jupiter.api.Assertions.assertTrue;\n\n");
        sb.append("// Generated by Aegis QA Studio — Pure Java BDD (Cucumber + Selenium)\n");
        sb.append("// Target URL: ").append(url).append("\n");
        sb.append("public class ").append(className).append(" {\n\n");
        sb.append("    private final WebDriver driver;\n\n");
        sb.append("    public ").append(className).append("(WebDriver driver) {\n");
        sb.append("        this.driver = driver;\n");
        sb.append("    }\n\n");
        sb.append("    // Scenarios covered: ").append(scenarios.size()).append("\n");
        sb.append("    // Switch target dropdown above to cross-compile to ")
                .append("Playwright TS, Cypress, Pytest, or Karate.\n");
        sb.append("}\n");
        return sb.toString();
    }

    private static String renderRecordedPlaywrightTs(String url, List<RecordedAction> steps) {
        StringBuilder sb = new StringBuilder();
        sb.append("import { test, expect } from '@playwright/test';\n\n");
        sb.append("test('Recorded user journey', async ({ page }) => {\n");
        if (steps.isEmpty()) {
            sb.append("  await page.goto('").append(escSingle(url)).append("');\n");
        }
        for (RecordedAction act : steps) {
            switch (act.action().toUpperCase(Locale.ROOT)) {
                case "NAVIGATE" -> sb.append("  await page.goto('").append(escSingle(act.url())).append("');\n");
                case "TYPE" -> sb.append("  await page.locator(\"").append(escDouble(act.selector()))
                        .append("\").fill('").append(escSingle(act.value())).append("');\n");
                case "SELECT" -> sb.append("  await page.locator(\"").append(escDouble(act.selector()))
                        .append("\").selectOption('").append(escSingle(act.value())).append("');\n");
                default -> sb.append("  await page.locator(\"").append(escDouble(act.selector()))
                        .append("\").click();\n");
            }
        }
        sb.append("  await expect(page).toHaveURL(/.+/);\n");
        sb.append("});\n");
        return sb.toString();
    }

    private static String renderRecordedCypressJs(String url, List<RecordedAction> steps) {
        StringBuilder sb = new StringBuilder();
        sb.append("describe('Recorded user journey', () => {\n");
        sb.append("  it('replays captured browser steps', () => {\n");
        if (steps.isEmpty()) {
            sb.append("    cy.visit('").append(escSingle(url)).append("');\n");
        }
        for (RecordedAction act : steps) {
            switch (act.action().toUpperCase(Locale.ROOT)) {
                case "NAVIGATE" -> sb.append("    cy.visit('").append(escSingle(act.url())).append("');\n");
                case "TYPE" -> sb.append("    cy.get(\"").append(escDouble(act.selector()))
                        .append("\").clear().type('").append(escSingle(act.value())).append("');\n");
                case "SELECT" -> sb.append("    cy.get(\"").append(escDouble(act.selector()))
                        .append("\").select('").append(escSingle(act.value())).append("');\n");
                default -> sb.append("    cy.get(\"").append(escDouble(act.selector())).append("\").click();\n");
            }
        }
        sb.append("  });\n");
        sb.append("});\n");
        return sb.toString();
    }

    private static String renderRecordedPytest(String url, List<RecordedAction> steps) {
        StringBuilder sb = new StringBuilder();
        sb.append("from playwright.sync_api import Page, expect\n\n");
        sb.append("def test_recorded_user_journey(page: Page) -> None:\n");
        if (steps.isEmpty()) {
            sb.append("    page.goto(\"").append(url).append("\")\n");
        }
        for (RecordedAction act : steps) {
            switch (act.action().toUpperCase(Locale.ROOT)) {
                case "NAVIGATE" -> sb.append("    page.goto(\"").append(act.url()).append("\")\n");
                case "TYPE" -> sb.append("    page.locator(\"").append(escDouble(act.selector()))
                        .append("\").fill(\"").append(escDouble(act.value())).append("\")\n");
                case "SELECT" -> sb.append("    page.locator(\"").append(escDouble(act.selector()))
                        .append("\").select_option(\"").append(escDouble(act.value())).append("\")\n");
                default -> sb.append("    page.locator(\"").append(escDouble(act.selector())).append("\").click()\n");
            }
        }
        sb.append("    expect(page.locator(\"body\")).to_be_visible()\n");
        return sb.toString();
    }

    private static String translateStepPlaywright(String step) {
        String low = step.toLowerCase(Locale.ROOT);
        List<String> quotes = extractQuotes(step);
        if (low.contains("logged in") || low.contains("standard user")) {
            return "    await page.locator(\"[data-test='username']\").fill('standard_user');\n"
                    + "    await page.locator(\"[data-test='password']\").fill('secret_sauce');\n"
                    + "    await page.locator(\"[data-test='login-button']\").click();\n";
        }
        if (low.startsWith("then ") && !quotes.isEmpty()) {
            return "    await expect(page.getByText('" + escSingle(quotes.get(0)) + "')).toBeVisible();\n";
        }
        if (low.contains("clicks") && !quotes.isEmpty()) {
            return "    await page.getByRole('button', { name: '" + escSingle(quotes.get(0)) + "' }).click();\n";
        }
        return "";
    }

    private static String translateStepCypress(String step) {
        String low = step.toLowerCase(Locale.ROOT);
        List<String> quotes = extractQuotes(step);
        if (low.contains("logged in") || low.contains("standard user")) {
            return "    cy.get(\"[data-test='username']\").type('standard_user');\n"
                    + "    cy.get(\"[data-test='password']\").type('secret_sauce');\n"
                    + "    cy.get(\"[data-test='login-button']\").click();\n";
        }
        if (low.startsWith("then ") && !quotes.isEmpty()) {
            return "    cy.contains('" + escSingle(quotes.get(0)) + "').should('be.visible');\n";
        }
        if (low.contains("clicks") && !quotes.isEmpty()) {
            return "    cy.contains('button', '" + escSingle(quotes.get(0)) + "').click();\n";
        }
        return "";
    }

    private static String translateStepPytest(String step) {
        String low = step.toLowerCase(Locale.ROOT);
        List<String> quotes = extractQuotes(step);
        if (low.contains("logged in") || low.contains("standard user")) {
            return "    page.locator(\"[data-test='username']\").fill(\"standard_user\")\n"
                    + "    page.locator(\"[data-test='password']\").fill(\"secret_sauce\")\n"
                    + "    page.locator(\"[data-test='login-button']\").click()\n";
        }
        if (low.startsWith("then ") && !quotes.isEmpty()) {
            return "    expect(page.get_by_text(\"" + escDouble(quotes.get(0)) + "\")).to_be_visible()\n";
        }
        return "";
    }

    private record ScenarioBlock(String title, List<String> steps) {
    }

    private static List<ScenarioBlock> parseScenarios(String gherkin) {
        List<ScenarioBlock> blocks = new ArrayList<>();
        if (gherkin == null || gherkin.isBlank()) {
            blocks.add(new ScenarioBlock("Verify core user journey", List.of("Given user opens the application")));
            return blocks;
        }
        String currentTitle = null;
        List<String> currentSteps = new ArrayList<>();
        for (String raw : gherkin.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith("Scenario:") || line.startsWith("Scenario Outline:")) {
                if (currentTitle != null) {
                    blocks.add(new ScenarioBlock(currentTitle, new ArrayList<>(currentSteps)));
                }
                currentTitle = line.replaceFirst("^Scenario(?: Outline)?:\\s*", "").trim();
                currentSteps.clear();
            } else if (currentTitle != null && (line.startsWith("Given ") || line.startsWith("When ")
                    || line.startsWith("Then ") || line.startsWith("And ") || line.startsWith("But "))) {
                currentSteps.add(line);
            }
        }
        if (currentTitle != null) {
            blocks.add(new ScenarioBlock(currentTitle, currentSteps));
        }
        if (blocks.isEmpty()) {
            blocks.add(new ScenarioBlock("Verify acceptance criteria", List.of("Given user opens the app")));
        }
        return blocks;
    }

    private static String extractFeatureTitle(String gherkin) {
        if (gherkin != null) {
            for (String raw : gherkin.split("\\R")) {
                String t = raw.trim();
                if (t.startsWith("Feature:")) {
                    return t.substring("Feature:".length()).trim();
                }
            }
        }
        return "Automated Acceptance Journey";
    }

    private static List<String> extractDataTestHooks(String devContext) {
        List<String> hooks = new ArrayList<>();
        if (devContext == null || devContext.isBlank()) {
            return hooks;
        }
        Matcher m = DATA_TEST.matcher(devContext);
        while (m.find()) {
            String val = m.group(1);
            if (!hooks.contains(val)) {
                hooks.add(val);
            }
        }
        return hooks;
    }

    private static List<String> extractQuotes(String text) {
        List<String> out = new ArrayList<>();
        Matcher m = QUOTED.matcher(text);
        while (m.find()) {
            out.add(m.group(1));
        }
        return out;
    }

    private static String normalizeFramework(String raw) {
        if (raw == null) {
            return "java-screenplay";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "playwright-ts", "playwright" -> "playwright-ts";
            case "cypress-js", "cypress" -> "cypress-js";
            case "pytest-playwright", "pytest", "python" -> "pytest-playwright";
            case "karate-api", "karate" -> "karate-api";
            default -> "java-screenplay";
        };
    }

    private static String toSlug(String raw) {
        String s = raw == null ? "feature" : raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        return s.isEmpty() ? "feature" : (s.length() > 36 ? s.substring(0, 36) : s);
    }

    private static String toClassName(String raw) {
        StringBuilder sb = new StringBuilder();
        for (String part : toSlug(raw).split("-")) {
            if (!part.isEmpty()) {
                sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
            }
        }
        return sb.isEmpty() ? "Generated" : sb.toString();
    }

    private static String toCamel(String raw) {
        String[] parts = raw.toLowerCase(Locale.ROOT).split("[^a-z0-9]+");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (parts[i].isEmpty()) {
                continue;
            }
            if (sb.isEmpty()) {
                sb.append(parts[i]);
            } else {
                sb.append(Character.toUpperCase(parts[i].charAt(0))).append(parts[i].substring(1));
            }
        }
        return sb.isEmpty() ? "element" : sb.toString();
    }

    private static String shortHost(String url) {
        return url.replaceFirst("^https?://", "").replaceFirst("/.*$", "");
    }

    private static String escSingle(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("'", "\\'");
    }

    private static String escDouble(String s) {
        return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
