package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.FailureDebugger.FailureDiagnosis;
import automation.analyst.FailureEvidenceStore.ConsoleEntry;
import automation.analyst.FailureEvidenceStore.NetworkFailure;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.ScenarioStability;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FailureEvidenceAndFlakyTriageTest {

    @Test
    void savesLoadsAndMatchesScenarioEvidenceAcrossNameVariants(@TempDir Path tempDir) throws IOException {
        FailureEvidenceStore store = new FailureEvidenceStore(tempDir);
        ScenarioEvidence saved = new ScenarioEvidence(
                "java-checkout-completes",
                "Checkout completes with valid card",
                "Checkout",
                "Java \u2022 BDD",
                "2026-12-24T09:00:00Z",
                "https://shop.example.com/checkout",
                "Checkout",
                "/reports/evidence/java-checkout-completes.png",
                List.of(new ConsoleEntry("ERROR", "TypeError: Cannot read properties of null", "app.js", "")),
                List.of(new NetworkFailure("POST", "https://shop.example.com/api/orders",
                        500, "Internal Server Error", 412L, "fetch", "")),
                "Payment service unavailable",
                ""
        );
        store.save(saved);

        List<ScenarioEvidence> loaded = store.loadAll();
        assertEquals(1, loaded.size());
        assertTrue(loaded.get(0).summary().contains("500 POST /api/orders"));
        assertTrue(loaded.get(0).summary().contains("1 JS/console error"));

        ScenarioEvidence matched = store.findForScenario("test_01_checkout_completes_with_valid_card");
        assertNotNull(matched);
        assertEquals("https://shop.example.com/checkout", matched.pageUrl());
    }

    @Test
    void classifiesBackend5xxAuth4xxAndFrontendJsErrorsFromEvidence() {
        ScenarioEvidence serverErr = new ScenarioEvidence(
                "ev-500", "Submit order", "Checkout", "Java \u2022 BDD", "",
                "https://app.example.com/checkout", "Checkout", "/reports/evidence/ev-500.png",
                List.of(),
                List.of(new NetworkFailure("POST", "https://app.example.com/api/checkout",
                        500, "Internal Server Error", 250L, "fetch", "")),
                "Order failed", ""
        );
        FailureDiagnosis diag500 = FailureDebugger.classifyFailure(
                "Submit order", "Checkout", "FAILURE",
                "NoSuchElementException: [data-test='complete-header'] not found",
                "Then shopper sees confirmation", "",
                List.of("When shopper clicks finish"),
                serverErr, "FLAKY", true
        );
        assertEquals("Backend / API Error (HTTP 500)", diag500.rootCauseCategory());
        assertEquals("High", diag500.severity());
        assertEquals("/reports/evidence/ev-500.png", diag500.screenshotUrl());
        assertTrue(diag500.quarantined());
        assertTrue(diag500.jiraMarkdownTicket().contains("### Failed Network Requests"));
        assertTrue(diag500.jiraMarkdownTicket().contains("`500` | `POST`"));
        assertTrue(diag500.jiraMarkdownTicket().contains("FLAKY (Quarantined)"));

        ScenarioEvidence authErr = new ScenarioEvidence(
                "ev-401", "Load profile", "Account", "TypeScript \u2022 Playwright", "",
                "https://app.example.com/profile", "Profile", "",
                List.of(),
                List.of(new NetworkFailure("GET", "https://app.example.com/api/me",
                        401, "Unauthorized", 80L, "xhr", "")),
                "", ""
        );
        FailureDiagnosis diag401 = FailureDebugger.classifyFailure(
                "Load profile", "Account", "FAILURE", "Assertion failed",
                "Then profile loads", "", List.of(), authErr, "NEW_FAILURE", false
        );
        assertEquals("Auth / Session Failure (HTTP 401)", diag401.rootCauseCategory());

        ScenarioEvidence jsErr = new ScenarioEvidence(
                "ev-js", "Sort catalog", "Catalog", "Python \u2022 Pytest", "",
                "https://app.example.com/inventory", "Inventory", "",
                List.of(new ConsoleEntry("PAGEERROR", "ReferenceError: sortPrices is not defined", "main.js", "")),
                List.of(), "", ""
        );
        FailureDiagnosis diagJs = FailureDebugger.classifyFailure(
                "Sort catalog", "Catalog", "FAILURE", "Items not sorted",
                "When user sorts low-to-high", "", List.of(), jsErr, "NEW_FAILURE", false
        );
        assertEquals("Frontend JS Exception", diagJs.rootCauseCategory());
        assertTrue(diagJs.jiraMarkdownTicket().contains("### Browser Console Errors"));
        assertTrue(diagJs.jiraMarkdownTicket().contains("ReferenceError: sortPrices is not defined"));
    }

    @Test
    void computesFlipRateStabilityScoresClassificationsAndQuarantine(@TempDir Path tempDir) {
        RunHistoryStore store = new RunHistoryStore(tempDir);
        // Run 1..4:
        // - "Flaky Checkout": P -> F -> P -> F (3 flips -> FLAKY)
        // - "Recovered Login": F -> P -> P -> P (3 trailing passes -> RECOVERED)
        // - "Broken Coupon": F -> F -> F -> F (CHRONIC_FAIL)
        // - "Solid Cart": P -> P -> P -> P (STABLE)
        store.recordRun(RunHistoryStore.createEntry("firefox", "", 4, 2, 2, 0, 10L, 1, 0, 0,
                List.of("Recovered Login", "Broken Coupon"),
                Map.of("Flaky Checkout", "SUCCESS", "Recovered Login", "FAILURE",
                        "Broken Coupon", "FAILURE", "Solid Cart", "SUCCESS")));
        store.recordRun(RunHistoryStore.createEntry("firefox", "", 4, 2, 2, 0, 10L, 1, 0, 0,
                List.of("Flaky Checkout", "Broken Coupon"),
                Map.of("Flaky Checkout", "FAILURE", "Recovered Login", "SUCCESS",
                        "Broken Coupon", "FAILURE", "Solid Cart", "SUCCESS")));
        store.recordRun(RunHistoryStore.createEntry("firefox", "", 4, 3, 1, 0, 10L, 1, 0, 0,
                List.of("Broken Coupon"),
                Map.of("Flaky Checkout", "SUCCESS", "Recovered Login", "SUCCESS",
                        "Broken Coupon", "FAILURE", "Solid Cart", "SUCCESS")));
        store.recordRun(RunHistoryStore.createEntry("firefox", "", 4, 2, 2, 0, 10L, 1, 0, 0,
                List.of("Flaky Checkout", "Broken Coupon"),
                Map.of("Flaky Checkout", "FAILURE", "Recovered Login", "SUCCESS",
                        "Broken Coupon", "FAILURE", "Solid Cart", "SUCCESS")));

        HistoryInsights insights = store.computeInsights();
        assertEquals(1, insights.flakyCount());
        assertEquals(1, insights.chronicFailureCount());
        assertEquals(50.0, insights.suiteStabilityScore());
        assertEquals(4, insights.scenarioStability().size());

        ScenarioStability flaky = insights.scenarioStability().stream()
                .filter(s -> s.scenarioName().equals("Flaky Checkout")).findFirst().orElseThrow();
        assertEquals("FLAKY", flaky.classification());
        assertEquals(3, flaky.flipCount());
        assertTrue(flaky.flakinessScore() >= 90);
        assertEquals(List.of("SUCCESS", "FAILURE", "SUCCESS", "FAILURE"), flaky.recentTrend());

        ScenarioStability recovered = insights.scenarioStability().stream()
                .filter(s -> s.scenarioName().equals("Recovered Login")).findFirst().orElseThrow();
        assertEquals("RECOVERED", recovered.classification());

        ScenarioStability chronic = insights.scenarioStability().stream()
                .filter(s -> s.scenarioName().equals("Broken Coupon")).findFirst().orElseThrow();
        assertEquals("CHRONIC_FAIL", chronic.classification());

        HistoryInsights afterQ = store.setQuarantined("Flaky Checkout", true, "Investigating race condition");
        assertEquals(1, afterQ.quarantinedCount());
        ScenarioStability qEntry = afterQ.scenarioStability().stream()
                .filter(s -> s.scenarioName().equals("Flaky Checkout")).findFirst().orElseThrow();
        assertTrue(qEntry.quarantined());
        assertEquals("Investigating race condition", qEntry.quarantineReason());

        HistoryInsights afterRelease = store.setQuarantined("Flaky Checkout", false, "");
        assertEquals(0, afterRelease.quarantinedCount());
        assertFalse(afterRelease.scenarioStability().stream()
                .filter(s -> s.scenarioName().equals("Flaky Checkout")).findFirst().orElseThrow().quarantined());
    }

    @Test
    void embedsFailureEvidenceInInteractiveHtmlReport(@TempDir Path tempDir) throws IOException {
        FailureEvidenceStore store = new FailureEvidenceStore(tempDir);
        store.save(new ScenarioEvidence(
                "java-checkout-fails",
                "Checkout fails on 500",
                "Checkout",
                "Java \u2022 BDD",
                "2026-12-24T09:15:00Z",
                "https://shop.example.com/checkout",
                "Checkout",
                "/reports/evidence/java-checkout-fails.png",
                List.of(new ConsoleEntry("ERROR", "Checkout API crashed", "checkout.js", "")),
                List.of(new NetworkFailure("POST", "https://shop.example.com/api/pay",
                        500, "Server Error", 320L, "fetch", "")),
                "Payment gateway error",
                ""
        ));

        TestRunSummary summary = new TestRunSummary(
                1, 0, 1, 0, 0, true, true,
                List.of(new OutcomeSummary(
                        "Checkout fails on 500", "Checkout", "FAILURE", 1200L,
                        "Expected thank you header", List.of("@checkout"), 1)),
                "Java \u2022 BDD", "https://shop.example.com", "2026-12-24T09:15:00Z"
        );
        UnifiedHtmlReportGenerator.publishJavaBddReport(
                tempDir, "https://shop.example.com", summary, List.of());

        String html = Files.readString(
                tempDir.resolve("target/site/aegis-reports/index.html"), StandardCharsets.UTF_8);
        assertTrue(html.contains("Captured Failure Evidence"));
        assertTrue(html.contains("https://shop.example.com/api/pay"));
        assertTrue(html.contains("Checkout API crashed"));
        assertTrue(html.contains("Payment gateway error"));
    }

    @Test
    void servesEvidenceFlakyQuarantineAndVersionEndpointsLive(@TempDir Path tempDir) throws Exception {
        FailureEvidenceStore evStore = new FailureEvidenceStore(tempDir);
        evStore.save(new ScenarioEvidence(
                "live-ev", "Live Checkout Failure", "Checkout", "Java \u2022 BDD",
                "2026-12-24T09:30:00Z", "https://demo.local/checkout", "Checkout", "",
                List.of(new ConsoleEntry("ERROR", "Boom", "app.js", "")),
                List.of(), "Banner error", ""
        ));

        TestAnalystApp app = new TestAnalystApp(tempDir);
        int port = app.start(0);
        try {
            HttpClient client = HttpClient.newHttpClient();

            HttpResponse<String> evResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/evidence")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, evResp.statusCode());
            assertTrue(evResp.body().contains("Live Checkout Failure"));

            HttpResponse<String> qResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/triage/quarantine"))
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(
                                    "{\"scenarioName\":\"Live Checkout Failure\",\"quarantined\":true,"
                                            + "\"reason\":\"Known race\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, qResp.statusCode());
            assertTrue(qResp.body().replace(" ", "").contains("\"quarantined\":true"));

            HttpResponse<String> flakyResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/triage/flaky")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, flakyResp.statusCode());
            assertTrue(flakyResp.body().contains("Known race"));

            HttpResponse<String> aboutResp = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/about")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, aboutResp.statusCode());
            assertTrue(aboutResp.body().contains(AppInfo.VERSION));

            HttpResponse<String> err500 = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                            + "/api/playground/orders?fault=api500"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(500, err500.statusCode());

            HttpResponse<String> err401 = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                            + "/api/playground/orders?fault=auth401"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, err401.statusCode());

            HttpResponse<String> flaky1 = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                            + "/api/playground/orders?fault=flaky&case=test1"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> flaky2 = client.send(
                    HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                            + "/api/playground/orders?fault=flaky&case=test1"))
                            .POST(HttpRequest.BodyPublishers.ofString("{}")).build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(503, flaky1.statusCode());
            assertEquals(201, flaky2.statusCode());
        } finally {
            app.stop();
        }
    }

    @Test
    void validatesShowcase36CaseXlsxImportWorkbook() throws IOException {
        Path xlsx = Path.of("sample-backlogs/aegis_v1226_2_showcase_36_cases.xlsx");
        assertTrue(Files.isRegularFile(xlsx), "Showcase .xlsx workbook should exist");
        String b64 = Base64.getEncoder().encodeToString(Files.readAllBytes(xlsx));

        StoryImportValidationService.ImportValidationReport report =
                StoryImportValidationService.parseAndValidateSpreadsheet(
                        xlsx.getFileName().toString(), b64, "");

        assertEquals("PASSED", report.overallStatus());
        assertEquals(36, report.totalRows());
        assertEquals(36, report.validCount());
        assertEquals(0, report.invalidCount());
        assertTrue(report.stories().stream().anyMatch(s -> s.storyId().startsWith("EVID-")));
        assertTrue(report.stories().stream().anyMatch(s -> s.storyId().startsWith("FLAKY-")));
        assertTrue(report.stories().stream().anyMatch(s -> s.storyId().startsWith("HEAL-")));
    }

    @Test
    void shrinksFailureListAndEvidenceOnTargetedRerunAndDismiss(@TempDir Path tempDir) throws IOException {
        FailureEvidenceStore evStore = new FailureEvidenceStore(tempDir);
        evStore.save(new ScenarioEvidence("ev-a", "Fail A", "Checkout", "Java", "", "http://x/a", "A", "",
                List.of(new ConsoleEntry("ERROR", "Err A", "a.js", "")), List.of(), "", ""));
        evStore.save(new ScenarioEvidence("ev-b", "Fail B", "Checkout", "Java", "", "http://x/b", "B", "",
                List.of(new ConsoleEntry("ERROR", "Err B", "b.js", "")), List.of(), "", ""));

        TestRunSummary initial = new TestRunSummary(
                3, 1, 2, 0, 0, true, true,
                List.of(
                        new OutcomeSummary("Pass 1", "Shop", "SUCCESS", 100L, "", List.of(), 1),
                        new OutcomeSummary("Fail A", "Checkout", "FAILURE", 200L, "HTTP 500", List.of(), 1),
                        new OutcomeSummary("Fail B", "Checkout", "FAILURE", 200L, "HTTP 401", List.of(), 1)
                ), "Java • BDD", "http://localhost:8080", "2026-12-24T10:00:00Z");

        // Targeted re-run of Fail A now passes -> shrinks 2 failures -> 1 failure, deletes Fail A evidence
        TestRunSummary rerunA = new TestRunSummary(
                1, 1, 0, 0, 0, true, true,
                List.of(new OutcomeSummary("Fail A", "Checkout", "SUCCESS", 150L, "", List.of(), 1)),
                "Java • BDD", "http://localhost:8080", "2026-12-24T10:01:00Z");
        TestRunSummary afterA = TestRunManager.mergeTargetedOutcomes(initial, rerunA, evStore);
        assertEquals(3, afterA.total());
        assertEquals(2, afterA.passed());
        assertEquals(1, afterA.failed());
        assertEquals(1, evStore.loadAll().size());
        assertEquals("Fail B", evStore.loadAll().get(0).scenarioName());

        // Publish and dismiss the last remaining failure -> shrinks 1 -> 0
        UnifiedHtmlReportGenerator.publishJavaBddReport(tempDir, "http://localhost:8080", afterA, List.of());
        TestRunManager mgr = new TestRunManager(tempDir);
        assertTrue(mgr.dismissActiveFailure("Fail B"));
        assertTrue(new FailureDebugger(tempDir).inspectLatestFailures().isEmpty());
        assertTrue(evStore.loadAll().isEmpty());
    }

    @Test
    void breaksDownRtmAndAuditByTimeframeWindow() {
        Instant now = Instant.now();
        WorkspaceSnapshot snap = new WorkspaceSnapshot(
                false, "local",
                List.of(new FeatureSummary(
                        "shopping/checkout.feature", "shopping", "Checkout Flow",
                        List.of("@story:SHOP-101"), List.of("Complete checkout"), "")),
                List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );
        List<RunHistoryStore.RunHistoryEntry> runs = List.of(
                new RunHistoryStore.RunHistoryEntry(
                        "R1", now.minus(200, ChronoUnit.DAYS).toString(), "firefox", "",
                        1, 0, 1, 0, 5L, 1, 0, 0, List.of("Complete checkout"),
                        Map.of("Complete checkout", "FAILURE")),
                new RunHistoryStore.RunHistoryEntry(
                        "R2", now.minus(60, ChronoUnit.DAYS).toString(), "firefox", "",
                        1, 1, 0, 0, 5L, 1, 0, 0, List.of(),
                        Map.of("Complete checkout", "SUCCESS")),
                new RunHistoryStore.RunHistoryEntry(
                        "R3", now.minus(10, ChronoUnit.DAYS).toString(), "firefox", "",
                        1, 1, 0, 0, 5L, 1, 0, 0, List.of(),
                        Map.of("Complete checkout", "SUCCESS")),
                new RunHistoryStore.RunHistoryEntry(
                        "R4", now.toString(), "firefox", "",
                        1, 1, 0, 0, 5L, 1, 0, 0, List.of(),
                        Map.of("Complete checkout", "SUCCESS"))
        );

        TraceabilityService.RtmSnapshot today = TraceabilityService.buildMatrix(snap, runs, "today");
        assertEquals("today", today.timeframe());
        assertEquals(1, today.runsInPeriod());
        assertEquals(1, today.rows().get(0).runsInPeriod());
        assertEquals(100, today.rows().get(0).passRatePercent());
        assertEquals(6, today.timeframeBreakdown().size());

        TraceabilityService.RtmSnapshot month = TraceabilityService.buildMatrix(snap, runs, "month");
        assertEquals(2, month.runsInPeriod());
        assertEquals(100, month.rows().get(0).passRatePercent());

        TraceabilityService.RtmSnapshot threeMonths = TraceabilityService.buildMatrix(snap, runs, "3m");
        assertEquals(3, threeMonths.runsInPeriod());

        TraceabilityService.RtmSnapshot twelveMonths = TraceabilityService.buildMatrix(snap, runs, "12m");
        assertEquals(4, twelveMonths.runsInPeriod());
        assertEquals(75, twelveMonths.rows().get(0).passRatePercent());

        assertTrue(TraceabilityService.toCsv(month).contains("Last 30 Days"));
        assertTrue(TraceabilityService.toAuditHtml(threeMonths).contains("Last 3 Months"));
    }

    @Test
    void appTestModeBuildsValidXlsxAndCleansShadowWorkspaceSafely(@TempDir Path tempDir) throws Exception {
        byte[] xlsx = AppTestModeService.buildTestModeXlsxBytes("http://127.0.0.1:18080");
        StoryImportValidationService.ImportValidationReport report =
                StoryImportValidationService.parseAndValidateSpreadsheet(
                        "aegis_test_mode.xlsx", Base64.getEncoder().encodeToString(xlsx), "");
        assertEquals("PASSED", report.overallStatus());
        assertEquals(4, report.validCount());
        assertEquals(0, report.invalidCount());

        // Verify shadow workspace provisioning and safe symlink cleanup never touches real files
        Path realSentinel = tempDir.resolve("node_modules/sentinel.txt");
        Files.createDirectories(realSentinel.getParent());
        Files.writeString(realSentinel, "do-not-delete", StandardCharsets.UTF_8);

        AppTestModeService svc = new AppTestModeService(tempDir);
        Path shadow = svc.prepareShadowWorkspace();
        assertTrue(Files.isDirectory(shadow));
        assertTrue(Files.isSymbolicLink(shadow.resolve("node_modules")));
        AppTestModeService.deleteShadowWorkspaceSafely(shadow);
        assertFalse(Files.exists(shadow));
        assertTrue(Files.isRegularFile(realSentinel), "Real symlink target must remain untouched");
        assertEquals("IDLE", svc.status().verdict());
    }

    @Test
    void timeBoxedQuarantineGrantsConditionalGoUntil7DayExpiryBlocksAsNoGo(@TempDir Path tempDir) throws IOException {
        RunHistoryStore store = new RunHistoryStore(tempDir);
        store.recordRun(RunHistoryStore.createEntry(
                "firefox", "@stage:Shipped_Regression", 2, 1, 1, 0, 10L, 1, 0, 0,
                List.of("Intermittent Gateway Flake"),
                Map.of("Stable Login", "SUCCESS", "Intermittent Gateway Flake", "FAILURE")));

        TestRunSummary run = new TestRunSummary(
                2, 1, 1, 0, 0, true, true,
                List.of(
                        new OutcomeSummary("Stable Login", "Auth", "SUCCESS", 100L, ""),
                        new OutcomeSummary("Intermittent Gateway Flake", "Checkout", "FAILURE", 200L, "HTTP 503")
                ), "Java • BDD", "http://localhost:8080", Instant.now().toString());
        WorkspaceSnapshot snap = new WorkspaceSnapshot(
                false, "Local", List.of(), List.of(), List.of(), List.of(), run, List.of());

        // 1. Before quarantine -> hard NO-GO
        assertEquals("NO-GO", StakeholderExporter.generate(snap, store.computeInsights(), null).verdict());

        // 2. Active 7-day quarantine -> CONDITIONAL GO (does not block release, shows days remaining)
        HistoryInsights activeQ = store.setQuarantined("Intermittent Gateway Flake", true, "Investigating 503", 7);
        assertEquals(1, activeQ.quarantinedCount());
        assertEquals(0, activeQ.expiredQuarantineCount());
        assertEquals("CONDITIONAL GO", StakeholderExporter.generate(snap, activeQ, null).verdict());
        TeamNotificationService notifier = new TeamNotificationService(tempDir);
        assertEquals("CONDITIONAL GO",
                notifier.buildContext(snap, activeQ, null, List.of()).verdict());

        // 3. Simulate expired quarantine (>7 days old) -> reverts to hard NO-GO
        Path qFile = tempDir.resolve(".analyst-data/quarantine.json");
        String expiredJson = """
                {
                  "intermittent gateway flake": {
                    "scenarioName": "Intermittent Gateway Flake",
                    "reason": "Old unfixed flake",
                    "quarantinedAt": "2026-12-01T00:00:00Z",
                    "expiresAt": "2026-12-08T00:00:00Z"
                  }
                }
                """;
        Files.writeString(qFile, expiredJson, StandardCharsets.UTF_8);
        HistoryInsights expiredInsights = store.computeInsights();
        assertEquals(0, expiredInsights.quarantinedCount());
        assertEquals(1, expiredInsights.expiredQuarantineCount());
        assertEquals("NO-GO", StakeholderExporter.generate(snap, expiredInsights, null).verdict());
        assertEquals("NO-GO", notifier.buildContext(snap, expiredInsights, null, List.of()).verdict());
    }

    @Test
    void shippedFlakeGuardPromotesPassedOnRetryAndConfirmsDoubleFailure() {
        UniversalReportImporter.ImportedReportSummary initial = new UniversalReportImporter.ImportedReportSummary(
                Instant.now().toString(), "JUnit XML", "Java • BDD", 3, 1, 2, 0, 33, 3.0, "1/3",
                List.of(
                        new UniversalReportImporter.ImportedTestCase("Auth", "Stable Login", "PASSED", 1.0, ""),
                        new UniversalReportImporter.ImportedTestCase("Shop", "Flaky Gateway", "FAILED", 1.0, "503"),
                        new UniversalReportImporter.ImportedTestCase("Shop", "Real Bug", "FAILED", 1.0, "NPE")
                ));
        UniversalReportImporter.ImportedReportSummary retry = new UniversalReportImporter.ImportedReportSummary(
                Instant.now().toString(), "JUnit XML", "Java • BDD", 2, 1, 1, 0, 50, 2.0, "1/2",
                List.of(
                        new UniversalReportImporter.ImportedTestCase("Shop", "Flaky Gateway", "PASSED", 1.0, ""),
                        new UniversalReportImporter.ImportedTestCase("Shop", "Real Bug", "FAILED", 1.0, "NPE again")
                ));

        java.util.List<String> passedOnRetry = new java.util.ArrayList<>();
        UniversalReportImporter.ImportedReportSummary reconciled =
                TestRunManager.reconcileShippedRetryOutcomes(initial, retry, passedOnRetry);

        assertEquals(3, reconciled.total());
        assertEquals(2, reconciled.passed());
        assertEquals(1, reconciled.failed());
        assertEquals(List.of("Flaky Gateway"), passedOnRetry);
        assertTrue(reconciled.cases().stream()
                .anyMatch(c -> "Flaky Gateway".equals(c.name())
                        && "PASSED".equals(c.status())
                        && c.failureMessage().contains("FLAKY")));
        assertTrue(reconciled.cases().stream()
                .anyMatch(c -> "Real Bug".equals(c.name())
                        && "FAILED".equals(c.status())
                        && c.failureMessage().contains("Confirmed Regression")));
    }
}
