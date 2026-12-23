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

        // Restore brings back generated feature + custom step
        ResetResult restored1 = svc.restoreLastBackup();
        assertEquals(5, restored1.restoredFiles());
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

        // Restore recovers all features & step files cleanly
        ResetResult restored2 = svc.restoreLastBackup();
        assertEquals(5, restored2.restoredFiles());
        assertEquals(2, restored2.status().totalFeatures());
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
        write(root.resolve("target/site/serenity/index.html"), "<html>report</html>");
        write(root.resolve("target/run-history.json"), "[]");
    }

    private static void write(Path path, String content) throws Exception {
        Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }
}
