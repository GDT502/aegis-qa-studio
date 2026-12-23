package automation.analyst;

import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.ApiContractService.ContractValidationResult;
import automation.analyst.ExploratorySessionService.ConvertedArtifacts;
import automation.analyst.ExploratorySessionService.ExploratorySession;
import automation.analyst.ReleaseWallboardService.WallboardSnapshot;
import automation.analyst.SecurityAuditService.SecurityAuditReport;
import automation.analyst.StudioSelfTestAnalyst.SelfTestReport;
import automation.analyst.TestQualityAuditorService.TestQualityReport;
import automation.analyst.TraceabilityService.RtmSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class EnterpriseQaPlatformTest {

    @Test
    void buildsTraceabilityMatrixCsvAndAuditHtml() {
        WorkspaceScanner scanner = new WorkspaceScanner(Path.of(""));
        WorkspaceSnapshot ws = scanner.scan(false, "local");
        RtmSnapshot rtm = TraceabilityService.buildMatrix(ws);

        assertTrue(rtm.totalRequirements() >= 10);
        assertTrue(rtm.uniqueStories() >= 3);
        String csv = TraceabilityService.toCsv(rtm);
        assertTrue(csv.startsWith("Requirement_ID,Capability,Feature,Scenario"));
        String html = TraceabilityService.toAuditHtml(rtm);
        assertTrue(html.contains("Requirements Traceability Matrix (RTM)"));
        assertTrue(html.contains("<table>"));
    }

    @Test
    void testQualityAuditorEvaluatesFeaturesAndAssertions() {
        TestQualityAuditorService auditor = new TestQualityAuditorService(Path.of(""));
        TestQualityReport report = auditor.auditSuite();

        assertTrue(report.featuresAnalyzed() >= 4);
        assertTrue(report.stepFilesAnalyzed() >= 4);
        assertTrue(report.totalAssertionsFound() > 0);
        assertTrue(report.overallScore() >= 50);
        assertFalse(report.featureScores().isEmpty());
    }

    @Test
    void apiContractValidatorDetectsMatchesAndBreakingDrift() {
        ContractValidationResult ok = ApiContractService.validatePayload(
                "https://api.example/orders/1",
                200,
                200,
                "application/json",
                "application/json; charset=utf-8",
                12L,
                Map.of("orderId", "string", "total", "number", "items", "array"),
                "{\"orderId\":\"ORD-1\",\"total\":49.99,\"items\":[{\"id\":1}]}"
        );
        assertEquals("CONTRACT VALID", ok.verdict());
        assertEquals(0, ok.driftChecks());

        ContractValidationResult drift = ApiContractService.validatePayload(
                "https://api.example/orders/1",
                200,
                200,
                "application/json",
                "application/json",
                15L,
                Map.of("orderId", "string", "total", "number", "customer.zip", "string"),
                "{\"orderId\":123,\"total\":\"49.99\"}"
        );
        assertEquals("DRIFT DETECTED", drift.verdict());
        assertEquals(3, drift.driftChecks());
    }

    @Test
    void exploratorySessionLogsNotesAndConvertsToBddAndTickets(@TempDir Path tempDir) {
        ExploratorySessionService service = new ExploratorySessionService(tempDir);
        ExploratorySession s = service.startCharter("Checkout Stress", "Verify rapid edits", "Alex", 20);
        assertEquals("Checkout Stress", s.title());

        service.addNote("BUG", "Cart Badge", "Cart count flickers when removing last item quickly");
        service.addNote("UX", "Checkout Form", "Postal code placeholder could be clearer");
        assertEquals(2, service.currentSession().notes().size());

        ConvertedArtifacts out = service.convertToBddAndTickets();
        assertEquals(1, out.bugCount());
        assertEquals(2, out.scenarioCount());
        assertTrue(out.gherkinFeature().contains("@exploratory"));
        assertTrue(out.gherkinFeature().contains("Cart Badge"));
        assertTrue(out.bugTicketsMarkdown().contains("Ticket #1 [BUG] Cart Badge"));
    }

    @Test
    void releaseWallboardComputesDecisionAcrossAllSixGates() {
        Path root = Path.of("").toAbsolutePath().normalize();
        WorkspaceScanner scanner = new WorkspaceScanner(root);
        WorkspaceSnapshot ws = scanner.scan(false, "local");
        TestRunManager runManager = new TestRunManager(root);
        PerformanceMonitorService perf = new PerformanceMonitorService(scanner, runManager);
        SecurityAuditReport sec = SecurityAuditService.evaluateResponse(
                "https://www.saucedemo.com", 200, 15L, Map.of(
                        "strict-transport-security", List.of("max-age=31536000"),
                        "content-security-policy", List.of("default-src 'self'"),
                        "x-frame-options", List.of("DENY"),
                        "x-content-type-options", List.of("nosniff")
                ), "<html>ok</html>");
        TestQualityReport quality = new TestQualityAuditorService(root).auditSuite();
        RtmSnapshot rtm = TraceabilityService.buildMatrix(ws);
        SelfTestReport selfTest = new SelfTestReport(
                "now", 20L, 10, 10, 0, 0, "ALL GREEN", "All green", List.of());

        WallboardSnapshot wb = ReleaseWallboardService.build(
                ws,
                runManager.historyStore().computeInsights(),
                perf.snapshot(10),
                sec,
                quality,
                rtm,
                selfTest,
                new EnvironmentProfileStore(root).activeProfile()
        );
        assertEquals(6, wb.signals().size());
        assertTrue(wb.readinessScore() >= 0 && wb.readinessScore() <= 100);
        assertTrue(List.of("GO FOR RELEASE", "CONDITIONAL GO", "NO-GO").contains(wb.decision()));
    }
}
