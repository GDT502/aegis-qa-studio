package automation.analyst;

import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.BacklogBatchAnalyzer.BatchAnalysisResponse;
import automation.analyst.FailureDebugger.FailureDiagnosis;
import automation.analyst.LivePageInspector.DomElementInfo;
import automation.analyst.LocatorPatcher.PatchPreview;
import automation.analyst.LocatorPatcher.PatchResult;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.StakeholderExporter.ExportSummary;
import automation.quality.VisualRegressionCheck;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnterpriseFeaturesTest {

    @Test
    void previewsAndAppliesSelfHealingLocatorPatchSafely(@TempDir Path tempDir) throws IOException {
        Path uiFile = tempDir.resolve("src/test/java/automation/ui/CheckoutPage.java");
        Files.createDirectories(uiFile.getParent());
        Files.writeString(uiFile, """
                package automation.ui;
                import org.openqa.selenium.By;
                public class CheckoutPage {
                    static final By FINISH = By.cssSelector("[data-test='old-finish']");
                }
                """, StandardCharsets.UTF_8);

        LocatorPatcher patcher = new LocatorPatcher(tempDir);
        PatchPreview preview = patcher.previewFix(
                "finish button",
                "By.cssSelector: [data-test='old-finish']",
                "By.cssSelector: [data-test='finish']"
        );

        assertTrue(preview.found());
        assertEquals(4, preview.lineNumber());
        assertTrue(preview.afterLine().contains("By.cssSelector(\"[data-test='finish']\")"));

        PatchResult applied = patcher.applyFix(
                "finish button",
                "By.cssSelector: [data-test='old-finish']",
                "By.cssSelector: [data-test='finish']"
        );
        assertTrue(applied.applied());
        String patchedSource = Files.readString(uiFile, StandardCharsets.UTF_8);
        assertTrue(patchedSource.contains("By.cssSelector(\"[data-test='finish']\")"));
        assertFalse(patchedSource.contains("old-finish"));

        // Also verify patching drifted locators directly inside Gherkin .feature files
        // AND marking the event patched inside target/healing-report.json
        Path healingJson = tempDir.resolve("target/healing-report.json");
        Files.createDirectories(healingJson.getParent());
        Files.writeString(healingJson, """
                [
                  {
                    "timestamp": "2026-12-24T10:00:00Z",
                    "targetName": "Sign In button",
                    "failedLocator": "By.cssSelector: [data-test='legacy-sign-in-v1']",
                    "healedLocator": "By.cssSelector: [data-test='sign-in']",
                    "strategy": "DOM_HEURISTIC",
                    "confidence": 0.95,
                    "reason": "Matched button",
                    "pageUrl": "http://localhost:8080/playground"
                  }
                ]
                """, StandardCharsets.UTF_8);

        Path featFile = tempDir.resolve("src/test/resources/features/self_healing/heal_301.feature");
        Files.createDirectories(featFile.getParent());
        Files.writeString(featFile, """
                @self_healing
                Feature: Sign in drift
                  Scenario: Heals login button
                    When Sarah clicks "Sign In button" using locator "[data-test='legacy-sign-in-v1']"
                """, StandardCharsets.UTF_8);

        PatchPreview featPreview = patcher.previewFix(
                "Sign In button",
                "By.cssSelector: [data-test='legacy-sign-in-v1']",
                "By.cssSelector: [data-test='sign-in']"
        );
        assertTrue(featPreview.found());
        assertEquals("src/test/resources/features/self_healing/heal_301.feature", featPreview.relativePath());
        assertTrue(featPreview.afterLine().contains("\"[data-test='sign-in']\""));

        PatchResult featApplied = patcher.applyFix(
                "Sign In button",
                "By.cssSelector: [data-test='legacy-sign-in-v1']",
                "By.cssSelector: [data-test='sign-in']"
        );
        assertTrue(featApplied.applied());
        String patchedFeat = Files.readString(featFile, StandardCharsets.UTF_8);
        assertTrue(patchedFeat.contains("using locator \"[data-test='sign-in']\""));
        assertFalse(patchedFeat.contains("legacy-sign-in-v1"));
        String updatedHealing = Files.readString(healingJson, StandardCharsets.UTF_8);
        assertTrue(updatedHealing.contains("\"patched\": true"));
        assertTrue(updatedHealing.contains("heal_301.feature"));
    }

    @Test
    void tracksRunHistoryFlakyScenariosAndMultiAnalystSpeedup(@TempDir Path tempDir) {
        RunHistoryStore store = new RunHistoryStore(tempDir);
        store.recordRun(RunHistoryStore.createEntry(
                "firefox", "", 10, 9, 1, 0, 40L, 1, 0, 0,
                List.of("Checkout completes"),
                Map.of("Checkout completes", "FAILURE", "Login works", "SUCCESS")
        ));
        store.recordRun(RunHistoryStore.createEntry(
                "firefox", "", 10, 10, 0, 0, 20L, 2, 1, 1,
                List.of(),
                Map.of("Checkout completes", "SUCCESS", "Login works", "SUCCESS")
        ));

        HistoryInsights insights = store.computeInsights();
        assertEquals(2, insights.runs().size());
        assertEquals(1, insights.flakyScenarios().size());
        assertEquals("Checkout completes", insights.flakyScenarios().get(0).scenarioName());
        assertEquals(50.0, insights.speedBenchmark().estimatedSpeedupPercent());
    }

    @Test
    void classifiesFailuresAndBuildsJiraMarkdownTickets() {
        FailureDiagnosis locatorDrift = FailureDebugger.classifyFailure(
                "Finish checkout", "Checkout", "ERROR",
                "NoSuchElementException: Unable to locate [data-test='old-btn']",
                "When Sarah clicks finish", "/reports/shot.png",
                List.of("Given Sarah is logged in", "When Sarah clicks finish")
        );
        assertEquals("Stale Locator / UI Drift", locatorDrift.rootCauseCategory());
        assertTrue(locatorDrift.jiraMarkdownTicket().contains("## [QA Defect] Finish checkout"));

        FailureDiagnosis outage = FailureDebugger.classifyFailure(
                "API health", "API", "FAILURE",
                "HTTP 503 Service Unavailable after timeout",
                "When API client sends GET", "", List.of()
        );
        assertEquals("Environment / Network Outage", outage.rootCauseCategory());
    }

    @Test
    void validatesLiveInspectorUrlsAndFormatsDevContext() {
        assertEquals("https://www.saucedemo.com", LivePageInspector.validateUrl("https://www.saucedemo.com"));
        assertThrows(IllegalArgumentException.class, () -> LivePageInspector.validateUrl("file:///etc/passwd"));

        String snippet = LivePageInspector.formatDevContextSnippet(
                "https://www.saucedemo.com",
                "Swag Labs",
                List.of(new DomElementInfo(
                        "button", "login-button", "login-button", "login-button", "", "submit", "Login",
                        "[data-test='login-button']"))
        );
        assertTrue(snippet.contains("data-test=\"login-button\""));
    }

    @Test
    void computesVisualRegressionPixelDiffAccurately(@TempDir Path tempDir) throws IOException {
        BufferedImage base = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        BufferedImage changed = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 10; y++) {
            for (int x = 0; x < 10; x++) {
                base.setRGB(x, y, Color.WHITE.getRGB());
                changed.setRGB(x, y, x < 2 ? Color.BLACK.getRGB() : Color.WHITE.getRGB());
            }
        }

        double identicalDiff = VisualRegressionCheck.compareAndWriteDiff(
                base, base, tempDir.resolve("same.png"));
        assertEquals(0.0, identicalDiff);

        double modifiedDiff = VisualRegressionCheck.compareAndWriteDiff(
                base, changed, tempDir.resolve("diff.png"));
        assertEquals(20.0, modifiedDiff);
        assertTrue(Files.isRegularFile(tempDir.resolve("diff.png")));
    }

    @Test
    void analyzesBacklogBatchAndExportsStakeholderSummaries() {
        MultiAnalystOrchestrator orchestrator = new MultiAnalystOrchestrator(new GeminiAnalystClient());
        BacklogBatchAnalyzer batch = new BacklogBatchAnalyzer(orchestrator);
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false, "gemini-flash-latest", List.of(), List.of(),
                new TestRunSummary(10, 10, 0, 0, 0, true, true, List.of()), List.of()
        );

        String backlog = """
                STORY-401: As a shopper I want price filtering under $20
                ---
                STORY-402: As a shopper I want promo codes at checkout
                """;
        BatchAnalysisResponse resp = batch.analyzeBacklog(backlog, "shopping", "in-dev", snapshot);
        assertEquals(2, resp.storiesProcessed());
        assertEquals("STORY-401", resp.items().get(0).storyId());
        assertEquals("STORY-402", resp.items().get(1).storyId());
        assertEquals("Alex (Analyst 1)", resp.items().get(0).assignedAnalyst());
        assertEquals("Sam (Analyst 2)", resp.items().get(1).assignedAnalyst());

        ExportSummary export = StakeholderExporter.generate(
                snapshot,
                new HistoryInsights(List.of(), List.of(), List.of(),
                        new RunHistoryStore.SpeedBenchmark(0, 0, 0, 0, 0, "N/A")),
                new QualitySnapshot(List.of(), List.of())
        );
        assertEquals("GO", export.verdict());
        assertTrue(export.slackText().contains("Verdict: GO"));
        assertTrue(export.markdownReport().contains("# Aegis QA Sprint Sign-Off Report"));
    }
}
