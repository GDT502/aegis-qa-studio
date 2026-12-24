package automation.analyst;

import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.AutonomousFeatureCompiler.CompilationResult;
import automation.analyst.FailureDebugger.FailureDiagnosis;
import automation.analyst.TraceabilityService.RtmSnapshot;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.UniversalReportImporter.ImportedTestCase;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UniversalAutopilotTest {

    private static final String FLIGHT_APP_HTML = """
            <!doctype html>
            <html>
            <head><title>Skyline Flight Booking</title></head>
            <body>
              <h1>Skyline Flight Booking</h1>
              <input id="from" placeholder="Departure City" />
              <input id="to" aria-label="Destination City" />
              <select aria-label="Cabin Class" id="cabin">
                <option value="Economy">Economy</option>
                <option value="Business">Business</option>
              </select>
              <button id="search-btn" onclick="runSearch()">Search Flights</button>
              <div id="results"></div>
              <script>
                function runSearch() {
                  var f = document.getElementById('from').value;
                  var t = document.getElementById('to').value;
                  var c = document.getElementById('cabin').value;
                  document.getElementById('results').textContent =
                    'Direct Flights: ' + f + ' -> ' + t + ' (' + c + ')';
                }
              </script>
            </body>
            </html>
            """;

    @Test
    void compilesAndExecutesBrandNewNonSauceDemoWebAppAcrossAllEngines(@TempDir Path tempRoot) throws Exception {
        HttpServer demo = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        demo.createContext("/", ex -> {
            byte[] body = FLIGHT_APP_HTML.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "text/html; charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        demo.createContext("/api/flights", ex -> {
            byte[] body = "{\"route\":\"London-Paris\",\"available\":true}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json; charset=UTF-8");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        demo.start();

        try {
            String baseUrl = "http://127.0.0.1:" + demo.getAddress().getPort();
            String story = """
                    1. Search flights from London to Paris
                    * Given I open "%s/"
                    * When I enter "London" into "Departure City"
                    * And I enter "Paris" into "Destination City"
                    * And I select "Business" from "Cabin Class"
                    * And I click "Search Flights"
                    * Then I should see "Direct Flights: London -> Paris (Business)"

                    2. Flights availability API responds with routes
                    * When the API client sends a GET request to "/api/flights"
                    * Then the API should respond with HTTP 200 within 1000 ms
                    * And the response should contain "London-Paris"
                    """.formatted(baseUrl);

            WorkspaceScanner scanner = new WorkspaceScanner(tempRoot);
            WorkspaceSnapshot snapshot = scanner.scan(false, "local");
            GeminiAnalystClient client = new GeminiAnalystClient();
            StoryAnalysisResult analysis = client.analyzeStory(
                    new StoryAnalysisRequest(story, "flights", baseUrl, "FLT-101", "ready-for-qa", ""),
                    snapshot);

            assertFalse(analysis.featureContent().contains("SauceDemo"));
            assertTrue(analysis.featureContent().contains("Direct Flights: London -> Paris (Business)"));

            String runnable = TestAnalystApp.ensureAutopilotExecutable(
                    analysis.featureContent(), "@autopilot_flights");
            scanner.saveFeatureFile("flights", "skyline_flights.feature", runnable);

            CompilationResult pw = AutonomousFeatureCompiler.compileWorkspace(
                    tempRoot, "playwright-ts", "@autopilot_flights", false, baseUrl);
            assertEquals(2, pw.scenariosCompiled());
            String pwCode = Files.readString(pw.generatedFiles().get(0));
            assertTrue(pwCode.contains("smartFill(page, 'Departure City', 'London')"));
            assertTrue(pwCode.contains("smartSelect(page, 'Cabin Class', 'Business')"));
            assertTrue(pwCode.contains("smartClick(page, 'Search Flights')"));
            assertTrue(pwCode.contains("smartSee(page, 'Direct Flights: London -> Paris (Business)')"));
            assertTrue(pwCode.contains("request.get(BASE + '/api/flights')"));

            CompilationResult cy = AutonomousFeatureCompiler.compileWorkspace(
                    tempRoot, "cypress-js", "@autopilot_flights", false, baseUrl);
            assertEquals(2, cy.scenariosCompiled());
            String cyCode = Files.readString(cy.generatedFiles().get(0));
            assertTrue(cyCode.contains("smartFill('Departure City', 'London')"));
            assertTrue(cyCode.contains("smartSelect('Cabin Class', 'Business')"));
            assertTrue(cyCode.contains("smartClick('Search Flights')"));
            assertTrue(cyCode.contains("smartSee('Direct Flights: London -> Paris (Business)')"));

            CompilationResult py = AutonomousFeatureCompiler.compileWorkspace(
                    tempRoot, "pytest-playwright", "@autopilot_flights", false, baseUrl);
            assertEquals(2, py.scenariosCompiled());
            String pyCode = Files.readString(py.generatedFiles().get(0));
            assertTrue(pyCode.contains("_smart_fill(page, \"Departure City\", \"London\")"));
            assertTrue(pyCode.contains("_smart_select(page, \"Cabin Class\", \"Business\")"));
            assertTrue(pyCode.contains("_smart_click(page, \"Search Flights\")"));
            assertTrue(pyCode.contains("_smart_see(page, \"Direct Flights: London -> Paris (Business)\")"));

            CompilationResult karate = AutonomousFeatureCompiler.compileWorkspace(
                    tempRoot, "karate-api", "@autopilot_flights", false, baseUrl);
            assertTrue(karate.scenariosCompiled() >= 1);
            String karateFeature = Files.readString(karate.generatedFiles().get(0));
            assertTrue(karateFeature.contains("Given path '/api/flights'"));
            assertTrue(karateFeature.contains("match response contains 'London-Paris'"));

            List<String> logs = new ArrayList<>();
            ImportedReportSummary liveApi = KarateDslExecutor.executeFeatureFiles(
                    karate.generatedFiles(), tempRoot.resolve("target/karate-junit.xml"), logs::add);
            assertTrue(liveApi.passed() >= 1);
            assertEquals(0, liveApi.failed());
        } finally {
            demo.stop(0);
        }
    }

    @Test
    void autopilotApiEndpointSavesExecutableFeatureAndValidatesInput(@TempDir Path tempRoot) throws Exception {
        TestAnalystApp app = new TestAnalystApp(tempRoot);
        int port = app.start(0);
        try {
            HttpClient http = HttpClient.newHttpClient();

            HttpRequest bad = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/autopilot"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"targetUrl\":\"ftp://bad\",\"story\":\"hi\"}"))
                    .build();
            HttpResponse<String> badRes = http.send(bad, HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badRes.statusCode());

            String validJson = """
                    {
                      "targetUrl": "https://booking.example.com",
                      "story": "1. Open home\\n* Given I open \\"/\\"\\n* Then I should see \\"Welcome\\"",
                      "capability": "booking",
                      "engine": "playwright-ts",
                      "scanLivePage": false,
                      "autoRun": false
                    }
                    """;
            HttpRequest ok = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/autopilot"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(validJson))
                    .build();
            HttpResponse<String> okRes = http.send(ok, HttpResponse.BodyHandlers.ofString());
            assertEquals(200, okRes.statusCode());
            assertTrue(okRes.body().contains("\"engine\": \"playwright-ts\""));
            assertTrue(okRes.body().contains("@autopilot_"));
            assertTrue(okRes.body().contains("src/test/resources/features/booking/"));
        } finally {
            app.stop();
        }
    }

    @Test
    void reportingHubSyncsMetadataRtmStageTagsAndFailuresForPolyglotRuns(@TempDir Path tempRoot) throws Exception {
        WorkspaceScanner scanner = new WorkspaceScanner(tempRoot);
        scanner.saveFeatureFile("auth", "heroku_login.feature", """
                @ready-for-qa @story-auth-201
                Feature: Heroku Login
                  Scenario: AC1 - Valid user logs into the secure area
                    Given I open "https://the-internet.herokuapp.com/login"
                  Scenario: AC2 - Invalid password displays an authentication error
                    Given I open "https://the-internet.herokuapp.com/login"
                """);

        ImportedReportSummary cyFail = new ImportedReportSummary(
                "2026-12-23T20:30:00Z", "JUnit XML", "JavaScript • Cypress",
                2, 1, 1, 0, 50, 2.5, "1/2 passed",
                List.of(
                        new ImportedTestCase("Heroku Login",
                                "Heroku Login #1 AC1 - Valid user logs into the secure area",
                                "PASSED", 1.2, ""),
                        new ImportedTestCase("Heroku Login",
                                "test_02_ac2_invalid_password_displays_an_authent[firefox]",
                                "FAILED", 1.3, "AssertionError: expected error banner")
                )
        );
        UnifiedHtmlReportGenerator.publishPolyglotReport(
                tempRoot, "cypress-js", "JavaScript • Cypress", "https://the-internet.herokuapp.com", cyFail);

        WorkspaceSnapshot snap = scanner.scan(false, "local");
        TestRunSummary run = snap.latestRun();
        assertEquals("JavaScript • Cypress", run.engine());
        assertEquals("https://the-internet.herokuapp.com", run.targetUrl());
        assertFalse(run.executedAt().isBlank());
        assertEquals(1, run.passed());
        assertEquals(1, run.failed());

        RtmSnapshot rtm = TraceabilityService.buildMatrix(snap);
        assertEquals(1, rtm.verifiedPassed());
        assertEquals(1, rtm.failedOrBroken());

        List<FailureDiagnosis> diags = new FailureDebugger(tempRoot).inspectLatestFailures();
        assertEquals(1, diags.size());
        assertTrue(diags.get(0).errorMessage().contains("AssertionError"));

        String interactiveHtml = Files.readString(tempRoot.resolve("target/site/aegis-reports/index.html"));
        assertTrue(interactiveHtml.contains("AUTH-201-AC1"));
        assertTrue(interactiveHtml.contains("Cucumber / Gherkin Specification"));
        assertTrue(interactiveHtml.contains("printFullReport()"));
        assertTrue(interactiveHtml.contains("@media print"));

        String summaryHtml = Files.readString(tempRoot.resolve("target/site/aegis-reports/executive-summary.html"));
        assertTrue(summaryHtml.contains("AUTH-201-AC1"));
        assertTrue(summaryHtml.contains("Print / Save PDF"));

        // Verify Java BDD also publishes the exact same unified Aegis Interactive & Executive Report
        UnifiedHtmlReportGenerator.publishJavaBddReport(
                tempRoot, "https://www.saucedemo.com", run, List.of());
        String javaInteractive = Files.readString(tempRoot.resolve("target/site/aegis-reports/index.html"));
        assertTrue(javaInteractive.contains("Aegis QA Interactive Test Report"));
        assertTrue(javaInteractive.contains("Java • BDD"));
        assertTrue(javaInteractive.contains("printFullReport()"));
    }
}
