package automation.healing;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DomSimilarityHealerTest {

    private static final List<DomCandidate> CHECKOUT_CANDIDATES = List.of(
            new DomCandidate(
                    "button", "cancel", "cancel", "cancel",
                    "", "", "button", "Cancel", "[data-test='cancel']"),
            new DomCandidate(
                    "button", "finish", "finish", "finish",
                    "", "", "button", "Finish", "[data-test='finish']"),
            new DomCandidate(
                    "a", "shopping-cart-link", "", "shopping-cart-link",
                    "", "", "", "1", "[data-test='shopping-cart-link']")
    );

    @Test
    void matchesRenamedFinishButtonWithHighConfidence() {
        Optional<HealingResult> result = DomSimilarityHealer.heal(
                "finish order button",
                "By.cssSelector: [data-test='renamed-finish-order-btn']",
                CHECKOUT_CANDIDATES,
                0.45
        );

        assertTrue(result.isPresent());
        assertEquals(By.cssSelector("[data-test='finish']"), result.get().locator());
        assertEquals(HealingStrategy.DOM_HEURISTIC, result.get().strategy());
        assertTrue(result.get().confidence() >= 0.45);
    }

    @Test
    void prefersInputFieldOverButtonForFieldTargets() {
        List<DomCandidate> loginCandidates = List.of(
                new DomCandidate(
                        "input", "user-name", "user-name", "username",
                        "", "Username", "text", "", "[data-test='username']"),
                new DomCandidate(
                        "button", "username-help", "", "username-help",
                        "", "", "button", "Username help", "[data-test='username-help']")
        );

        Optional<HealingResult> result = DomSimilarityHealer.heal(
                "username field",
                "By.cssSelector: [data-test='legacy-username']",
                loginCandidates,
                0.45
        );

        assertTrue(result.isPresent());
        assertEquals(By.cssSelector("[data-test='username']"), result.get().locator());
    }

    @Test
    void returnsEmptyWhenNoCandidateMeetsConfidenceThreshold() {
        Optional<HealingResult> result = DomSimilarityHealer.heal(
                "newsletter subscribe toggle",
                "By.cssSelector: [data-test='newsletter-opt-in']",
                CHECKOUT_CANDIDATES,
                0.45
        );

        assertTrue(result.isEmpty());
    }
}
