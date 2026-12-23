package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;

public final class QualityGateService {

    private static final Gson GSON = new Gson();
    private static final Type A11Y_LIST_TYPE = new TypeToken<List<A11yPageReport>>() {
    }.getType();
    private static final Type VISUAL_LIST_TYPE = new TypeToken<List<VisualPageReport>>() {
    }.getType();

    private final Path projectRoot;

    public QualityGateService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record A11yViolationItem(String ruleId, String severity, String message, int count) {
    }

    public record A11yPageReport(
            String timestamp,
            String pageName,
            String pageUrl,
            int criticalCount,
            int warningCount,
            List<A11yViolationItem> violations) {
    }

    public record VisualPageReport(
            String timestamp,
            String pageKey,
            String status,
            double diffPercent,
            double maxAllowedPercent,
            String diffImageUrl,
            String message) {
    }

    public record QualitySnapshot(
            List<A11yPageReport> accessibilityReports,
            List<VisualPageReport> visualReports) {
    }

    public QualitySnapshot readSnapshot() {
        return new QualitySnapshot(readA11yReports(), readVisualReports());
    }

    public String acceptVisualBaseline(String rawPageKey) throws IOException {
        String key = (rawPageKey == null ? "" : rawPageKey.trim().toLowerCase(Locale.ROOT))
                .replaceAll("[^a-z0-9_-]+", "");
        if (key.isBlank()) {
            throw new IllegalArgumentException("Invalid visual baseline page key.");
        }
        Path latest = projectRoot.resolve(".analyst-data/visual-latest/" + key + ".png").normalize();
        Path baseline = projectRoot.resolve(".analyst-data/visual-baselines/" + key + ".png").normalize();
        if (!Files.isRegularFile(latest)) {
            throw new IllegalArgumentException(
                    "No latest screenshot found for '" + key + "'. Run @visual first.");
        }
        Files.createDirectories(baseline.getParent());
        Files.copy(latest, baseline, StandardCopyOption.REPLACE_EXISTING);
        return "Accepted latest screenshot as new visual baseline for '" + key + "'.";
    }

    private List<A11yPageReport> readA11yReports() {
        Path file = projectRoot.resolve("target/quality-a11y-report.json");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            List<A11yPageReport> parsed = GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), A11Y_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }

    private List<VisualPageReport> readVisualReports() {
        Path file = projectRoot.resolve("target/quality-visual-report.json");
        if (!Files.isRegularFile(file)) {
            return List.of();
        }
        try {
            List<VisualPageReport> parsed = GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), VISUAL_LIST_TYPE);
            return parsed == null ? List.of() : parsed;
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }
}
