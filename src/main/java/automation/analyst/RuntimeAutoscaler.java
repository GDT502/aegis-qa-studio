package automation.analyst;

import java.util.Optional;

public final class RuntimeAutoscaler {

    public static final int DEFAULT_SLA_SECONDS = 12;
    public static final int DEFAULT_MAX_ANALYSTS = 3;
    public static final int HARD_MAX_ANALYSTS = 4;
    public static final long CLONE_COOLDOWN_SECONDS = 6L;

    private RuntimeAutoscaler() {
    }

    public record RuntimeMetrics(
            long elapsedSeconds,
            long secondsSinceLastClone,
            int activeAnalysts,
            int maxAnalysts,
            int completedScenarios,
            int totalScenarios,
            int remainingQueueBatches,
            int slaSeconds,
            boolean simulateSurge) {
    }

    public record CloneTrigger(
            int newAnalystNumber,
            long estimatedRemainingSeconds,
            String reason) {
    }

    public static long estimateRemainingSeconds(
            long elapsedSeconds,
            int completedScenarios,
            int totalScenarios,
            int activeAnalysts) {
        int remainingScenarios = Math.max(0, totalScenarios - completedScenarios);
        if (remainingScenarios == 0) {
            return 0L;
        }
        int effectiveAnalysts = Math.max(1, activeAnalysts);
        if (completedScenarios <= 0) {
            // Conservative initial estimate: ~3 seconds per scenario divided across active analysts
            return Math.max(1L, Math.round((remainingScenarios * 3.0) / effectiveAnalysts));
        }
        double secondsPerScenario = Math.max(0.5, (double) elapsedSeconds / completedScenarios);
        return Math.max(1L, Math.round(secondsPerScenario * remainingScenarios));
    }

    public static Optional<CloneTrigger> evaluate(RuntimeMetrics metrics) {
        if (metrics == null) {
            return Optional.empty();
        }
        if (metrics.activeAnalysts() >= Math.min(metrics.maxAnalysts(), HARD_MAX_ANALYSTS)) {
            return Optional.empty();
        }
        if (metrics.remainingQueueBatches() <= 0) {
            return Optional.empty();
        }
        if (metrics.secondsSinceLastClone() < CLONE_COOLDOWN_SECONDS) {
            return Optional.empty();
        }

        int nextAnalyst = metrics.activeAnalysts() + 1;
        long eta = estimateRemainingSeconds(
                metrics.elapsedSeconds(),
                metrics.completedScenarios(),
                metrics.totalScenarios(),
                metrics.activeAnalysts()
        );

        if (metrics.simulateSurge() && metrics.elapsedSeconds() >= 2L) {
            return Optional.of(new CloneTrigger(
                    nextAnalyst,
                    eta,
                    "Simulated workload surge with " + metrics.remainingQueueBatches()
                            + " batch(es) queued -> cloning Analyst " + nextAnalyst + " at runtime!"
            ));
        }

        int sla = Math.max(5, metrics.slaSeconds());
        boolean pastSlaWithWorkLeft = metrics.elapsedSeconds() >= sla && metrics.remainingQueueBatches() >= 1;
        boolean etaExceedsSla = metrics.elapsedSeconds() >= Math.max(4, sla / 2)
                && eta > sla
                && metrics.remainingQueueBatches() >= 2;

        if (pastSlaWithWorkLeft) {
            return Optional.of(new CloneTrigger(
                    nextAnalyst,
                    eta,
                    "Run time (" + metrics.elapsedSeconds() + "s) reached " + sla
                            + "s SLA with " + metrics.remainingQueueBatches()
                            + " queued batch(es) left (ETA ~" + eta + "s) -> cloning Analyst " + nextAnalyst + "!"
            ));
        }

        if (etaExceedsSla) {
            return Optional.of(new CloneTrigger(
                    nextAnalyst,
                    eta,
                    "Predicted ETA (~" + eta + "s) exceeds " + sla + "s SLA with "
                            + metrics.remainingQueueBatches()
                            + " queued batch(es) left -> cloning Analyst " + nextAnalyst + "!"
            ));
        }

        return Optional.empty();
    }
}
