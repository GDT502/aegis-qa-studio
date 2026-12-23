package automation.healing;

public record HealingEvent(
        String timestamp,
        String targetName,
        String failedLocator,
        String healedLocator,
        HealingStrategy strategy,
        double confidence,
        String reason,
        String pageUrl) {
}
