package automation.analyst;

import automation.analyst.WorkspaceResetService.ResetResult;
import automation.analyst.WorkspaceResetService.ResetStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkspaceResetServiceTest {

    @Test
    void flushesGeneratedOnlyThenCleanSlateAndRestoresFromBackup(@TempDir Path tempRoot) throws Exception {
        seedWorkspace(tempRoot);
        WorkspaceResetService svc = new WorkspaceResetService(tempRoot);

        ResetStatus before = svc.inspectStatus();
        assertEquals(2, before.totalFeatures());
        assertEquals(1, before.generatedFeatures());
        assertEquals(3, before.totalStepFiles());
        assertEquals(1, before.generatedStepFiles());
        assertFalse(before.hasBackup());

        // Mode 1: Flush generated only
        ResetResult gen = svc.flushGeneratedOnly();
        assertEquals(1, gen.featuresRemoved());
        assertEquals(1, gen.stepsRemoved());
        assertTrue(gen.artifactsCleared() >= 2);
        assertTrue(gen.backupCreated());
        assertEquals(1, gen.status().totalFeatures());
        assertEquals(0, gen.status().generatedFeatures());
        assertTrue(gen.status().hasBackup());

        // Restore brings back generated feature + custom step + testdata fixture
        ResetResult restored1 = svc.restoreLastBackup();
        assertEquals(6, restored1.restoredFiles());
        assertEquals(2, restored1.status().totalFeatures());
        assertEquals(3, restored1.status().totalStepFiles());

        // Mode 2: Full clean-slate factory reset
        ResetResult clean = svc.fullCleanSlateReset();
        assertEquals(2, clean.featuresRemoved());
        assertEquals(2, clean.stepsRemoved());
        assertEquals(0, clean.status().totalFeatures());
        assertEquals(1, clean.status().totalStepFiles()); // ParameterDefinitions.java kept for compile safety
        assertTrue(Files.exists(
                tempRoot.resolve("src/test/java/automation/stepdefinitions/ParameterDefinitions.java")));
        assertFalse(Files.exists(tempRoot.resolve(".analyst-data/run-history.json")));
        assertFalse(Files.exists(tempRoot.resolve("target/quality-a11y-report.json")));
        assertFalse(Files.exists(tempRoot.resolve(".analyst-data/visual-baselines/login.png")));
        assertFalse(Files.exists(tempRoot.resolve("src/test/resources/testdata/active-dataset.json")));

        // Restore recovers all features, step files & testdata fixtures cleanly
        ResetResult restored2 = svc.restoreLastBackup();
        assertEquals(6, restored2.restoredFiles());
        assertEquals(2, restored2.status().totalFeatures());
        assertTrue(Files.exists(tempRoot.resolve("src/test/resources/testdata/active-dataset.json")));
    }

    @Test
    void exposesWorkspaceResetHttpEndpoints(@TempDir Path tempRoot) throws Exception {
        seedWorkspace(tempRoot);
        TestAnalystApp app = new TestAnalystApp(tempRoot);
        int port = app.start(0);
        HttpClient http = HttpClient.newHttpClient();
        String url = "http://127.0.0.1:" + port + "/api/workspace/reset";
        try {
            HttpResponse<String> getRes = http.send(
                    HttpRequest.newBuilder(URI.create(url)).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, getRes.statusCode());
            assertTrue(getRes.body().contains("\"totalFeatures\": 2"));

            HttpResponse<String> badRes = http.send(
                    HttpRequest.newBuilder(URI.create(url))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"nope\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badRes.statusCode());

            HttpResponse<String> cleanRes = http.send(
                    HttpRequest.newBuilder(URI.create(url))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"clean-slate\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, cleanRes.statusCode());
            assertTrue(cleanRes.body().contains("\"totalFeatures\": 0"));

            // Test Data Graph must be empty (0 nodes) right after clean-slate
            HttpResponse<String> graphRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/testdata/graph"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, graphRes.statusCode());
            assertTrue(graphRes.body().contains("\"nodeCount\": 0"));
            assertTrue(graphRes.body().contains("\"datasetId\": \"EMPTY\""));

            // Insights & Run History must also be empty (0 runs)
            HttpResponse<String> insRes = http.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/insights"))
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, insRes.statusCode());
            assertTrue(insRes.body().contains("\"runs\": []"));
            assertTrue(insRes.body().contains("\"flakyScenarios\": []"));

            HttpResponse<String> restoreRes = http.send(
                    HttpRequest.newBuilder(URI.create(url))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"restore\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, restoreRes.statusCode());
            assertTrue(restoreRes.body().contains("\"totalFeatures\": 2"));
        } finally {
            app.stop();
        }
    }

    @Test
    void preservesBackupOnRepeatedEmptyResetsAndSkipsLegacyDuplicateShopSteps(@TempDir Path tempRoot)
            throws Exception {
        seedWorkspace(tempRoot);
        write(tempRoot.resolve("src/test/java/automation/stepdefinitions/UniversalShopSteps.java"),
                "package automation.stepdefinitions; public class UniversalShopSteps {}");
        WorkspaceResetService svc = new WorkspaceResetService(tempRoot);

        // First clean-slate backs up 2 features into .analyst-data/reset-backup (survives mvn clean)
        ResetResult first = svc.fullCleanSlateReset();
        assertTrue(first.backupCreated());
        assertEquals(0, first.status().totalFeatures());
        assertEquals(2, first.status().backupFeatureCount());
        assertTrue(Files.isRegularFile(tempRoot.resolve(".analyst-data/reset-backup/backup-meta.json")));

        // Second clean-slate & flush on an empty workspace must NOT overwrite the valid backup
        ResetResult second = svc.fullCleanSlateReset();
        assertFalse(second.backupCreated());
        assertEquals(2, second.status().backupFeatureCount());

        ResetResult third = svc.flushGeneratedOnly();
        assertFalse(third.backupCreated());
        assertEquals(2, third.status().backupFeatureCount());

        // Restore recovers features and skips legacy AuthenticationSteps.java because UniversalShopSteps.java exists
        ResetResult restored = svc.restoreLastBackup();
        assertEquals(2, restored.status().totalFeatures());
        assertTrue(Files.exists(
                tempRoot.resolve("src/test/java/automation/stepdefinitions/UniversalShopSteps.java")));
        assertFalse(Files.exists(
                tempRoot.resolve("src/test/java/automation/stepdefinitions/AuthenticationSteps.java")));
        assertTrue(Files.exists(
                tempRoot.resolve("src/test/java/automation/stepdefinitions/CustomGeneratedSteps.java")));
    }

    private static void seedWorkspace(Path root) throws Exception {
        write(root.resolve("src/test/resources/features/authentication/login.feature"),
                "Feature: Login\n  Scenario: S1\n    Given x\n");
        write(root.resolve("src/test/resources/features/catalog/book_101_travel.feature"),
                "Feature: Book\n  Scenario: S2\n    Given y\n");
        write(root.resolve("src/test/java/automation/stepdefinitions/ParameterDefinitions.java"),
                "package automation.stepdefinitions; public class ParameterDefinitions {}");
        write(root.resolve("src/test/java/automation/stepdefinitions/AuthenticationSteps.java"),
                "package automation.stepdefinitions; public class AuthenticationSteps {}");
        write(root.resolve("src/test/java/automation/stepdefinitions/CustomGeneratedSteps.java"),
                "package automation.stepdefinitions; public class CustomGeneratedSteps {}");
        write(root.resolve("target/site/aegis-reports/index.html"), "<html>report</html>");
        write(root.resolve(".analyst-data/run-history.json"), "[{\"passed\":3}]");
        write(root.resolve("target/quality-a11y-report.json"), "{\"violations\":1}");
        write(root.resolve(".analyst-data/visual-baselines/login.png"), "png");
        write(root.resolve("src/test/resources/testdata/active-dataset.json"), "{\"records\":[]}");
        write(root.resolve("target/run-history.json"), "[]");
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
