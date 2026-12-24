package automation.healing;

import org.openqa.selenium.By;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

public final class DomSimilarityHealer {

    private static final Pattern NON_ALPHANUMERIC = Pattern.compile("[^a-z0-9]+");
    private static final Set<String> STOP_WORDS = Set.of(
            "the", "a", "an", "for", "of", "in", "on", "to", "by",
            "cssselector", "xpath", "data", "test", "div", "span",
            "legacy", "old", "renamed", "broken", "stale", "btn"
    );

    private DomSimilarityHealer() {
    }

    public static Optional<HealingResult> heal(
            String targetName,
            String failedLocator,
            List<DomCandidate> candidates,
            double minScore) {
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }

        Set<String> queryTokens = extractQueryTokens(targetName, failedLocator);
        if (queryTokens.isEmpty()) {
            return Optional.empty();
        }

        String normalizedTarget = targetName == null ? "" : targetName.toLowerCase(Locale.ROOT);

        return candidates.stream()
                .map(candidate -> new ScoredCandidate(
                        candidate,
                        score(candidate, queryTokens, normalizedTarget)))
                .filter(scored -> scored.score() >= minScore)
                .max(Comparator.comparingDouble(ScoredCandidate::score))
                .map(best -> new HealingResult(
                        By.cssSelector(best.candidate().cssSelector()),
                        HealingStrategy.DOM_HEURISTIC,
                        best.score(),
                        "Matched DOM element " + best.candidate().summaryLine()
                ));
    }

    static double score(DomCandidate candidate, Set<String> queryTokens, String normalizedTarget) {
        Set<String> candidateTokens = new HashSet<>();
        addTokens(candidateTokens, candidate.dataTest());
        addTokens(candidateTokens, candidate.id());
        addTokens(candidateTokens, candidate.name());
        addTokens(candidateTokens, candidate.ariaLabel());
        addTokens(candidateTokens, candidate.placeholder());
        addTokens(candidateTokens, candidate.text());

        if (candidateTokens.isEmpty()) {
            return 0.0;
        }

        long matchedQueryTokens = queryTokens.stream()
                .filter(token -> candidateTokens.contains(token)
                        || candidateTokens.stream().anyMatch(ct -> ct.contains(token) || token.contains(ct)))
                .count();
        long matchedCandidateTokens = candidateTokens.stream()
                .filter(ct -> queryTokens.contains(ct)
                        || queryTokens.stream().anyMatch(token -> ct.contains(token) || token.contains(ct)))
                .count();

        double recall = (double) matchedQueryTokens / queryTokens.size();
        double precision = Math.min(1.0, (double) matchedCandidateTokens / candidateTokens.size());
        double baseScore = (0.75 * recall) + (0.25 * precision);

        double tagBonus = computeTagAffinity(candidate, normalizedTarget);
        return Math.min(1.0, baseScore + tagBonus);
    }

    private static double computeTagAffinity(DomCandidate candidate, String normalizedTarget) {
        String tag = candidate.tag().toLowerCase(Locale.ROOT);
        String type = candidate.type().toLowerCase(Locale.ROOT);
        boolean isButton = "button".equals(tag) || ("input".equals(tag)
                && ("submit".equals(type) || "button".equals(type)));
        boolean isInput = ("input".equals(tag) && !"submit".equals(type) && !"button".equals(type))
                || "textarea".equals(tag);

        if (normalizedTarget.contains("button") || normalizedTarget.contains("submit")) {
            return isButton ? 0.15 : -0.15;
        }
        if (normalizedTarget.contains("field") || normalizedTarget.contains("input")) {
            return isInput ? 0.15 : -0.15;
        }
        if (normalizedTarget.contains("dropdown") || normalizedTarget.contains("select")) {
            return "select".equals(tag) ? 0.15 : -0.15;
        }
        if (normalizedTarget.contains("link")) {
            return "a".equals(tag) ? 0.15 : -0.10;
        }
        return 0.0;
    }

    private static Set<String> extractQueryTokens(String targetName, String failedLocator) {
        Set<String> tokens = new HashSet<>();
        addTokens(tokens, targetName);
        addTokens(tokens, failedLocator);
        tokens.remove("button");
        tokens.remove("field");
        tokens.remove("link");
        tokens.remove("dropdown");
        return tokens;
    }

    private static void addTokens(Set<String> target, String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        String spacedCamel = text.replaceAll("([a-z])([A-Z])", "$1 $2").toLowerCase(Locale.ROOT);
        Arrays.stream(NON_ALPHANUMERIC.split(spacedCamel))
                .filter(token -> token.length() >= 2 && !STOP_WORDS.contains(token))
                .forEach(target::add);
    }

    private record ScoredCandidate(DomCandidate candidate, double score) {
    }
}
