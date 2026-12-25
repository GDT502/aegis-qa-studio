package automation.analyst;

import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.EnvironmentProfileStore.EnvironmentProfile;
import automation.analyst.PerformanceMonitorService.PerformanceSnapshot;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.SecurityAuditService.SecurityAuditReport;
import automation.analyst.StudioSelfTestAnalyst.SelfTestReport;
import automation.analyst.TestQualityAuditorService.TestQualityReport;
import automation.analyst.TraceabilityService.RtmSnapshot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class ReleaseWallboardService {

    private ReleaseWallboardService() {
    }

    public record GateSignal(
            String key,
            String title,
            String value,
            String status,
            String detail) {
    }

    public record WallboardSnapshot(
            String updatedAt,
            String environmentName,
            String environmentUrl,
            String decision,
            int readinessScore,
            String headline,
            List<GateSignal> signals) {
    }

    public static WallboardSnapshot build(
            WorkspaceSnapshot workspace,
            HistoryInsights history,
            PerformanceSnapshot perf,
            SecurityAuditReport security,
            TestQualityReport quality,
            RtmSnapshot rtm,
            SelfTestReport selfTest,
            EnvironmentProfile env) {
        List<GateSignal> signals = new ArrayList<>();
        int score = 100;
        boolean blocker = false;

        // 1. Functional Execution Gate (Quarantine-Aware: active 7d quarantine -> AMBER; expired/unquarantined -> RED)
        TestRunSummary run = workspace.latestRun();
        int failures = run.failed() + run.broken();
        RunHistoryStore.GateFailureSplit gateSplit = RunHistoryStore.evaluateGateFailures(run, history);
        int passPct = run.total() > 0 ? (int) Math.round((run.passed() * 100.0) / run.total()) : 0;
        if (gateSplit.blockingFailures() > 0) {
            blocker = true;
            score -= 35;
            String expNote = gateSplit.expiredQuarantinedFailures() > 0
                    ? " (" + gateSplit.expiredQuarantinedFailures() + " expired quarantine(s) blocking gate!)"
                    : "";
            signals.add(new GateSignal(
                    "functional", "Functional Pass Rate", passPct + "%", "RED",
                    gateSplit.blockingFailures() + " blocking failure(s) across "
                            + run.total() + " executed test(s)" + expNote + "."));
        } else if (gateSplit.activeQuarantinedFailures() > 0) {
            score -= 10;
            signals.add(new GateSignal(
                    "functional", "Functional Pass Rate", passPct + "%", "AMBER",
                    gateSplit.activeQuarantinedFailures()
                            + " failure(s) under active 7-day quarantine (time-boxed; expires automatically)."));
        } else if (run.total() == 0) {
            score -= 10;
            signals.add(new GateSignal(
                    "functional", "Functional Pass Rate", "IDLE", "AMBER",
                    "No test run executed yet — trigger a suite run to verify."));
        } else {
            signals.add(new GateSignal(
                    "functional", "Functional Pass Rate", passPct + "%", "GREEN",
                    run.passed() + "/" + run.total() + " passed (" + run.pending() + " pending In-Dev)."));
        }

        // 2. Requirements Traceability (RTM)
        String rtmStatus = rtm.failedOrBroken() > 0 ? "RED" : (rtm.coveragePercent() >= 60 ? "GREEN" : "AMBER");
        if ("AMBER".equals(rtmStatus)) {
            score -= 8;
        }
        signals.add(new GateSignal(
                "rtm", "Requirements Traceability", rtm.coveragePercent() + "%", rtmStatus,
                rtm.verifiedPassed() + " verified / " + rtm.totalRequirements()
                        + " total scenarios (" + rtm.uniqueStories() + " stories)."));

        // 3. Test Quality & Mutation Readiness
        String qualStatus = quality.overallScore() >= 80 ? "GREEN"
                : (quality.overallScore() >= 60 ? "AMBER" : "RED");
        if ("AMBER".equals(qualStatus)) {
            score -= 6;
        } else if ("RED".equals(qualStatus)) {
            score -= 15;
        }
        signals.add(new GateSignal(
                "quality", "Mutation Readiness", quality.grade() + " (" + quality.overallScore() + ")",
                qualStatus,
                quality.totalAssertionsFound() + " assertions across "
                        + quality.featuresAnalyzed() + " features."));

        // 4. OWASP Security Gate
        String secStatus;
        String secVal;
        String secDetail;
        if (security.findings() == null || security.findings().isEmpty()) {
            secStatus = "AMBER";
            secVal = "UNSCANNED";
            secDetail = "Run OWASP Security Scan in QA Labs to verify headers & cookies.";
            score -= 5;
        } else if (security.failed() > 0) {
            secStatus = "RED";
            secVal = security.grade() + " (" + security.score() + ")";
            secDetail = security.failed() + " high-risk security finding(s) require action.";
            score -= 20;
            blocker = true;
        } else {
            secStatus = security.score() >= 75 ? "GREEN" : "AMBER";
            secVal = security.grade() + " (" + security.score() + ")";
            secDetail = security.passed() + " passed, " + security.warnings() + " header warning(s).";
            if ("AMBER".equals(secStatus)) {
                score -= 6;
            }
        }
        signals.add(new GateSignal("security", "OWASP Security Grade", secVal, secStatus, secDetail));

        // 5. Performance & Self-Healing Resilience
        int healCount = workspace.healingEvents() == null ? 0 : workspace.healingEvents().size();
        int flakyCount = history.flakyScenarios() == null ? 0 : history.flakyScenarios().size();
        String resStatus = flakyCount > 0 ? "AMBER" : "GREEN";
        if (flakyCount > 0) {
            score -= 8;
        }
        signals.add(new GateSignal(
                "resilience", "Resilience & Telemetry",
                String.format("CPU %.0f%% | %d Heals", perf.currentSystem().cpuPercent(), healCount),
                resStatus,
                "Heap " + perf.currentSystem().heapUsedMb() + "/" + perf.currentSystem().heapMaxMb()
                        + " MB | " + flakyCount + " flaky scenario(s) on radar."));

        // 6. Studio Self-Test Analyst
        String stStatus = selfTest.failed() > 0 ? "RED" : "GREEN";
        if (selfTest.failed() > 0) {
            score -= 20;
            blocker = true;
        }
        signals.add(new GateSignal(
                "selftest", "Studio Self-Test",
                selfTest.passed() + "/" + selfTest.totalChecks() + " OK",
                stStatus,
                selfTest.overallVerdict() + " in " + selfTest.totalDurationMs() + " ms."));

        int finalScore = Math.max(0, Math.min(100, score));
        String decision = blocker || finalScore < 60
                ? "NO-GO" : (finalScore >= 82 ? "GO FOR RELEASE" : "CONDITIONAL GO");
        String headline = switch (decision) {
            case "GO FOR RELEASE" -> "All critical functional, security, and Studio self-test gates are green.";
            case "CONDITIONAL GO" -> "Zero blockers, but review amber warnings (security/RTM/idle run) before ship.";
            default -> "Release blocked — resolve RED quality or security gate failures before deployment.";
        };

        return new WallboardSnapshot(
                Instant.now().toString(),
                env.name(),
                env.baseUrl(),
                decision,
                finalScore,
                headline,
                signals
        );
    }
}
