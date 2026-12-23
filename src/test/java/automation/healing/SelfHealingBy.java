package automation.healing;

import org.openqa.selenium.By;
import org.openqa.selenium.InvalidSelectorException;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;

import java.util.List;
import java.util.Optional;

public final class SelfHealingBy extends By {

    private final String targetName;
    private final By primary;
    private final List<By> fallbacks;
    private final String cacheKey;

    private SelfHealingBy(String targetName, By primary, List<By> fallbacks) {
        this.targetName = targetName;
        this.primary = primary;
        this.fallbacks = List.copyOf(fallbacks);
        this.cacheKey = targetName + "::" + primary;
    }

    public static SelfHealingBy forTarget(String targetName, By primary, By... fallbacks) {
        return new SelfHealingBy(targetName, primary, List.of(fallbacks));
    }

    @Override
    public List<WebElement> findElements(SearchContext context) {
        List<WebElement> primaryMatches = primary.findElements(context);
        if (!primaryMatches.isEmpty() || !HealingConfig.isEnabled()) {
            return primaryMatches;
        }

        Optional<By> cached = HealingRecorder.getCachedLocator(cacheKey);
        if (cached.isPresent()) {
            List<WebElement> cachedMatches = safeFind(cached.get(), context);
            if (!cachedMatches.isEmpty()) {
                return cachedMatches;
            }
        }

        String pageUrl = extractPageUrl(context);

        for (By fallback : fallbacks) {
            List<WebElement> fallbackMatches = safeFind(fallback, context);
            if (!fallbackMatches.isEmpty()) {
                HealingResult result = new HealingResult(
                        fallback,
                        HealingStrategy.FALLBACK_LOCATOR,
                        1.0,
                        "Matched configured fallback locator"
                );
                HealingRecorder.record(cacheKey, targetName, primary, result, pageUrl);
                return fallbackMatches;
            }
        }

        if (!(context instanceof WebDriver driver) || !DomInspector.isDocumentReady(driver)) {
            return List.of();
        }

        String attemptKey = pageUrl + "|" + cacheKey;
        if (!HealingRecorder.markDynamicAttempt(attemptKey)) {
            return List.of();
        }

        List<DomCandidate> candidates = DomInspector.extractCandidates(driver);
        Optional<HealingResult> healed = attemptDynamicHealing(candidates);
        if (healed.isPresent()) {
            List<WebElement> healedMatches = safeFind(healed.get().locator(), driver);
            if (!healedMatches.isEmpty()) {
                HealingRecorder.record(cacheKey, targetName, primary, healed.get(), pageUrl);
                return healedMatches;
            }
        }

        return List.of();
    }

    private Optional<HealingResult> attemptDynamicHealing(List<DomCandidate> candidates) {
        String failedLocator = primary.toString();
        double minScore = HealingConfig.minHeuristicScore();

        if (HealingConfig.isAiFirst() && HealingConfig.isGeminiEnabled()) {
            Optional<HealingResult> aiResult = GeminiLocatorHealer.heal(targetName, failedLocator, candidates);
            if (aiResult.isPresent()) {
                return aiResult;
            }
            return DomSimilarityHealer.heal(targetName, failedLocator, candidates, minScore);
        }

        Optional<HealingResult> heuristicResult = DomSimilarityHealer.heal(
                targetName,
                failedLocator,
                candidates,
                minScore
        );
        if (heuristicResult.isPresent()) {
            return heuristicResult;
        }

        return GeminiLocatorHealer.heal(targetName, failedLocator, candidates);
    }

    private static List<WebElement> safeFind(By locator, SearchContext context) {
        try {
            return locator.findElements(context);
        } catch (InvalidSelectorException e) {
            return List.of();
        }
    }

    private static String extractPageUrl(SearchContext context) {
        if (context instanceof WebDriver driver) {
            try {
                return driver.getCurrentUrl();
            } catch (RuntimeException ignored) {
                return "unknown";
            }
        }
        return "nested-context";
    }

    @Override
    public String toString() {
        return "SelfHealingBy(" + targetName + " -> " + primary + ")";
    }
}
