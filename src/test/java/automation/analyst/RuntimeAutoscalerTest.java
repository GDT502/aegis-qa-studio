package automation.analyst;

import automation.analyst.RuntimeAutoscaler.CloneTrigger;
import automation.analyst.RuntimeAutoscaler.RuntimeMetrics;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeAutoscalerTest {

    @Test
    void doesNotCloneWhenWithinSlaOrQueueEmpty() {
        Optional<CloneTrigger> fastRun = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                3L, 3L, 1, 3, 2, 4, 1, 12, false
        ));
        assertTrue(fastRun.isEmpty());

        Optional<CloneTrigger> emptyQueue = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                30L, 30L, 1, 3, 10, 10, 0, 12, false
        ));
        assertTrue(emptyQueue.isEmpty());
    }

    @Test
    void clonesAnalystMidRunWhenRunExceedsSlaWithWorkQueued() {
        Optional<CloneTrigger> trigger = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                13L, 13L, 1, 3, 4, 20, 8, 12, false
        ));

        assertTrue(trigger.isPresent());
        assertEquals(2, trigger.get().newAnalystNumber());
        assertTrue(trigger.get().reason().contains("cloning Analyst 2"));
    }

    @Test
    void clonesProactivelyWhenPredictedEtaExceedsSla() {
        Optional<CloneTrigger> trigger = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                7L, 7L, 1, 3, 2, 20, 9, 12, false
        ));

        assertTrue(trigger.isPresent());
        assertEquals(2, trigger.get().newAnalystNumber());
        assertTrue(trigger.get().estimatedRemainingSeconds() > 12L);
    }

    @Test
    void respectsCooldownAndMaxAnalystsCap() {
        Optional<CloneTrigger> coolingDown = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                15L, 2L, 2, 3, 6, 25, 9, 12, false
        ));
        assertTrue(coolingDown.isEmpty());

        Optional<CloneTrigger> atMax = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                25L, 10L, 3, 3, 10, 25, 5, 12, true
        ));
        assertTrue(atMax.isEmpty());
    }

    @Test
    void triggersRapidCloneWhenSimulateSurgeIsEnabled() {
        Optional<CloneTrigger> surge = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                6L, 6L, 1, 3, 1, 6, 3, 20, true
        ));

        assertTrue(surge.isPresent());
        assertEquals(2, surge.get().newAnalystNumber());
        assertTrue(surge.get().reason().toLowerCase().contains("surge"));
    }

    @Test
    void polyglotRuntimeMetricsMapsFieldsInCorrectOrderAfterFourCompletedScenarios() {
        RuntimeMetrics metrics = TestRunManager.buildPolyglotRuntimeMetrics(
                14L,
                RuntimeAutoscaler.CLONE_COOLDOWN_SECONDS,
                1,
                3,
                12,
                50,
                10,
                12,
                false
        );

        assertEquals(1, metrics.activeAnalysts());
        assertEquals(3, metrics.maxAnalysts());
        assertEquals(12, metrics.completedScenarios());
        assertEquals(50, metrics.totalScenarios());
        assertEquals(10, metrics.remainingQueueBatches());

        Optional<CloneTrigger> trigger = RuntimeAutoscaler.evaluate(metrics);
        assertTrue(trigger.isPresent());
        assertEquals(2, trigger.get().newAnalystNumber());

        RuntimeMetrics earlySurge = TestRunManager.buildPolyglotRuntimeMetrics(
                2L,
                RuntimeAutoscaler.CLONE_COOLDOWN_SECONDS,
                1,
                3,
                0,
                20,
                5,
                12,
                true
        );
        Optional<CloneTrigger> surgeTrigger = RuntimeAutoscaler.evaluate(earlySurge);
        assertTrue(surgeTrigger.isPresent());
        assertEquals(2, surgeTrigger.get().newAnalystNumber());
    }

    @Test
    void hardwareAwareCapacityScalesWithCpuCoresAndRam() {
        var smallLaptop = RuntimeAutoscaler.calculateHardwareCapacity(4, 8);
        assertEquals(2, smallLaptop.maxLocalAnalysts());
        assertEquals(12, smallLaptop.maxCloudAnalysts());

        var midLaptop = RuntimeAutoscaler.calculateHardwareCapacity(8, 16);
        assertEquals(5, midLaptop.maxLocalAnalysts());
        assertEquals(4, midLaptop.recommendedLocalMax());

        var macMini12c24g = RuntimeAutoscaler.calculateHardwareCapacity(12, 24);
        assertEquals(8, macMini12c24g.maxLocalAnalysts());
        assertEquals(6, macMini12c24g.recommendedLocalMax());

        var workstation = RuntimeAutoscaler.calculateHardwareCapacity(20, 64);
        assertEquals(12, workstation.maxLocalAnalysts());

        var detected = RuntimeAutoscaler.detectHardwareCapacity();
        assertTrue(detected.cpuCores() >= 1);
        assertTrue(detected.maxLocalAnalysts() >= 2 && detected.maxLocalAnalysts() <= 12);

        // Autoscaler can now clone past 4 when maxAnalysts allows it on capable hardware
        Optional<CloneTrigger> clone6 = RuntimeAutoscaler.evaluate(new RuntimeMetrics(
                20L, 8L, 5, 8, 10, 50, 12, 12, false));
        assertTrue(clone6.isPresent());
        assertEquals(6, clone6.get().newAnalystNumber());
    }
}
