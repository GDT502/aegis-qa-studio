package automation.analyst;

import automation.analyst.PolyglotTestRunnerService.PolyglotEngineInfo;
import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PolyglotRunnerTest {

    @Test
    void inspectsAllFourPolyglotEnginesAndStarterSpecs() {
        PolyglotTestRunnerService runner = new PolyglotTestRunnerService(Path.of(""));
        List<PolyglotEngineInfo> engines = runner.inspectEngines();

        assertEquals(4, engines.size());
        for (PolyglotEngineInfo info : engines) {
            assertTrue(!info.specFiles().isEmpty(), "Missing starter spec for " + info.id());
        }
        assertTrue(engines.stream().anyMatch(e -> "karate-api".equals(e.id()) && e.runtimeReady()));

        var prereqs = runner.inspectPrerequisites();
        assertEquals(5, prereqs.size());
        assertTrue(prereqs.stream().anyMatch(p -> "Java".equals(p.tool()) && p.installed()));
        assertTrue(Files.isExecutable(Path.of("setup-all-engines.sh")));
    }

    @Test
    void savesSpecFilesForAllFourFrameworks(@TempDir Path tempDir) throws Exception {
        PolyglotTestRunnerService runner = new PolyglotTestRunnerService(tempDir);

        Path pw = runner.saveSpecFile("playwright-ts", "checkout", "test('ok', () => {});");
        assertEquals("playwright-tests/checkout.spec.ts", pw.toString().replace('\\', '/'));

        Path cy = runner.saveSpecFile("cypress-js", "checkout", "describe('ok', () => {});");
        assertEquals("cypress/e2e/checkout.cy.js", cy.toString().replace('\\', '/'));

        Path py = runner.saveSpecFile("pytest-playwright", "checkout", "def test_ok(): pass");
        assertEquals("pytest-tests/test_checkout.py", py.toString().replace('\\', '/'));

        Path karate = runner.saveSpecFile("karate-api", "orders", "Feature: Orders");
        assertEquals("src/test/resources/karate/orders_api.feature", karate.toString().replace('\\', '/'));
    }

    @Test
    void karateDslExecutorRunsLiveFeatureAndEmitsJunitXml(@TempDir Path tempDir) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/health", ex -> {
            byte[] body = "{\"status\":\"UP\",\"service\":\"aegis\"}".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().set("Content-Type", "application/json");
            ex.sendResponseHeaders(200, body.length);
            try (OutputStream out = ex.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();
        int port = server.getAddress().getPort();

        try {
            Path feature = tempDir.resolve("health_api.feature");
            Files.writeString(feature, """
                    Feature: Local Loopback API Health
                      Background:
                        * url 'http://127.0.0.1:%d'
                        * header Accept = 'application/json'

                      Scenario: Health endpoint returns UP
                        Given path '/health'
                        When method GET
                        Then status 200
                        And assert responseTime < 2000
                        And match response contains 'aegis'
                    """.formatted(port), StandardCharsets.UTF_8);

            Path junitXml = tempDir.resolve("karate-junit.xml");
            List<String> logs = new ArrayList<>();
            ImportedReportSummary result = KarateDslExecutor.executeFeatureFiles(
                    List.of(feature), junitXml, logs::add);

            assertEquals(1, result.total());
            assertEquals(1, result.passed());
            assertEquals(0, result.failed());
            assertTrue(Files.isRegularFile(junitXml));
            assertTrue(!logs.isEmpty());

            ImportedReportSummary reparsed = UniversalReportImporter.parseJunitXml(
                    Files.readString(junitXml, StandardCharsets.UTF_8), "karate-junit.xml");
            assertEquals(1, reparsed.passed());

            var unified = UnifiedHtmlReportGenerator.publishPolyglotReport(
                    tempDir, "karate-api", "Karate DSL • API", "http://127.0.0.1:" + port, reparsed);
            assertEquals(1, unified.passed());
            assertTrue(Files.isRegularFile(tempDir.resolve("target/site/aegis-reports/index.html")));
            assertTrue(Files.isRegularFile(tempDir.resolve("target/site/aegis-reports/executive-summary.html")));

            var scanned = new WorkspaceScanner(tempDir).scanTestOutcomes();
            assertEquals(1, scanned.total());
            assertEquals(1, scanned.passed());
            assertTrue(scanned.interactiveReportAvailable());
            assertTrue(scanned.singlePageReportAvailable());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void autonomousFeatureCompilerSynthesizesAllFourEnginesFromFeatures(@TempDir Path tempDir) throws Exception {
        Path uiFeat = tempDir.resolve("src/test/resources/features/shopping/checkout.feature");
        Path apiFeat = tempDir.resolve("src/test/resources/features/api/health.feature");
        Files.createDirectories(uiFeat.getParent());
        Files.createDirectories(apiFeat.getParent());
        Files.writeString(uiFeat, """
                Feature: Storefront Checkout
                  @smoke
                  Scenario: Standard user logs in and checks out
                    Given Sarah is on the SauceDemo login page
                    When Sarah attempts to log in with username "standard_user" and password "secret_sauce"
                    Then Sarah should see the inventory page

                  @regression
                  Scenario: Locked out user sees error message
                    Given Sarah is on the SauceDemo login page
                    When Sarah attempts to log in with username "locked_out_user" and password "secret_sauce"
                    Then Sarah should see the login error "locked out"
                """, StandardCharsets.UTF_8);
        Files.writeString(apiFeat, """
                @api
                Feature: Storefront API Health
                  Scenario: Storefront homepage responds 200
                    When the API client sends a GET request to "https://www.saucedemo.com"
                    Then the API should respond with HTTP 200 within 5000 ms
                """, StandardCharsets.UTF_8);

        var pw = AutonomousFeatureCompiler.compileWorkspace(
                tempDir, "playwright-ts", "", false, "https://www.saucedemo.com");
        var cy = AutonomousFeatureCompiler.compileWorkspace(
                tempDir, "cypress-js", "", false, "https://www.saucedemo.com");
        var py = AutonomousFeatureCompiler.compileWorkspace(
                tempDir, "pytest-playwright", "", false, "https://www.saucedemo.com");
        var ka = AutonomousFeatureCompiler.compileWorkspace(
                tempDir, "karate-api", "", false, "https://www.saucedemo.com");

        assertTrue(pw.scenariosCompiled() >= 3);
        assertEquals(pw.scenariosCompiled(), cy.scenariosCompiled());
        assertEquals(pw.scenariosCompiled(), py.scenariosCompiled());
        assertTrue(ka.scenariosCompiled() >= 1);

        // Verify generated Python compiles cleanly with zero syntax errors
        Path pySpec = py.generatedFiles().get(0);
        Path venvPy = Path.of(".venv/bin/python").toAbsolutePath();
        String pythonBin = Files.isExecutable(venvPy) ? venvPy.toString() : "python3";
        Process pyCheck = new ProcessBuilder(pythonBin, "-m", "py_compile", pySpec.toString())
                .redirectErrorStream(true).start();
        String pyOut = new String(pyCheck.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, pyCheck.waitFor(), "Generated Pytest file has syntax error:\n" + pyOut);

        var smokeOnly = AutonomousFeatureCompiler.compileWorkspace(
                tempDir, "cypress-js", "@smoke", false, "https://www.saucedemo.com");
        assertTrue(smokeOnly.scenariosCompiled() >= 1 && smokeOnly.scenariosCompiled() < cy.scenariosCompiled());
    }
}
