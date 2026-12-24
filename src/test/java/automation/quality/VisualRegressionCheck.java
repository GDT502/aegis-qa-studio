package automation.quality;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class VisualRegressionCheck {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Path BASELINE_DIR = Path.of(".analyst-data/visual-baselines");
    private static final Path LATEST_DIR = Path.of(".analyst-data/visual-latest");
    private static final Path DIFF_DIR = Path.of("target/site/aegis-reports");
    private static final Path REPORT_FILE = Path.of("target/quality-visual-report.json");
    private static final Type LIST_TYPE = new TypeToken<List<VisualResult>>() {
    }.getType();
    private static final int CHANNEL_TOLERANCE = 18;

    private VisualRegressionCheck() {
    }

    public record VisualResult(
            String timestamp,
            String pageKey,
            String status,
            double diffPercent,
            double maxAllowedPercent,
            String diffImageUrl,
            String message) {
    }

    public static VisualResult captureAndCompare(WebDriver driver, String rawPageKey, double maxAllowedPercent)
            throws IOException {
        String viewport = System.getProperty("test.viewport", "desktop").trim().toLowerCase(Locale.ROOT);
        String suffix = ("mobile".equals(viewport) || "tablet".equals(viewport)) ? "_" + viewport : "";
        String pageKey = sanitizeKey(rawPageKey + suffix);
        byte[] pngBytes = ((TakesScreenshot) driver).getScreenshotAs(OutputType.BYTES);
        BufferedImage currentImg = ImageIO.read(new ByteArrayInputStream(pngBytes));

        Files.createDirectories(BASELINE_DIR);
        Files.createDirectories(LATEST_DIR);
        Files.createDirectories(DIFF_DIR);

        Path latestPath = LATEST_DIR.resolve(pageKey + ".png");
        Files.write(latestPath, pngBytes);

        Path baselinePath = BASELINE_DIR.resolve(pageKey + ".png");
        VisualResult result;

        if (!Files.isRegularFile(baselinePath)) {
            Files.write(baselinePath, pngBytes);
            result = new VisualResult(
                    Instant.now().toString(),
                    pageKey,
                    "BASELINE_CREATED",
                    0.0,
                    maxAllowedPercent,
                    "",
                    "Initial visual baseline saved to " + baselinePath + "."
            );
        } else {
            BufferedImage baselineImg = ImageIO.read(baselinePath.toFile());
            Path diffPath = DIFF_DIR.resolve("visual-diff-" + pageKey + ".png");
            double diffPct = compareAndWriteDiff(baselineImg, currentImg, diffPath);
            boolean passed = diffPct <= maxAllowedPercent;
            result = new VisualResult(
                    Instant.now().toString(),
                    pageKey,
                    passed ? "PASSED" : "VISUAL_DRIFT",
                    diffPct,
                    maxAllowedPercent,
                    "/reports/visual-diff-" + pageKey + ".png",
                    passed
                            ? String.format("Visual match: %.2f%% diff (<= %.2f%% threshold).",
                                    diffPct, maxAllowedPercent)
                            : String.format("Visual drift detected: %.2f%% diff exceeds %.2f%% threshold!",
                                    diffPct, maxAllowedPercent)
            );
        }

        persistResult(result);
        return result;
    }

    public static double compareAndWriteDiff(BufferedImage baseline, BufferedImage current, Path diffOut)
            throws IOException {
        if (baseline == null || current == null) {
            throw new IOException("Could not decode baseline or current screenshot image.");
        }
        int width = Math.min(baseline.getWidth(), current.getWidth());
        int height = Math.min(baseline.getHeight(), current.getHeight());
        if (width <= 0 || height <= 0) {
            return 0.0;
        }
        long totalPixels = (long) Math.max(baseline.getWidth(), current.getWidth())
                * Math.max(baseline.getHeight(), current.getHeight());
        long diffPixels = totalPixels - ((long) width * height);

        BufferedImage diffImg = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        int highlightRgb = new Color(239, 68, 68).getRGB();

        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int rgbA = baseline.getRGB(x, y);
                int rgbB = current.getRGB(x, y);
                if (pixelsDiffer(rgbA, rgbB)) {
                    diffPixels++;
                    diffImg.setRGB(x, y, highlightRgb);
                } else {
                    diffImg.setRGB(x, y, dimPixel(rgbB));
                }
            }
        }
        if (diffOut != null) {
            if (diffOut.getParent() != null) {
                Files.createDirectories(diffOut.getParent());
            }
            ImageIO.write(diffImg, "png", diffOut.toFile());
        }
        if (totalPixels <= 0) {
            return 0.0;
        }
        return Math.round(((double) diffPixels / totalPixels) * 10000.0) / 100.0;
    }

    private static boolean pixelsDiffer(int rgbA, int rgbB) {
        int dr = Math.abs(((rgbA >> 16) & 0xff) - ((rgbB >> 16) & 0xff));
        int dg = Math.abs(((rgbA >> 8) & 0xff) - ((rgbB >> 8) & 0xff));
        int db = Math.abs((rgbA & 0xff) - (rgbB & 0xff));
        return dr > CHANNEL_TOLERANCE || dg > CHANNEL_TOLERANCE || db > CHANNEL_TOLERANCE;
    }

    private static int dimPixel(int rgb) {
        int r = ((rgb >> 16) & 0xff) / 2;
        int g = ((rgb >> 8) & 0xff) / 2;
        int b = (rgb & 0xff) / 2;
        return (r << 16) | (g << 8) | b;
    }

    private static String sanitizeKey(String raw) {
        String cleaned = (raw == null ? "page" : raw.trim().toLowerCase(Locale.ROOT))
                .replaceAll("[^a-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        return cleaned.isBlank() ? "page" : cleaned;
    }

    private static synchronized void persistResult(VisualResult result) {
        try {
            Files.createDirectories(REPORT_FILE.getParent());
            List<VisualResult> existing = new ArrayList<>();
            if (Files.isRegularFile(REPORT_FILE)) {
                try {
                    String raw = Files.readString(REPORT_FILE, StandardCharsets.UTF_8);
                    List<VisualResult> parsed = GSON.fromJson(raw, LIST_TYPE);
                    if (parsed != null) {
                        parsed.stream().filter(r -> r != null && r.pageKey() != null).forEach(existing::add);
                    }
                } catch (com.google.gson.JsonParseException ignored) {
                    // Recover cleanly from truncated concurrent read
                }
            }
            existing.removeIf(r -> result.pageKey() != null && r.pageKey().equalsIgnoreCase(result.pageKey()));
            existing.add(result);
            Path tmp = REPORT_FILE.resolveSibling(REPORT_FILE.getFileName() + "." + ProcessHandle.current().pid());
            Files.writeString(tmp, GSON.toJson(existing) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, REPORT_FILE, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }
}
