package automation.analyst;

import java.util.List;

public final class AnalystModels {

    private AnalystModels() {
    }

    public record FeatureSummary(
            String relativePath,
            String capability,
            String featureTitle,
            List<String> tags,
            List<String> scenarios,
            String content) {
    }

    public record StepPattern(String keyword, String expression, String sourceFile) {
    }

    public record OutcomeSummary(
            String name,
            String featureName,
            String result,
            long durationMs,
            String errorMessage,
            List<String> tags,
            int exampleCount) {

        public OutcomeSummary(
                String name,
                String featureName,
                String result,
                long durationMs,
                String errorMessage) {
            this(name, featureName, result, durationMs, errorMessage, List.of(), 1);
        }

        public OutcomeSummary(
                String name,
                String featureName,
                String result,
                long durationMs,
                String errorMessage,
                List<String> tags) {
            this(name, featureName, result, durationMs, errorMessage, tags, 1);
        }
    }

    public record TestRunSummary(
            int total,
            int passed,
            int failed,
            int broken,
            int pending,
            boolean interactiveReportAvailable,
            boolean singlePageReportAvailable,
            List<OutcomeSummary> outcomes,
            String engine,
            String targetUrl,
            String executedAt) {

        public TestRunSummary(
                int total,
                int passed,
                int failed,
                int broken,
                int pending,
                boolean interactiveReportAvailable,
                boolean singlePageReportAvailable,
                List<OutcomeSummary> outcomes) {
            this(total, passed, failed, broken, pending,
                    interactiveReportAvailable, singlePageReportAvailable, outcomes,
                    "Java • BDD", "", "");
        }
    }

    public record HealingRecord(
            String timestamp,
            String targetName,
            String failedLocator,
            String healedLocator,
            String strategy,
            double confidence,
            String reason,
            String pageUrl,
            boolean patched,
            String patchedFile,
            int patchedLine) {

        public HealingRecord(
                String timestamp,
                String targetName,
                String failedLocator,
                String healedLocator,
                String strategy,
                double confidence,
                String reason,
                String pageUrl) {
            this(timestamp, targetName, failedLocator, healedLocator, strategy,
                    confidence, reason, pageUrl, false, "", 0);
        }
    }

    public record StageSummary(
            String key,
            String label,
            String tagName,
            String description,
            int totalScenarios,
            int latestPassed,
            int latestFailed,
            int latestPending,
            List<String> featureTitles,
            int promotableCount,
            boolean rerunRequired) {

        public StageSummary(
                String key,
                String label,
                String tagName,
                String description,
                int totalScenarios,
                int latestPassed,
                int latestFailed,
                int latestPending,
                List<String> featureTitles) {
            this(key, label, tagName, description, totalScenarios,
                    latestPassed, latestFailed, latestPending, featureTitles,
                    latestPassed, false);
        }
    }

    public record WorkspaceSnapshot(
            boolean geminiConfigured,
            String geminiModel,
            List<FeatureSummary> features,
            List<StepPattern> stepPatterns,
            List<String> availableTags,
            List<StageSummary> sprintStages,
            TestRunSummary latestRun,
            List<HealingRecord> healingEvents) {

        public WorkspaceSnapshot(
                boolean geminiConfigured,
                String geminiModel,
                List<FeatureSummary> features,
                List<StepPattern> stepPatterns,
                List<String> availableTags,
                TestRunSummary latestRun,
                List<HealingRecord> healingEvents) {
            this(geminiConfigured, geminiModel, features, stepPatterns, availableTags,
                    List.of(), latestRun, healingEvents);
        }

        public WorkspaceSnapshot(
                boolean geminiConfigured,
                String geminiModel,
                List<FeatureSummary> features,
                List<StepPattern> stepPatterns,
                TestRunSummary latestRun,
                List<HealingRecord> healingEvents) {
            this(geminiConfigured, geminiModel, features, stepPatterns, List.of(),
                    List.of(), latestRun, healingEvents);
        }
    }

