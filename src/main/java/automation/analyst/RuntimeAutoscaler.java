package automation.analyst;

import java.lang.management.ManagementFactory;
import java.lang.management.OperatingSystemMXBean;
import java.util.Optional;

public final class RuntimeAutoscaler {

    public static final int DEFAULT_SLA_SECONDS = 12;
    public static final int DEFAULT_MAX_ANALYSTS = 3;
    public static final int HARD_MAX_ANALYSTS = 12;
    public static final int CLOUD_MAX_ANALYSTS = 12;
    public static final long CLONE_COOLDOWN_SECONDS = 6L;

    private RuntimeAutoscaler() {
    }

    public record HardwareCapacity(
            int cpuCores,
            long totalRamGb,
            int recommendedLocalMax,
            int maxLocalAnalysts,
            int maxCloudAnalysts,
            String summary) {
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

    /**
     * Detects host CPU cores and physical RAM to determine safe local parallel Analyst capacity.
     */
    public static HardwareCapacity detectHardwareCapacity() {
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        long totalRamGb = detectPhysicalRamGb();
        return calculateHardwareCapacity(cores, totalRamGb);
    }

    /**
     * Pure deterministic capacity formula:
     * - Leaves OS + Studio headroom (~1 CPU core & ~2 GB RAM)
     * - Allocates ~1.25 CPU cores & ~2.2 GB physical RAM per local full-stack browser Analyst
     * - Remote Cloud Grids run browsers off-machine and can safely scale up to 12 Analysts.
     */
    public static HardwareCapacity calculateHardwareCapacity(int cpuCores, long totalRamGb) {
        int safeCores = Math.max(1, cpuCores);
        int cpuCap = Math.max(2, (int) Math.floor((safeCores - 1) / 1.25));
        int ramCap = totalRamGb > 0
                ? Math.max(2, (int) Math.floor(Math.max(0L, totalRamGb - 2L) / 2.2))
                : 4;
        int maxLocal = Math.max(2, Math.min(HARD_MAX_ANALYSTS, Math.min(cpuCap, ramCap)));
        int recommended = Math.max(2, Math.min(maxLocal, (int) Math.ceil(maxLocal * 0.75)));
        String ramPart = totalRamGb > 0 ? totalRamGb + " GB RAM" : "RAM auto";
        String summary = safeCores + " CPU cores • " + ramPart
                + " -> up to " + maxLocal + " local Analysts (" + recommended + " recommended) / "
                + CLOUD_MAX_ANALYSTS + " Cloud";
        return new HardwareCapacity(
                safeCores,
                Math.max(0L, totalRamGb),
                recommended,
                maxLocal,
                CLOUD_MAX_ANALYSTS,
                summary
        );
    }

    public static int effectiveHardMax(boolean remoteCloudGrid) {
        HardwareCapacity hw = detectHardwareCapacity();
        return remoteCloudGrid ? hw.maxCloudAnalysts() : hw.maxLocalAnalysts();
    }

    private static long detectPhysicalRamGb() {
        try {
            OperatingSystemMXBean bean = ManagementFactory.getOperatingSystemMXBean();
            if (bean instanceof com.sun.management.OperatingSystemMXBean sunOs) {
                long bytes = sunOs.getTotalMemorySize();
                if (bytes > 0L) {
                    return Math.max(1L, Math.round(bytes / (1024.0 * 1024.0 * 1024.0)));
                }
            }
        } catch (Throwable ignored) {
            // Non-HotSpot JVM fallback below
        }
        long heapMax = Runtime.getRuntime().maxMemory();
        return heapMax > 0L ? Math.max(4L, Math.round((heapMax * 4.0) / (1024.0 * 1024.0 * 1024.0))) : 8L;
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
