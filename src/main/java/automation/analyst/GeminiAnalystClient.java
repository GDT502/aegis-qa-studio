package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.SerenityRunSummary;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.TriageReport;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.DevContextParser.ExtractedHooks;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class GeminiAnalystClient {

    private static final String ENDPOINT_TEMPLATE =
            "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent";
    private static final String DEFAULT_MODEL = "gemini-flash-latest";
    private static final String FALLBACK_LITE_MODEL = "gemini-flash-lite-latest";
    private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(60);
    private static final int MAX_OUTPUT_TOKENS = 8192;
    private static final Pattern NUMBERED_HEADING = Pattern.compile("^\\s*(\\d+)\\.\\s+(.+)$");
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final HttpClient httpClient;

    public GeminiAnalystClient() {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(15))
                .build();
    }

    public boolean isConfigured() {
        return apiKey().isPresent();
    }

    public String configuredModel() {
        String model = System.getProperty("gemini.model");
        if (model != null && !model.isBlank()) {
            return model.trim();
        }
        return DEFAULT_MODEL;
    }

    public StoryAnalysisResult analyzeStory(StoryAnalysisRequest request, WorkspaceSnapshot workspace) {
        if (request == null || request.story() == null || request.story().isBlank()) {
            throw new IllegalArgumentException("Please enter a user story or acceptance criteria to analyze.");
        }

        String fallbackReason = "GEMINI_API_KEY not set";
        if (isConfigured()) {
            String prompt = buildStoryAnalysisPrompt(request, workspace);
            JsonObject schema = buildStoryAnalysisSchema();
            AiCallOutcome outcome = callGeminiWithFallback(prompt, schema);
            if (outcome.jsonText() != null) {
                Optional<StoryAnalysisResult> parsed = parseStoryAnalysis(
                        outcome.jsonText(),
                        "Gemini AI (" + outcome.modelUsed() + ")",
                        request,
                        workspace
                );
                if (parsed.isPresent()) {
                    return parsed.get();
                }
                System.err.println("[TEST-ANALYST] Could not parse Gemini story analysis JSON from "
                        + outcome.modelUsed() + ": " + truncate(outcome.jsonText(), 400));
                fallbackReason = "Gemini (" + outcome.modelUsed() + ") returned unparseable JSON";
            } else {
                fallbackReason = outcome.errorDetail();
            }
        }

        return localFallbackStoryAnalysis(request, workspace, fallbackReason);
    }

    StoryAnalysisResult analyzeWithPersona(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            String analystName,
            String assignedScope,
            String personaInstructions) {
        String fallbackReason = "GEMINI_API_KEY not set";
        if (isConfigured()) {
            String basePrompt = buildStoryAnalysisPrompt(request, workspace);
            String specialistPrompt = """
                    SPECIALIST ASSIGNMENT — YOU ARE %s
                    Your assigned share of the team's work: %s

                    Specialist focus instructions:
                    %s

                    IMPORTANT: Write ONLY the scenarios belonging to YOUR assigned share so your teammate
                    can own the other half without overlapping or duplicating scenarios.

                    %s
                    """.formatted(analystName, assignedScope, personaInstructions, basePrompt);
            AiCallOutcome outcome = callGeminiWithFallback(specialistPrompt, buildStoryAnalysisSchema());
            if (outcome.jsonText() != null) {
                Optional<StoryAnalysisResult> parsed = parseStoryAnalysis(
                        outcome.jsonText(),
                        "Gemini AI (" + outcome.modelUsed() + ")",
                        request,
                        workspace
                );
                if (parsed.isPresent()) {
                    return parsed.get();
                }
                fallbackReason = "Gemini (" + outcome.modelUsed() + ") returned unparseable JSON";
            } else {
                fallbackReason = outcome.errorDetail();
            }
        }
        return localFallbackStoryAnalysis(request, workspace, fallbackReason);
    }

    public TriageReport generateTriage(WorkspaceSnapshot workspace) {
        return generateTriage(workspace, "");
    }

    public TriageReport generateTriage(WorkspaceSnapshot workspace, String tagFilter) {
        WorkspaceSnapshot scoped = filterWorkspaceByTag(workspace, tagFilter);
        String scopeLabel = tagFilter == null || tagFilter.isBlank()
                ? "Full Suite"
                : "Sprint / Tag Scope: " + DevContextParser.normalizeStoryTag(tagFilter);

        String fallbackReason = "GEMINI_API_KEY not set";
        if (isConfigured()) {
            String prompt = buildTriagePrompt(scoped, scopeLabel);
            JsonObject schema = buildTriageSchema();
            AiCallOutcome outcome = callGeminiWithFallback(prompt, schema);
            if (outcome.jsonText() != null) {
                Optional<TriageReport> parsed = parseTriageReport(
                        outcome.jsonText(),
                        "Gemini AI (" + outcome.modelUsed() + ")",
                        scopeLabel
                );
                if (parsed.isPresent()) {
                    return parsed.get();
                }
                System.err.println("[TEST-ANALYST] Could not parse Gemini triage JSON from "
                        + outcome.modelUsed() + ": " + truncate(outcome.jsonText(), 400));
                fallbackReason = "Gemini (" + outcome.modelUsed() + ") returned unparseable JSON";
            } else {
                fallbackReason = outcome.errorDetail();
            }
        }

        return localFallbackTriage(scoped, fallbackReason, scopeLabel);
    }

    private AiCallOutcome callGeminiWithFallback(String prompt, JsonObject responseSchema) {
        String key = apiKey().orElse("");
        if (key.isBlank()) {
            return AiCallOutcome.failure("GEMINI_API_KEY not set");
        }
        String primary = configuredModel();
        AiCallOutcome first = invokeModel(primary, key, prompt, responseSchema);
        if (first.jsonText() != null) {
            return first;
        }
        System.err.println("[TEST-ANALYST] Primary Gemini model '" + primary
                + "' failed: " + first.errorDetail());
        if (!FALLBACK_LITE_MODEL.equalsIgnoreCase(primary)) {
            System.err.println("[TEST-ANALYST] Retrying with fallback model '" + FALLBACK_LITE_MODEL + "'...");
            AiCallOutcome second = invokeModel(FALLBACK_LITE_MODEL, key, prompt, responseSchema);
            if (second.jsonText() != null) {
                return second;
            }
            System.err.println("[TEST-ANALYST] Fallback Gemini model '" + FALLBACK_LITE_MODEL
                    + "' failed: " + second.errorDetail());
            return AiCallOutcome.failure(primary + ": " + first.errorDetail()
                    + " | " + FALLBACK_LITE_MODEL + ": " + second.errorDetail());
        }
        return first;
    }

    private AiCallOutcome invokeModel(String model, String key, String prompt, JsonObject responseSchema) {
        String payload = buildGeminiPayload(prompt, responseSchema);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(String.format(ENDPOINT_TEMPLATE, model)))
                .timeout(REQUEST_TIMEOUT)
                .header("Content-Type", "application/json")
                .header("x-goog-api-key", key)
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        try {
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return AiCallOutcome.failure("HTTP " + response.statusCode() + " "
                        + extractApiError(response.body()));
            }
            Optional<String> extracted = extractTextFromGeminiBody(response.body());
            return extracted
                    .map(text -> AiCallOutcome.success(model, text))
                    .orElseGet(() -> AiCallOutcome.failure("Empty Gemini response"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return AiCallOutcome.failure("Request interrupted");
        } catch (IOException e) {
            return AiCallOutcome.failure(e.getMessage() == null ? "Network error" : e.getMessage());
        }
    }

    static String buildGeminiPayload(String prompt, JsonObject responseSchema) {
        JsonObject textPart = new JsonObject();
        textPart.addProperty("text", prompt);

        JsonArray parts = new JsonArray();
        parts.add(textPart);

        JsonObject content = new JsonObject();
        content.add("parts", parts);

        JsonArray contents = new JsonArray();
        contents.add(content);

        JsonObject generationConfig = new JsonObject();
        generationConfig.addProperty("temperature", 0.2);
        generationConfig.addProperty("maxOutputTokens", MAX_OUTPUT_TOKENS);
        generationConfig.addProperty("responseMimeType", "application/json");
        if (responseSchema != null) {
            generationConfig.add("responseSchema", responseSchema);
        }

        JsonObject root = new JsonObject();
        root.add("contents", contents);
        root.add("generationConfig", generationConfig);
        return GSON.toJson(root);
    }

    static JsonObject buildStoryAnalysisSchema() {
        JsonObject props = new JsonObject();
        props.add("analystSummary", stringSchema());
        props.add("existingCoverage", stringArraySchema());
        props.add("coverageGaps", stringArraySchema());
        props.add("riskAreas", stringArraySchema());
        props.add("clarifyingQuestions", stringArraySchema());
        props.add("devTestabilityContract", stringArraySchema());
        props.add("recommendedCapability", stringSchema());
        props.add("recommendedFilename", stringSchema());
        props.add("featureContent", stringSchema());
        props.add("reusedSteps", stringArraySchema());
        props.add("newStepsNeeded", stringArraySchema());
        props.add("recommendedStepClassName", stringSchema());
        props.add("stepDefinitionJava", stringSchema());

        JsonArray required = new JsonArray();
        for (String key : props.keySet()) {
            required.add(key);
        }

        JsonObject schema = new JsonObject();
        schema.addProperty("type", "OBJECT");
        schema.add("properties", props);
        schema.add("required", required);
        return schema;
    }

    static JsonObject buildTriageSchema() {
        JsonObject props = new JsonObject();
        props.add("verdict", stringSchema());
        props.add("executiveSummary", stringSchema());
        props.add("keyFindings", stringArraySchema());
        props.add("defectDrafts", stringArraySchema());
        props.add("unbuiltFeatures", stringArraySchema());
        props.add("locatorMaintenanceActions", stringArraySchema());
        props.add("nextSteps", stringArraySchema());

        JsonArray required = new JsonArray();
        for (String key : props.keySet()) {
            required.add(key);
        }

        JsonObject schema = new JsonObject();
        schema.addProperty("type", "OBJECT");
        schema.add("properties", props);
        schema.add("required", required);
        return schema;
    }

    private static JsonObject stringSchema() {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "STRING");
        return obj;
    }

    private static JsonObject stringArraySchema() {
        JsonObject obj = new JsonObject();
        obj.addProperty("type", "ARRAY");
        obj.add("items", stringSchema());
        return obj;
    }

    static Optional<String> extractTextFromGeminiBody(String body) {
        if (body == null || body.isBlank()) {
            return Optional.empty();
        }
        try {
            JsonObject root = GSON.fromJson(body, JsonObject.class);
            JsonArray candidates = root.getAsJsonArray("candidates");
            if (candidates == null || candidates.isEmpty()) {
                return Optional.empty();
            }
            JsonObject content = candidates.get(0).getAsJsonObject().getAsJsonObject("content");
            if (content == null) {
                return Optional.empty();
            }
            JsonArray parts = content.getAsJsonArray("parts");
            if (parts == null || parts.isEmpty()) {
                return Optional.empty();
            }

            String fallbackText = "";
            for (JsonElement element : parts) {
                if (!element.isJsonObject()) {
                    continue;
                }
                JsonObject part = element.getAsJsonObject();
                boolean isThought = part.has("thought")
                        && part.get("thought").isJsonPrimitive()
                        && part.get("thought").getAsBoolean();
                String text = stringField(part, "text");
                if (text.isBlank()) {
                    continue;
                }
                if (!isThought) {
                    return Optional.of(extractJsonObject(stripMarkdownFences(text)));
                }
                fallbackText = text;
            }
            return fallbackText.isBlank()
                    ? Optional.empty()
                    : Optional.of(extractJsonObject(stripMarkdownFences(fallbackText)));
        } catch (JsonParseException | IllegalStateException | NullPointerException e) {
            return Optional.empty();
        }
    }

    static Optional<StoryAnalysisResult> parseStoryAnalysis(String jsonText, String engine) {
        return parseStoryAnalysis(jsonText, engine, null, null);
    }

    static Optional<StoryAnalysisResult> parseStoryAnalysis(
            String jsonText,
            String engine,
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace) {
        try {
            JsonObject obj = GSON.fromJson(extractJsonObject(stripMarkdownFences(jsonText)), JsonObject.class);
            if (obj == null) {
                return Optional.empty();
            }
            String featureContent = stringField(obj, "featureContent");
            if (featureContent.isBlank()) {
                return Optional.empty();
            }
            String storyTag = request == null ? "" : DevContextParser.normalizeStoryTag(request.storyId());
            if (!storyTag.isBlank() && !featureContent.contains(storyTag)) {
                featureContent = storyTag + "\n" + featureContent;
            }
            boolean readyForQa = isReadyForQa(request);
            ExtractedHooks hooks = request == null
                    ? new ExtractedHooks(List.of(), List.of(), List.of())
                    : DevContextParser.extract(request.devContext());
            List<AnalystModels.StepPattern> existingSteps = workspace == null
                    ? List.of()
                    : workspace.stepPatterns();

            String filename = defaultIfBlank(stringField(obj, "recommendedFilename"), "new_story.feature");
            List<String> reusedSteps = new ArrayList<>(stringList(obj, "reusedSteps"));
            List<String> newSteps = new ArrayList<>();
            for (String candidateStep : stringList(obj, "newStepsNeeded")) {
                if (StepDefinitionScaffolder.isAlreadyDefined(candidateStep, existingSteps)) {
                    if (!reusedSteps.contains(candidateStep)) {
                        reusedSteps.add(candidateStep);
                    }
                } else {
                    newSteps.add(candidateStep);
                }
            }
            String stepClass = stringField(obj, "recommendedStepClassName");
            String stepJava = stringField(obj, "stepDefinitionJava");
            if (!newSteps.isEmpty() && stepJava.isBlank()) {
                stepClass = StepDefinitionScaffolder.toStepClassName(
                        stepClass.isBlank() ? filename : stepClass);
                stepJava = StepDefinitionScaffolder.scaffoldClass(
                        stepClass, newSteps, hooks, readyForQa, existingSteps);
            }
            List<String> devContract = stringList(obj, "devTestabilityContract");
            if (devContract.isEmpty() && !hooks.isEmpty()) {
                devContract = hooks.summaryLines();
            }
            return Optional.of(new StoryAnalysisResult(
                    engine,
                    stringField(obj, "analystSummary"),
                    stringList(obj, "existingCoverage"),
                    stringList(obj, "coverageGaps"),
                    stringList(obj, "riskAreas"),
                    stringList(obj, "clarifyingQuestions"),
                    devContract,
                    defaultIfBlank(stringField(obj, "recommendedCapability"), "shopping"),
                    filename,
                    featureContent,
                    reusedSteps,
                    newSteps,
                    stepClass,
                    stepJava
            ));
        } catch (JsonParseException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    static Optional<TriageReport> parseTriageReport(String jsonText, String engine) {
        return parseTriageReport(jsonText, engine, "Full Suite");
    }

    static Optional<TriageReport> parseTriageReport(String jsonText, String engine, String scopeLabel) {
        try {
            JsonObject obj = GSON.fromJson(extractJsonObject(stripMarkdownFences(jsonText)), JsonObject.class);
            if (obj == null) {
                return Optional.empty();
            }
            String summary = stringField(obj, "executiveSummary");
            if (summary.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new TriageReport(
                    engine,
                    scopeLabel,
                    defaultIfBlank(stringField(obj, "verdict"), "GO WITH WARNINGS"),
                    summary,
                    stringList(obj, "keyFindings"),
                    stringList(obj, "defectDrafts"),
                    stringList(obj, "unbuiltFeatures"),
                    stringList(obj, "locatorMaintenanceActions"),
                    stringList(obj, "nextSteps")
            ));
        } catch (JsonParseException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    private static String buildStoryAnalysisPrompt(StoryAnalysisRequest request, WorkspaceSnapshot workspace) {
        String existingFeatures = workspace.features().stream()
                .map(f -> "- " + f.relativePath() + " (" + f.featureTitle() + "): "
                        + String.join("; ", f.scenarios()))
                .collect(Collectors.joining("\n"));

        String existingSteps = workspace.stepPatterns().stream()
                .map(s -> "- @" + s.keyword() + "(\"" + s.expression() + "\")")
                .collect(Collectors.joining("\n"));

        String capabilityHint = defaultIfBlank(request.capability(), "shopping");
        String targetUrl = defaultIfBlank(request.targetUrl(), "https://www.saucedemo.com");
        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        boolean readyForQa = isReadyForQa(request);
        String stageLabel = readyForQa
                ? "READY IN QA ENV (Dev Handoff — build is deployed; write LIVE @automated Screenplay steps)"
                : "IN REFINEMENT / IN DEV (Shift-Left — tag @pending and define Dev data-test contract)";
        ExtractedHooks hooks = DevContextParser.extract(request.devContext());
        String devContextText = request.devContext() == null || request.devContext().isBlank()
                ? "(none supplied)"
                : truncate(request.devContext().trim(), 4000);
        String extractedHooksText = hooks.isEmpty()
                ? "(none extracted)"
                : String.join("\n- ", hooks.summaryLines());

        return """
                You are a Senior QA Test Analyst and Serenity BDD Automation Engineer working in an Agile sprint.
                Thoroughly analyze EVERY SINGLE acceptance criterion in the user's requirements below.

                Target application URL: %s
                Suggested capability folder: %s
                Sprint / Story tag: %s
                Workflow stage: %s

                User Story / Acceptance Criteria:
                %s

                Dev Handoff Context (PR diff / HTML / JSX / OpenAPI supplied by developer):
                %s

                Verified hooks extracted from Dev Handoff Context:
                - %s

                Existing .feature files and scenarios in this repository:
                %s

                Existing Cucumber step definitions (reuse exact phrasing ONLY where it truly fits an AC):
                %s

                Available Screenplay UI classes you may import if writing UI steps:
                - automation.ui.LoginForm (USERNAME_FIELD, PASSWORD_FIELD, LOGIN_BUTTON, ERROR_BANNER)
                - automation.ui.InventoryPage (PAGE_TITLE, PRODUCT_NAMES, PRODUCT_PRICES, PRODUCT_TITLE_LINK_FOR)
                - automation.ui.ProductDetailPage (PRODUCT_NAME, PRODUCT_DESCRIPTION, PRODUCT_PRICE, ADD_TO_CART_BUTTON)
                - automation.ui.CartPage (CART_ITEM_NAMES, CHECKOUT_BUTTON, CONTINUE_SHOPPING_BUTTON)
                - automation.ui.CheckoutPage (FIRST_NAME_FIELD, LAST_NAME_FIELD, POSTAL_CODE_FIELD, FINISH_BUTTON)
                - automation.ui.HeaderBar (MENU_BUTTON, LOGOUT_LINK, CART_LINK, CART_BADGE)

                CRITICAL TEST ANALYST RULES:
                1. COVER EVERY ACCEPTANCE CRITERION explicitly! Include the Sprint/Story tag (%s) on the Feature if set.
                2. Populate devTestabilityContract with concrete data-test attributes or API endpoints for Dev:
                   - In 'IN REFINEMENT / IN DEV' stage: recommend exact data-test='...' / endpoint hooks Dev should add.
                   - In 'READY IN QA ENV' stage: confirm hooks found in Dev Handoff Context and flag any missing hooks.
                3. Stage behavior:
                   - In 'IN REFINEMENT / IN DEV' stage: tag unbuilt scenarios @pending and use
                     automation.support.FeatureAvailability.requireNotYetBuilt(featureName, reason) in Java steps.
                   - In 'READY IN QA ENV' stage: tag scenarios @automated and wire REAL Serenity Screenplay code
                     (SelfHealingTarget, Click, Enter, WaitUntil, Ensure) targeting the exact selectors from Dev Context
                     and existing automation.ui.* classes!
                4. Generated Java step definitions must be compilable Java 17 in package automation.stepdefinitions
                   (max line length 120 chars, no star/unused imports, 4-space indentation, PascalCase *Steps).
                5. If ALL steps reuse existing definitions, set newStepsNeeded to [] and stepDefinitionJava to "".
                """.formatted(
                targetUrl,
                capabilityHint,
                storyTag.isBlank() ? "(none)" : storyTag,
                stageLabel,
                request.story().trim(),
                devContextText,
                extractedHooksText,
                existingFeatures,
                existingSteps,
                storyTag.isBlank() ? "none" : storyTag
        );
    }

    private static String buildTriagePrompt(WorkspaceSnapshot workspace, String scopeLabel) {
        SerenityRunSummary run = workspace.latestRun();
        String outcomes = run.outcomes().stream()
                .map(o -> "- [" + o.result() + "] " + o.featureName() + " :: " + o.name()
                        + (o.errorMessage().isBlank() ? "" : " | Error: " + o.errorMessage()))
                .collect(Collectors.joining("\n"));

        String healings = workspace.healingEvents().stream()
                .map(h -> "- Target '" + h.targetName() + "' healed via " + h.strategy()
                        + " (confidence=" + h.confidence() + "): "
                        + h.failedLocator() + " -> " + h.healedLocator() + " on " + h.pageUrl())
                .collect(Collectors.joining("\n"));

        return """
                You are a Senior QA Test Analyst preparing a Release Readiness & Triage Report
                from a Serenity BDD automated test run and self-healing telemetry.

                Sign-Off Scope: %s
                Latest Run Totals: total=%d, passed=%d, failed=%d, broken=%d, pending=%d
                Outcomes:
                %s

                Self-Healing Events:
                %s

                Separate real product defects (FAILURE/ERROR/COMPROMISED -> defectDrafts) from
                not-yet-built backlog specs (PENDING/IGNORED/SKIPPED -> unbuiltFeatures).
                Verdict must be GO, GO WITH WARNINGS, or NO-GO.
                """.formatted(
                scopeLabel,
                run.total(),
                run.passed(),
                run.failed(),
                run.broken(),
                run.pending(),
                outcomes.isBlank() ? "(no test outcomes found yet)" : outcomes,
                healings.isBlank() ? "(none)" : healings
        );
    }

    StoryAnalysisResult localFallbackStoryAnalysis(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace) {
        return localFallbackStoryAnalysis(request, workspace, "Local mode");
    }

    StoryAnalysisResult localFallbackStoryAnalysis(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            String fallbackReason) {
        String story = request.story().trim();
        String lower = story.toLowerCase(Locale.ROOT);
        List<String> numberedCriteria = extractNumberedHeadings(story);

        List<String> storyKeywords = Arrays.stream(lower.split("[^a-z0-9]+"))
                .filter(w -> w.length() >= 4)
                .distinct()
                .toList();

        List<String> existingMatches = new ArrayList<>();
        for (FeatureSummary feature : workspace.features()) {
            for (String scenario : feature.scenarios()) {
                String lowerScenario = scenario.toLowerCase(Locale.ROOT);
                boolean overlaps = storyKeywords.stream().anyMatch(lowerScenario::contains);
                if (overlaps) {
                    existingMatches.add(feature.relativePath() + " -> " + scenario);
                }
            }
        }
        if (existingMatches.isEmpty()) {
            existingMatches.add("No existing automated scenarios cover this story yet.");
        }

        boolean isCustomTargetUrl = request.targetUrl() != null
                && !request.targetUrl().isBlank()
                && !request.targetUrl().toLowerCase(Locale.ROOT).contains("saucedemo");

        boolean isApiStory = !isCustomTargetUrl && (lower.contains("microservice") || lower.contains("openapi")
                || lower.contains("swagger") || lower.contains("get /health")
                || lower.contains("restassured") || lower.contains("api contract")
                || lower.contains("endpoint") || lower.contains("http 200")
                || lower.contains("jwt") || lower.contains("apis"));
        if (isApiStory) {
            return buildApiMicroservicesFallback(request, existingMatches, numberedCriteria, fallbackReason);
        }

        boolean hasComplexityAc = !isCustomTargetUrl && (lower.contains("complexity") || lower.contains("uppercase")
                || lower.contains("special character") || lower.contains("confirm password"));
        if (hasComplexityAc) {
            return buildDetailedPasswordComplexityFallback(request, existingMatches, numberedCriteria, fallbackReason);
        }

        if (isCustomTargetUrl || numberedCriteria.size() >= 2) {
            return buildGenericAcceptanceCriteriaFallback(
                    request, workspace, existingMatches, numberedCriteria, fallbackReason);
        }

        boolean isAuthStory = lower.contains("password") || lower.contains("login")
                || lower.contains("auth") || lower.contains("logout") || lower.contains("locked");
        boolean isSortStory = !isAuthStory && lower.contains("sort");

        String capability = isAuthStory ? "authentication"
                : defaultIfBlank(request.capability(), "shopping")
                        .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_");

        String firstLine = Arrays.stream(story.split("\\R"))
                .map(String::trim)
                .filter(line -> !line.isBlank())
                .findFirst()
                .orElse("New capability verification");
        String filename = toSnakeCase(firstLine) + ".feature";

        String featureContent;
        List<String> reusedSteps;
        if (isAuthStory) {
            featureContent = """
                    @authentication @generated
                    Feature: %s
                      As a shopper on SauceDemo
                      I want authentication and password rules enforced reliably
                      So that my account remains secure

                      Scenario: Password field masks user input on login
                        Given Colin is on the SauceDemo login page
                        Then he should see the password input is masked

                      @negative
                      Scenario Outline: Invalid or missing passwords are rejected
                        Given Colin is on the SauceDemo login page
                        When he attempts to log in with username "<username>" and password "<password>"
                        Then he should see the login error "<error>"

                        Examples:
                          | username      | password       | error                              |
                          | standard_user |                | Password is required               |
                          | standard_user | wrong_password | Username and password do not match |
                          | standard_user | SECRET_SAUCE   | Username and password do not match |
                    """.formatted(truncate(firstLine, 70));
            reusedSteps = List.of(
                    "Given Colin is on the SauceDemo login page",
                    "Then he should see the password input is masked",
                    "When he attempts to log in with username \"<username>\" and password \"<password>\"",
                    "Then he should see the login error \"<error>\""
            );
        } else if (isSortStory) {
            featureContent = """
                    @shopping @catalog @generated
                    Feature: %s
                      As a shopper on SauceDemo
                      I want product sorting to behave accurately
                      So that I can compare items reliably

                      Scenario Outline: Catalog sorts items accurately
                        Given Sarah is logged in as "a standard user"
                        When she sorts the products by "<order>"
                        Then she should see products ordered by "<order>"

                        Examples:
                          | order               |
                          | Name (A to Z)       |
                          | Price (low to high) |
                          | Price (high to low) |
                    """.formatted(truncate(firstLine, 70));
            reusedSteps = List.of(
                    "Given Sarah is logged in as \"a standard user\"",
                    "When she sorts the products by \"<order>\"",
                    "Then she should see products ordered by \"<order>\""
            );
        } else {
            featureContent = """
                    @%s @generated
                    Feature: %s
                      As a shopper on SauceDemo
                      I want cart and checkout flows to stay accurate
                      So that orders complete without errors

                      @smoke
                      Scenario: Shopper completes checkout with accurate totals
                        Given Sarah is logged in as "a standard user"
                        When she adds "Sauce Labs Backpack" to the shopping cart
                        And she opens the shopping cart
                        And she proceeds to checkout
                        And she submits checkout details:
                          | firstName | lastName | postalCode |
                          | Sarah     | Connor   | 90210      |
                        Then she should see an accurate order summary total
                        When she confirms the order
                        Then she should see the order confirmation "Thank you for your order!"

                      @negative
                      Scenario: Checkout rejects blank postal code
                        Given Sarah is logged in as "a standard user"
                        When she adds "Sauce Labs Backpack" to the shopping cart
                        And she opens the shopping cart
                        And she proceeds to checkout
                        And she submits checkout details with first name "Sarah", last name "Connor", and postal code ""
                        Then she should see the checkout error "Postal Code is required"
                    """.formatted(capability, truncate(firstLine, 70));
            reusedSteps = List.of(
                    "Given Sarah is logged in as \"a standard user\"",
                    "When she adds \"Sauce Labs Backpack\" to the shopping cart",
                    "And she opens the shopping cart",
                    "And she proceeds to checkout",
                    "Then she should see an accurate order summary total",
                    "Then she should see the checkout error \"Postal Code is required\""
            );
        }

        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        if (!storyTag.isBlank()) {
            featureContent = storyTag + "\n" + featureContent;
        }

        return new StoryAnalysisResult(
                "Local Fallback (" + fallbackReason + ")",
                "Generated immediately runnable Gherkin reusing existing Screenplay step definitions "
                        + "(checked against " + workspace.features().size() + " feature files and "
                        + workspace.stepPatterns().size() + " step patterns).",
                existingMatches,
                List.of(
                        "Verify case-sensitivity, whitespace trimming, and empty-input error feedback.",
                        "Confirm state persistence after page reload or session timeout.",
                        "Test non-standard accounts (locked-out, problem user, performance glitch user)."
                ),
                List.of(
                        "Authentication or checkout validation regressions across browsers.",
                        "Sensitive values leaking into logs or Serenity reports.",
                        "Locator drift if UI data-test attributes change."
                ),
                List.of(
                        "What exact error copy should display for invalid or missing inputs?",
                        "Should inputs trim leading/trailing spaces automatically?",
                        "Are there rate-limiting or lockout thresholds after repeated failures?"
                ),
                List.of("Maintain existing data-test attributes on login, cart, and checkout forms."),
                capability,
                filename,
                featureContent,
                reusedSteps,
                List.of(),
                "",
                ""
        );
    }

    private static StoryAnalysisResult buildGenericAcceptanceCriteriaFallback(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            List<String> existingMatches,
            List<String> numberedCriteria,
            String fallbackReason) {
        String story = request.story().trim();
        String capability = defaultIfBlank(request.capability(), "shopping")
                .toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]+", "_");
        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        boolean readyForQa = isReadyForQa(request);
        ExtractedHooks hooks = DevContextParser.extract(request.devContext());

        List<AcSection> sections = parseAcSections(story);
        String featureTitle = sections.isEmpty()
                ? "Acceptance criteria verification"
                : truncate(sections.get(0).title(), 65);
        String filename = toSnakeCase(featureTitle) + ".feature";
        String stepClassName = StepDefinitionScaffolder.toStepClassName(filename);

        String stageTag = readyForQa ? "@stage:Ready_in_QA" : "@stage:In_Dev_Backlog";
        String storyScopedTag = storyTag.isBlank() ? "" : "@story:" + storyTag.substring(1);

        boolean isCustomTargetUrl = request.targetUrl() != null
                && !request.targetUrl().isBlank()
                && !request.targetUrl().toLowerCase(Locale.ROOT).contains("saucedemo");
        boolean mentionsApi = story.toLowerCase(Locale.ROOT).contains("get \"/")
                || story.toLowerCase(Locale.ROOT).contains("post \"/")
                || story.toLowerCase(Locale.ROOT).contains("http 200")
                || story.toLowerCase(Locale.ROOT).contains("endpoint");

        StringBuilder gherkin = new StringBuilder();
        gherkin.append("@").append(capability);
        if (mentionsApi) {
            gherkin.append(" @api");
        }
        if (!storyTag.isBlank()) {
            gherkin.append(" ").append(storyScopedTag).append(" ").append(storyTag);
        }
        gherkin.append(readyForQa ? " @automated " : " @generated ").append(stageTag).append("\n");
        gherkin.append("Feature: ").append(featureTitle).append("\n");
        gherkin.append(isCustomTargetUrl
                ? "  As a user of " + request.targetUrl().trim() + "\n"
                : "  As a SauceDemo shopper\n");
        gherkin.append("  I want all acceptance criteria verified end-to-end\n");
        gherkin.append("  So that new features ship without regressions\n");

        List<String> reusedSteps = new ArrayList<>();
        List<String> newSteps = new ArrayList<>();
        List<String> gaps = new ArrayList<>();
        List<String> devContract = new ArrayList<>(hooks.summaryLines());

        for (AcSection section : sections) {
            String lowerSection = (section.title() + " " + String.join(" ", section.steps()))
                    .toLowerCase(Locale.ROOT);
            boolean isUpcoming = !readyForQa || lowerSection.contains("upcoming")
                    || lowerSection.contains("future") || lowerSection.contains("not yet");

            gherkin.append("\n");
            if (isUpcoming) {
                gherkin.append("  @pending @stage:In_Dev_Backlog\n");
                gaps.add("AC" + section.number() + " (" + section.title()
                        + "): Tagged @pending for In-Dev sprint tracking; guarded via FeatureAvailability.");
            } else {
                gherkin.append("  @automated @stage:Ready_in_QA\n");
                gaps.add("AC" + section.number() + " (" + section.title()
                        + "): Ready in QA — wired against Dev handoff selectors where provided.");
            }
            if (hooks.isEmpty()) {
                devContract.add("Add data-test='" + DevContextParser.suggestDataTestSlug(section.title())
                        + "' for AC" + section.number() + " (" + section.title() + ")");
            }
            gherkin.append("  Scenario: AC").append(section.number())
                    .append(" - ").append(section.title()).append("\n");

            if (section.steps().isEmpty()) {
                String fallbackStep = "When Sarah verifies \"" + section.title().replace("\"", "") + "\"";
                gherkin.append("    ").append(fallbackStep).append("\n");
                newSteps.add(fallbackStep);
            } else {
                for (String step : section.steps()) {
                    String normalized = normalizeActorStep(step);
                    gherkin.append("    ").append(normalized).append("\n");
                    if (StepDefinitionScaffolder.isAlreadyDefined(normalized, workspace.stepPatterns())) {
                        reusedSteps.add(normalized);
                    } else {
                        newSteps.add(normalized);
                    }
                }
            }
        }

        String stepJava = StepDefinitionScaffolder.scaffoldClass(
                stepClassName, newSteps, hooks, readyForQa, workspace.stepPatterns());

        return new StoryAnalysisResult(
                "Local Fallback (" + fallbackReason + ")",
                "Parsed all " + sections.size() + " acceptance criteria in '"
                        + (readyForQa ? "Ready in QA Env" : "In Refinement / In Dev") + "' stage"
                        + (hooks.isEmpty() ? "" : " using " + hooks.summaryLines().size()
                        + " verified hook(s) from Dev Handoff Context")
                        + " and generated " + stepClassName + ".java (reusing "
                        + reusedSteps.size() + " existing step(s) with zero duplicates).",
                existingMatches,
                gaps,
                List.of(
                        "Ensure generated step methods use resilient data-test / SelfHealingTarget locators.",
                        "Verify state persistence across navigation and browser reloads.",
                        "Confirm Dev implemented every data-test hook listed in the Dev Testability Contract."
                ),
                List.of(
                        "Which of these acceptance criteria are deployed in the current QA build?",
                        "Are the agreed data-test attributes present on every interactive control?",
                        "Are there negative/error-state requirements for each scenario?"
                ),
                devContract,
                capability,
                filename,
                gherkin.toString(),
                reusedSteps,
                newSteps,
                newSteps.isEmpty() ? "" : stepClassName,
                stepJava
        );
    }

    private static List<AcSection> parseAcSections(String story) {
        List<AcSection> sections = new ArrayList<>();
        AcSection current = null;
        List<String> looseSteps = new ArrayList<>();
        String looseHeading = "";
        for (String rawLine : story.split("\\R")) {
            String trimmed = rawLine.trim();
            if (trimmed.isBlank()) {
                continue;
            }
            Matcher heading = NUMBERED_HEADING.matcher(trimmed);
            if (heading.matches()) {
                current = new AcSection(heading.group(1), heading.group(2).trim(), new ArrayList<>());
                sections.add(current);
                continue;
            }
            String bullet = trimmed.replaceFirst("^[-*•]+\\s*", "").trim();
            boolean isGherkinStep = bullet.startsWith("Given ") || bullet.startsWith("When ")
                    || bullet.startsWith("Then ") || bullet.startsWith("And ")
                    || bullet.startsWith("But ");
            if (current != null && isGherkinStep) {
                current.steps().add(bullet);
            } else if (current == null && isGherkinStep) {
                looseSteps.add(bullet);
            } else if (current == null && looseHeading.isEmpty()
                    && !trimmed.toLowerCase(Locale.ROOT).startsWith("acceptance criteria")) {
                looseHeading = trimmed.replaceFirst("(?i)^(user story|scenario|feature):\\s*", "").trim();
            }
        }
        if (sections.isEmpty() && !looseSteps.isEmpty()) {
            sections.add(new AcSection(
                    "1",
                    looseHeading.isEmpty() ? "End-to-end acceptance criteria verification" : looseHeading,
                    looseSteps));
        }
        return sections;
    }

    private static String normalizeActorStep(String step) {
        return step
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+am\\b", "$1 Sarah is")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+have\\b", "$1 Sarah has")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+should\\b", "$1 Sarah should")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+open\\b", "$1 Sarah opens")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+visit\\b", "$1 Sarah visits")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+navigate\\b", "$1 Sarah navigates")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+click\\b", "$1 Sarah clicks")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+scroll\\b", "$1 Sarah scrolls")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+enter\\b", "$1 Sarah enters")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+type\\b", "$1 Sarah types")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+fill\\b", "$1 Sarah fills")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+select\\b", "$1 Sarah selects")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+submit\\b", "$1 Sarah submits")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+send\\b", "$1 Sarah sends")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+request\\b", "$1 Sarah requests")
                .replaceFirst("^(Given|When|Then|And|But)\\s+I\\s+", "$1 Sarah ");
    }

    private record AcSection(String number, String title, List<String> steps) {
    }

    private static StoryAnalysisResult buildApiMicroservicesFallback(
            StoryAnalysisRequest request,
            List<String> existingMatches,
            List<String> numberedCriteria,
            String fallbackReason) {
        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        String featureTagLine = storyTag.isBlank()
                ? "@api @microservices"
                : "@api @microservices " + storyTag;
        String featureContent = featureTagLine + "\n" + """
                Feature: SauceDemo API and microservice verification
                  As a Developer
                  I want automated checks against the SauceDemo APIs and microservices
                  So that I can verify service health, contracts, auth, resilience, and latency before release

                  @automated @smoke
                  Scenario: AC1 & AC7 - Storefront endpoint responds with HTTP 200 within baseline latency
                    When the API client sends a GET request to the base storefront URL
                    Then the API should respond with HTTP 200 within 2000 ms

                  @pending @api
                  Scenario Outline: AC1 - Core microservices report healthy readiness payloads
                    Given the "<service>" microservice base URL is configured
                    When the API client requests GET "/health" on "<service>"
                    Then the service should return HTTP 200 with a healthy dependency payload

                    Examples:
                      | service   |
                      | auth      |
                      | inventory |
                      | cart      |
                      | checkout  |

                  @pending @api @security
                  Scenario Outline: AC2 - Auth API enforces valid tokens and rejects unauthorized access
                    Given the "auth" microservice base URL is configured
                    When the API client calls POST "/login" with "<account_case>"
                    Then the API should respond with HTTP <status> and standardized auth payload

                    Examples:
                      | account_case         | status |
                      | valid standard_user  | 200    |
                      | locked_out_user      | 403    |
                      | invalid credentials  | 401    |
                      | missing bearer token | 401    |

                  @pending @api @contract
                  Scenario Outline: AC3 - Microservice responses conform to OpenAPI JSON schema contracts
                    Given the "<service>" microservice base URL is configured
                    When the API client requests "<method>" "<path>" on "<service>"
                    Then the response Content-Type should be "application/json" and match the OpenAPI schema

                    Examples:
                      | service   | method | path      |
                      | inventory | GET    | /products |
                      | cart      | POST   | /cart     |
                      | checkout  | POST   | /orders   |

                  @pending @api @e2e
                  Scenario: AC4 - Authenticated CRUD flow persists cart and checkout totals consistently
                    Given an authenticated API session for "standard_user"
                    When the API client fetches inventory, updates cart items, and submits an order
                    Then create, read, update, and delete operations should return 200, 201, or 204 consistently

                  @pending @api @resilience
                  Scenario: AC5 - Upstream checkout degrades gracefully when a downstream dependency fails
                    Given a downstream payment or inventory service returns HTTP 503
                    When the API client submits a checkout order
                    Then the upstream service should return HTTP 502, 503, or 504 with zero orphaned charges

                  @pending @api @negative
                  Scenario Outline: AC6 - Invalid API payloads return 400 or 404 and never 500
                    Given the "<service>" microservice base URL is configured
                    When the API client sends invalid input "<invalid_case>" to "<service>"
                    Then the API should return HTTP <status> with a structured error code

                    Examples:
                      | service   | invalid_case       | status |
                      | cart      | malformed JSON     | 400    |
                      | cart      | negative quantity  | 400    |
                      | inventory | nonexistent itemId | 404    |

                  @pending @api @performance
                  Scenario: AC7 & AC8 - Baseline API calls meet p95 latency SLAs and emit CI telemetry
                    Given the "inventory" microservice base URL is configured
                    When the API client executes baseline read requests with correlation IDs
                    Then p95 latency should stay under 300 ms with zero unexpected 5xx responses
                """;

        String stepJava = """
                package automation.stepdefinitions;

                import automation.support.FeatureAvailability;
                import io.cucumber.java.en.Given;
                import io.cucumber.java.en.Then;
                import io.cucumber.java.en.When;
                import net.serenitybdd.core.Serenity;

                import java.io.IOException;
                import java.net.URI;
                import java.net.http.HttpClient;
                import java.net.http.HttpRequest;
                import java.net.http.HttpResponse;
                import java.time.Duration;

                import static org.junit.jupiter.api.Assertions.assertEquals;
                import static org.junit.jupiter.api.Assertions.assertTrue;

                public class ApiMicroserviceSteps {

                    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(10))
                            .build();

                    private int lastStatusCode;
                    private long lastDurationMs;

                    @When("the API client sends a GET request to the base storefront URL")
                    public void sendGetToBaseStorefrontUrl() throws IOException, InterruptedException {
                        String baseUrl = System.getProperty("webdriver.base.url", "https://www.saucedemo.com");
                        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl))
                                .timeout(Duration.ofSeconds(10))
                                .GET()
                                .build();
                        long start = System.nanoTime();
                        HttpResponse<Void> response = HTTP_CLIENT.send(
                                request, HttpResponse.BodyHandlers.discarding());
                        lastDurationMs = (System.nanoTime() - start) / 1_000_000L;
                        lastStatusCode = response.statusCode();
                        Serenity.recordReportData()
                                .withTitle("HTTP Probe: GET " + baseUrl)
                                .andContents("Status: " + lastStatusCode + "\\nLatency: " + lastDurationMs + " ms");
                    }

                    @Then("the API should respond with HTTP {int} within {long} ms")
                    public void verifyStatusAndLatency(int expectedStatus, long maxLatencyMs) {
                        assertEquals(expectedStatus, lastStatusCode);
                        assertTrue(lastDurationMs <= maxLatencyMs,
                                "Expected latency <= " + maxLatencyMs + " ms but took " + lastDurationMs + " ms");
                    }

                    @Given("the {string} microservice base URL is configured")
                    public void verifyMicroserviceConfigured(String service) {
                        String propKey = "api." + service + ".base.url";
                        String configured = System.getProperty(propKey);
                        if (configured == null || configured.isBlank()) {
                            FeatureAvailability.requireNotYetBuilt(
                                    service + " microservice API",
                                    "Public SauceDemo is a static SPA with no backend REST APIs; "
                                            + "pass -D" + propKey + "=https://... once deployed"
                            );
                        }
                    }

                    @Given("an authenticated API session for {string}")
                    public void authenticatedApiSession(String username) {
                        FeatureAvailability.requireNotYetBuilt(
                                "Auth REST API",
                                "Configure -Dapi.auth.base.url to obtain JWT token for " + username
                        );
                    }

                    @Given("a downstream payment or inventory service returns HTTP {int}")
                    public void simulateDownstreamFault(int statusCode) {
                        FeatureAvailability.requireNotYetBuilt(
                                "Microservice Fault Injection",
                                "Requires WireMock/Toxiproxy or staging chaos endpoint returning HTTP " + statusCode
                        );
                    }

                    @When("the API client requests GET {string} on {string}")
                    public void requestHealthEndpoint(String path, String service) {
                        FeatureAvailability.requireNotYetBuilt(
                                service + " " + path, "Awaiting microservice deployment");
                    }

                    @When("the API client calls POST {string} with {string}")
                    public void callAuthLogin(String path, String accountCase) {
                        FeatureAvailability.requireNotYetBuilt("Auth " + path, "Case: " + accountCase);
                    }

                    @When("the API client requests {string} {string} on {string}")
                    public void callContractEndpoint(String method, String path, String service) {
                        FeatureAvailability.requireNotYetBuilt(service + " " + method + " " + path, "OpenAPI contract");
                    }

                    @When("the API client fetches inventory, updates cart items, and submits an order")
                    public void executeCrudJourney() {
                        FeatureAvailability.requireNotYetBuilt("API CRUD Journey", "Awaiting backend microservices");
                    }

                    @When("the API client submits a checkout order")
                    public void submitCheckoutOrder() {
                        FeatureAvailability.requireNotYetBuilt("Checkout API", "Awaiting checkout microservice");
                    }

                    @When("the API client sends invalid input {string} to {string}")
                    public void sendInvalidInput(String invalidCase, String service) {
                        FeatureAvailability.requireNotYetBuilt(service + " validation", "Case: " + invalidCase);
                    }

                    @When("the API client executes baseline read requests with correlation IDs")
                    public void executeBaselineReadRequests() {
                        FeatureAvailability.requireNotYetBuilt("API Latency SLA", "Awaiting inventory microservice");
                    }

                    @Then("the service should return HTTP {int} with a healthy dependency payload")
                    public void assertHealthyPayload(int expectedStatus) {
                        FeatureAvailability.requireNotYetBuilt("Health assertion", "Expected HTTP " + expectedStatus);
                    }

                    @Then("the API should respond with HTTP {int} and standardized auth payload")
                    public void assertAuthPayload(int expectedStatus) {
                        FeatureAvailability.requireNotYetBuilt("Auth assertion", "Expected HTTP " + expectedStatus);
                    }

                    @Then("the response Content-Type should be {string} and match the OpenAPI schema")
                    public void assertOpenApiContract(String contentType) {
                        FeatureAvailability.requireNotYetBuilt("Schema assertion", "Expected " + contentType);
                    }

                    @Then("create, read, update, and delete operations should return 200, 201, or 204 consistently")
                    public void assertCrudConsistency() {
                        FeatureAvailability.requireNotYetBuilt("CRUD consistency", "Awaiting backend microservices");
                    }

                    @Then("the upstream service should return HTTP 502, 503, or 504 with zero orphaned charges")
                    public void assertGracefulDegradation() {
                        FeatureAvailability.requireNotYetBuilt("Resilience assertion", "Awaiting fault-injection env");
                    }

                    @Then("the API should return HTTP {int} with a structured error code")
                    public void assertValidationError(int expectedStatus) {
                        FeatureAvailability.requireNotYetBuilt("Validation assertion", "Expected " + expectedStatus);
                    }

                    @Then("p95 latency should stay under {int} ms with zero unexpected 5xx responses")
                    public void assertP95Latency(int maxP95Ms) {
                        FeatureAvailability.requireNotYetBuilt("SLA assertion", "Target p95 < " + maxP95Ms + " ms");
                    }
                }
                """;

        return new StoryAnalysisResult(
                "Local Fallback (" + fallbackReason + ")",
                "Mapped all " + Math.max(8, numberedCriteria.size())
                        + " API & microservice acceptance criteria. Important Test Analyst finding: public "
                        + "www.saucedemo.com is a client-side static React SPA with no backend REST microservices "
                        + "(/health, /login, /products, /cart, /orders). Added a live HTTP 200 + latency probe "
                        + "(@automated) plus full @pending BDD specs and FeatureAvailability-guarded Java steps "
                        + "ready to point at real microservices via -Dapi.<service>.base.url.",
                existingMatches,
                List.of(
                        "AC1–AC6: Public SauceDemo exposes no backend REST microservices; backend service base URLs "
                                + "and OpenAPI specs are required to execute contract, auth, and CRUD checks.",
                        "AC3: Add RestAssured / serenity-screenplay-rest and JSON Schema Validator once OpenAPI "
                                + "specs are published.",
                        "AC5: Downstream fault injection (502/503/504, circuit breaker) requires WireMock or "
                                + "staging chaos tooling.",
                        "AC7: True p95 load testing under baseline traffic should run via k6/Gatling alongside "
                                + "functional API SLA assertions."
                ),
                List.of(
                        "Schema drift between OpenAPI spec and live microservice JSON payloads.",
                        "Orphaned payment charges or stock deductions during partial checkout failures.",
                        "Sensitive JWTs or stack traces leaking in 401/403/500 responses or CI logs."
                ),
                List.of(
                        "What are the staging/dev base URLs for Auth, Inventory, Cart, and Checkout microservices?",
                        "Where are the authoritative OpenAPI/Swagger specs hosted for contract validation?",
                        "What exact correlation ID header (e.g. X-Correlation-Id) and error schema standard are used?",
                        "Are test environments isolated so CRUD and fault-injection tests won't pollute shared data?"
                ),
                List.of(
                        "Expose GET /health returning HTTP 200 JSON on auth, inventory, cart, and checkout services",
                        "Publish OpenAPI 3.x schema for POST /login, GET /products, POST /cart, POST /orders",
                        "Return standardized error JSON with X-Correlation-Id header on 400/401/403/404/503"
                ),
                "api",
                "saucedemo_api_microservices.feature",
                featureContent,
                List.of(),
                List.of(
                        "When the API client sends a GET request to the base storefront URL",
                        "Then the API should respond with HTTP 200 within 2000 ms",
                        "Given the \"<service>\" microservice base URL is configured",
                        "When the API client requests GET \"/health\" on \"<service>\"",
                        "When the API client calls POST \"/login\" with \"<account_case>\"",
                        "When the API client requests \"<method>\" \"<path>\" on \"<service>\"",
                        "When the API client fetches inventory, updates cart items, and submits an order",
                        "When the API client sends invalid input \"<invalid_case>\" to \"<service>\""
                ),
                "ApiMicroserviceSteps",
                stepJava
        );
    }

    private static StoryAnalysisResult buildDetailedPasswordComplexityFallback(
            StoryAnalysisRequest request,
            List<String> existingMatches,
            List<String> numberedCriteria,
            String fallbackReason) {
        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        String featureTagLine = storyTag.isBlank()
                ? "@authentication @password-policy"
                : "@authentication @password-policy " + storyTag;
        String featureContent = featureTagLine + "\n" + """
                Feature: Password complexity, masking, confirmation, and security
                  As a user managing my account credentials
                  I want password complexity, masking, confirmation, and security rules enforced
                  So that accounts are protected against weak or exposed passwords

                  @automated
                  Scenario: AC5 - Password field masks characters by default on login
                    Given Colin is on the SauceDemo login page
                    Then he should see the password input is masked

                  @automated @negative
                  Scenario: AC6 - Empty password submission is blocked with required error
                    Given Colin is on the SauceDemo login page
                    When he attempts to log in with username "standard_user" and password ""
                    Then he should see the login error "Password is required"

                  @automated @security
                  Scenario: AC7 - Login page is served strictly over HTTPS
                    Given Colin is on the SauceDemo login page
                    Then he should be on an HTTPS page

                  @pending @registration @negative
                  Scenario Outline: AC1 & AC2 - Invalid password complexity rules block submission
                    Given Colin is on the registration or password update form
                    When he enters candidate password "<password>" and submits the password form
                    Then the password form should reject submission with "<expected_error>"

                    Examples:
                      | rule                | password         | expected_error                          |
                      | Too short (7 chars) | Ab1!xyz          | Minimum of 8 characters                 |
                      | Missing uppercase   | password1!       | At least 1 uppercase letter             |
                      | Missing lowercase   | PASSWORD1!       | At least 1 lowercase letter             |
                      | Missing number      | Password!@#      | At least 1 number                       |
                      | Missing special     | Password123      | At least 1 special character            |
                      | Leading whitespace  |  Password1!      | No leading or trailing whitespace       |
                      | Trailing whitespace | Password1!       | No leading or trailing whitespace       |

                  @pending @registration
                  Scenario: AC3 - Valid complex password is accepted
                    Given Colin is on the registration or password update form
                    When he enters candidate password "Str0ng!Pass2026" and submits the password form
                    Then the password update should succeed

                  @pending @registration @negative
                  Scenario: AC4 - Mismatched confirmation password blocks submission
                    Given Colin is on the registration or password update form
                    When he enters candidate password "Str0ng!Pass2026" and confirm password "Str0ng!Pass2027"
                    Then the password form should reject submission with "Passwords do not match"

                  @pending @registration
                  Scenario: AC5b - Password visibility toggle reveals and re-masks input
                    Given Colin is on the registration or password update form
                    When he toggles password visibility on and off
                    Then the password field should switch between visible text and masked input
                """;

        String stepJava = """
                package automation.stepdefinitions;

                import automation.support.FeatureAvailability;
                import io.cucumber.java.en.Given;
                import io.cucumber.java.en.Then;
                import io.cucumber.java.en.When;
                import net.serenitybdd.screenplay.Actor;
                import net.serenitybdd.screenplay.abilities.BrowseTheWeb;
                import net.serenitybdd.screenplay.ensure.Ensure;

                public class PasswordPolicySteps {

                    private static final String REGISTRATION_FEATURE = "Registration / Password Update Form";

                    @Then("{actor} should be on an HTTPS page")
                    public void actorShouldBeOnAnHttpsPage(Actor actor) {
                        String currentUrl = BrowseTheWeb.as(actor).getDriver().getCurrentUrl();
                        actor.attemptsTo(
                                Ensure.that(currentUrl).startsWith("https://")
                        );
                    }

                    @Given("{actor} is on the registration or password update form")
                    public void actorIsOnRegistrationOrPasswordForm(Actor actor) {
                        FeatureAvailability.requireNotYetBuilt(
                                REGISTRATION_FEATURE,
                                "Registration/password update form is not yet built on SauceDemo"
                        );
                    }

                    @When("{actor} enters candidate password {string} and submits the password form")
                    public void actorEntersCandidatePasswordAndSubmits(Actor actor, String candidatePassword) {
                        FeatureAvailability.requireNotYetBuilt(
                                REGISTRATION_FEATURE,
                                "Wire to registration form locators once UI is available"
                        );
                    }

                    @When("{actor} enters candidate password {string} and confirm password {string}")
                    public void actorEntersPasswordAndConfirmPassword(
                            Actor actor,
                            String candidatePassword,
                            String confirmPassword) {
                        FeatureAvailability.requireNotYetBuilt(
                                REGISTRATION_FEATURE,
                                "Wire to confirm password field once UI is available"
                        );
                    }

                    @When("{actor} toggles password visibility on and off")
                    public void actorTogglesPasswordVisibility(Actor actor) {
                        FeatureAvailability.requireNotYetBuilt(
                                "Password Visibility Toggle",
                                "Wire to password visibility toggle once UI is available"
                        );
                    }

                    @Then("the password form should reject submission with {string}")
                    public void passwordFormShouldRejectWith(String expectedError) {
                        FeatureAvailability.requireNotYetBuilt(
                                REGISTRATION_FEATURE,
                                "Assert validation error banner contains: " + expectedError
                        );
                    }

                    @Then("the password update should succeed")
                    public void passwordUpdateShouldSucceed() {
                        FeatureAvailability.requireNotYetBuilt(
                                REGISTRATION_FEATURE,
                                "Assert confirmation banner once registration/update UI exists"
                        );
                    }

                    @Then("the password field should switch between visible text and masked input")
                    public void passwordFieldShouldSwitchMasking() {
                        FeatureAvailability.requireNotYetBuilt(
                                "Password Visibility Toggle",
                                "Assert input type toggles between 'text' and 'password'"
                        );
                    }
                }
                """;

        return new StoryAnalysisResult(
                "Local Fallback (" + fallbackReason + ")",
                "Mapped all " + Math.max(7, numberedCriteria.size())
                        + " acceptance criteria. AC5 (masking), AC6 (empty password), and AC7 (HTTPS) are "
                        + "immediately automatable on SauceDemo; AC1–AC4 and AC5b require a registration or "
                        + "password-update form (not present on SauceDemo) and are tagged @pending with scaffolded "
                        + "Java steps; AC7 one-way hashing requires backend/security audit verification.",
                existingMatches,
                List.of(
                        "AC1–AC3: SauceDemo has no registration or password update UI—complexity rules cannot be "
                                + "executed via UI until that form exists.",
                        "AC4: No Confirm Password field exists on SauceDemo.",
                        "AC5b: No show/hide password visibility toggle exists on SauceDemo.",
                        "AC7: One-way password hashing (Argon2/bcrypt) must be verified via backend/DB/security tests."
                ),
                List.of(
                        "Boundary length bugs at exactly 7, 8, 64, and 65 characters.",
                        "Unicode/emoji or internal vs. leading/trailing whitespace handling.",
                        "Plaintext password leakage in browser history, server logs, or test reports."
                ),
                List.of(
                        "What is the exact maximum password length (64, 72 for bcrypt, or 128)?",
                        "Which exact special characters are allowed and are internal spaces permitted?",
                        "Should validation trigger on blur, on keystroke, or only on form submit?",
                        "What is the exact URL/route for the registration and password-update forms?"
                ),
                List.of(
                        "Add data-test='register-password' and data-test='register-confirm-password' inputs",
                        "Add data-test='password-visibility-toggle' button switching input type text/password",
                        "Add data-test='password-error' banner with specific rule-violation messages"
                ),
                "authentication",
                "password_policy.feature",
                featureContent,
                List.of(
                        "Given Colin is on the SauceDemo login page",
                        "Then he should see the password input is masked",
                        "When he attempts to log in with username \"standard_user\" and password \"\"",
                        "Then he should see the login error \"Password is required\""
                ),
                List.of(
                        "Then he should be on an HTTPS page",
                        "Given Colin is on the registration or password update form",
                        "When he enters candidate password \"<password>\" and submits the password form",
                        "When he enters candidate password \"...\" and confirm password \"...\"",
                        "When he toggles password visibility on and off",
                        "Then the password form should reject submission with \"<expected_error>\"",
                        "Then the password update should succeed",
                        "Then the password field should switch between visible text and masked input"
                ),
                "PasswordPolicySteps",
                stepJava
        );
    }

    TriageReport localFallbackTriage(WorkspaceSnapshot workspace) {
        return localFallbackTriage(workspace, "Local mode", "Full Suite");
    }

    TriageReport localFallbackTriage(WorkspaceSnapshot workspace, String fallbackReason, String scopeLabel) {
        SerenityRunSummary run = workspace.latestRun();
        List<HealingRecord> healings = workspace.healingEvents();

        String verdict;
        if (run.total() == 0 || run.failed() > 0 || run.broken() > 0) {
            verdict = "NO-GO";
        } else if (!healings.isEmpty()) {
            verdict = "GO WITH WARNINGS";
        } else {
            verdict = "GO";
        }

        List<String> findings = new ArrayList<>();
        findings.add("Executed " + run.total() + " scenario(s): "
                + run.passed() + " passed, " + run.failed() + " failed, "
                + run.broken() + " broken, " + run.pending() + " pending/not-yet-built.");
        if (!healings.isEmpty()) {
            findings.add(healings.size() + " locator(s) required runtime self-healing and should be updated in code.");
        }

        List<String> defects = new ArrayList<>();
        List<String> unbuilt = new ArrayList<>();
        for (OutcomeSummary outcome : run.outcomes()) {
            if ("FAILURE".equals(outcome.result())
                    || "ERROR".equals(outcome.result())
                    || "COMPROMISED".equals(outcome.result())) {
                defects.add("[" + outcome.result() + "] " + outcome.featureName() + " - " + outcome.name()
                        + (outcome.errorMessage().isBlank() ? "" : ": " + outcome.errorMessage()));
            } else if (!"SUCCESS".equals(outcome.result())) {
                unbuilt.add("[" + outcome.result() + "] " + outcome.featureName() + " - " + outcome.name());
            }
        }

        List<String> maintenance = healings.stream()
                .map(h -> "Update '" + h.targetName() + "' primary locator from "
                        + h.failedLocator() + " to " + h.healedLocator()
                        + " (healed via " + h.strategy() + ", confidence " + h.confidence() + ").")
                .toList();

        List<String> nextSteps = new ArrayList<>();
        if (run.total() == 0) {
            nextSteps.add("Run the Serenity suite from the Test Runner tab to generate fresh test evidence.");
        }
        if (!defects.isEmpty()) {
            nextSteps.add("Investigate failing scenarios and attach Serenity screenshots to defect tickets.");
        }
        if (!unbuilt.isEmpty()) {
            nextSteps.add("Keep @pending specs linked to upcoming stories; run with -Dstrict.features=true "
                    + "before release once those features are deployed.");
        }
        if (!maintenance.isEmpty()) {
            nextSteps.add("Open a quick maintenance PR to replace stale locators surfaced by self-healing.");
        }
        if (nextSteps.isEmpty()) {
            nextSteps.add("Suite is clean—ready for release sign-off or expanding coverage with new stories.");
        }

        String summary = run.total() == 0
                ? "No Serenity test results found yet. Run a suite before issuing release sign-off."
                : String.format(
                        "Shipped features: %d passed, %d failed/broken. Backlog / not-yet-built specs: %d. "
                                + "Self-healing alerts: %d. Release recommendation: %s.",
                        run.passed(),
                        run.failed() + run.broken(),
                        run.pending(),
                        healings.size(),
                        verdict
                );

        return new TriageReport(
                "Local Fallback (" + fallbackReason + ")",
                scopeLabel,
                verdict,
                summary,
                findings,
                defects,
                unbuilt,
                maintenance,
                nextSteps
        );
    }

    static WorkspaceSnapshot filterWorkspaceByTag(WorkspaceSnapshot workspace, String rawTag) {
        String normalizedTag = DevContextParser.normalizeStoryTag(rawTag);
        if (normalizedTag.isBlank()) {
            return workspace;
        }
        SerenityRunSummary run = workspace.latestRun();
        List<OutcomeSummary> matching = run.outcomes().stream()
                .filter(o -> o.tags().stream().anyMatch(t -> t.equalsIgnoreCase(normalizedTag)))
                .toList();

        int passed = 0;
        int failed = 0;
        int broken = 0;
        int pending = 0;
        for (OutcomeSummary o : matching) {
            switch (o.result()) {
                case "SUCCESS" -> passed++;
                case "FAILURE" -> failed++;
                case "ERROR", "COMPROMISED" -> broken++;
                default -> pending++;
            }
        }
        SerenityRunSummary filteredRun = new SerenityRunSummary(
                matching.size(),
                passed,
                failed,
                broken,
                pending,
                run.interactiveReportAvailable(),
                run.singlePageReportAvailable(),
                matching
        );
        return new WorkspaceSnapshot(
                workspace.geminiConfigured(),
                workspace.geminiModel(),
                workspace.features(),
                workspace.stepPatterns(),
                workspace.availableTags(),
                filteredRun,
                workspace.healingEvents()
        );
    }

    private static boolean isReadyForQa(StoryAnalysisRequest request) {
        return request != null
                && request.stage() != null
                && "ready-for-qa".equalsIgnoreCase(request.stage().trim());
    }

    private static List<String> extractNumberedHeadings(String story) {
        List<String> headings = new ArrayList<>();
        for (String line : story.split("\\R")) {
            Matcher m = NUMBERED_HEADING.matcher(line);
            if (m.matches()) {
                headings.add(m.group(1) + ". " + m.group(2).trim());
            }
        }
        return headings;
    }

    private static String extractJsonObject(String text) {
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start >= 0 && end > start) {
            return text.substring(start, end + 1);
        }
        return text;
    }

    private static String extractApiError(String body) {
        if (body == null || body.isBlank()) {
            return "";
        }
        try {
            JsonObject root = GSON.fromJson(body, JsonObject.class);
            if (root != null && root.has("error") && root.get("error").isJsonObject()) {
                return truncate(stringField(root.getAsJsonObject("error"), "message"), 120);
            }
        } catch (JsonParseException | IllegalStateException ignored) {
            // Fall through
        }
        return truncate(body.replaceAll("\\s+", " "), 120);
    }

    private static Optional<String> apiKey() {
        String prop = System.getProperty("gemini.api.key");
        if (prop != null && !prop.isBlank()) {
            return Optional.of(prop.trim());
        }
        String env = System.getenv("GEMINI_API_KEY");
        if (env != null && !env.isBlank()) {
            return Optional.of(env.trim());
        }
        return Optional.empty();
    }

    private static String stripMarkdownFences(String text) {
        if (text != null && text.startsWith("```")) {
            int firstNewline = text.indexOf('\n');
            int lastFence = text.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return text.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return text == null ? "" : text.trim();
    }

    private static String stringField(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el == null || el.isJsonNull() ? "" : el.getAsString().trim();
    }

    private static List<String> stringList(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        if (el == null || !el.isJsonArray()) {
            return List.of();
        }
        List<String> list = new ArrayList<>();
        for (JsonElement item : el.getAsJsonArray()) {
            if (item != null && !item.isJsonNull()) {
                String value = item.getAsString().trim();
                if (!value.isBlank()) {
                    list.add(value);
                }
            }
        }
        return list;
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value.trim();
    }

    private static String truncate(String text, int maxLen) {
        return text.length() <= maxLen ? text : text.substring(0, maxLen).trim();
    }

    private static String toSnakeCase(String text) {
        String cleaned = text.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (cleaned.isBlank()) {
            return "generated_story";
        }
        return cleaned.length() > 40 ? cleaned.substring(0, 40).replaceAll("_+$", "") : cleaned;
    }

    private record AiCallOutcome(String modelUsed, String jsonText, String errorDetail) {
        static AiCallOutcome success(String model, String text) {
            return new AiCallOutcome(model, text, "");
        }

        static AiCallOutcome failure(String error) {
            return new AiCallOutcome("", null, error);
        }
    }
}
