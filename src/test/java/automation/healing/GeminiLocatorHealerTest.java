package automation.healing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.openqa.selenium.By;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeminiLocatorHealerTest {

    @AfterEach
    void cleanSystemProperties() {
        System.clearProperty(HealingConfig.GEMINI_API_KEY_PROP);
        System.clearProperty(HealingConfig.GEMINI_ENABLED_PROP);
        GeminiLocatorHealer.resetCallCounterForTests();
    }

    @Test
    void buildsStructuredJsonRequestWithCandidates() {
        List<DomCandidate> candidates = List.of(
                new DomCandidate("button", "finish", "finish", "finish",
                        "", "", "button", "Finish", "[data-test='finish']")
        );

        String payload = GeminiLocatorHealer.buildRequestPayload(
                "finish order button",
                "[data-test='broken-finish']",
                candidates
        );

        assertTrue(payload.contains("application/json"));
        assertTrue(payload.contains("finish order button"));
        assertTrue(payload.contains("[data-test='finish']"));
    }

    @Test
    void parsesValidGeminiJsonResponse() {
        String innerJson = "{\\\"cssSelector\\\": \\\"[data-test='finish']\\\", "
                + "\\\"confidence\\\": 0.95, \\\"reason\\\": \\\"Matches Finish\\\"}";
        String apiResponse = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\""
                + innerJson + "\"}]}}]}";

        Optional<HealingResult> result = GeminiLocatorHealer.parseApiResponse(apiResponse);

        assertTrue(result.isPresent());
        assertEquals(By.cssSelector("[data-test='finish']"), result.get().locator());
        assertEquals(HealingStrategy.GEMINI_AI, result.get().strategy());
        assertEquals(0.95, result.get().confidence(), 0.001);
    }

    @Test
    void parsesGeminiResponseWrappedInMarkdownFences() {
        String innerJson = "```json\\n{\\\"cssSelector\\\": \\\"#checkout\\\", "
                + "\\\"confidence\\\": 0.88, \\\"reason\\\": \\\"Matches checkout\\\"}\\n```";
        String apiResponse = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\""
                + innerJson + "\"}]}}]}";

        Optional<HealingResult> result = GeminiLocatorHealer.parseApiResponse(apiResponse);

        assertTrue(result.isPresent());
        assertEquals(By.cssSelector("#checkout"), result.get().locator());
    }

    @Test
    void returnsEmptyWhenGeminiProposesNoSelector() {
        String innerJson = "{\\\"cssSelector\\\": \\\"\\\", "
                + "\\\"confidence\\\": 0.1, \\\"reason\\\": \\\"No match\\\"}";
        String apiResponse = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\""
                + innerJson + "\"}]}}]}";

        assertTrue(GeminiLocatorHealer.parseApiResponse(apiResponse).isEmpty());
    }

    @Test
    void staysDisabledWhenExplicitlyTurnedOff() {
        System.setProperty(HealingConfig.GEMINI_API_KEY_PROP, "fake-key");
        System.setProperty(HealingConfig.GEMINI_ENABLED_PROP, "false");

        assertFalse(HealingConfig.isGeminiEnabled());
    }
}
