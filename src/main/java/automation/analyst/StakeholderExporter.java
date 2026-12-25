package automation.analyst;

import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.QualityGateService.A11yPageReport;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.QualityGateService.VisualPageReport;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.RunHistoryEntry;

import java.time.Instant;
import java.util.List;

public final class StakeholderExporter {

    private StakeholderExporter() {
    }

    public record ExportSummary(
            String verdict,
            String slackText,
            String markdownReport) {
    }

    public static ExportSummary generate(
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality) {
        TestRunSummary run = snapshot.latestRun();
        int failures = run.failed() + run.broken();
        RunHistoryStore.GateFailureSplit gateSplit = RunHistoryStore.evaluateGateFailures(run, history);
        int healings = snapshot.healingEvents() == null ? 0 : snapshot.healingEvents().size();
        int a11yCritical = quality == null ? 0
                : quality.accessibilityReports().stream().mapToInt(A11yPageReport::criticalCount).sum();
        long visualDrifts = quality == null ? 0
                : quality.visualReports().stream()
                        .filter(v -> "VISUAL_DRIFT".equalsIgnoreCase(v.status())).count();

        String verdict;
        if (run.total() == 0) {
            verdict = "NOT RUN";
        } else if (gateSplit.blockingFailures() > 0 || a11yCritical > 0 || visualDrifts > 0) {
            verdict = "NO-GO";
        } else if (gateSplit.activeQuarantinedFailures() > 0 || healings > 0 || run.pending() > 0) {
            verdict = "CONDITIONAL GO";
        } else {
            verdict = "GO";
        }

        RunHistoryEntry lastEntry = history != null && !history.runs().isEmpty()
                ? history.runs().get(history.runs().size() - 1)
                : null;
        String analystLine = lastEntry == null
                ? "N/A"
                : lastEntry.analystsUsed() + " Analyst(s) (" + lastEntry.clonesSpawned()
                        + " runtime clone(s)) in " + lastEntry.durationSeconds() + "s";

        StringBuilder stageSummary = new StringBuilder();
        for (StageSummary st : snapshot.sprintStages()) {
            if (stageSummary.length() > 0) {
                stageSummary.append(" | ");
            }
            stageSummary.append(st.label()).append(": ").append(st.totalScenarios());
        }

        String engineInfo = (run.engine() == null || run.engine().isBlank()) ? "Java • BDD" : run.engine();
        String targetInfo = (run.targetUrl() == null || run.targetUrl().isBlank())
                ? "Active QA Target" : run.targetUrl();

        String slack = """
                *Aegis QA Sprint Release Update — Verdict: %s*
                • *Engine & Target:* %s (%s)
                • *Latest Run:* %d passed / %d total (%d failed, %d pending)
                • *Elastic Analysts:* %s
                • *Sprint Stages:* %s
                • *Self-Healing Alerts:* %d locator(s) healed
                • *Quality Gates:* WCAG Critical=%d | Visual Drift=%d
                • *Speed Benchmark:* %s
                """.formatted(
                verdict,
                engineInfo, targetInfo,
                run.passed(), run.total(), failures, run.pending(),
                analystLine,
                stageSummary.toString(),
                healings,
                a11yCritical,
                visualDrifts,
                history == null ? "N/A" : history.speedBenchmark().summary()
        ).trim();

        StringBuilder md = new StringBuilder();
        md.append("# Aegis QA Sprint Sign-Off Report\n\n");
        md.append("- **Generated:** ").append(Instant.now()).append("\n");
        md.append("- **Engine & Target:** ").append(engineInfo).append(" (`").append(targetInfo).append("`)\n");
        md.append("- **Release Verdict:** **").append(verdict).append("**\n");
        md.append("- **Latest Execution:** ").append(run.passed()).append(" passed / ")
                .append(run.total()).append(" total (").append(failures).append(" failed, ")
                .append(run.pending()).append(" pending)\n");
        md.append("- **Elastic Test Analysts:** ").append(analystLine).append("\n");
        md.append("- **Self-Healing Alerts:** ").append(healings).append("\n");
        md.append("- **Accessibility Gate:** ").append(a11yCritical).append(" critical violation(s)\n");
        md.append("- **Visual Regression Gate:** ").append(visualDrifts).append(" drift(s)\n\n");

        md.append("## Sprint Workflow Stages\n\n");
        md.append("| Stage | Tag | Scenarios | Passed | Failed | Pending |\n");
        md.append("| --- | --- | ---: | ---: | ---: | ---: |\n");
        for (StageSummary st : snapshot.sprintStages()) {
            md.append(String.format("| %s | `%s` | %d | %d | %d | %d |%n",
                    st.label(), st.tagName(), st.totalScenarios(),
                    st.latestPassed(), st.latestFailed(), st.latestPending()));
        }

        if (history != null && !history.flakyScenarios().isEmpty()) {
            md.append("\n## Flaky Test Radar\n");
            for (RunHistoryStore.FlakyScenario f : history.flakyScenarios()) {
                md.append(String.format("- **%s**: %d pass / %d fail (last: %s)%n",
                        f.scenarioName(), f.passes(), f.failures(), f.lastStatus()));
            }
        }

        List<A11yPageReport> a11y = quality == null ? List.of() : quality.accessibilityReports();
        if (!a11y.isEmpty()) {
            md.append("\n## WCAG Accessibility Audit\n");
            for (A11yPageReport p : a11y) {
                md.append(String.format("- **%s** (%s): %d critical, %d warnings%n",
                        p.pageName(), p.pageUrl(), p.criticalCount(), p.warningCount()));
            }
        }

        List<VisualPageReport> vis = quality == null ? List.of() : quality.visualReports();
        if (!vis.isEmpty()) {
            md.append("\n## Visual Regression Checks\n");
            for (VisualPageReport v : vis) {
                md.append(String.format("- **%s**: %s (%.2f%% diff / %.2f%% max)%n",
                        v.pageKey(), v.status(), v.diffPercent(), v.maxAllowedPercent()));
            }
        }

        return new ExportSummary(verdict, slack, md.toString());
    }
}
