package automation.support;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.opentest4j.TestAbortedException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FeatureAvailabilityTest {

    @AfterEach
    void clearStrictFlag() {
        System.clearProperty(FeatureAvailability.STRICT_FEATURES_PROP);
    }

    @Test
    void skipsGracefullyInDefaultAgileMode() {
        TestAbortedException ex = assertThrows(
                TestAbortedException.class,
                () -> FeatureAvailability.requireNotYetBuilt("Registration Form", "Not deployed yet")
        );
        assertTrue(ex.getMessage().contains("Registration Form"));
    }

    @Test
    void failsHardWhenStrictFeatureGateIsEnabled() {
        System.setProperty(FeatureAvailability.STRICT_FEATURES_PROP, "true");

        AssertionError err = assertThrows(
                AssertionError.class,
                () -> FeatureAvailability.requireNotYetBuilt("Registration Form", "Not deployed yet")
        );
        assertTrue(err.getMessage().contains("Strict release gate failed"));
    }
}
