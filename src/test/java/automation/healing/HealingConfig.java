package automation.healing;

import java.nio.file.Path;
import java.util.Locale;
import java.util.Optional;

public final class HealingConfig {

    public static final String ENABLED_PROP = "self.healing.enabled";
    public static final String STRATEGY_PROP = "self.healing.strategy";
    public static final String MIN_SCORE_PROP = "self.healing.min.score";
    public static final String REPORT_PATH_PROP = "self.healing.report.path";
    public static final String GEMINI_ENABLED_PROP = "self.healing.gemini.enabled";
    public static final String GEMINI_API_KEY_PROP = "gemini.api.key";
    public static final String GEMINI_API_KEY_ENV = "GEMINI_API_KEY";
    public static final String GEMINI_MODEL_PROP = "gemini.model";
    public static final String MAX_AI_CALLS_PROP = "self.healing.max.ai.calls";

    private static final String DEFAULT_GEMINI_MODEL = "gemini-flash-latest";
    private static final double DEFAULT_MIN_SCORE = 0.45;
    private static final int DEFAULT_MAX_AI_CALLS = 5;
    private static final String DEFAULT_REPORT_PATH = "target/healing-report.json";

    private HealingConfig() {
    }

    public static boolean isEnabled() {
        return Boolean.parseBoolean(System.getProperty(ENABLED_PROP, "true"));
    }

    public static boolean isAiFirst() {
        String mode = System.getProperty(STRATEGY_PROP, "heuristic-first");
        return "ai-first".equalsIgnoreCase(mode.trim());
    }

    public static boolean isGeminiEnabled() {
        if (!isEnabled()) {
            return false;
        }
        String explicit = System.getProperty(GEMINI_ENABLED_PROP);
        if (explicit != null && !Boolean.parseBoolean(explicit)) {
            return false;
        }
        return geminiApiKey().isPresent();
    }

    public static Optional<String> geminiApiKey() {
        String fromProp = System.getProperty(GEMINI_API_KEY_PROP);
        if (fromProp != null && !fromProp.isBlank()) {
            return Optional.of(fromProp.trim());
        }
        String fromEnv = System.getenv(GEMINI_API_KEY_ENV);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return Optional.of(fromEnv.trim());
        }
        return Optional.empty();
    }

    public static String geminiModel() {
        return System.getProperty(GEMINI_MODEL_PROP, DEFAULT_GEMINI_MODEL).trim();
    }

    public static double minHeuristicScore() {
        String raw = System.getProperty(MIN_SCORE_PROP);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MIN_SCORE;
        }
        try {
            return Double.parseDouble(raw.trim());
        } catch (NumberFormatException ignored) {
            return DEFAULT_MIN_SCORE;
        }
    }

    public static int maxAiCallsPerRun() {
        String raw = System.getProperty(MAX_AI_CALLS_PROP);
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MAX_AI_CALLS;
        }
        try {
            return Math.max(0, Integer.parseInt(raw.trim()));
        } catch (NumberFormatException ignored) {
            return DEFAULT_MAX_AI_CALLS;
        }
    }

    public static Path reportPath() {
        String path = System.getProperty(REPORT_PATH_PROP, DEFAULT_REPORT_PATH);
        return Path.of(path.trim().toLowerCase(Locale.ROOT).isEmpty() ? DEFAULT_REPORT_PATH : path.trim());
    }
}
