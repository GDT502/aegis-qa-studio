package automation.analyst;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CustomTestEditorAndLockTest {

    @Test
    void lockedCustomTestsArePreservedByFlushCleanSlateAndAutopilot(@TempDir Path tempDir) throws Exception {
        Path featuresDir = tempDir.resolve("src/test/resources/features/custom");
        Path customStepsDir = tempDir.resolve("src/test/java/automation/stepdefinitions/custom");
        Files.createDirectories(featuresDir);
        Files.createDirectories(customStepsDir);

        Path lockedFeature = featuresDir.resolve("protected_checkout.feature");
        Path unlockedFeature = featuresDir.resolve("temp_generated.feature");
        Path lockedStep = customStepsDir.resolve("ProtectedCustomSteps.java");
        Path unlockedStep = customStepsDir.resolve("TempGeneratedSteps.java");

        Files.writeString(lockedFeature, "Feature: Protected\n  Scenario: Safe\n    Given ok\n");
        Files.writeString(unlockedFeature, "Feature: Temp\n  Scenario: Wipe\n    Given ok\n");
        Files.writeString(lockedStep,
                "package automation.stepdefinitions.custom;\npublic class ProtectedCustomSteps {}\n");
        Files.writeString(unlockedStep,
                "package automation.stepdefinitions.custom;\npublic class TempGeneratedSteps {}\n");

        CustomTestLockStore locks = new CustomTestLockStore(tempDir);
        locks.lock("src/test/resources/features/custom/protected_checkout.feature", "Hand-tuned", "QA");
        locks.lock("src/test/java/automation/stepdefinitions/custom/ProtectedCustomSteps.java", "Hand-tuned", "QA");
        assertEquals(2, locks.count());

        // Autopilot / Story save must refuse to overwrite locked feature
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        assertThrows(IllegalStateException.class, () ->
                scanner.saveFeatureFile("custom", "protected_checkout", "Feature: Overwritten\n"));

        // Flush Generated deletes unlocked files but preserves locked custom files
        WorkspaceResetService reset = new WorkspaceResetService(tempDir);
        var flushRes = reset.flushGeneratedOnly();
        assertTrue(Files.exists(lockedFeature));
        assertTrue(Files.exists(lockedStep));
        assertFalse(Files.exists(unlockedFeature));
        assertFalse(Files.exists(unlockedStep));
        assertTrue(flushRes.message().contains("Preserved 2 locked custom test(s)"));

        // Clean-Slate with preserveLocked=true keeps locked custom files
        reset.fullCleanSlateReset(true);
        assertTrue(Files.exists(lockedFeature));
        assertTrue(Files.exists(lockedStep));

        // Clean-Slate with preserveLocked=false removes everything and clears lock store
        reset.fullCleanSlateReset(false);
        assertFalse(Files.exists(lockedFeature));
        assertFalse(Files.exists(lockedStep));
        assertEquals(0, locks.count());
    }

    @Test
    void validatorEnforcesHardSandboxAndCompilesCustomJavaWithFixSuggestions(@TempDir Path tempDir) {
        TestCodeValidator validator = new TestCodeValidator(tempDir);

        // Strictly block Aegis core code, config, scripts, core step definitions, and traversal
        assertThrows(SecurityException.class, () ->
                validator.resolveSandboxedTestPath("src/main/java/automation/analyst/TestAnalystApp.java"));
        assertThrows(SecurityException.class, () ->
                validator.resolveSandboxedTestPath("pom.xml"));
        assertThrows(SecurityException.class, () ->
                validator.resolveSandboxedTestPath("start-analyst-app.sh"));
        assertThrows(SecurityException.class, () ->
                validator.resolveSandboxedTestPath("src/test/java/automation/stepdefinitions/UniversalWebSteps.java"));
        assertThrows(SecurityException.class, () ->
                validator.resolveSandboxedTestPath("src/test/resources/features/../../pom.xml"));

        // Valid custom Java step compiles cleanly via javac
        String validJava = validator.buildTemplate("java-steps", "PaymentCustom");
        var okRes = validator.validate(
                "src/test/java/automation/stepdefinitions/custom/PaymentCustomSteps.java", validJava);
        assertTrue(okRes.valid(), "Expected valid template to compile: " + okRes.summary() + " " + okRes.diagnostics());

        // Broken custom Java step (missing package, missing imports, missing semicolon) gets Aegis fix suggestions
        String brokenJava = """
                public class BrokenCustomSteps {
                    @Given("a custom trigger")
                    public void trigger() {
                        Assertions.assertTrue(true)
                    }
                }
                """;
        var badRes = validator.validate(
                "src/test/java/automation/stepdefinitions/custom/BrokenCustomSteps.java", brokenJava);
        assertFalse(badRes.valid());
        assertFalse(badRes.suggestions().isEmpty(), "Expected Aegis fix suggestions for broken Java step");
        assertFalse(badRes.suggestedCode().isBlank(), "Expected non-empty suggestedCode patch");

        // Applying Aegis's suggested fix produces compilable Java!
        var fixedRes = validator.validate(
                "src/test/java/automation/stepdefinitions/custom/BrokenCustomSteps.java", badRes.suggestedCode());
        assertTrue(fixedRes.valid(),
                "Expected Aegis suggested fix to compile cleanly: " + fixedRes.diagnostics());

        // Python syntax error is caught via py_compile
        var badPy = validator.validate("pytest-tests/test_bad.py", "def test_broken(page)\n    pass\n");
        assertFalse(badPy.valid());
        var goodPy = validator.validate("pytest-tests/test_good.py", "def test_ok(page):\n    assert 1 == 1\n");
        assertTrue(goodPy.valid());
    }

    @Test
    void standaloneEditorAddonApiServesSandboxValidationBackupAndRevert(@TempDir Path tempDir) throws Exception {
        TestEditorAddOnApp editor = new TestEditorAddOnApp(tempDir, "http://localhost:8080");
        int port = editor.start(0);
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;

        try {
            // 1. Health check
            var health = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/health")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, health.statusCode());
            assertTrue(health.body().contains(AppInfo.VERSION));

            // 2. Trying to read Aegis core file returns 403 Forbidden
            var forbidden = client.send(
                    HttpRequest.newBuilder(URI.create(base
                            + "/api/editor/file?path=src/main/java/automation/analyst/AppInfo.java")).GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(403, forbidden.statusCode());

            // 3. Create new Custom Java Step Definition from template (auto-locked)
            var createResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/create"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"engine\":\"java-steps\",\"name\":\"SmokeCustom\",\"autoLock\":true}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(201, createResp.statusCode());
            JsonObject created = JsonParser.parseString(createResp.body()).getAsJsonObject();
            String relPath = created.get("relativePath").getAsString();
            assertEquals("src/test/java/automation/stepdefinitions/custom/SmokeCustomSteps.java", relPath);
            assertTrue(created.get("locked").getAsBoolean());

            // 4. Saving broken Java code is blocked with HTTP 422 + Aegis fix suggestion
            String brokenCode = "public class SmokeCustomSteps { "
                    + "@Given(\"hi\") public void hi() { Assertions.assertTrue(true) } }";
            String brokenPayload = new com.google.gson.Gson().toJson(java.util.Map.of(
                    "path", relPath, "content", brokenCode));
            var blockedSave = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/save"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(brokenPayload))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(422, blockedSave.statusCode());
            JsonObject blockedJson = JsonParser.parseString(blockedSave.body()).getAsJsonObject();
            String suggestedCode = blockedJson.getAsJsonObject("validation").get("suggestedCode").getAsString();
            assertFalse(suggestedCode.isBlank());

            // 5. Save the Aegis-suggested fixed code -> 200 OK + automatic backup created
            String validSaveBody = new com.google.gson.Gson().toJson(java.util.Map.of(
                    "path", relPath, "content", suggestedCode, "autoLock", true));
            var okSave = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/save"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(validSaveBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, okSave.statusCode());
            assertTrue(okSave.body().contains("\"hasBackup\": true"));

            // 6. Revert restores previous template version cleanly
            var revert = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/revert"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"" + relPath + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, revert.statusCode());
            assertTrue(revert.body().contains("customContextPrepared"));

            // 7. Safe Delete blocks core files (403) and locked custom tests (409)
            var delCore = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/delete"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"path\":\"src/main/java/automation/analyst/AppInfo.java\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(403, delCore.statusCode());

            var delLocked = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/delete"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"" + relPath + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(409, delLocked.statusCode());

            // 8. Unlock -> Delete moves to Trash -> Restore recovers file cleanly
            client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/lock"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"path\":\"" + relPath + "\",\"locked\":false}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            var delOk = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/delete"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"" + relPath + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, delOk.statusCode());
            assertFalse(Files.exists(tempDir.resolve(relPath)));
            String trashId = JsonParser.parseString(delOk.body()).getAsJsonObject().get("trashId").getAsString();

            var restoreOk = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/trash/restore"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"id\":\"" + trashId + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, restoreOk.statusCode());
            assertTrue(Files.exists(tempDir.resolve(relPath)));

            // 9. Generate Missing Java Step creates valid compilable @When method (and appends cleanly to existing)
            String genBody = new com.google.gson.Gson().toJson(java.util.Map.of(
                    "keyword", "When",
                    "stepText", "the user applies promo \"SAVE20\" for 2 items",
                    "targetClass", "PromoCustom"));
            var genResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/generate-step"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(genBody))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(201, genResp.statusCode());
            JsonObject genJson = JsonParser.parseString(genResp.body()).getAsJsonObject();
            assertTrue(genJson.get("valid").getAsBoolean(), "gen-step failed: " + genResp.body());
            String promoRel = genJson.get("relativePath").getAsString();
            assertTrue(genJson.get("expression").getAsString().contains("{string}"));
            assertTrue(genJson.get("expression").getAsString().contains("{int}"));

            // Appending a second step to an existing custom step class also compiles cleanly!
            String genBody2 = new com.google.gson.Gson().toJson(java.util.Map.of(
                    "keyword", "Then",
                    "stepText", "discount total equals \"20\" percent",
                    "targetClass", "SmokeCustom"));
            var genResp2 = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/generate-step"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(genBody2))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(201, genResp2.statusCode());
            assertTrue(JsonParser.parseString(genResp2.body()).getAsJsonObject().get("valid").getAsBoolean(),
                    "append gen-step failed: " + genResp2.body());

            // 10. Duplicate & Rename (locked -> 409; unlocked -> 200 with class rename) + Run javac check
            var dupResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/duplicate"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"path\":\"" + promoRel + "\",\"newName\":\"PromoCopy\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(201, dupResp.statusCode());
            String copyRel = JsonParser.parseString(dupResp.body()).getAsJsonObject()
                    .get("relativePath").getAsString();

            var lockedRen = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/rename"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"path\":\"" + promoRel + "\",\"newName\":\"BlockedRename\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(409, lockedRen.statusCode());

            var okRen = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/rename"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"path\":\"" + copyRel + "\",\"newName\":\"PromoRenamed\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, okRen.statusCode());
            String renamedRel = JsonParser.parseString(okRen.body()).getAsJsonObject()
                    .get("relativePath").getAsString();
            assertTrue(Files.readString(tempDir.resolve(renamedRel)).contains("public class PromoRenamedSteps"));

            var runStepResp = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/editor/run"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"path\":\"" + renamedRel + "\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            assertEquals(200, runStepResp.statusCode());
            assertTrue(runStepResp.body().contains("\"passed\": true"));
        } finally {
            editor.stop();
        }
    }
}
