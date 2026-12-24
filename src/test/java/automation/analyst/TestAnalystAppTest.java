package automation.analyst;

import automation.analyst.TestRunManager.RunRequest;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TestAnalystAppTest {

    @Test
    void servesDashboardAndWorkspaceApi() throws Exception {
        TestAnalystApp app = new TestAnalystApp(Path.of(""));
        int port = app.start(0);
        HttpClient client = HttpClient.newHttpClient();
        try {
            HttpResponse<String> htmlRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, htmlRes.statusCode());
            assertTrue(htmlRes.body().contains("Aegis QA Studio"));

            HttpResponse<String> aboutRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/about")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, aboutRes.statusCode());
            assertTrue(aboutRes.body().contains("\"version\": \"" + AppInfo.VERSION + "\""));
            assertTrue(aboutRes.body().contains("\"engines\""));
            assertTrue(aboutRes.body().contains("\"javaVersion\""));

            HttpResponse<String> wsRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/workspace")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, wsRes.statusCode());
            assertTrue(wsRes.body().contains("\"features\""));
            assertTrue(wsRes.body().contains("stepPatterns"));

            HttpResponse<String> canvasRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/node-canvas.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, canvasRes.statusCode());
            assertTrue(canvasRes.body().contains("AegisNodeCanvas"));

            HttpResponse<String> perfJsRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/perf-dashboard.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, perfJsRes.statusCode());
            assertTrue(perfJsRes.body().contains("AegisPerfDashboard"));

            HttpResponse<String> perfApiRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/performance")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, perfApiRes.statusCode());
            assertTrue(perfApiRes.body().contains("currentSystem"));

            HttpResponse<String> tdJsRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/testdata-graph.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, tdJsRes.statusCode());
            assertTrue(tdJsRes.body().contains("AegisTestDataGraph"));

            HttpResponse<String> tdApiRes = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/testdata/graph")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, tdApiRes.statusCode());
            assertTrue(tdApiRes.body().contains("\"nodes\""));
            assertTrue(tdApiRes.body().contains("\"relationships\""));

            HttpResponse<String> selfTestRes = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/self-test/run")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, selfTestRes.statusCode());
            assertTrue(selfTestRes.body().contains("totalChecks"));
            assertTrue(selfTestRes.body().contains("Live Studio HTTP Probes"));
            assertTrue(selfTestRes.body().contains("\"failed\": 0"));

            HttpResponse<String> selfTestStream = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/self-test/stream?fast=1")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, selfTestStream.statusCode());
            assertTrue(selfTestStream.body().contains("\"type\":\"init\""));
            assertTrue(selfTestStream.body().contains("\"type\":\"check_start\""));
            assertTrue(selfTestStream.body().contains("\"type\":\"check_done\""));
            assertTrue(selfTestStream.body().contains("\"type\":\"complete\""));

            HttpResponse<String> tourJs = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/demo-tour.js")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, tourJs.statusCode());
            assertTrue(tourJs.body().contains("AegisDemoTour"));

            HttpResponse<String> ciRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/ci-pack")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, ciRes.statusCode());
            assertTrue(ciRes.body().contains("Dockerfile"));
            assertTrue(ciRes.body().contains("qa-pipeline.yml"));

            HttpResponse<String> rtmRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/rtm")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, rtmRes.statusCode());
            assertTrue(rtmRes.body().contains("totalRequirements"));

            HttpResponse<String> rtmCsv = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/rtm/export?format=csv")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, rtmCsv.statusCode());
            assertTrue(rtmCsv.body().contains("Requirement_ID,Capability"));

            HttpResponse<String> wbRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/wallboard")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, wbRes.statusCode());
            assertTrue(wbRes.body().contains("readinessScore"));
            assertTrue(wbRes.body().contains("signals"));

            HttpResponse<String> gridsRes = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/cloud-grids")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, gridsRes.statusCode());
            assertTrue(gridsRes.body().contains("browserstack"));
            assertTrue(gridsRes.body().contains("saucelabs"));

            HttpResponse<String> bpRes = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/cloud-blueprints")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, bpRes.statusCode());
            assertTrue(bpRes.body().contains("aws-ecs"));
            assertTrue(bpRes.body().contains("gcp-cloudrun"));

            HttpResponse<String> polyRes = client.send(
                    HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + port + "/api/polyglot/status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
            );
            assertEquals(200, polyRes.statusCode());
            assertTrue(polyRes.body().contains("playwright-ts"));
            assertTrue(polyRes.body().contains("cypress-js"));
            assertTrue(polyRes.body().contains("pytest-playwright"));
            assertTrue(polyRes.body().contains("karate-api"));
        } finally {
            app.stop();
        }
    }

    @Test
    void validatesRunRequestCommandSafely() {
        List<String> cmd = TestRunManager.buildCommand(
                new RunRequest("firefox", "@smoke", "ai-first", true, false, true));
        assertTrue(cmd.contains("-Denvironment=firefox"));
        assertTrue(cmd.contains("-Dcucumber.filter.tags=(@smoke) and not @pending and not @wip"));
        assertTrue(cmd.contains("-Dself.healing.strategy=ai-first"));
        assertTrue(cmd.contains("-Dstrict.features=true"));

        List<String> includePendingCmd = TestRunManager.buildCommand(
                new RunRequest("firefox", "", "heuristic-first", true, true, false),
                new WorkspaceScanner(Path.of("")).scanSprintStages());
        assertTrue(includePendingCmd.contains("-Dcucumber.filter.tags="));
        assertTrue(includePendingCmd.stream().anyMatch(
                arg -> arg.startsWith("-Dreport.customfields.Sprint_Stages=In Dev Backlog:")
                        && arg.contains("Ready in QA:")
                        && arg.contains("Shipped Regression:")));

        assertThrows(IllegalArgumentException.class, () ->
                TestRunManager.buildCommand(
                        new RunRequest("firefox", "@smoke; rm -rf /", "ai-first", true, false, false)));
        assertThrows(IllegalArgumentException.class, () ->
                TestRunManager.buildCommand(
                        new RunRequest("invalid-browser", "", "heuristic-first", true, false, false)));

        List<String> dualAnalystCmd = TestRunManager.buildCommand(
                new RunRequest("firefox", "", "heuristic-first", true, false, false, "2", false),
                List.of(),
                WorkloadEvaluator.evaluateTestRun(10, "2", false)
        );
        assertTrue(dualAnalystCmd.contains("-Dcucumber.execution.parallel.config.fixed.parallelism=6"));
        assertTrue(dualAnalystCmd.stream().anyMatch(
                arg -> arg.startsWith("-Dreport.customfields.Test_Analysts=2 Analysts")));

        List<String> singleAnalystCmd = TestRunManager.buildCommand(
                new RunRequest("firefox", "@smoke", "heuristic-first", true, false, false, "1", false),
                List.of(),
                WorkloadEvaluator.evaluateTestRun(2, "1", false)
        );
        assertTrue(singleAnalystCmd.contains("-Dcucumber.execution.parallel.config.fixed.parallelism=2"));
        assertTrue(singleAnalystCmd.stream().anyMatch(
                arg -> arg.startsWith("-Dreport.customfields.Test_Analysts=1 Analyst")));
    }

    @Test
    void authLoginSessionAndLogoutLifecycle() throws Exception {
        TestAnalystApp app = new TestAnalystApp(Path.of(""));
        int port = app.start(0);
        HttpClient client = HttpClient.newHttpClient();
        String base = "http://127.0.0.1:" + port;
        try {
            HttpResponse<String> unauth = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/auth/session")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, unauth.statusCode());
            assertTrue(unauth.body().contains("\"authenticated\": false"));

            HttpResponse<String> bad = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/auth/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"username\":\"admin\",\"password\":\"wrong\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, bad.statusCode());

            HttpResponse<String> ok = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/auth/login"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"username\":\"admin\",\"password\":\"aegis2026\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, ok.statusCode());
            assertTrue(ok.body().contains("\"authenticated\": true"));
            String cookie = ok.headers().firstValue("Set-Cookie").orElse("");
            assertTrue(cookie.contains("aegis_session="));
            String sessionCookie = cookie.split(";")[0];

            HttpResponse<String> authed = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/auth/session"))
                            .header("Cookie", sessionCookie)
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, authed.statusCode());
            assertTrue(authed.body().contains("\"authenticated\": true"));

            HttpResponse<String> loggedOut = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/auth/logout"))
                            .header("Cookie", sessionCookie)
                            .POST(HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, loggedOut.statusCode());
            assertTrue(loggedOut.body().contains("\"authenticated\": false"));
        } finally {
            app.stop();
        }
    }
}
