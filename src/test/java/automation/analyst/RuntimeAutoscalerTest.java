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
}
