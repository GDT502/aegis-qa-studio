package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.StepPattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceScannerTest {

    @Test
    void scansProjectFeaturesAndStepDefinitions(@TempDir Path tempDir) throws IOException {
        WorkspaceScanner projectScanner = new WorkspaceScanner(Path.of(""));
        List<StepPattern> steps = projectScanner.scanStepDefinitions();

        assertFalse(steps.isEmpty());
        assertTrue(steps.stream().anyMatch(s -> "Given".equals(s.keyword())));

        WorkspaceScanner tempScanner = new WorkspaceScanner(tempDir);
        tempScanner.saveFeatureFile("authentication", "login.feature",
                "@smoke\nFeature: User Login\n  Scenario: Valid user signs in\n    Given Sarah opens \"/\"\n");
        tempScanner.saveFeatureFile("shopping", "checkout.feature",
                "@checkout\nFeature: Checkout\n  Scenario: Shopper completes order\n    Given Sarah opens \"/cart\"\n");
        tempScanner.saveFeatureFile("api", "health.feature",
                "@api\nFeature: API Health\n  Scenario: Endpoint responds 200\n"
                        + "    When the API client sends a GET request to \"/health\"\n");

        List<FeatureSummary> features = tempScanner.scanFeatures();
        assertTrue(features.size() >= 3);
        assertTrue(features.stream().anyMatch(f -> f.relativePath().endsWith("login.feature")));
    }

    @Test
    void savesGeneratedFeatureSafelyUnderFeaturesDirectory(@TempDir Path tempDir) throws IOException {
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);

        Path saved = scanner.saveFeatureFile(
                "../evil/shopping",
                "My Promo Story.feature",
                "Feature: Promo Story\n  Scenario: Works\n"
        );

        assertEquals("src/test/resources/features/evil_shopping/my_promo_story.feature",
                saved.toString().replace('\\', '/'));
        assertTrue(Files.isRegularFile(tempDir.resolve(saved)));
    }

    @Test
    void savesNewStepDefinitionsAndProtectsCoreStepClasses(@TempDir Path tempDir) throws IOException {
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);

        Path saved = scanner.saveStepDefinitionFile(
                "PasswordAuditSteps",
                "package automation.stepdefinitions;\npublic class PasswordAuditSteps {}\n"
        );
        assertEquals("src/test/java/automation/stepdefinitions/PasswordAuditSteps.java",
                saved.toString().replace('\\', '/'));
        assertTrue(Files.isRegularFile(tempDir.resolve(saved)));

        assertThrows(IllegalArgumentException.class, () ->
                scanner.saveStepDefinitionFile("AuthenticationSteps", "class X {}"));
        assertThrows(IllegalArgumentException.class, () ->
                scanner.saveStepDefinitionFile("../BadName", "class X {}"));

        scanner.saveStepDefinitionFile(
                "FirstFeatureSteps",
                "package automation.stepdefinitions;\n"
                        + "import io.cucumber.java.en.Given;\n"
                        + "public class FirstFeatureSteps {\n"
                        + "    @Given(\"{actor} is viewing a product detail page\")\n"
                        + "    public void s() {}\n}\n"
        );
        assertThrows(IllegalArgumentException.class, () ->
                scanner.saveStepDefinitionFile(
                        "SecondFeatureSteps",
                        "package automation.stepdefinitions;\n"
                                + "import io.cucumber.java.en.Given;\n"
                                + "public class SecondFeatureSteps {\n"
                                + "    @Given(\"{actor} is viewing a product detail page\")\n"
                                + "    public void dup() {}\n}\n"
                ));

        scanner.saveStepDefinitionFile(
                "ApiProbeSteps",
                "package automation.stepdefinitions;\n"
                        + "import io.cucumber.java.en.Then;\n"
                        + "public class ApiProbeSteps {\n"
                        + "    @Then(\"the API should respond with HTTP {int} within {long} ms\")\n"
                        + "    public void ok(int s, long ms) {}\n}\n"
        );
        assertThrows(IllegalArgumentException.class, () ->
                scanner.saveStepDefinitionFile(
                        "ConflictingApiSteps",
                        "package automation.stepdefinitions;\n"
                                + "import io.cucumber.java.en.Then;\n"
                                + "public class ConflictingApiSteps {\n"
                                + "    @Then(\"the API should respond with HTTP 200 within 2000 ms\")\n"
                                + "    public void dup() {}\n}\n"
                ));
        assertTrue(StepDefinitionScaffolder.isAlreadyDefined(
                "Then the API should respond with HTTP 200 within 2000 ms",
                List.of(new StepPattern(
                        "Then", "the API should respond with HTTP {int} within {long} ms", "ApiProbeSteps.java"))
        ));
    }

    @Test
    void buildsWorkQueueRespectingTagsAndPendingExclusion(@TempDir Path tempDir) throws IOException {
        Path feat = tempDir.resolve("src/test/resources/features/smoke.feature");
        Files.createDirectories(feat.getParent());
        Files.writeString(feat, """
                Feature: Smoke Queue
                  @smoke
                  Scenario: Active smoke test
                    Given Sarah opens "https://www.saucedemo.com"

                  @smoke @pending
                  Scenario: Upcoming pending smoke test
                    Given Sarah opens "https://www.saucedemo.com"
                """, StandardCharsets.UTF_8);

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        List<WorkspaceScanner.WorkBatch> smokeBatches = scanner.buildExecutionQueue("@smoke", false);
        assertEquals(1, smokeBatches.size());
        assertTrue(smokeBatches.stream().allMatch(b -> !b.featureTargets().isEmpty()));
        assertTrue(smokeBatches.stream().allMatch(b -> b.featureTargets().get(0).contains(".feature:")));
    }

    @Test
    void countsDataTableExampleRowsAccuratelyInAegisOutcomes(@TempDir Path tempDir) throws IOException {
        Path aegisDir = tempDir.resolve("target/site/aegis-reports");
        Files.createDirectories(aegisDir);
        Files.writeString(aegisDir.resolve("outline.json"), """
                {
                  "title": "Invalid credentials display error",
                  "result": "SUCCESS",
                  "duration": 2000,
                  "tags": [{ "name": "Shipped_Regression", "type": "stage" }],
                  "dataTable": {
                    "rows": [
                      { "values": ["a"] },
                      { "values": ["b"] },
                      { "values": ["c"] },
                      { "values": ["d"] },
                      { "values": ["e"] }
                    ]
                  }
                }
                """);

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        AnalystModels.TestRunSummary summary = scanner.scanTestOutcomes();
        assertEquals(5, summary.total());
        assertEquals(5, summary.passed());
    }

    @Test
    void explicitShippedStageWinsAndPromotesPassingQaFeatures(@TempDir Path tempDir) throws IOException {
        Path featuresDir = tempDir.resolve("src/test/resources/features/shop");
        Files.createDirectories(featuresDir);
        Path feat = featuresDir.resolve("checkout_story.feature");
        Files.writeString(feat, """
                @story:SHOP-1 @automated @stage:Ready_in_QA
                Feature: Checkout Story
                  @automated @stage:Ready_in_QA
                  Scenario: Complete checkout cleanly
                    Given Sarah opens "http://localhost:8080/playground"
                """, StandardCharsets.UTF_8);

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        var before = scanner.scanSprintStages();
        assertEquals(1, before.stream().filter(s -> "ready_in_qa".equals(s.key()))
                .findFirst().orElseThrow().totalScenarios());

        // Promote passing QA feature -> Shipped Regression (even though @story: and @automated remain!)
        var fakeRun = new AnalystModels.TestRunSummary(
                1, 1, 0, 0, 0, true, true,
                List.of(new AnalystModels.OutcomeSummary(
                        "Complete checkout cleanly", "Checkout Story", "SUCCESS", 100L, ""))
        );
        var promo = scanner.promotePassedQaToShipped(fakeRun);
        assertEquals(1, promo.promotedCount());

        var after = scanner.scanSprintStages();
        assertEquals(0, after.stream().filter(s -> "ready_in_qa".equals(s.key()))
                .findFirst().orElseThrow().totalScenarios());
        assertEquals(1, after.stream().filter(s -> "shipped".equals(s.key()))
                .findFirst().orElseThrow().totalScenarios());

        // Move to Backlog / In Dev adds @pending @stage:In_Dev_Backlog
        scanner.updateFeatureStage("shop/checkout_story.feature", "in_dev");
        var backlog = scanner.scanSprintStages();
        assertEquals(1, backlog.stream().filter(s -> "in_dev".equals(s.key()))
                .findFirst().orElseThrow().totalScenarios());
    }
}
