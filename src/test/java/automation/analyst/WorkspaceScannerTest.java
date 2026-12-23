package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.StepPattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceScannerTest {

    @Test
    void scansProjectFeaturesAndStepDefinitions() {
        WorkspaceScanner scanner = new WorkspaceScanner(Path.of(""));

        List<FeatureSummary> features = scanner.scanFeatures();
        List<StepPattern> steps = scanner.scanStepDefinitions();

        assertTrue(features.size() >= 3);
        assertFalse(steps.isEmpty());
        assertTrue(features.stream().anyMatch(f -> f.relativePath().endsWith("login.feature")));
        assertTrue(steps.stream().anyMatch(s -> "Given".equals(s.keyword())));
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
    void buildsWorkQueueRespectingTagsAndPendingExclusion() {
        WorkspaceScanner scanner = new WorkspaceScanner(Path.of(""));
        List<WorkspaceScanner.WorkBatch> smokeBatches = scanner.buildExecutionQueue("@smoke", false);
        assertFalse(smokeBatches.isEmpty());
        assertTrue(smokeBatches.stream().allMatch(b -> !b.featureTargets().isEmpty()));
        assertTrue(smokeBatches.stream().allMatch(b -> b.featureTargets().get(0).contains(".feature:")));
    }

    @Test
    void countsDataTableExampleRowsAccuratelyInSerenityOutcomes(@TempDir Path tempDir) throws IOException {
        Path serenityDir = tempDir.resolve("target/site/serenity");
        Files.createDirectories(serenityDir);
        Files.writeString(serenityDir.resolve("outline.json"), """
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
        AnalystModels.SerenityRunSummary summary = scanner.scanSerenityOutcomes();
        assertEquals(5, summary.total());
        assertEquals(5, summary.passed());
    }
}
