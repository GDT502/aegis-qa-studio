package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.TriageReport;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GeminiAnalystClientTest {

    @Test
    void parsesStructuredStoryAnalysisJson() {
        String json = """
                {
                  "analystSummary": "Covers promo code validation and checkout totals.",
                  "existingCoverage": ["purchase_products.feature -> end-to-end purchase"],
                  "coverageGaps": ["Expired promo code rejection"],
                  "riskAreas": ["Tax calculation rounding"],
                  "clarifyingQuestions": ["Can two promo codes stack?"],
                  "recommendedCapability": "shopping",
                  "recommendedFilename": "promo_codes.feature",
                  "featureContent": "@shopping\\nFeature: Promo codes\\n  Scenario: Valid promo\\n",
                  "reusedSteps": ["Given Sarah is logged in as \\"a standard user\\""],
                  "newStepsNeeded": ["When she applies promo code \\"SAVE10\\""]
                }
                """;

        Optional<StoryAnalysisResult> parsed = GeminiAnalystClient.parseStoryAnalysis(json, "Gemini AI");

        assertTrue(parsed.isPresent());
        assertEquals("promo_codes.feature", parsed.get().recommendedFilename());
        assertEquals(1, parsed.get().coverageGaps().size());
        assertTrue(parsed.get().featureContent().contains("Feature: Promo codes"));
    }

    @Test
    void localFallbackProducesCoverageGapsAndValidGherkin() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(new FeatureSummary(
                        "shopping/purchase_products.feature",
                        "shopping",
                        "Shopping cart and checkout",
                        List.of("@shopping"),
                        List.of("Shopper completes an end-to-end purchase"),
                        ""
                )),
                List.of(),
                new TestRunSummary(2, 2, 0, 0, 0, true, true, List.of()),
                List.of()
        );

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest("Shopper applies a discount coupon during checkout", "shopping", ""),
                snapshot
        );

        assertFalse(result.coverageGaps().isEmpty());
        assertFalse(result.clarifyingQuestions().isEmpty());
        assertTrue(result.newStepsNeeded().isEmpty());
        assertTrue(result.featureContent().contains("Feature:"));
    }

    @Test
    void localFallbackGeneratesRunnablePasswordScenariosForAuthStories() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest(
                        "As a shopper I want to make sure the password works correctly", "shopping", ""),
                snapshot
        );

        assertEquals("authentication", result.recommendedCapability());
        assertTrue(result.newStepsNeeded().isEmpty());
        assertTrue(result.featureContent().contains("password input is masked"));
    }

    @Test
    void localTriageFlagsGoWithWarningsWhenSelfHealingEventsExist() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(2, 2, 0, 0, 0, true, true, List.of()),
                List.of(new HealingRecord(
                        "2026-12-23T10:00:00Z",
                        "finish order button",
                        "[data-test='old-finish']",
                        "[data-test='finish']",
                        "GEMINI_AI",
                        0.95,
                        "Matched Finish button",
                        "https://www.saucedemo.com/checkout-step-two.html"
                ))
        );

        TriageReport report = client.localFallbackTriage(snapshot);

        assertEquals("GO WITH WARNINGS", report.verdict());
        assertEquals(1, report.locatorMaintenanceActions().size());
        assertTrue(report.defectDrafts().isEmpty());
        assertTrue(report.unbuiltFeatures().isEmpty());
    }

    @Test
    void localTriageSeparatesPendingUnbuiltSpecsFromProductDefects() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(
                        3, 2, 0, 0, 1, true, true,
                        List.of(
                                new AnalystModels.OutcomeSummary("AC5 Masking", "Password", "SUCCESS", 500, ""),
                                new AnalystModels.OutcomeSummary("AC6 Empty", "Password", "SUCCESS", 500, ""),
                                new AnalystModels.OutcomeSummary("AC3 Registration", "Password", "IGNORED", 5, "")
                        )),
                List.of()
        );

        TriageReport report = client.localFallbackTriage(snapshot);

        assertEquals("GO", report.verdict());
        assertTrue(report.defectDrafts().isEmpty());
        assertEquals(1, report.unbuiltFeatures().size());
    }

    @Test
    void extractsFinalAnswerWhenGeminiReturnsThinkingPartFirst() {
        String innerJson = "{\\\"analystSummary\\\": \\\"All 7 ACs mapped\\\", "
                + "\\\"featureContent\\\": \\\"Feature: Password\\\"}";
        String responseWithThought = "{\"candidates\":[{\"content\":{\"parts\":["
                + "{\"thought\":true,\"text\":\"Thinking through 7 ACs...\"},"
                + "{\"text\":\"" + innerJson + "\"}"
                + "]}}]}";

        Optional<String> extracted = GeminiAnalystClient.extractTextFromGeminiBody(responseWithThought);

        assertTrue(extracted.isPresent());
        Optional<StoryAnalysisResult> parsed = GeminiAnalystClient.parseStoryAnalysis(extracted.get(), "Gemini AI");
        assertTrue(parsed.isPresent());
        assertEquals("All 7 ACs mapped", parsed.get().analystSummary());
    }

    @Test
    void localFallbackMapsAllSevenPasswordComplexityAcceptanceCriteria() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        String fullAcs = "1. Password Complexity Requirements: Minimum of 8 characters, uppercase, lowercase, "
                + "number, special character, no leading or trailing whitespace. "
                + "4. Confirm Password match. 5. Masking & toggle. 6. Empty field. 7. HTTPS & hashing.";

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest(fullAcs, "authentication", "https://www.saucedemo.com"),
                snapshot
        );

        assertEquals("password_policy.feature", result.recommendedFilename());
        assertTrue(result.featureContent().contains("AC1 & AC2"));
        assertTrue(result.featureContent().contains("AC4"));
        assertTrue(result.featureContent().contains("AC7"));
        assertEquals("PasswordPolicySteps", result.recommendedStepClassName());
        assertTrue(result.stepDefinitionJava().contains("public class PasswordPolicySteps"));
    }

    @Test
    void localFallbackMapsApiAndMicroservicesStoryInsteadOfUiPasswordSteps() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        String apiStory = "As a Developer, I want automated checks against the Sauce Demo APIs and microservices. "
                + "1. Service Health GET /health. 2. Auth POST /login JWT locked_out_user. "
                + "3. OpenAPI Schema. 4. CRUD. 5. Resilience 5xx. 6. 400/404. 7. Latency p95. 8. CI.";

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest(apiStory, "api", "https://www.saucedemo.com"),
                snapshot
        );

        assertEquals("api", result.recommendedCapability());
        assertEquals("saucedemo_api_microservices.feature", result.recommendedFilename());
        assertEquals("ApiMicroserviceSteps", result.recommendedStepClassName());
        assertTrue(result.featureContent().contains("GET \"/health\""));
        assertTrue(result.stepDefinitionJava().contains("public class ApiMicroserviceSteps"));
    }

    @Test
    void includesResponseSchemaInGeminiStructuredPayload() {
        String payload = GeminiAnalystClient.buildGeminiPayload(
                "Analyze story",
                GeminiAnalystClient.buildStoryAnalysisSchema()
        );
        assertTrue(payload.contains("responseSchema"));
        assertTrue(payload.contains("stepDefinitionJava"));
    }

    @Test
    void autoScaffoldsStepDefinitionsWhenGeminiOmitsJavaSource() {
        String json = """
                {
                  "analystSummary": "Covers product details.",
                  "existingCoverage": [],
                  "coverageGaps": ["Product detail page"],
                  "riskAreas": [],
                  "clarifyingQuestions": [],
                  "recommendedCapability": "shopping",
                  "recommendedFilename": "product_detail.feature",
                  "featureContent": "Feature: PDP\\n  Scenario: Open\\n",
                  "reusedSteps": [],
                  "newStepsNeeded": [
                    "When Sarah clicks on product \\"Sauce Labs Backpack\\"",
                    "Then Sarah should see the average star rating"
                  ],
                  "recommendedStepClassName": "",
                  "stepDefinitionJava": ""
                }
                """;

        Optional<StoryAnalysisResult> parsed = GeminiAnalystClient.parseStoryAnalysis(json, "Gemini AI");

        assertTrue(parsed.isPresent());
        assertEquals("ProductDetailSteps", parsed.get().recommendedStepClassName());
        assertTrue(parsed.get().stepDefinitionJava().contains("public class ProductDetailSteps"));
        assertTrue(parsed.get().stepDefinitionJava().contains("@When(\"{actor} clicks on product {string}\")"));
    }

    @Test
    void localFallbackParsesProductDetailAcceptanceCriteriaAndGeneratesSteps() {
        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false,
                "gemini-flash-latest",
                List.of(),
                List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()),
                List.of()
        );

        String pdpStory = """
                1. Open Product Detail Page
                * Given I am logged in on the product catalog page
                * When I click on "Sauce Labs Backpack"
                * Then I should see the product price "$29.99"

                2. Customer Reviews & Star Ratings (Upcoming Agile Feature)
                * Given I am on a product detail page
                * When I scroll to the reviews section
                * Then I should see the average star rating
                """;

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest(pdpStory, "shopping", "https://www.saucedemo.com"),
                snapshot
        );

        assertTrue(result.featureContent().contains("AC1 - Open Product Detail Page"));
        assertTrue(result.featureContent().contains("@pending"));
        assertTrue(result.featureContent().contains("AC2 - Customer Reviews"));
        assertFalse(result.stepDefinitionJava().isBlank());
        assertTrue(result.stepDefinitionJava().contains("FeatureAvailability.requireNotYetBuilt"));
    }

    @Test
    void extractsHooksFromDevHandoffDiffAndGeneratesLiveScreenplaySteps() {
        String devDiff = """
                +<button data-test="submit-review" id="review-btn">Submit Review</button>
                +<div data-test="review-rating">4.8</div>
                +POST /api/reviews
                """;

        DevContextParser.ExtractedHooks hooks = DevContextParser.extract(devDiff);
        assertEquals(List.of("submit-review", "review-rating"), hooks.dataTestSelectors());
        assertEquals(List.of("review-btn"), hooks.idSelectors());
        assertEquals(List.of("POST /api/reviews"), hooks.apiRoutes());

        GeminiAnalystClient client = new GeminiAnalystClient();
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false, "gemini-flash-latest", List.of(), List.of(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of()), List.of()
        );

        String story = """
                1. Submit Product Review
                * When Sarah clicks the submit review button
                * Then Sarah should see the review rating displayed
                2. Rating Persistence
                * Given Sarah reloads the page
                * Then Sarah should see the review rating displayed
                """;

        StoryAnalysisResult result = client.localFallbackStoryAnalysis(
                new StoryAnalysisRequest(story, "shopping", "https://www.saucedemo.com",
                        "STORY-104", "ready-for-qa", devDiff),
                snapshot
        );

        assertTrue(result.featureContent().contains("@STORY-104"));
        assertTrue(result.featureContent().contains("@automated"));
        assertFalse(result.devTestabilityContract().isEmpty());
        assertTrue(result.stepDefinitionJava().contains("By.cssSelector("));
        assertTrue(result.stepDefinitionJava().contains("BrowserSession.getOrCreate()"));
        assertTrue(result.stepDefinitionJava().contains("[data-test='submit-review']"));
        assertTrue(result.stepDefinitionJava().contains("[data-test='review-rating']"));
    }

    @Test
    void scopesTriageReportToSpecificSprintStoryTag() {
        WorkspaceSnapshot snapshot = new WorkspaceSnapshot(
                false, "gemini-flash-latest", List.of(), List.of(), List.of("@STORY-104", "@smoke"),
                new TestRunSummary(
                        2, 1, 1, 0, 0, true, true,
                        List.of(
                                new AnalystModels.OutcomeSummary(
                                        "Story 104 happy path", "Reviews", "SUCCESS", 300, "",
                                        List.of("@STORY-104")),
                                new AnalystModels.OutcomeSummary(
                                        "Unrelated failure", "Other", "FAILURE", 200, "Boom",
                                        List.of("@other"))
                        )),
                List.of()
        );

        WorkspaceSnapshot scoped = GeminiAnalystClient.filterWorkspaceByTag(snapshot, "@STORY-104");
        assertEquals(1, scoped.latestRun().total());
        assertEquals(1, scoped.latestRun().passed());
        assertEquals(0, scoped.latestRun().failed());

        GeminiAnalystClient client = new GeminiAnalystClient();
        TriageReport report = client.localFallbackTriage(scoped, "Local", "Sprint / Tag Scope: @STORY-104");
        assertEquals("GO", report.verdict());
        assertEquals("Sprint / Tag Scope: @STORY-104", report.scopeLabel());
    }
}
