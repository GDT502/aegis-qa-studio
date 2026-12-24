package automation.analyst;

import automation.analyst.AnalystModels.AnalystContribution;
import automation.analyst.AnalystModels.ScalingDecision;
import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.DevContextParser.ExtractedHooks;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MultiAnalystOrchestrator {

    private final GeminiAnalystClient client;
    private final ExecutorService executor;

    public MultiAnalystOrchestrator(GeminiAnalystClient client) {
        this.client = client;
        this.executor = Executors.newFixedThreadPool(4, runnable -> {
            Thread t = new Thread(runnable, "test-analyst-worker");
            t.setDaemon(true);
            return t;
        });
    }

    public StoryAnalysisResult analyze(StoryAnalysisRequest request, WorkspaceSnapshot workspace) {
        if (request == null || request.story() == null || request.story().isBlank()) {
            throw new IllegalArgumentException("Please enter a user story or acceptance criteria to analyze.");
        }

        ScalingDecision decision = WorkloadEvaluator.evaluateStory(request);
        if (decision.analystsActive() <= 1) {
            return runSingleAnalyst(request, workspace, decision);
        }

        boolean generalistMode = isGeneralist(request.analystOneRole()) && isGeneralist(request.analystTwoRole());
        AnalystPersona p1;
        AnalystPersona p2;
        StoryAnalysisRequest req1;
        StoryAnalysisRequest req2;

        if (generalistMode) {
            List<String> halves = WorkloadEvaluator.splitStoryIntoTwoHalves(request.story());
            boolean splitByAcs = !halves.get(0).equals(halves.get(1));
            p1 = new AnalystPersona(
                    "generalist-1",
                    "Alex (Analyst 1)",
                    "Full-Stack Test Analyst",
                    splitByAcs
                            ? "First half of ACs, core end-to-end flows & Dev data-test contract"
                            : "Core happy paths, primary ACs, step reuse & Dev data-test contract",
                    "You are a full-stack Test Analyst capable of UI, API, security, and edge-case testing. "
                            + "Own this first share of the story thoroughly while Analyst 2 handles the remaining "
                            + "share in parallel."
            );
            p2 = new AnalystPersona(
                    "generalist-2",
                    "Sam (Analyst 2)",
                    "Full-Stack Test Analyst (Elastic Jump-In)",
                    splitByAcs
                            ? "Second half of ACs, negative validation & cross-cutting edge cases"
                            : "Negative validation, security, boundary edge cases & failure resilience",
                    "You are a full-stack Test Analyst who jumped in to share a heavy workload. "
                            + "Own this second share of the story plus cross-cutting negative, boundary, and "
                            + "security edge cases without duplicating Analyst 1's scenarios."
            );
            req1 = withStoryText(request, halves.get(0));
            req2 = withStoryText(request, halves.get(1));
        } else {
            p1 = resolvePersona(request.analystOneRole(), "functional");
            p2 = resolvePersona(request.analystTwoRole(), "security");
            if (p1.key().equals(p2.key())) {
                p2 = "security".equals(p1.key())
                        ? resolvePersona("boundary", "boundary")
                        : resolvePersona("security", "security");
            }
            req1 = request;
            req2 = request;
        }

        AnalystPersona firstPersona = p1;
        AnalystPersona secondPersona = p2;
        StoryAnalysisRequest firstReq = req1;
        StoryAnalysisRequest secondReq = req2;

        CompletableFuture<AnalystRun> run1 = CompletableFuture.supplyAsync(
                () -> executePersona(firstPersona, "A1", firstReq, workspace, true), executor);
        CompletableFuture<AnalystRun> run2 = CompletableFuture.supplyAsync(
                () -> executePersona(secondPersona, "A2", secondReq, workspace, false), executor);

        AnalystRun res1 = run1.join();
        AnalystRun res2 = run2.join();

        return synthesize(request, workspace, res1, res2, decision);
    }

    private StoryAnalysisResult runSingleAnalyst(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            ScalingDecision decision) {
        long start = System.nanoTime();
        StoryAnalysisResult solo = client.analyzeStory(request, workspace);
        long durationMs = (System.nanoTime() - start) / 1_000_000L;
        List<String> scenarios = extractScenarioTitles(solo.featureContent());

        AnalystContribution soloContribution = new AnalystContribution(
                "A1",
                "Alex (Analyst 1)",
                "Full-Stack Test Analyst (Solo)",
                "Complete story analysis (Analyst 2 on standby — workload manageable by 1 analyst)",
                solo.engine(),
                durationMs,
                solo.analystSummary(),
                scenarios.size(),
                limitList(solo.coverageGaps(), 3),
                scenarios
        );

        return new StoryAnalysisResult(
                solo.engine(),
                solo.analystSummary(),
                solo.existingCoverage(),
                solo.coverageGaps(),
                solo.riskAreas(),
                solo.clarifyingQuestions(),
                solo.devTestabilityContract(),
                solo.recommendedCapability(),
                solo.recommendedFilename(),
                solo.featureContent(),
                solo.reusedSteps(),
                solo.newStepsNeeded(),
                solo.recommendedStepClassName(),
                solo.stepDefinitionJava(),
                List.of(soloContribution),
                decision
        );
    }

    private AnalystRun executePersona(
            AnalystPersona persona,
            String analystId,
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            boolean isPrimary) {
        long start = System.nanoTime();
        StoryAnalysisResult result;
        if (client.isConfigured()) {
            result = client.analyzeWithPersona(
                    request,
                    workspace,
                    persona.name(),
                    persona.assignedScope(),
                    persona.instructions()
            );
        } else {
            result = buildLocalPersonaResult(persona, request, workspace, isPrimary);
        }
        long durationMs = (System.nanoTime() - start) / 1_000_000L;
        return new AnalystRun(analystId, persona, result, durationMs);
    }

    private StoryAnalysisResult buildLocalPersonaResult(
            AnalystPersona persona,
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            boolean isPrimary) {
        if (isPrimary) {
            return client.localFallbackStoryAnalysis(request, workspace, "Local Elastic Team");
        }
        if ("generalist-2".equals(persona.key())
                && request.story() != null
                && request.story().matches("(?s).*\\d+\\.\\s+.*")) {
            return client.localFallbackStoryAnalysis(request, workspace, "Local Elastic Team");
        }

        String rawCap = request.capability() == null || request.capability().isBlank()
                ? "shopping"
                : request.capability().trim().toLowerCase(Locale.ROOT);
        String capability = rawCap.replaceAll("[^a-z0-9_-]+", "_").replaceAll("^_+|_+$", "");
        if (capability.isBlank()) {
            capability = "shopping";
        }
        boolean readyForQa = "ready-for-qa".equalsIgnoreCase(
                request.stage() == null ? "" : request.stage().trim());
        String stageTag = readyForQa ? "@automated @stage:Ready_in_QA" : "@pending @stage:In_Dev_Backlog";
        String storyTag = DevContextParser.normalizeStoryTag(request.storyId());
        String tagLine = storyTag.isBlank()
                ? "@" + capability + " @" + persona.key()
                : "@" + capability + " @story:" + storyTag.substring(1) + " " + storyTag + " @" + persona.key();

        String featureContent;
        List<String> gaps;
        List<String> risks;
        List<String> questions;
        List<String> contract;
        List<String> newSteps;

        switch (persona.key()) {
            case "security", "generalist-2" -> {
                featureContent = """
                        %s
                        Feature: Cross-cutting negative and security checks
                          As a Full-Stack Test Analyst
                          I want negative paths and security boundaries verified
                          So that edge cases do not leak into production

                          @automated @security @stage:Ready_in_QA
                          Scenario: Storefront enforces HTTPS transport security
                            Given Colin is on the SauceDemo login page
                            Then he should be on an HTTPS page

                          %s @security @negative
                          Scenario: Unauthenticated user cannot access protected sprint workflow directly
                            Given an unauthenticated visitor opens the protected feature URL directly
                            Then access should be denied and redirected to the login page
                        """.formatted(tagLine, stageTag);
                gaps = List.of("[Analyst 2] Verify authorization guards and negative paths on every new route.");
                risks = List.of(
                        "[Analyst 2] Sensitive inputs or tokens leaking into logs, URLs, or error payloads.",
                        "[Analyst 2] Broken access control allowing unauthenticated or locked-out users."
                );
                questions = List.of(
                        "[Analyst 2] Which user roles are authorized to trigger this new capability?",
                        "[Analyst 2] Are server-side checks enforcing the same rules as client-side UI validation?"
                );
                contract = List.of("[Analyst 2] Ensure error responses omit stack traces and internal IDs.");
                newSteps = List.of(
                        "Given an unauthenticated visitor opens the protected feature URL directly",
                        "Then access should be denied and redirected to the login page"
                );
            }
            case "boundary" -> {
                featureContent = """
                        %s
                        Feature: Boundary and negative input validation
                          As a Boundary Data Test Analyst
                          I want extreme, empty, and malformed inputs handled gracefully
                          So that edge cases never corrupt state or crash the UI

                          %s @negative @boundary
                          Scenario Outline: Boundary and malformed inputs display clear validation errors
                            Given Sarah is on the target sprint form
                            When she submits boundary input "<input_value>" for the story field
                            Then the form should block submission with a clear validation message

                            Examples:
                              | case                | input_value         |
                              | Blank whitespace    |                     |
                              | Special characters  | <script>alert(1)</> |
                              | Over-length string  | AAAAAAAAAA_65_CHARS |
                        """.formatted(tagLine, stageTag);
                gaps = List.of("[Boundary] Add min/max length, whitespace, and special-character boundary coverage.");
                risks = List.of(
                        "[Boundary] Double-click submission creating duplicate orders or records.",
                        "[Boundary] Leading/trailing spaces or unicode input breaking form validation."
                );
                questions = List.of(
                        "[Boundary] What are the exact min/max character and numeric limits?",
                        "[Boundary] Should the submit button disable while a request is in flight?"
                );
                contract = List.of("[Boundary] Add data-test='validation-error' for inline boundary feedback.");
                newSteps = List.of(
                        "Given Sarah is on the target sprint form",
                        "When she submits boundary input \"<input_value>\" for the story field",
                        "Then the form should block submission with a clear validation message"
                );
            }
            case "accessibility" -> {
                featureContent = """
                        %s
                        Feature: Accessibility and keyboard usability verification
                          As an Accessibility Test Analyst
                          I want keyboard navigation and accessible error states verified
                          So that all shoppers can complete the journey

                          %s @accessibility
                          Scenario: Interactive controls expose accessible labels and keyboard focus
                            Given Sarah is on the target sprint screen
                            When she navigates interactive controls using the keyboard
                            Then focus order and ARIA error announcements should remain accessible
                        """.formatted(tagLine, stageTag);
                gaps = List.of("[a11y] Verify keyboard-only traversal, ARIA roles, and screen-reader error alerts.");
                risks = List.of(
                        "[a11y] Missing aria-label or role attributes breaking assistive technologies.",
                        "[a11y] Error banners not announced via aria-live regions."
                );
                questions = List.of(
                        "[a11y] What WCAG level (AA/AAA) is required for this sprint release?",
                        "[a11y] Does focus move cleanly to the first invalid field on validation failure?"
                );
                contract = List.of("[a11y] Add aria-label and role='alert' to new interactive controls and errors.");
                newSteps = List.of(
                        "Given Sarah is on the target sprint screen",
                        "When she navigates interactive controls using the keyboard",
                        "Then focus order and ARIA error announcements should remain accessible"
                );
            }
            default -> {
                featureContent = """
                        %s
                        Feature: API and contract resilience checks
                          As an API Test Analyst
                          I want backend contracts and failure modes verified
                          So that UI and services stay aligned

                          %s @api @negative
                          Scenario: Downstream service failure returns graceful error without corrupting state
                            Given the backend service returns HTTP 503 for the sprint endpoint
                            When the client invokes the sprint operation
                            Then the application should surface a graceful retryable error
                        """.formatted(tagLine, stageTag);
                gaps = List.of("[API] Validate OpenAPI response schema and 4xx/5xx error handling.");
                risks = List.of("[API] Contract drift or unhandled 503 timeouts leaving inconsistent UI state.");
                questions = List.of("[API] What HTTP status codes and retry policies apply to this endpoint?");
                contract = List.of("[API] Publish OpenAPI schema and standardized error payload for this story.");
                newSteps = List.of(
                        "Given the backend service returns HTTP 503 for the sprint endpoint",
                        "When the client invokes the sprint operation",
                        "Then the application should surface a graceful retryable error"
                );
            }
        }

        return new StoryAnalysisResult(
                "Local Elastic Team (set GEMINI_API_KEY for Gemini AI)",
                persona.name() + " jumped in with a " + persona.specialty()
                        + " lens, adding complementary coverage in parallel.",
                List.of(),
                gaps,
                risks,
                questions,
                contract,
                capability,
                "specialist_" + persona.key() + ".feature",
                featureContent,
                List.of(),
                newSteps,
                "",
                ""
        );
    }

    private StoryAnalysisResult synthesize(
            StoryAnalysisRequest request,
            WorkspaceSnapshot workspace,
            AnalystRun first,
            AnalystRun second,
            ScalingDecision decision) {
        StoryAnalysisResult r1 = first.result();
        StoryAnalysisResult r2 = second.result();

        List<String> firstScenarios = extractScenarioTitles(r1.featureContent());
        List<String> secondScenarios = extractScenarioTitles(r2.featureContent());

        String mergedGherkin = mergeFeatureFiles(
                r1.featureContent(),
                first.persona().name() + " (" + first.persona().specialty() + ")",
                r2.featureContent(),
                second.persona().name() + " (" + second.persona().specialty() + ")"
        );

        List<String> existingCoverage = mergeUnique(r1.existingCoverage(), r2.existingCoverage());
        List<String> coverageGaps = mergeUnique(r1.coverageGaps(), r2.coverageGaps());
        List<String> riskAreas = mergeUnique(r1.riskAreas(), r2.riskAreas());
        List<String> questions = mergeUnique(r1.clarifyingQuestions(), r2.clarifyingQuestions());
        List<String> devContract = mergeUnique(r1.devTestabilityContract(), r2.devTestabilityContract());

        List<String> reusedSteps = new ArrayList<>(mergeUnique(r1.reusedSteps(), r2.reusedSteps()));
        List<String> rawNewSteps = mergeUnique(r1.newStepsNeeded(), r2.newStepsNeeded());
        List<String> deduplicatedNewSteps = new ArrayList<>();
        for (String step : rawNewSteps) {
            if (StepDefinitionScaffolder.isAlreadyDefined(step, workspace.stepPatterns())) {
                if (!reusedSteps.contains(step)) {
                    reusedSteps.add(step);
                }
            } else {
                deduplicatedNewSteps.add(step);
            }
        }

        String capability = r1.recommendedCapability();
        String filename = r1.recommendedFilename();
        String stepClassName = deduplicatedNewSteps.isEmpty()
                ? ""
                : StepDefinitionScaffolder.toStepClassName(filename);

        boolean readyForQa = "ready-for-qa".equalsIgnoreCase(
                request.stage() == null ? "" : request.stage().trim());
        ExtractedHooks hooks = DevContextParser.extract(request.devContext());
        String mergedJava = deduplicatedNewSteps.isEmpty()
                ? ""
                : StepDefinitionScaffolder.scaffoldClass(
                        stepClassName, deduplicatedNewSteps, hooks, readyForQa, workspace.stepPatterns());

        List<AnalystContribution> contributions = List.of(
                new AnalystContribution(
                        first.analystId(),
                        first.persona().name(),
                        first.persona().specialty(),
                        first.persona().assignedScope(),
                        r1.engine(),
                        first.durationMs(),
                        r1.analystSummary(),
                        firstScenarios.size(),
                        limitList(r1.coverageGaps(), 3),
                        firstScenarios
                ),
                new AnalystContribution(
                        second.analystId(),
                        second.persona().name(),
                        second.persona().specialty(),
                        second.persona().assignedScope(),
                        r2.engine(),
                        second.durationMs(),
                        r2.analystSummary(),
                        secondScenarios.size(),
                        limitList(mergeUnique(r2.coverageGaps(), r2.riskAreas()), 3),
                        secondScenarios
                )
        );

        String prefix = decision.autoScaled() ? "Auto-Scaled 2-Analyst Team" : "2-Analyst Parallel Team";
        String combinedEngine = prefix + " (" + r1.engine() + ")";

        String combinedSummary = String.format(
                "%s: %s authored %d scenario(s) and %s authored %d scenario(s) in parallel. "
                        + "Merged into %s with zero duplicate steps.",
                prefix,
                first.persona().name(),
                firstScenarios.size(),
                second.persona().name(),
                secondScenarios.size(),
                filename
        );

        return new StoryAnalysisResult(
                combinedEngine,
                combinedSummary,
                existingCoverage,
                coverageGaps,
                riskAreas,
                questions,
                devContract,
                capability,
                filename,
                mergedGherkin,
                reusedSteps,
                deduplicatedNewSteps,
                stepClassName,
                mergedJava,
                contributions,
                decision
        );
    }

    static String mergeFeatureFiles(
            String primaryFeature,
            String primaryAuthor,
            String secondaryFeature,
            String secondaryAuthor) {
        StringBuilder merged = new StringBuilder();
        String trimmedPrimary = primaryFeature == null
                ? ""
                : primaryFeature.replace("\r\n", "\n").replace("\r", "\n").trim();
        int firstScenarioIdx = findFirstScenarioStart(trimmedPrimary);
        if (firstScenarioIdx > 0) {
            merged.append(trimmedPrimary, 0, firstScenarioIdx).append("\n");
            merged.append("  # === Authored by ").append(primaryAuthor).append(" ===\n");
            merged.append(trimmedPrimary.substring(firstScenarioIdx)).append("\n");
        } else {
            merged.append(trimmedPrimary).append("\n");
        }

        String normalizedSecondary = secondaryFeature == null
                ? ""
                : secondaryFeature.replace("\r\n", "\n").replace("\r", "\n");
        String secondaryScenarios = extractScenarioSection(normalizedSecondary);
        if (!secondaryScenarios.isBlank()) {
            merged.append("\n  # === Authored by ").append(secondaryAuthor).append(" ===\n");
            merged.append(secondaryScenarios).append("\n");
        }
        return merged.toString();
    }

    private static boolean isGeneralist(String role) {
        return role == null || role.isBlank() || "generalist".equalsIgnoreCase(role.trim());
    }

    private static StoryAnalysisRequest withStoryText(StoryAnalysisRequest base, String storyText) {
        return new StoryAnalysisRequest(
                storyText,
                base.capability(),
                base.targetUrl(),
                base.storyId(),
                base.stage(),
                base.devContext(),
                base.analystCount(),
                base.analystOneRole(),
                base.analystTwoRole(),
                base.scalingMode(),
                base.simulateSurge()
        );
    }

    private static int findFirstScenarioStart(String content) {
        String[] lines = content.split("\\R", -1);
        int offset = 0;
        boolean seenFeature = false;
        int pendingTagOffset = -1;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("Feature:")) {
                seenFeature = true;
            } else if (seenFeature && trimmed.startsWith("@") && pendingTagOffset < 0) {
                pendingTagOffset = offset;
            } else if (seenFeature && (trimmed.startsWith("Scenario:") || trimmed.startsWith("Scenario Outline:"))) {
                return pendingTagOffset >= 0 ? pendingTagOffset : offset;
            } else if (!trimmed.isBlank() && !trimmed.startsWith("@") && !trimmed.startsWith("#")) {
                pendingTagOffset = -1;
            }
            offset += line.length() + 1;
        }
        return -1;
    }

    private static String extractScenarioSection(String content) {
        if (content == null || content.isBlank()) {
            return "";
        }
        int start = findFirstScenarioStart(content.trim());
        return start >= 0 ? content.trim().substring(start) : "";
    }

    private static List<String> extractScenarioTitles(String content) {
        List<String> titles = new ArrayList<>();
        if (content == null) {
            return titles;
        }
        for (String rawLine : content.split("\\R")) {
            String line = rawLine.trim();
            if (line.startsWith("Scenario Outline:")) {
                titles.add(line.substring("Scenario Outline:".length()).trim());
            } else if (line.startsWith("Scenario:")) {
                titles.add(line.substring("Scenario:".length()).trim());
            }
        }
        return titles;
    }

    private static List<String> mergeUnique(List<String> first, List<String> second) {
        Set<String> set = new LinkedHashSet<>();
        if (first != null) {
            set.addAll(first);
        }
        if (second != null) {
            set.addAll(second);
        }
        return List.copyOf(set);
    }

    private static List<String> limitList(List<String> items, int max) {
        if (items == null || items.isEmpty()) {
            return List.of();
        }
        return items.size() <= max ? items : items.subList(0, max);
    }

    static AnalystPersona resolvePersona(String rawKey, String fallbackKey) {
        String key = rawKey == null || rawKey.isBlank()
                ? fallbackKey
                : rawKey.trim().toLowerCase(Locale.ROOT);
        return switch (key) {
            case "security" -> new AnalystPersona(
                    "security",
                    "Marcus",
                    "Security & Adversarial Analyst",
                    "Auth bypass, HTTPS, secret masking, role permissions & negative abuse cases",
                    "Focus strictly on security, authorization, HTTPS, session handling, and abuse/negative "
                            + "scenarios. Tag scenarios @security and @negative."
            );
            case "boundary" -> new AnalystPersona(
                    "boundary",
                    "Devon",
                    "Boundary & Edge-Case Analyst",
                    "Min/max lengths, empty/null inputs, special chars, rounding & race conditions",
                    "Focus strictly on boundary values, malformed inputs, empty fields, max limits, and "
                            + "negative edge cases using Scenario Outlines. Tag scenarios @boundary and @negative."
            );
            case "api" -> new AnalystPersona(
                    "api",
                    "Priya",
                    "API & Contract Analyst",
                    "HTTP contracts, OpenAPI schemas, 4xx/5xx resilience & latency SLAs",
                    "Focus strictly on REST API contracts, HTTP status codes, JSON schemas, downstream 5xx "
                            + "resilience, and latency SLAs. Tag scenarios @api."
            );
            case "accessibility" -> new AnalystPersona(
                    "accessibility",
                    "Nadia",
                    "Accessibility & UX Analyst",
                    "Keyboard navigation, ARIA roles, focus management & error announcements",
                    "Focus strictly on WCAG accessibility, keyboard traversal, ARIA attributes, and "
                            + "screen-reader friendly validation feedback. Tag scenarios @accessibility."
            );
            default -> new AnalystPersona(
                    "functional",
                    "Elena",
                    "Functional BDD Analyst",
                    "Primary happy paths, end-to-end journeys, step reuse & Dev data-test contract",
                    "Focus strictly on core functional happy paths, primary acceptance criteria, reusing "
                            + "existing steps, and defining the Dev data-test contract."
            );
        };
    }

    record AnalystPersona(
            String key,
            String name,
            String specialty,
            String assignedScope,
            String instructions) {
    }

    private record AnalystRun(
            String analystId,
            AnalystPersona persona,
            StoryAnalysisResult result,
            long durationMs) {
    }
}
