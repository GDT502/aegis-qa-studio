package automation.healing;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.serenitybdd.core.Serenity;
import org.openqa.selenium.By;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

public final class HealingRecorder {

    private static final Logger LOGGER = LoggerFactory.getLogger(HealingRecorder.class);
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private static final List<HealingEvent> EVENTS = new CopyOnWriteArrayList<>();
    private static final Map<String, By> HEALED_CACHE = new ConcurrentHashMap<>();
    private static final Set<String> ATTEMPTED_DYNAMIC_KEYS = ConcurrentHashMap.newKeySet();

    private HealingRecorder() {
    }

    public static Optional<By> getCachedLocator(String cacheKey) {
        return Optional.ofNullable(HEALED_CACHE.get(cacheKey));
    }

    public static boolean markDynamicAttempt(String attemptKey) {
        return ATTEMPTED_DYNAMIC_KEYS.add(attemptKey);
    }

    public static void record(
            String cacheKey,
            String targetName,
            By failedLocator,
            HealingResult result,
            String pageUrl) {
        HEALED_CACHE.put(cacheKey, result.locator());

        HealingEvent event = new HealingEvent(
                Instant.now().toString(),
                targetName,
                failedLocator.toString(),
                result.locator().toString(),
                result.strategy(),
                Math.round(result.confidence() * 100.0) / 100.0,
                result.reason(),
                pageUrl
        );
        EVENTS.add(event);

        LOGGER.warn(
                "[SELF-HEALING] Target '{}' healed via {} (confidence={}): {} -> {} ({})",
                targetName,
                result.strategy(),
                String.format("%.2f", result.confidence()),
                failedLocator,
                result.locator(),
                result.reason()
        );

        attachToSerenityReport(event);
        writeReportFile();
    }

    public static List<HealingEvent> events() {
        return List.copyOf(EVENTS);
    }

    public static void resetForTests() {
        EVENTS.clear();
        HEALED_CACHE.clear();
        ATTEMPTED_DYNAMIC_KEYS.clear();
    }

    private static void attachToSerenityReport(HealingEvent event) {
        try {
            String details = String.format(
                    "Target: %s%nStrategy: %s (confidence: %.2f)%nBroken Locator: %s%n"
                            + "Healed Locator: %s%nPage URL: %s%nReason: %s%n"
                            + "Action Required: Update the primary locator in your UI class.",
                    event.targetName(),
                    event.strategy(),
                    event.confidence(),
                    event.failedLocator(),
                    event.healedLocator(),
                    event.pageUrl(),
                    event.reason()
            );
            Serenity.recordReportData()
                    .withTitle("Self-Healing Alert: " + event.targetName())
                    .andContents(details);
        } catch (RuntimeException ignored) {
            // Outside an active Serenity step context (e.g. unit tests)
        }
    }

    private static synchronized void writeReportFile() {
        Path reportPath = HealingConfig.reportPath();
        try {
            Path parent = reportPath.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(reportPath, GSON.toJson(EVENTS) + System.lineSeparator(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.warn("[SELF-HEALING] Unable to write healing report to {}: {}", reportPath, e.getMessage());
        }
    }
}
