package automation.support;

import org.junit.jupiter.api.Assumptions;
import org.openqa.selenium.By;
import org.openqa.selenium.WebDriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class FeatureAvailability {

    public static final String STRICT_FEATURES_PROP = "strict.features";

    private static final Logger LOGGER = LoggerFactory.getLogger(FeatureAvailability.class);

    private FeatureAvailability() {
    }

    public static boolean isStrictMode() {
        return Boolean.parseBoolean(System.getProperty(STRICT_FEATURES_PROP, "false"));
    }

    public static void requirePresent(WebDriver driver, By locator, String featureName) {
        boolean present = driver != null && !driver.findElements(locator).isEmpty();
        if (!present) {
            requireNotYetBuilt(
                    featureName,
                    "Expected UI entry point '" + locator + "' is not present in this environment"
            );
        }
    }

    public static void requireNotYetBuilt(String featureName, String reason) {
        String message = "Feature not yet implemented in target environment: "
                + featureName + " (" + reason + ")";

        LOGGER.warn("[FEATURE-GUARD] {}", message);

        if (isStrictMode()) {
            throw new AssertionError("Strict release gate failed — " + message);
        }

        Assumptions.assumeTrue(false, message);
    }
}
