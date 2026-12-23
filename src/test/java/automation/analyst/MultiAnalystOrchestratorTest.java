package automation.analyst;

import automation.analyst.AnalystModels.SerenityRunSummary;
import automation.analyst.AnalystModels.StepPattern;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MultiAnalystOrchestratorTest {

    @Test
    void dividesWorkAcrossTwoParallelAnalystsAndMergesWithoutDuplicateSteps() {
        MultiAnalystOrchestrator orchestrator = new MultiAnalystOrchestrator(new GeminiAnalystClient());
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(
                        new StepPattern(
                                "Given", "{actor} is viewing a product detail page", "OpenProductDetailPageSteps.java"),
                        new StepPattern("Given", "{actor} is on the SauceDemo login page", "AuthenticationSteps.java")
                ),
                new SerenityRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        String story = """
                1. Display Average Star Rating
                - Given I am viewing a product detail page
                - When the page finishes loading
                - Then I should see the average star rating

                2. Submit Product Review
                - Given I am viewing a product detail page
                - When I submit a review comment
                - Then my review appears in the list
                """;

        StoryAnalysisResult result = orchestrator.analyze(
                new StoryAnalysisRequest(
                        story, "shopping", "https://www.saucedemo.com",
                        "STORY-104", "in-dev", "", 2, "functional", "security"),
                snapshot
        );

        assertEquals(2, result.teamContributions().size());
        assertEquals("A1", result.teamContributions().get(0).analystId());
        assertEquals("A2", result.teamContributions().get(1).analystId());
        assertNotEquals(
                result.teamContributions().get(0).specialty(),
                result.teamContributions().get(1).specialty()
        );
        assertTrue(result.featureContent().contains("Authored by Elena"));
        assertTrue(result.featureContent().contains("Authored by Marcus"));
        assertFalse(result.stepDefinitionJava().contains("{actor} is viewing a product detail page"));
        assertFalse(result.stepDefinitionJava().isBlank());
    }

    @Test
    void avoidsDuplicatePersonaWhenBothSlotsChooseSameSpecialty() {
        MultiAnalystOrchestrator orchestrator = new MultiAnalystOrchestrator(new GeminiAnalystClient());
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new SerenityRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        StoryAnalysisResult result = orchestrator.analyze(
                new StoryAnalysisRequest(
                        "As a shopper I want cart totals verified accurately",
                        "shopping", "https://www.saucedemo.com",
                        "STORY-202", "in-dev", "", 2, "security", "security"),
                snapshot
        );

        assertEquals(2, result.teamContributions().size());
        assertEquals("Marcus", result.teamContributions().get(0).analystName());
        assertEquals("Devon", result.teamContributions().get(1).analystName());
    }

    @Test
    void runsSoloGeneralistOnLightStoryAndAutoSpinsUpAnalystTwoOnSurge() {
        MultiAnalystOrchestrator orchestrator = new MultiAnalystOrchestrator(new GeminiAnalystClient());
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new SerenityRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        StoryAnalysisResult lightResult = orchestrator.analyze(
                new StoryAnalysisRequest(
                        "As a shopper I want to view item descriptions",
                        "shopping", "https://www.saucedemo.com",
                        "STORY-301", "in-dev", "", 0, "generalist", "generalist", "auto", false),
                snapshot
        );
        assertEquals(1, lightResult.scalingDecision().analystsActive());
        assertFalse(lightResult.scalingDecision().autoScaled());
        assertEquals(1, lightResult.teamContributions().size());
        assertEquals("Alex (Analyst 1)", lightResult.teamContributions().get(0).analystName());

        StoryAnalysisResult surgeResult = orchestrator.analyze(
                new StoryAnalysisRequest(
                        """
                        As a shopper I want product reviews.
                        1. View rating
                        - Given I am viewing a product detail page
                        - When the page loads
                        - Then I see the rating
                        2. Submit review
                        - Given I am viewing a product detail page
                        - When I submit a review
                        - Then my review is listed
                        """,
                        "shopping", "https://www.saucedemo.com",
                        "STORY-302", "in-dev", "", 0, "generalist", "generalist", "auto", true),
                snapshot
        );
        assertEquals(2, surgeResult.scalingDecision().analystsActive());
        assertTrue(surgeResult.scalingDecision().autoScaled());
        assertEquals(2, surgeResult.teamContributions().size());
        assertEquals("Alex (Analyst 1)", surgeResult.teamContributions().get(0).analystName());
        assertEquals("Sam (Analyst 2)", surgeResult.teamContributions().get(1).analystName());
    }
}