    public record ScalingDecision(
            String mode,
            int analystsActive,
            int workloadScore,
            boolean autoScaled,
            String reason) {
    }

    public record StoryAnalysisRequest(
            String story,
            String capability,
            String targetUrl,
            String storyId,
            String stage,
            String devContext,
            int analystCount,
            String analystOneRole,
            String analystTwoRole,
            String scalingMode,
            boolean simulateSurge) {

        public StoryAnalysisRequest(String story, String capability, String targetUrl) {
            this(story, capability, targetUrl, "", "in-dev", "", 0, "generalist", "generalist", "auto", false);
        }

        public StoryAnalysisRequest(
                String story,
                String capability,
                String targetUrl,
                String storyId,
                String stage,
                String devContext) {
            this(story, capability, targetUrl, storyId, stage, devContext,
                    0, "generalist", "generalist", "auto", false);
        }

        public StoryAnalysisRequest(
                String story,
                String capability,
                String targetUrl,
                String storyId,
                String stage,
                String devContext,
                int analystCount,
                String analystOneRole,
                String analystTwoRole) {
            this(story, capability, targetUrl, storyId, stage, devContext,
                    analystCount, analystOneRole, analystTwoRole,
                    analystCount >= 2 ? "dual" : "single", false);
        }
    }

    public record AnalystContribution(
            String analystId,
            String analystName,
            String specialty,
            String assignedScope,
            String engine,
            long durationMs,
            String summary,
            int scenariosAuthored,
            List<String> keyFindings,
            List<String> scenarios) {
    }

    public record StoryAnalysisResult(
            String engine,
            String analystSummary,
            List<String> existingCoverage,
            List<String> coverageGaps,
            List<String> riskAreas,
            List<String> clarifyingQuestions,
            List<String> devTestabilityContract,
            String recommendedCapability,
            String recommendedFilename,
            String featureContent,
            List<String> reusedSteps,
            List<String> newStepsNeeded,
            String recommendedStepClassName,
            String stepDefinitionJava,
            List<AnalystContribution> teamContributions,
            ScalingDecision scalingDecision) {

        public StoryAnalysisResult(
                String engine,
                String analystSummary,
                List<String> existingCoverage,
                List<String> coverageGaps,
                List<String> riskAreas,
                List<String> clarifyingQuestions,
                List<String> devTestabilityContract,
                String recommendedCapability,
                String recommendedFilename,
                String featureContent,
                List<String> reusedSteps,
                List<String> newStepsNeeded,
                String recommendedStepClassName,
                String stepDefinitionJava) {
            this(engine, analystSummary, existingCoverage, coverageGaps, riskAreas,
                    clarifyingQuestions, devTestabilityContract, recommendedCapability,
                    recommendedFilename, featureContent, reusedSteps, newStepsNeeded,
                    recommendedStepClassName, stepDefinitionJava, List.of(), null);
        }

        public StoryAnalysisResult(
                String engine,
                String analystSummary,
                List<String> existingCoverage,
                List<String> coverageGaps,
                List<String> riskAreas,
                List<String> clarifyingQuestions,
                List<String> devTestabilityContract,
                String recommendedCapability,
                String recommendedFilename,
                String featureContent,
                List<String> reusedSteps,
                List<String> newStepsNeeded,
                String recommendedStepClassName,
                String stepDefinitionJava,
                List<AnalystContribution> teamContributions) {
            this(engine, analystSummary, existingCoverage, coverageGaps, riskAreas,
                    clarifyingQuestions, devTestabilityContract, recommendedCapability,
                    recommendedFilename, featureContent, reusedSteps, newStepsNeeded,
                    recommendedStepClassName, stepDefinitionJava, teamContributions, null);
        }
    }

    public record TriageRequest(String tagFilter) {
    }

    public record TriageReport(
            String engine,
            String scopeLabel,
            String verdict,
            String executiveSummary,
            List<String> keyFindings,
            List<String> defectDrafts,
            List<String> unbuiltFeatures,
            List<String> locatorMaintenanceActions,
            List<String> nextSteps) {
    }
}
