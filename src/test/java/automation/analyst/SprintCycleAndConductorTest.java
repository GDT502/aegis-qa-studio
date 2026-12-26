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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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

        String certHtml = conductor.buildReleaseCertificateHtml(brief, ws, sprint, hi, "2701.3");
        assertTrue(certHtml.contains("Release Quality Certificate"));
        assertTrue(certHtml.contains("v2701.3"));
        assertTrue(certHtml.contains("Quality Gates"));
        assertTrue(certHtml.contains("Integrity Digest (SHA-256)"));
    }

    @Test
    void ownerAndTicketClosedLoopQuarantineAndGraduation(@TempDir Path tempDir) throws Exception {
        RunHistoryStore historyStore = new RunHistoryStore(tempDir);
        ConductorService conductor = new ConductorService(tempDir);
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        SprintCycleStore sprintStore = new SprintCycleStore(tempDir);

        // Quarantine with inline Ticket ID & @owner inside reason
        historyStore.setQuarantined(
                "Checkout Flaky Probe", true, "JIRA-712 @alex intermittent gateway timeout", 7);
        RunHistoryStore.QuarantineRecord rec = historyStore.getQuarantineRecord("Checkout Flaky Probe");
        assertNotNull(rec);
        assertEquals("JIRA-712", rec.effectiveTicketId());
        assertEquals("@alex", rec.effectiveOwner());

        // Record 3 clean passes so it is eligible for graduation
        for (int i = 0; i < 3; i++) {
            historyStore.recordRun(RunHistoryStore.createEntry(
                    "firefox", "@all", 1, 1, 0, 0, 2, 1, 0, 0,
                    List.of(), Map.of("Checkout Flaky Probe", "SUCCESS")));
        }

        WorkspaceSnapshot ws = scanner.scan(false, "");
        HistoryInsights hi = historyStore.computeInsights();
        SprintCycleSnapshot sprint = sprintStore.buildSnapshot(scanner, ws.latestRun(), hi);

        // Advisor mode should surface [JIRA-712 · @alex] on the graduation alert
        ConductorBriefing advisor = conductor.evaluateBriefing(ws, sprint, hi, historyStore, 0);
        assertTrue(advisor.alerts().stream().anyMatch(
                a -> a.title().contains("JIRA-712") && a.title().contains("@alex")));

        // Run Conductor Sweep -> should graduate scenario & return closed-loop ticket ready to close
        ConductorService.ConductorSweepResult sweep = conductor.runConductorSweep(
                ws, sprint, hi, historyStore, 0, null, null, null);
        assertEquals(1, sweep.graduatedCount());
        assertTrue(sweep.closedLoopTickets().stream().anyMatch(t -> t.contains("JIRA-712")));
        assertNull(historyStore.getQuarantineRecord("Checkout Flaky Probe"));
        assertTrue(conductor.loadConfig().activityLog().stream()
                .anyMatch(line -> line.contains("Closed-loop ready: Ticket JIRA-712")));
    }

    @Test
    void qualityGateDriftGitImpactSweepAndPolicyRoundTrip(@TempDir Path tempDir) throws Exception {
        ConductorService conductor = new ConductorService(tempDir);
        WorkspaceScanner scanner = new WorkspaceScanner(tempDir);
        SprintCycleStore sprintStore = new SprintCycleStore(tempDir);
        RunHistoryStore historyStore = new RunHistoryStore(tempDir);

        WorkspaceSnapshot ws = scanner.scan(false, "");
        HistoryInsights hi = historyStore.computeInsights();
        SprintCycleSnapshot sprint = sprintStore.buildSnapshot(scanner, ws.latestRun(), hi);

        QualityGateService.QualitySnapshot driftQuality = new QualityGateService.QualitySnapshot(
                List.of(new QualityGateService.A11yPageReport(
                        Instant.now().toString(), "Checkout", "https://example.test/checkout",
                        2, 1, List.of())),
                List.of(new QualityGateService.VisualPageReport(
                        Instant.now().toString(), "checkout", "DRIFT",
                        4.2, 1.0, "/diff.png", "Pixel diff exceeded"))
        );
        ImpactAnalyzer.ImpactAnalysisResult impact = new ImpactAnalyzer.ImpactAnalysisResult(
                "Local Git Diff",
                List.of("src/main/CheckoutService.java"),
                List.of(new ImpactAnalyzer.ImpactedFeature(
                        "features/checkout.feature", "Checkout Flow", "Checkout",
                        List.of("@checkout"), 4, 95, "Matched keyword checkout")),
                "@checkout",
                4,
                12,
                67,
                "4/12 scenarios impacted"
        );

        ConductorBriefing brief = conductor.evaluateBriefing(
                ws, sprint, hi, historyStore, 0, null, driftQuality, impact);
        assertEquals(2, brief.qualityDrift().wcagCriticalCount());
        assertEquals(1, brief.qualityDrift().visualDriftCount());
        assertEquals(4, brief.impactHint().impactedScenariosCount());
        assertTrue(brief.alerts().stream().anyMatch(a -> "quality-wcag-drift".equals(a.id())));
        assertTrue(brief.alerts().stream().anyMatch(a -> "quality-visual-drift".equals(a.id())));
        assertTrue(brief.alerts().stream().anyMatch(
                a -> "git-impact-slice".equals(a.id()) && "run-impacted".equals(a.actionType())));

        String cert = conductor.buildReleaseCertificateHtml(brief, ws, sprint, hi, "2701.3");
        assertTrue(cert.contains("2 WCAG critical"));
        assertTrue(cert.contains("1 visual drift"));
        assertTrue(cert.contains("GO WITH CAUTION"));

        // Export -> modify -> Import Policy round-trip
        ConductorService.ConductorPolicySnapshot exported = conductor.exportPolicy();
        assertEquals(ConductorService.MODE_ADVISOR, exported.mode());
        ConductorService.ConductorPolicySnapshot updatedPolicy = new ConductorService.ConductorPolicySnapshot(
                ConductorService.MODE_COPILOT, 4, 3, true, 85, 35, true, "08:30");
        conductor.importPolicy(updatedPolicy);
        ConductorService.ConductorPolicySnapshot reExported = conductor.exportPolicy();
        assertEquals(ConductorService.MODE_COPILOT, reExported.mode());
        assertEquals(4, reExported.graduationPassStreak());
        assertEquals(85, reExported.autoHealConfidencePercent());
        assertEquals(35, reExported.blastRadiusThresholdPercent());
        assertEquals("08:30", reExported.morningBriefTime());
    }
}
