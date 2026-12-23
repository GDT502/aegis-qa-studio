package automation.analyst;

import automation.analyst.AnalystModels.StoryAnalysisRequest;
import automation.analyst.AnalystModels.StoryAnalysisResult;
import automation.analyst.AnalystModels.WorkspaceSnapshot;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class BacklogBatchAnalyzer {

    private static final int MAX_BATCH_STORIES = 8;
    private static final Pattern STORY_ID_PATTERN = Pattern.compile("\\b([A-Z]{2,10}-\\d+)\\b");

    private final MultiAnalystOrchestrator orchestrator;
    private final ExecutorService pool;

    public BacklogBatchAnalyzer(MultiAnalystOrchestrator orchestrator) {
        this.orchestrator = orchestrator;
        this.pool = Executors.newFixedThreadPool(2, r -> {
            Thread t = new Thread(r, "backlog-batch-analyst");
            t.setDaemon(true);
            return t;
        });
    }

    public record BatchStoryResult(
            int index,
            String storyId,
            String assignedAnalyst,
            String title,
            String capability,
            String filename,
            int scenariosGenerated,
            int coverageGaps,
            int riskAreas,
            String featureContent,
            String stepClassName,
            String stepJava) {
    }

    public record BatchAnalysisResponse(
            int storiesProcessed,
            int totalScenariosGenerated,
            String summary,
            List<BatchStoryResult> items) {
    }

    public BatchAnalysisResponse analyzeBacklog(
            String rawBacklog,
            String defaultCapability,
            String stage,
            WorkspaceSnapshot snapshot) {
        List<String> stories = parseStories(rawBacklog);
        if (stories.isEmpty()) {
            throw new IllegalArgumentException(
                    "Paste at least one user story (separate multiple stories with '---' or CSV rows).");
        }
        if (stories.size() > MAX_BATCH_STORIES) {
            stories = stories.subList(0, MAX_BATCH_STORIES);
        }

        String cap = defaultCapability == null || defaultCapability.isBlank()
                ? "shopping" : defaultCapability.trim().toLowerCase(Locale.ROOT);
        String targetStage = stage == null || stage.isBlank() ? "in-dev" : stage.trim();

        List<CompletableFuture<BatchStoryResult>> futures = new ArrayList<>();
        for (int i = 0; i < stories.size(); i++) {
            final int idx = i;
            final String storyText = stories.get(i);
            final String assigned = (i % 2 == 0) ? "Alex (Analyst 1)" : "Sam (Analyst 2)";
            futures.add(CompletableFuture.supplyAsync(() -> {
                String storyId = extractStoryId(storyText, idx + 1);
                StoryAnalysisRequest req = new StoryAnalysisRequest(
                        storyText, cap, "https://www.saucedemo.com", storyId, targetStage, "",
                        1, "generalist", "generalist", "single", false);
                StoryAnalysisResult res = orchestrator.analyze(req, snapshot);
                int scenarioCount = countScenarios(res.featureContent());
                return new BatchStoryResult(
                        idx + 1,
                        storyId,
                        assigned,
                        extractFirstLineTitle(storyText),
                        res.recommendedCapability(),
                        res.recommendedFilename(),
                        scenarioCount,
                        res.coverageGaps() == null ? 0 : res.coverageGaps().size(),
                        res.riskAreas() == null ? 0 : res.riskAreas().size(),
                        res.featureContent(),
                        res.recommendedStepClassName(),
                        res.stepDefinitionJava()
                );
            }, pool));
        }

        List<BatchStoryResult> results = futures.stream().map(CompletableFuture::join).toList();
        int totalScenarios = results.stream().mapToInt(BatchStoryResult::scenariosGenerated).sum();
        String summary = String.format(
                "Analyzed %d sprint backlog stories across Alex & Sam in parallel -> %d Gherkin scenarios drafted.",
                results.size(), totalScenarios);
        return new BatchAnalysisResponse(results.size(), totalScenarios, summary, results);
    }

    static List<String> parseStories(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        String trimmed = raw.trim();
        // Support Markdown separator '---'
        if (trimmed.contains("\n---") || trimmed.startsWith("---")) {
            List<String> chunks = new ArrayList<>();
            for (String part : trimmed.split("(?m)^\\s*---\\s*$")) {
                if (!part.isBlank()) {
                    chunks.add(part.trim());
                }
            }
            if (!chunks.isEmpty()) {
                return chunks;
            }
        }
        // Support simple CSV format: StoryID,Title,AcceptanceCriteria
        String[] lines = trimmed.split("\\R");
        if (lines.length >= 2 && lines[0].toLowerCase(Locale.ROOT).contains("story")
                && lines[0].contains(",")) {
            List<String> csvStories = new ArrayList<>();
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i].trim();
                if (!line.isBlank()) {
                    csvStories.add(line.replace("\",\"", " — ").replace("\"", ""));
                }
            }
            if (!csvStories.isEmpty()) {
                return csvStories;
            }
        }
        return List.of(trimmed);
    }

    private static String extractStoryId(String story, int index) {
        Matcher m = STORY_ID_PATTERN.matcher(story);
        return m.find() ? m.group(1) : "SPRINT-" + (100 + index);
    }

    private static String extractFirstLineTitle(String story) {
        String first = story.split("\\R")[0].trim().replaceFirst("^#+\\s*", "");
        return first.length() > 80 ? first.substring(0, 77) + "..." : first;
    }

    private static int countScenarios(String featureContent) {
        if (featureContent == null) {
            return 0;
        }
        int count = 0;
        for (String line : featureContent.split("\\R")) {
            String t = line.trim();
            if (t.startsWith("Scenario:") || t.startsWith("Scenario Outline:")) {
                count++;
            }
        }
        return count;
    }
}
