package automation.support;

import net.serenitybdd.core.Serenity;
import net.serenitybdd.screenplay.Actor;
import net.serenitybdd.screenplay.questions.Presence;
import net.serenitybdd.screenplay.targets.Target;
import net.thucydides.core.steps.StepEventBus;
import org.junit.jupiter.api.Assumptions;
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

    public static void requirePresent(Actor actor, Target entryPoint, String featureName) {
        boolean present = Boolean.TRUE.equals(Presence.of(entryPoint).answeredBy(actor));
        if (!present) {
            requireNotYetBuilt(
                    featureName,
                    "Expected UI entry point '" + entryPoint.getName() + "' is not present in this environment"
            );
        }
    }

    public static void requireNotYetBuilt(String featureName, String reason) {
        String message = "Feature not yet implemented in target environment: "
                + featureName + " (" + reason + ")";

        LOGGER.warn("[FEATURE-GUARD] {}", message);
        attachSerenityNote(featureName, reason);

        if (isStrictMode()) {
            throw new AssertionError("Strict release gate failed — " + message);
        }

        Assumptions.assumeTrue(false, message);
    }

    private static void attachSerenityNote(String featureName, String reason) {
        if (!StepEventBus.getEventBus().isBaseStepListenerRegistered()) {
            return;
        }
        try {
            String details = String.format(
                    "Feature: %s%nStatus: Not yet implemented in target environment%nReason: %s%n"
                            + "Mode: %s%nTip: Run with -Dstrict.features=true to enforce as a hard release gate.",
                    featureName,
                    reason,
                    isStrictMode() ? "STRICT (fails build)" : "AGILE (gracefully skipped)"
            );
            Serenity.recordReportData()
                    .withTitle("Feature Not Yet Built: " + featureName)
                    .andContents(details);
        } catch (RuntimeException ignored) {
            // Outside an active Serenity step context (e.g. unit tests)
        }
    }
}
