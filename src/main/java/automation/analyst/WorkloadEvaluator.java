package automation.analyst;

import automation.analyst.AnalystModels.ScalingDecision;
import automation.analyst.AnalystModels.StoryAnalysisRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class WorkloadEvaluator {

    public static final int STORY_AUTO_SCALE_THRESHOLD = 50;
    public static final int RUNNER_SCENARIO_THRESHOLD = 6;
    public static final int SINGLE_ANALYST_THREADS = 2;
    public static final int DUAL_ANALYST_THREADS = 6;

    private static final Pattern NUMBERED_AC = Pattern.compile("(?m)^\\s*\\d+\\.\\s+.+$");
    private static final Pattern BULLET_AC = Pattern.compile("(?m)^\\s*[-*•]\\s+.+$");

    private WorkloadEvaluator() {
    }

    public static ScalingDecision evaluateStory(StoryAnalysisRequest request) {
        String mode = normalizeMode(request == null ? "auto" : request.scalingMode());
        boolean simulateSurge = request != null && request.simulateSurge();
        String story = request == null || request.story() == null ? "" : request.story().trim();

        int acCount = countMatches(NUMBERED_AC, story);
        int bulletCount = countMatches(BULLET_AC, story);
        int wordCount = story.isBlank() ? 0 : story.split("\\s+").length;
        int domainSignals = countDomainSignals(story);

        int score = Math.min(100, (acCount * 14) + (bulletCount * 4) + (wordCount / 8) + (domainSignals * 10));
        if (simulateSurge) {
            score = Math.max(score, 88);
        }

        if ("1".equals(mode) || "single".equals(mode)) {
            return new ScalingDecision(
                    "single",
                    1,
                    score,
                    false,
                    "Manual override: 1 full-stack Test Analyst assigned (workload score " + score + "/100)."
            );
        }

        if ("2".equals(mode) || "dual".equals(mode)) {
            return new ScalingDecision(
                    "dual",
                    2,
                    score,
                    false,
                    "Manual override: 2 full-stack Test Analysts assigned to split ACs in parallel (score "
                            + score + "/100)."
            );
        }

        if (simulateSurge) {
            return new ScalingDecision(
                    "auto",
                    2,
                    score,
                    true,
                    "Simulated workload surge triggered (score " + score + "/100 >= "
                            + STORY_AUTO_SCALE_THRESHOLD + ") — auto-spinning up Analyst 2 to share the load!"
            );
        }

        if (score >= STORY_AUTO_SCALE_THRESHOLD || acCount >= 4) {
            return new ScalingDecision(
                    "auto",
                    2,
                    score,
                    true,
                    "High story complexity detected (" + acCount + " ACs, " + wordCount + " words, score "
                            + score + "/100) — auto-spinning up Analyst 2 to divide work in parallel!"
            );
        }

        return new ScalingDecision(
                "auto",
                1,
                score,
                false,
                "Manageable story workload (" + wordCount + " words, score " + score + "/100 < "
                        + STORY_AUTO_SCALE_THRESHOLD + ") — Analyst 1 is handling solo."
        );
    }

    public static ScalingDecision evaluateTestRun(
            int expectedScenarios,
            String rawMode,
            boolean simulateSurge) {
        String mode = normalizeMode(rawMode);
        int score = Math.min(100, expectedScenarios * 10);
        if (simulateSurge) {
            score = Math.max(score, 90);
        }

        if ("1".equals(mode) || "single".equals(mode)) {
            return new ScalingDecision(
                    "single",
                    1,
                    score,
                    false,
                    "User selected 1 Test Analyst (" + SINGLE_ANALYST_THREADS + " parallel browser threads for "
                            + expectedScenarios + " scenario(s))."
            );
        }

        if ("2".equals(mode) || "dual".equals(mode)) {
            return new ScalingDecision(
                    "dual",
                    2,
                    score,
                    false,
                    "User selected 2 Test Analysts (" + DUAL_ANALYST_THREADS + " parallel browser threads) "
                            + "to accelerate " + expectedScenarios + " scenario(s)."
            );
        }

        if (simulateSurge) {
            return new ScalingDecision(
                    "auto",
                    2,
                    score,
                    true,
                    "Simulated execution surge! Auto-spinning up Analyst 2 (" + DUAL_ANALYST_THREADS
                            + " parallel browser threads) to speed up " + expectedScenarios + " scenario(s)."
            );
        }

        if (expectedScenarios > RUNNER_SCENARIO_THRESHOLD) {
            return new ScalingDecision(
                    "auto",
                    2,
                    score,
                    true,
                    "Heavy suite detected (" + expectedScenarios + " scenarios > " + RUNNER_SCENARIO_THRESHOLD
                            + ") — auto-spinning up Analyst 2 (" + DUAL_ANALYST_THREADS + " parallel threads)!"
            );
        }

        return new ScalingDecision(
                "auto",
                1,
                score,
                false,
                "Light suite (" + expectedScenarios + " scenario(s) <= " + RUNNER_SCENARIO_THRESHOLD
                        + ") — 1 Test Analyst (" + SINGLE_ANALYST_THREADS + " threads) can handle solo."
        );
    }

    public static int threadsForAnalysts(int analystCount) {
        return analystCount >= 2 ? DUAL_ANALYST_THREADS : SINGLE_ANALYST_THREADS;
    }

    public static List<String> splitStoryIntoTwoHalves(String story) {
        if (story == null || story.isBlank()) {
            return List.of("", "");
        }
        String[] lines = story.split("\\R");
        List<Integer> headingIndices = new ArrayList<>();
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].trim().matches("^\\d+\\.\\s+.+")) {
                headingIndices.add(i);
            }
        }
        if (headingIndices.size() >= 2) {
            int splitHeadingIdx = headingIndices.get(headingIndices.size() / 2);
            StringBuilder preamble = new StringBuilder();
            for (int i = 0; i < headingIndices.get(0); i++) {
                preamble.append(lines[i]).append("\n");
            }
            StringBuilder firstHalf = new StringBuilder(preamble);
            for (int i = headingIndices.get(0); i < splitHeadingIdx; i++) {
                firstHalf.append(lines[i]).append("\n");
            }
            StringBuilder secondHalf = new StringBuilder(preamble);
            for (int i = splitHeadingIdx; i < lines.length; i++) {
                secondHalf.append(lines[i]).append("\n");
            }
            return List.of(firstHalf.toString().trim(), secondHalf.toString().trim());
        }
        return List.of(story, story);
    }

    private static int countMatches(Pattern pattern, String text) {
        int count = 0;
        Matcher matcher = pattern.matcher(text);
        while (matcher.find()) {
            count++;
        }
        return count;
    }

    private static int countDomainSignals(String story) {
        String lower = story.toLowerCase(Locale.ROOT);
        int hits = 0;
        if (lower.contains("password") || lower.contains("auth") || lower.contains("security")) {
            hits++;
        }
        if (lower.contains("api") || lower.contains("microservice") || lower.contains("schema")) {
            hits++;
        }
        if (lower.contains("checkout") || lower.contains("cart") || lower.contains("payment")) {
            hits++;
        }
        if (lower.contains("latency") || lower.contains("performance") || lower.contains("resilience")) {
            hits++;
        }
        return hits;
    }

    private static String normalizeMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank()) {
            return "auto";
        }
        return rawMode.trim().toLowerCase(Locale.ROOT);
    }
}
