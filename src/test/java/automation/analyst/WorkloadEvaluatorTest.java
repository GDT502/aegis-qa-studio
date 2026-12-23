package automation.analyst;

import automation.analyst.AnalystModels.ScalingDecision;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorkloadEvaluatorTest {

    @Test
    void keepsSingleAnalystForLightStoryInAutoMode() {
        StoryAnalysisRequest request = new StoryAnalysisRequest(
                "As a shopper I want to view the product title on the item page",
                "shopping",
                "https://www.saucedemo.com"
        );

        ScalingDecision decision = WorkloadEvaluator.evaluateStory(request);

        assertEquals("auto", decision.mode());
        assertEquals(1, decision.analystsActive());
        assertFalse(decision.autoScaled());
    }

    @Test
    void autoScalesToTwoAnalystsForComplexMultiAcStory() {
        String largeStory = """
                As a shopper I want secure checkout validation and payment handling.
                1. Validate shipping address fields
                - Given I am on checkout
                - When I submit empty fields
                - Then I see validation errors
                2. Validate payment token security
                - Given I submit payment details
                - When the request is processed
                - Then payment uses HTTPS and masks sensitive data
                3. Validate order totals and tax calculation
                - Given I have 3 items in cart
                - When I view the summary
                - Then subtotal, tax, and total match
                4. Validate downstream resilience on API timeout
                - Given checkout API returns 503
                - When I click finish
                - Then the UI shows a graceful retry error
                """;
        StoryAnalysisRequest request = new StoryAnalysisRequest(
                largeStory, "shopping", "https://www.saucedemo.com");

        ScalingDecision decision = WorkloadEvaluator.evaluateStory(request);

        assertEquals("auto", decision.mode());
        assertEquals(2, decision.analystsActive());
        assertTrue(decision.autoScaled());
        assertTrue(decision.workloadScore() >= WorkloadEvaluator.STORY_AUTO_SCALE_THRESHOLD);
    }

    @Test
    void autoScalesWhenSimulateSurgeEnabledEvenForShortStory() {
        StoryAnalysisRequest request = new StoryAnalysisRequest(
                "Short story for surge demo",
                "shopping",
                "https://www.saucedemo.com",
                "STORY-999",
                "in-dev",
                "",
                0,
                "generalist",
                "generalist",
                "auto",
                true
        );

        ScalingDecision decision = WorkloadEvaluator.evaluateStory(request);

        assertEquals(2, decision.analystsActive());
        assertTrue(decision.autoScaled());
        assertTrue(decision.reason().toLowerCase().contains("surge"));
    }

    @Test
    void evaluatesTestRunThreadsForAutoManualAndSurgeModes() {
        ScalingDecision light = WorkloadEvaluator.evaluateTestRun(3, "auto", false);
        assertEquals(1, light.analystsActive());
        assertFalse(light.autoScaled());
        assertEquals(2, WorkloadEvaluator.threadsForAnalysts(light.analystsActive()));

        ScalingDecision heavy = WorkloadEvaluator.evaluateTestRun(15, "auto", false);
        assertEquals(2, heavy.analystsActive());
        assertTrue(heavy.autoScaled());
        assertEquals(6, WorkloadEvaluator.threadsForAnalysts(heavy.analystsActive()));

        ScalingDecision surge = WorkloadEvaluator.evaluateTestRun(2, "auto", true);
        assertEquals(2, surge.analystsActive());
        assertTrue(surge.autoScaled());

        ScalingDecision manualTwo = WorkloadEvaluator.evaluateTestRun(2, "2", false);
        assertEquals(2, manualTwo.analystsActive());
        assertFalse(manualTwo.autoScaled());
        assertEquals(6, WorkloadEvaluator.threadsForAnalysts(manualTwo.analystsActive()));

        ScalingDecision manualOne = WorkloadEvaluator.evaluateTestRun(25, "1", false);
        assertEquals(1, manualOne.analystsActive());
        assertFalse(manualOne.autoScaled());
        assertEquals(2, WorkloadEvaluator.threadsForAnalysts(manualOne.analystsActive()));
    }

    @Test
    void splitsNumberedAcceptanceCriteriaIntoTwoBalancedHalves() {
        String story = """
                As a shopper I want product reviews.
                1. Display star rating
                - Show average stars
                2. Display review count
                - Show total reviews
                3. Submit review comment
                - Save comment
                4. Block empty review
                - Show validation message
                """;

        List<String> halves = WorkloadEvaluator.splitStoryIntoTwoHalves(story);

        assertEquals(2, halves.size());
        assertTrue(halves.get(0).contains("As a shopper I want product reviews."));
        assertTrue(halves.get(0).contains("1. Display star rating"));
        assertTrue(halves.get(0).contains("2. Display review count"));
        assertFalse(halves.get(0).contains("3. Submit review comment"));

        assertTrue(halves.get(1).contains("As a shopper I want product reviews."));
        assertTrue(halves.get(1).contains("3. Submit review comment"));
        assertTrue(halves.get(1).contains("4. Block empty review"));
        assertFalse(halves.get(1).contains("1. Display star rating"));
    }
}
