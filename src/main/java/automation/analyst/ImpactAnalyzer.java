package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ImpactAnalyzer {

    private static final Pattern DIFF_FILE_PATTERN = Pattern.compile("(?:\\+\\+\\+ b/|diff --git a/\\S+ b/)(\\S+)");
    private static final Set<String> STOP_WORDS = Set.of(
            "src", "test", "main", "java", "resources", "features", "automation",
            "steps", "page", "feature", "com", "example", "file", "the", "and"
    );

    private final Path projectRoot;
    private final WorkspaceScanner scanner;

    public ImpactAnalyzer(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.scanner = new WorkspaceScanner(this.projectRoot);
    }

    public record ImpactedFeature(
            String relativePath,
            String featureTitle,
            String capability,
            List<String> tags,
            int scenarioCount,
            int score,
            String reason) {
    }

    public record ImpactAnalysisResult(
            String source,
            List<String> changedFiles,
            List<ImpactedFeature> impactedFeatures,
            String recommendedTagExpression,
            int impactedScenarios,
            int totalScenarios,
            int savedPercent,
            String summary) {
    }

    public ImpactAnalysisResult analyze(String rawDiffOrPaths) {
        List<String> changedFiles;
        String source;
        if (rawDiffOrPaths != null && !rawDiffOrPaths.isBlank()) {
            changedFiles = extractChangedPathsFromInput(rawDiffOrPaths);
            source = "Pasted PR Diff / File List";
        } else {
            changedFiles = detectLocalGitChanges();
            source = "Local Git Diff";
        }

        List<FeatureSummary> allFeatures = scanner.scanFeatures();
        int totalScenarios = allFeatures.stream().mapToInt(f -> f.scenarios().size()).sum();

        if (changedFiles.isEmpty()) {
            return new ImpactAnalysisResult(
                    source,
                    List.of(),
                    List.of(),
                    "@smoke",
                    0,
                    totalScenarios,
                    0,
                    "No modified files detected in git working tree. Paste changed file paths or a PR diff to test."
            );
        }

        Set<String> tokens = extractDomainTokens(changedFiles);
        List<ImpactedFeature> hits = new ArrayList<>();

        for (FeatureSummary feature : allFeatures) {
            ScoreMatch match = scoreFeature(feature, changedFiles, tokens);
            if (match.score() > 0) {
                hits.add(new ImpactedFeature(
                        feature.relativePath(),
                        feature.featureTitle(),
                        feature.capability(),
                        feature.tags(),
                        feature.scenarios().size(),
                        match.score(),
                        match.reason()
                ));
            }
        }
        hits.sort(Comparator.comparingInt(ImpactedFeature::score).reversed());

        Set<String> tagSet = new LinkedHashSet<>();
        int impactedScenarios = 0;
        for (ImpactedFeature f : hits) {
            impactedScenarios += f.scenarioCount();
            for (String tag : f.tags()) {
                if (!tag.startsWith("@stage:") && !"@pending".equalsIgnoreCase(tag)
                        && !"@wip".equalsIgnoreCase(tag) && !"@automated".equalsIgnoreCase(tag)) {
                    tagSet.add(tag);
                    break;
                }
            }
        }

        String tagExpr = tagSet.isEmpty() ? "@smoke" : String.join(" or ", tagSet);
        int savedPct = totalScenarios > 0
                ? Math.max(0, (int) Math.round(((double) (totalScenarios - impactedScenarios) / totalScenarios) * 100))
                : 0;
        String summary = hits.isEmpty()
                ? "Changed files did not directly map to a specific feature; recommend running @smoke."
                : String.format("Mapped %d changed file(s) -> %d impacted feature(s) (%d/%d scenarios, ~%d%% faster).",
                        changedFiles.size(), hits.size(), impactedScenarios, totalScenarios, savedPct);

        return new ImpactAnalysisResult(
                source,
                changedFiles,
                hits,
                tagExpr,
                impactedScenarios,
                totalScenarios,
                savedPct,
                summary
        );
    }

    static List<String> extractChangedPathsFromInput(String raw) {
        Set<String> paths = new LinkedHashSet<>();
        Matcher diffMatcher = DIFF_FILE_PATTERN.matcher(raw);
        while (diffMatcher.find()) {
            paths.add(diffMatcher.group(1).trim());
        }
        if (!paths.isEmpty()) {
            return List.copyOf(paths);
        }
        for (String line : raw.split("\\R")) {
            String trimmed = line.trim().replaceFirst("^[MADRCU?]{1,2}\\s+", "");
            if (!trimmed.isBlank() && !trimmed.startsWith("#")) {
                paths.add(trimmed);
            }
        }
        return List.copyOf(paths);
    }

    private List<String> detectLocalGitChanges() {
        Set<String> changed = new LinkedHashSet<>();
        runGitLines(List.of("git", "status", "--porcelain"), changed, true);
        if (changed.isEmpty()) {
            runGitLines(List.of("git", "diff", "--name-only", "HEAD~1", "HEAD"), changed, false);
        }
        return List.copyOf(changed);
    }

    private void runGitLines(List<String> cmd, Set<String> sink, boolean porcelain) {
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isBlank() || line.startsWith("fatal:")) {
                        continue;
                    }
                    String path = porcelain && line.length() > 3 ? line.substring(3).trim() : line.trim();
                    if (!path.isBlank()) {
                        sink.add(path);
                    }
                }
            }
            p.waitFor(5, TimeUnit.SECONDS);
        } catch (IOException | InterruptedException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static Set<String> extractDomainTokens(List<String> files) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String f : files) {
            String expanded = f.replaceAll("([a-z0-9])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
            for (String part : expanded.split("[^a-z0-9]+")) {
                if (part.length() >= 3 && !STOP_WORDS.contains(part)) {
                    tokens.add(part);
                }
            }
        }
        return tokens;
    }

    private static ScoreMatch scoreFeature(
            FeatureSummary feature,
            List<String> changedFiles,
            Set<String> tokens) {
        for (String cf : changedFiles) {
            if (cf.replace('\\', '/').endsWith(feature.relativePath())) {
                return new ScoreMatch(100, "Directly modified feature file");
            }
        }
        String haystack = (feature.relativePath() + " " + feature.capability() + " "
                + feature.featureTitle() + " " + String.join(" ", feature.tags()) + " "
                + String.join(" ", feature.scenarios())).toLowerCase(Locale.ROOT);

        List<String> matched = new ArrayList<>();
        for (String token : tokens) {
            if (haystack.contains(token)) {
                matched.add(token);
            }
        }
        if (matched.isEmpty()) {
            return new ScoreMatch(0, "");
        }
        int score = Math.min(95, 25 + matched.size() * 20);
        return new ScoreMatch(score, "Matched changed domain tokens: " + String.join(", ", matched));
    }

    private record ScoreMatch(int score, String reason) {
    }
}
