package automation.analyst;

import automation.analyst.FilmstripService.ScenarioFilmstrip;
import automation.analyst.ImpactAnalyzer.ImpactAnalysisResult;
import automation.analyst.RunScheduler.ScheduleEntry;
import automation.analyst.TestDataGenerator.EdgeCaseDataset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NextGenPlatformTest {

    @Test
    void mapsChangedFilesToImpactedFeatures(@TempDir Path tempDir) throws IOException {
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        scanner.saveFeatureFile("shopping", "purchase_products.feature", """
                @checkout @shopping
                Feature: Purchase products through checkout
                  Scenario: Complete checkout flow
                    Given Sarah is logged in as "a standard user"
                    When she proceeds to checkout
                    Then she should see the order confirmation "Thank you"
                """);
        scanner.saveFeatureFile("authentication", "login.feature", """
                @auth
                Feature: Login authentication
                  Scenario: Standard login
                    Given Colin is on the SauceDemo login page
                """);

        ImpactAnalyzer analyzer = new ImpactAnalyzer(tempDir);
        ImpactAnalysisResult res = analyzer.analyze("""
                +++ b/src/test/java/automation/ui/CheckoutPage.java
                """);

        assertEquals(1, res.changedFiles().size());
        assertFalse(res.impactedFeatures().isEmpty());
        assertTrue(res.impactedFeatures().stream()
                .anyMatch(f -> f.relativePath().contains("purchase_products.feature")));
        assertFalse(res.recommendedTagExpression().isBlank());
    }

    @Test
    void generatesSyntheticEdgeCaseDatasetsForAllProfiles() {
        EdgeCaseDataset auth = TestDataGenerator.generate("As a user I want password login validation", "auto");
        assertEquals("authentication", auth.profile());
        assertTrue(auth.gherkinOutlineSnippet().contains("Scenario Outline:"));
        assertTrue(auth.gherkinOutlineSnippet().contains("SQL injection"));

        EdgeCaseDataset checkout = TestDataGenerator.generate("As a shopper I want checkout order totals", "auto");
        assertEquals("checkout", checkout.profile());
        assertTrue(checkout.gherkinOutlineSnippet().contains("Renée-José"));

        EdgeCaseDataset api = TestDataGenerator.generate("Verify REST API microservice endpoints", "auto");
        assertEquals("api", api.profile());
        assertTrue(api.gherkinOutlineSnippet().contains("malformed-json"));
    }

    @Test
    void parsesAegisJsonIntoOrderedScreenshotFilmstrip(@TempDir Path tempDir) throws IOException {
        Path aegisDir = tempDir.resolve("target/site/aegis-reports");
        Files.createDirectories(aegisDir);
        Files.writeString(aegisDir.resolve("sample.json"), """
                {
                  "title": "Standard user logs in",
                  "result": "SUCCESS",
                  "duration": 1200,
                  "userStory": { "storyName": "Authentication" },
                  "testSteps": [
                    {
                      "description": "Given Colin is on login page",
                      "result": "SUCCESS",
                      "screenshots": [{ "screenshot": "shot1.png" }]
                    },
                    {
                      "description": "When he logs in",
                      "result": "SUCCESS",
                      "screenshots": [{ "screenshot": "shot2.png" }]
                    }
                  ]
                }
                """, StandardCharsets.UTF_8);

        FilmstripService service = new FilmstripService(tempDir);
        List<ScenarioFilmstrip> strips = service.scanFilmstrips();
        assertEquals(1, strips.size());
        assertEquals(2, strips.get(0).frames().size());
        assertEquals("/reports/shot1.png", strips.get(0).frames().get(0).imageUrl());
        assertEquals("/reports/shot2.png", strips.get(0).frames().get(1).imageUrl());
    }

    @Test
    void managesPersistentQaSchedules(@TempDir Path tempDir) {
        RunScheduler scheduler = new RunScheduler(tempDir, null);
        ScheduleEntry added = scheduler.addSchedule("Nightly Smoke", "@smoke", "mobile", 30, "");
        assertEquals(1, scheduler.list().size());
        assertTrue(added.enabled());
        assertEquals("mobile", added.viewport());

        ScheduleEntry toggled = scheduler.toggleSchedule(added.id());
        assertFalse(toggled.enabled());

        RunScheduler reloaded = new RunScheduler(tempDir, null);
        assertEquals(1, reloaded.list().size());
        assertFalse(reloaded.list().get(0).enabled());

        reloaded.deleteSchedule(added.id());
        assertTrue(reloaded.list().isEmpty());
        scheduler.stop();
        reloaded.stop();
    }

    @Test
    void computesPerformancePercentilesAndSystemSnapshot() {
        assertEquals(50L, PerformanceMonitorService.percentile(List.of(10L, 20L, 50L, 80L, 100L), 50));
        assertEquals(100L, PerformanceMonitorService.percentile(List.of(10L, 20L, 50L, 80L, 100L), 95));

        PerformanceMonitorService monitor = new PerformanceMonitorService(
                new WorkspaceScanner(Path.of("")), null);
        monitor.recordSample();
        PerformanceMonitorService.PerformanceSnapshot snap = monitor.snapshot(30);
        assertFalse(snap.timeSeries().isEmpty());
        assertTrue(snap.currentSystem().heapUsedMb() > 0);
        assertTrue(snap.currentSystem().liveThreads() > 0);
        monitor.stop();
    }

    @Test
    void persistsEnvironmentProfilesAndAnswersCopilotQueries(@TempDir Path tempDir) {
        EnvironmentProfileStore store = new EnvironmentProfileStore(tempDir);
        assertEquals("qa", store.activeProfile().id());

        store.saveProfile("custom", "Custom Staging", "https://staging.example.com", "@smoke", "Staging env");
        assertEquals("custom", store.activeProfile().id());
        assertEquals("https://staging.example.com", store.activeProfile().baseUrl());

        EnvironmentProfileStore reloaded = new EnvironmentProfileStore(tempDir);
        assertEquals("custom", reloaded.activeProfile().id());
        reloaded.deleteProfile("custom");
        assertEquals("qa", reloaded.activeProfile().id());

        QaCopilotService copilot = new QaCopilotService(null);
        AnalystModels.WorkspaceSnapshot ws = new WorkspaceScanner(Path.of(""))
                .scan(false, "gemini-flash-latest");
        QaCopilotService.CopilotReply reply = copilot.answer(
                "Are we ready to release this sprint?",
                ws, null, null, null, reloaded.activeProfile()
        );
        assertTrue(reply.answer().contains("Release Readiness Verdict"));
    }

    @Test
    void synthesizesNeo4jTestDataGraphWithUpstreamAndDownstreamLineage(@TempDir Path tempDir) throws IOException {
        Path feat = tempDir.resolve("src/test/resources/features/shopping/checkout.feature");
        Files.createDirectories(feat.getParent());
        Files.writeString(feat, """
                @story:SHOP-101 @checkout
                Feature: Checkout Flow
                  Scenario: Complete order with valid customer
                    Given Sarah is logged in as "a standard user"
                    When Sarah completes checkout
                    Then Sarah should see the order confirmation
                """, StandardCharsets.UTF_8);

        TestDataGraphService service = new TestDataGraphService(tempDir);
        TestDataGraphService.DataGraphResponse graph = service.generate("ecommerce", 3, true, "Sprint checkout");

        assertTrue(graph.nodes().stream().anyMatch(n -> "UPSTREAM".equals(n.tier())));
        assertTrue(graph.nodes().stream().anyMatch(n -> "DATA".equals(n.tier())));
        assertTrue(graph.nodes().stream().anyMatch(n -> "DOWNSTREAM".equals(n.tier())));
        assertTrue(graph.nodes().stream().anyMatch(n -> ":FuzzCustomer".equals(n.neoLabel())));
        assertTrue(graph.relationships().stream().anyMatch(r -> "PLACES_ORDER".equals(r.type())));
        assertTrue(graph.relationships().stream().anyMatch(r -> "FEEDS_SCENARIO".equals(r.type())));
        assertTrue(graph.gherkinExamples().contains("Examples:"));

        TestDataGraphService tempService = new TestDataGraphService(tempDir);
        Path saved = tempService.saveFixture("checkout_fixture.json", graph.jsonFixture());
        assertEquals("src/test/resources/testdata/checkout_fixture.json", saved.toString().replace('\\', '/'));
        assertTrue(Files.isRegularFile(tempDir.resolve(saved)));
        assertTrue(tempService.listSavedFixtures().contains("checkout_fixture.json"));

        automation.support.SyntheticTestDataLoader.CheckoutFixtureRecord loaded =
                automation.support.SyntheticTestDataLoader.loadCheckoutRecordFrom(tempDir.resolve(saved));
        assertTrue(loaded.fromSavedFixture());
        assertEquals(graph.datasetId(), loaded.datasetId());
        assertFalse(loaded.customer().firstName().isBlank());
        assertFalse(loaded.itemName().isBlank());
    }

    @Test
    void autoSynthesizesMultiDomainSyntheticDataForWorkspaceTests(@TempDir Path tempDir) throws IOException {
        TestDataGraphService service = new TestDataGraphService(tempDir);
        service.clearGraph();
        assertEquals("EMPTY", service.currentGraph().datasetId());
        assertEquals(0, service.currentGraph().nodeCount());

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        scanner.saveFeatureFile("authentication", "portal_login.feature", """
                @authentication @smoke
                Feature: Portal login verification
                  Scenario: Valid user signs in
                    Given Sarah opens "https://practicetestautomation.com/practice-test-login/"
                """);
        scanner.saveFeatureFile("api", "pokemon_api.feature", """
                @api
                Feature: Pokemon API health
                  Scenario: GET pikachu
                    When the API client sends a GET request to "https://pokeapi.co/api/v2/pokemon/pikachu"
                """);
        scanner.saveFeatureFile("shopping", "saucedemo_checkout.feature", """
                @shopping
                Feature: SauceDemo checkout confirmation
                  Scenario: Shopper completes checkout
                    Given Sarah is logged in as "a standard user"
                """);

        TestDataGraphService.DataGraphResponse graph = service.synthesizeForWorkspaceTests(
                "Runtime Execution (Java • BDD)", "https://www.saucedemo.com", "");

        assertEquals("multi-domain", graph.domain());
        assertFalse(service.isCleared());
        assertTrue(graph.nodeCount() >= 8);
        assertTrue(graph.nodes().stream().anyMatch(n -> ":Account".equals(n.neoLabel())));
        assertTrue(graph.nodes().stream().anyMatch(n -> ":ApiPayload".equals(n.neoLabel())));
        assertTrue(graph.nodes().stream().anyMatch(n -> ":Order".equals(n.neoLabel())));
        assertTrue(graph.nodes().stream().anyMatch(n -> ":Feature".equals(n.neoLabel())));
        assertTrue(graph.savedFixtures().contains("active_synthetic_dataset.json"));
        assertTrue(graph.savedFixtures().contains("ecommerce_fixture.json"));
        assertTrue(graph.savedFixtures().contains("authentication_fixture.json"));
        assertTrue(graph.savedFixtures().contains("api_fixture.json"));
    }
}
