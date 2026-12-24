package automation.analyst;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TrainingPlaygroundTest {

    @TempDir
    Path tempWorkspace;

    private TestAnalystApp app;
    private int port;
    private HttpClient http;

    @BeforeEach
    void setUp() throws Exception {
        Path realNodeModules = Path.of("node_modules").toAbsolutePath().normalize();
        if (Files.isDirectory(realNodeModules)) {
            Files.createSymbolicLink(tempWorkspace.resolve("node_modules"), realNodeModules);
        }
        app = new TestAnalystApp(tempWorkspace);
        port = app.start(0);
        http = HttpClient.newHttpClient();
    }

    @AfterEach
    void tearDown() {
        if (app != null) {
            app.stop();
        }
    }

    @Test
    void playgroundPracticeAppAndBugInjectionSwitchesWorkLive() throws Exception {
        HttpResponse<String> clean = get("/playground");
        assertEquals(200, clean.statusCode());
        assertTrue(clean.body().contains("Aegis Training Store"));
        assertTrue(clean.body().contains("data-test=\"sign-in\""));
        assertTrue(clean.body().contains("const OVERCHARGE = 0;"));
        assertTrue(clean.body().contains("alt=\"Aegis Training Product\""));

        HttpResponse<String> toggle = post("/api/playground/state",
                "{\"action\":\"bugs\",\"brokenButtonId\":true,\"wrongCartMath\":true,"
                        + "\"missingImageAlt\":true,\"slowApiDelay\":false,\"apiCheckout500\":true}");
        assertEquals(200, toggle.statusCode());

        HttpResponse<String> buggy = get("/playground");
        assertEquals(200, buggy.statusCode());
        assertTrue(buggy.body().contains("data-test=\"legacy-auth-btn-v2\""));
        assertTrue(buggy.body().contains("const OVERCHARGE = 900;"));
        assertFalse(buggy.body().contains("alt=\"Aegis Training Product\""));

        HttpResponse<String> failedOrder = post("/api/playground/orders", "{}");
        assertEquals(500, failedOrder.statusCode());

        HttpResponse<String> reset = post("/api/playground/state", "{\"action\":\"reset\"}");
        assertEquals(200, reset.statusCode());
        HttpResponse<String> okOrder = post("/api/playground/orders", "{}");
        assertEquals(201, okOrder.statusCode());
        assertTrue(okOrder.body().contains("CONFIRMED"));
    }

    @Test
    void playgroundProductsApiMissionsAndSyntaxTranslatorWork() throws Exception {
        HttpResponse<String> list = get("/api/playground/products");
        assertEquals(200, list.statusCode());
        assertTrue(list.body().contains("Aegis Mechanical Keyboard"));

        HttpResponse<String> missing = get("/api/playground/products/999");
        assertEquals(404, missing.statusCode());

        HttpResponse<String> stateRes = get("/api/playground/state");
        assertEquals(200, stateRes.statusCode());
        JsonObject st = JsonParser.parseString(stateRes.body()).getAsJsonObject();
        assertEquals(6, st.get("totalMissions").getAsInt());
        assertEquals(0, st.get("completedCount").getAsInt());

        HttpResponse<String> completeRes = post("/api/playground/state",
                "{\"action\":\"mission\",\"missionId\":\"M1\",\"completed\":true}");
        assertEquals(200, completeRes.statusCode());
        assertEquals(1, JsonParser.parseString(completeRes.body())
                .getAsJsonObject().get("completedCount").getAsInt());

        HttpResponse<String> tr = post("/api/playground/translate",
                "{\"step\":\"When I enter \\\"trainee\\\" into \\\"Username\\\"\"}");
        assertEquals(200, tr.statusCode());
        JsonObject code = JsonParser.parseString(tr.body()).getAsJsonObject();
        assertTrue(code.get("playwrightTs").getAsString().contains("trainee"));
        assertTrue(code.get("cypressJs").getAsString().contains("trainee"));
        assertTrue(code.get("pytestPy").getAsString().contains("trainee"));
        assertTrue(code.get("javaBdd").getAsString().contains("trainee"));
    }

    @Test
    void liveBrowserSelfTestRunsRealFirefoxAndPublishesFullReportAndFilmstrip() throws Exception {
        if (!Files.isExecutable(Path.of("node_modules/.bin/playwright"))) {
            return;
        }
        HttpResponse<String> started = post("/api/self-test/live-browser", "{}");
        assertEquals(202, started.statusCode());

        JsonObject finalStatus = null;
        for (int i = 0; i < 60; i++) {
            Thread.sleep(500L);
            HttpResponse<String> st = get("/api/runs/status");
            JsonObject obj = JsonParser.parseString(st.body()).getAsJsonObject();
            if (!obj.get("running").getAsBoolean()) {
                finalStatus = obj;
                break;
            }
        }
        assertTrue(finalStatus != null, "Live browser self-test did not finish within 30s");
        assertEquals(0, finalStatus.get("exitCode").getAsInt(),
                "Expected exit 0, logs: " + finalStatus.get("logs"));
        assertEquals(3, finalStatus.get("passedScenarios").getAsInt());
        assertEquals(0, finalStatus.get("failedScenarios").getAsInt());
        assertTrue(Files.isRegularFile(tempWorkspace.resolve("target/site/aegis-reports/index.html")));
        assertTrue(Files.isRegularFile(tempWorkspace.resolve("target/site/aegis-reports/executive-summary.html")));
        assertTrue(Files.isRegularFile(
                tempWorkspace.resolve("target/site/aegis-reports/filmstrip/selftest_01_login_gate.json")));
    }

    private HttpResponse<String> get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .GET().build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> post(String path, String json) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json))
                .build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
