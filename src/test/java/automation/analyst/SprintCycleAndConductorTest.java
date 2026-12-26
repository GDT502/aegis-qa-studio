package automation.analyst;

import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.ConductorService.ConductorBriefing;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.RunHistoryEntry;
import automation.analyst.SprintCycleStore.CycleActionResult;
import automation.analyst.SprintCycleStore.SprintCycleSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SprintCycleAndConductorTest {

    @Test
    void sprintCycleProgressesFromCycle1ToInSprintRegressionToShipped(@TempDir Path tempDir) throws Exception {
        Path featuresDir = tempDir.resolve("src/test/resources/features/shopping");
        Files.createDirectories(featuresDir);

        Path feat1 = featuresDir.resolve("feature_one.feature");
        Files.writeString(feat1, """
                @stage:Ready_in_QA @story:STORY-1
                Feature: Feature One Checkout
                  Scenario: Shopper completes Feature One
                    Given the shopper opens checkout
                """, StandardCharsets.UTF_8);

        Path feat2 = featuresDir.resolve("feature_two.feature");
        Files.writeString(feat2, """
                @stage:In_Dev_Backlog @pending @story:STORY-2
                Feature: Feature Two Promo
                  Scenario: Shopper applies Feature Two promo
                    Given the shopper opens promo
                """, StandardCharsets.UTF_8);

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        SprintCycleStore store = new SprintCycleStore(tempDir);
        RunHistoryStore historyStore = new RunHistoryStore(tempDir);

        TestRunSummary cycle1PassedRun = new TestRunSummary(
                1, 1, 0, 0, 0, false, false,
                List.of(new OutcomeSummary(
                        "Shopper completes Feature One",
                        "Feature One Checkout",
                        "SUCCESS",
                        1200L,
                        "",
                        List.of("@stage:Ready_in_QA")
                ))
        );

        HistoryInsights insights = historyStore.computeInsights();
        SprintCycleSnapshot snap1 = store.buildSnapshot(scanner, cycle1PassedRun, insights);
        assertEquals(1, snap1.state().sprintNumber());
        assertEquals(1, snap1.state().cycleNumber());
        assertEquals(1, snap1.currentCycleCount());
        assertEquals(1, snap1.inDevCount());
        assertEquals(0, snap1.inSprintRegressionCount());

        // Start Cycle 2: Feature 1 passes -> In-Sprint Regression; Feature 2 pulled from In Dev -> Cycle 2
        CycleActionResult nextCycle = store.startNextCycle(scanner, cycle1PassedRun, insights, true);
        assertEquals(2, nextCycle.snapshot().state().cycleNumber());
        assertEquals(1, nextCycle.snapshot().inSprintRegressionCount());
        assertEquals(1, nextCycle.snapshot().currentCycleCount());
        assertEquals(0, nextCycle.snapshot().inDevCount());

        String f1Updated = Files.readString(feat1, StandardCharsets.UTF_8);
        assertTrue(f1Updated.contains("@stage:In_Sprint_Regression"));
        assertFalse(f1Updated.contains("@stage:Ready_in_QA"));

        String f2Updated = Files.readString(feat2, StandardCharsets.UTF_8);
        assertTrue(f2Updated.contains("@stage:Ready_in_QA"));
        assertFalse(f2Updated.contains("@pending"));

        // Close Sprint 1 & Ship -> moves In-Sprint Regression to Production Shipped & opens Sprint 2 Cycle 1
        CycleActionResult closed = store.closeSprintAndShip(scanner, cycle1PassedRun, insights);
        assertEquals(2, closed.snapshot().state().sprintNumber());
        assertEquals(1, closed.snapshot().state().cycleNumber());
        assertEquals(0, closed.snapshot().inSprintRegressionCount());
        assertEquals(1, closed.snapshot().shippedRegressionCount());
        assertEquals(1, closed.snapshot().state().closedSprints().size());
        assertEquals("Sprint 1", closed.snapshot().state().closedSprints().get(0).sprintName());

        String f1Shipped = Files.readString(feat1, StandardCharsets.UTF_8);
        assertTrue(f1Shipped.contains("@stage:Shipped_Regression"));
        assertFalse(f1Shipped.contains("@stage:In_Sprint_Regression"));
    }

    @Test
    void conductorSurfacesAlertsAutoGraduatesInCopilotAndSnoozes(@TempDir Path tempDir) throws Exception {
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        SprintCycleStore sprintStore = new SprintCycleStore(tempDir);
        RunHistoryStore historyStore = new RunHistoryStore(tempDir);
        ConductorService conductor = new ConductorService(tempDir);

        // Record 3 clean passes for a quarantined scenario so it qualifies for graduation
        for (int i = 0; i < 3; i++) {
            historyStore.recordRun(new RunHistoryEntry(
                    "run-" + i,
                    Instant.now().toString(),
                    "firefox",
                    "@stage:Shipped_Regression",
                    1, 1, 0, 0, 1L, 1, 0, 0,
                    List.of(),
                    Map.of("Flaky Cart Recovery", "SUCCESS")
            ));
        }
        historyStore.setQuarantined("Flaky Cart Recovery", true, "Investigating race condition", 7);

        // In Advisor mode: Conductor flags graduation candidate without mutating quarantine
        WorkspaceSnapshot ws = scanner.scan(false, "");
        HistoryInsights hi = historyStore.computeInsights();
        SprintCycleSnapshot sprint = sprintStore.buildSnapshot(scanner, ws.latestRun(), hi);
        ConductorBriefing advisorBrief = conductor.evaluateBriefing(ws, sprint, hi, historyStore, 1);

        assertEquals(ConductorService.MODE_ADVISOR, advisorBrief.mode());
        assertTrue(advisorBrief.criticalCount() >= 1, "Active failure should raise CRITICAL alert");
        assertTrue(advisorBrief.alerts().stream().anyMatch(a -> a.id().startsWith("quarantine-graduate:")));

        // Snoozing an alert marks it snoozed
        conductor.snoozeAlert("triage-failures", 24);
        ConductorBriefing snoozedBrief = conductor.evaluateBriefing(ws, sprint, hi, historyStore, 1);
        assertTrue(snoozedBrief.snoozedCount() >= 1);

        // Switching to Co-Pilot mode auto-graduates the 3x-clean quarantined test
        conductor.updateConfig(ConductorService.MODE_COPILOT, 3, 2, true);
        ConductorBriefing copilotBrief = conductor.evaluateBriefing(ws, sprint, hi, historyStore, 0);
        assertEquals(ConductorService.MODE_COPILOT, copilotBrief.mode());
        assertFalse(historyStore.loadQuarantined().containsKey("Flaky Cart Recovery"),
                "Co-Pilot should auto-graduate scenario after 3 consecutive clean passes");
        assertTrue(conductor.buildDigestMarkdown(copilotBrief).contains("Aegis Conductor Brief"));
    }

    @Test
    void workspaceScannerClassifiesInSprintRegressionStage() {
        assertEquals("in_dev", WorkspaceScanner.classifyFeatureStage(List.of("@pending")));
        assertEquals("ready_in_qa", WorkspaceScanner.classifyFeatureStage(List.of("@stage:Ready_in_QA")));
        assertEquals("in_sprint_regression",
                WorkspaceScanner.classifyFeatureStage(List.of("@stage:In_Sprint_Regression")));
        assertEquals("self_healing", WorkspaceScanner.classifyFeatureStage(List.of("@self_healing")));
        assertEquals("shipped", WorkspaceScanner.classifyFeatureStage(List.of("@stage:Shipped_Regression")));
        assertEquals("shipped", WorkspaceScanner.classifyFeatureStage(List.of("@stage:Shipped_Regression",
                "@self_healing")));
    }

    @Test
    void bulkLocatorGroupingConfidenceAutoHealAndBlastRadiusBreaker(@TempDir Path tempDir) throws Exception {
        Path featuresDir = tempDir.resolve("src/test/resources/features/self_healing");
        Files.createDirectories(featuresDir);
        Path f1 = featuresDir.resolve("heal_a.feature");
        Path f2 = featuresDir.resolve("heal_b.feature");
        Files.writeString(f1, """
                @stage:Self_Healing_Demo
                Feature: Heal A
                  Scenario: Click legacy button A
                    When I click "Sign In" using locator "[data-test='legacy-bulk-v1']"
                """, StandardCharsets.UTF_8);
        Files.writeString(f2, """
                @stage:Self_Healing_Demo
                Feature: Heal B
                  Scenario: Click legacy button B
                    When I click "Sign In" using locator "[data-test='legacy-bulk-v1']"
                """, StandardCharsets.UTF_8);

        LocatorPatcher patcher = new LocatorPatcher(tempDir);
        ConductorService conductor = new ConductorService(tempDir);

        AnalystModels.HealingRecord rec1 = new AnalystModels.HealingRecord(
                Instant.now().toString(), "Sign In", "By.cssSelector: [data-test='legacy-bulk-v1']",
                "By.cssSelector: [data-test='sign-in']", "FALLBACK_LOCATOR", 0.94,
                "Matched by label", "http://localhost:8080/playground", false, "", 0);
        AnalystModels.HealingRecord rec2 = new AnalystModels.HealingRecord(
                Instant.now().toString(), "Sign In", "By.cssSelector: [data-test='legacy-bulk-v1']",
                "By.cssSelector: [data-test='sign-in']", "FALLBACK_LOCATOR", 0.92,
                "Matched by label", "http://localhost:8080/playground", false, "", 0);

        // 1. Blast-Radius Circuit Breaker: 3/4 failed (75% >= 30%) MUST trip and block auto-heal
        TestRunSummary outageRun = new TestRunSummary(4, 1, 3, 0, 0, false, false, List.of());
        WorkspaceSnapshot outageWs = new WorkspaceSnapshot(
                false, "Local", List.of(), List.of(), outageRun, List.of(rec1, rec2));
        ConductorService.BlastRadiusStatus tripped = conductor.evaluateBlastRadius(outageWs, 30);
        assertTrue(tripped.tripped());
        assertTrue(tripped.affectedPercent() >= 75);
        ConductorService.AutoHealSummary blocked = conductor.runConfidenceGatedAutoHeal(outageWs, patcher);
        assertTrue(blocked.blockedByBreaker());
        assertEquals(0, blocked.filesPatched());
        assertTrue(Files.readString(f1, StandardCharsets.UTF_8).contains("legacy-bulk-v1"));

        // 2. Healthy suite (10 scenarios, 2 heals = 20% < 30%) -> Bulk Auto-Heal patches BOTH files in 1 shot!
        TestRunSummary healthyRun = new TestRunSummary(10, 10, 0, 0, 0, false, false, List.of());
        WorkspaceSnapshot healthyWs = new WorkspaceSnapshot(
                false, "Local", List.of(), List.of(), healthyRun, List.of(rec1, rec2));
        List<LocatorPatcher.LocatorGroup> groups = patcher.groupBrokenLocators(List.of(rec1, rec2));
        assertEquals(1, groups.size());
        assertEquals(2, groups.get(0).totalOccurrences());
        assertEquals(2, groups.get(0).matchingFiles().size());

        ConductorService.AutoHealSummary healed = conductor.runConfidenceGatedAutoHeal(healthyWs, patcher);
        assertFalse(healed.blockedByBreaker());
        assertEquals(1, healed.groupsPatched());
        assertEquals(2, healed.filesPatched());
        assertTrue(Files.readString(f1, StandardCharsets.UTF_8).contains("[data-test='sign-in']"));
        assertTrue(Files.readString(f2, StandardCharsets.UTF_8).contains("[data-test='sign-in']"));
    }

    @Test
    void conductorDiagnosesRootCauseAndBuildsQualityCertificate(@TempDir Path tempDir) {
        ConductorService conductor = new ConductorService(tempDir);
        var diag500 = conductor.diagnoseFailure(
                "Checkout Payment", "Timeout waiting for confirmation",
                List.of("500 POST /api/orders"), List.of());
        assertEquals("BACKEND_5XX", diag500.category());

        var diagJs = conductor.diagnoseFailure(
                "Cart Total", "TypeError: Cannot read properties of undefined",
                List.of(), List.of("Uncaught TypeError"));
        assertEquals("FRONTEND_JS_CRASH", diagJs.category());

        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        SprintCycleStore sprintStore = new SprintCycleStore(tempDir);
        RunHistoryStore historyStore = new RunHistoryStore(tempDir);
        WorkspaceSnapshot ws = scanner.scan(false, "");
        HistoryInsights hi = historyStore.computeInsights();
        SprintCycleSnapshot sprint = sprintStore.buildSnapshot(scanner, ws.latestRun(), hi);
        ConductorBriefing brief = conductor.evaluateBriefing(ws, sprint, hi, historyStore, 0);

        String certHtml = conductor.buildReleaseCertificateHtml(brief, ws, sprint, hi, "2701.2");
        assertTrue(certHtml.contains("Release Quality Certificate"));
        assertTrue(certHtml.contains("v2701.2"));
        assertTrue(certHtml.contains("Integrity Digest (SHA-256)"));
    }
}
