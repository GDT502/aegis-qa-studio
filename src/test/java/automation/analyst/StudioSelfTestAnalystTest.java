package automation.analyst;

import automation.analyst.StudioSelfTestAnalyst.SelfTestReport;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudioSelfTestAnalystTest {

    @Test
    void fullStudioSelfTestPassesWithZeroFailures() {
        Path root = Path.of("").toAbsolutePath().normalize();
        WorkspaceScanner scanner = new WorkspaceScanner(root);
        GeminiAnalystClient client = new GeminiAnalystClient();
        MultiAnalystOrchestrator orchestrator = new MultiAnalystOrchestrator(client);
        TestRunManager runManager = new TestRunManager(root);
        LocatorPatcher locatorPatcher = new LocatorPatcher(root);
        ImpactAnalyzer impactAnalyzer = new ImpactAnalyzer(root);
        PerformanceMonitorService perfMonitor = new PerformanceMonitorService(scanner, runManager);
        EnvironmentProfileStore envStore = new EnvironmentProfileStore(root);
        QaCopilotService copilot = new QaCopilotService(client);
        TestDataGraphService testDataGraph = new TestDataGraphService(root);
        QualityGateService qualityGates = new QualityGateService(root);

        StudioSelfTestAnalyst selfTest = new StudioSelfTestAnalyst(
                root,
                scanner,
                client,
                orchestrator,
                locatorPatcher,
                impactAnalyzer,
                perfMonitor,
                envStore,
                copilot,
                testDataGraph,
                qualityGates,
                runManager.historyStore()
        );

        SelfTestReport report = selfTest.runFullSelfTest();
        String failureDetails = report.checks().stream()
                .filter(c -> "FAIL".equals(c.status()))
                .map(c -> "[" + c.suite() + "] " + c.name() + " -> " + c.detail())
                .collect(Collectors.joining("\n"));

        assertTrue(report.totalChecks() >= 15, "Expected at least 15 self-test checks");
        assertEquals(0, report.failed(), "Studio Self-Test detected failures:\n" + failureDetails);
        assertFalse(report.checks().isEmpty());
        assertTrue(report.checks().stream().anyMatch(c -> "PASS".equals(c.status())));
    }
}
