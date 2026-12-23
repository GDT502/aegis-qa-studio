package automation.analyst;

import automation.analyst.UniversalReportImporter.ImportedReportSummary;
import automation.analyst.UniversalReportImporter.ImportedTestCase;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

public final class FilmstripService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private final Path projectRoot;

    public FilmstripService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record FilmstripFrame(
            int index,
            String stepDescription,
            String stepResult,
            String imageUrl) {
    }

    public record ScenarioFilmstrip(
            String id,
            String scenarioName,
            String featureName,
            String result,
            long durationMs,
            List<FilmstripFrame> frames) {
    }

    public List<ScenarioFilmstrip> scanFilmstrips() {
        Path serenityDir = projectRoot.resolve("target/site/serenity");
        if (!Files.isDirectory(serenityDir)) {
            return List.of();
        }
        List<ScenarioFilmstrip> results = new ArrayList<>();
        Path polyFilmstripDir = serenityDir.resolve("filmstrip");
        if (Files.isDirectory(polyFilmstripDir)) {
            try (Stream<Path> files = Files.list(polyFilmstripDir)) {
                List<Path> manifests = files
                        .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
                for (Path file : manifests) {
                    ScenarioFilmstrip strip = parsePolyglotManifest(file);
                    if (strip != null && !strip.frames().isEmpty()) {
                        results.add(strip);
                    }
                }
            } catch (IOException ignored) {
                // Continue to standard Serenity scan
            }
        }
        if (!results.isEmpty()) {
            return results;
        }
        try (Stream<Path> files = Files.list(serenityDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
            for (Path file : jsonFiles) {
                ScenarioFilmstrip strip = parseFile(file);
                if (strip != null && !strip.frames().isEmpty()) {
                    results.add(strip);
                }
            }
        } catch (IOException ignored) {
            return List.of();
        }
        return results;
    }

    public static void ingestCypressScreenshots(Path projectRoot, ImportedReportSummary imported) {
        Path root = projectRoot.toAbsolutePath().normalize();
        ingestCypressScreenshotsFrom(
                root,
                root.resolve("cypress/screenshots"),
                root.resolve("target/aegis-generated/cypress-js/filmstrip-labels.json"),
                imported);
    }

    public static void ingestCypressScreenshotsFrom(
            Path projectRoot,
            Path cyShotsDir,
            Path labelsFile,
            ImportedReportSummary imported) {
        Path root = projectRoot.toAbsolutePath().normalize();
        if (cyShotsDir == null || !Files.isDirectory(cyShotsDir)) {
            return;
        }
        Map<String, JsonObject> scenarioMeta = new LinkedHashMap<>();
        if (Files.isRegularFile(labelsFile)) {
            try {
                JsonObject parsed = GSON.fromJson(
                        Files.readString(labelsFile, StandardCharsets.UTF_8), JsonObject.class);
                if (parsed != null) {
                    for (Map.Entry<String, JsonElement> e : parsed.entrySet()) {
                        if (e.getValue().isJsonObject()) {
                            scenarioMeta.put(e.getKey(), e.getValue().getAsJsonObject());
                        }
                    }
                }
            } catch (IOException | JsonParseException ignored) {
                // Continue with filename-derived metadata
            }
        }

        Path destDir = root.resolve("target/site/serenity/filmstrip");
        try {
            Files.createDirectories(destDir);
            Map<String, List<Path>> bySlug = new LinkedHashMap<>();
            try (Stream<Path> walk = Files.walk(cyShotsDir)) {
                List<Path> pngs = walk
                        .filter(p -> Files.isRegularFile(p)
                                && p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".png"))
                        .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                        .toList();
                for (Path png : pngs) {
                    String name = png.getFileName().toString();
                    if (name.startsWith("aegis-fs__")) {
                        String[] parts = name.replaceFirst("\\.png$", "").split("__");
                        String slug = parts.length >= 2 ? parts[1] : "scenario";
                        bySlug.computeIfAbsent(slug, k -> new ArrayList<>()).add(png);
                    }
                }
            }

            for (Map.Entry<String, List<Path>> entry : bySlug.entrySet()) {
                String slug = entry.getKey();
                JsonObject meta = scenarioMeta.get(slug);
                String scName = meta != null ? str(meta, "scenarioName") : slug;
                String featName = meta != null ? str(meta, "featureName") : "Cypress Suite";
                JsonArray labelsArr = meta != null && meta.has("steps") && meta.get("steps").isJsonArray()
                        ? meta.getAsJsonArray("steps") : new JsonArray();

                String result = "SUCCESS";
                long durationMs = 0L;
                if (imported != null && imported.cases() != null) {
                    String scNorm = UnifiedHtmlReportGenerator.normalizeName(scName);
                    for (ImportedTestCase tc : imported.cases()) {
                        if (UnifiedHtmlReportGenerator.namesMatch(
                                UnifiedHtmlReportGenerator.normalizeName(tc.name()), scNorm)) {
                            result = "PASSED".equalsIgnoreCase(tc.status()) ? "SUCCESS" : "FAILURE";
                            durationMs = Math.max(1L, Math.round(tc.durationSeconds() * 1000.0));
                            break;
                        }
                    }
                }

                List<FilmstripFrame> frames = new ArrayList<>();
                int frameIdx = 1;
                for (Path srcPng : entry.getValue()) {
                    String fname = srcPng.getFileName().toString();
                    Files.copy(srcPng, destDir.resolve(fname), StandardCopyOption.REPLACE_EXISTING);
                    String[] parts = fname.replaceFirst("\\.png$", "").split("__");
                    int stepNum = frameIdx;
                    if (parts.length >= 3) {
                        try {
                            stepNum = Integer.parseInt(parts[2]);
                        } catch (NumberFormatException ignored) {
                            stepNum = frameIdx;
                        }
                    }
                    String desc = (stepNum >= 1 && stepNum <= labelsArr.size())
                            ? labelsArr.get(stepNum - 1).getAsString()
                            : "Step " + stepNum;
                    frames.add(new FilmstripFrame(frameIdx++, desc, result, "/reports/filmstrip/" + fname));
                }

                ScenarioFilmstrip strip = new ScenarioFilmstrip(slug, scName, featName, result, durationMs, frames);
                Files.writeString(destDir.resolve(slug + ".json"), GSON.toJson(strip), StandardCharsets.UTF_8);
            }
        } catch (IOException ignored) {
            // Non-fatal filmstrip ingestion
        }
    }

    private ScenarioFilmstrip parsePolyglotManifest(Path file) {
        try {
            ScenarioFilmstrip strip = GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), ScenarioFilmstrip.class);
            if (strip == null || strip.frames() == null || strip.frames().isEmpty()) {
                return null;
            }
            return strip;
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private ScenarioFilmstrip parseFile(Path file) {
        try {
            JsonObject obj = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            if (obj == null || !obj.has("title") || !obj.has("testSteps")) {
                return null;
            }
            List<FilmstripFrame> frames = new ArrayList<>();
            collectFrames(obj.getAsJsonArray("testSteps"), frames);
            if (frames.isEmpty()) {
                return null;
            }
            String featureName = obj.has("userStory") && obj.get("userStory").isJsonObject()
                    ? str(obj.getAsJsonObject("userStory"), "storyName") : "";
            long duration = obj.has("duration") && obj.get("duration").isJsonPrimitive()
                    ? obj.get("duration").getAsLong() : 0L;
            return new ScenarioFilmstrip(
                    file.getFileName().toString().replace(".json", ""),
                    str(obj, "title"),
                    featureName,
                    str(obj, "result"),
                    duration,
                    frames
            );
        } catch (IOException | JsonParseException | IllegalStateException ignored) {
            return null;
        }
    }

    private void collectFrames(JsonArray steps, List<FilmstripFrame> sink) {
        if (steps == null) {
            return;
        }
        for (JsonElement el : steps) {
            if (!el.isJsonObject()) {
                continue;
            }
            JsonObject step = el.getAsJsonObject();
            String desc = str(step, "description");
            String res = str(step, "result");
            if (step.has("screenshots") && step.get("screenshots").isJsonArray()) {
                for (JsonElement shotEl : step.getAsJsonArray("screenshots")) {
                    if (shotEl.isJsonObject()) {
                        String png = str(shotEl.getAsJsonObject(), "screenshot");
                        if (!png.isBlank()) {
                            String url = "/reports/" + png;
                            boolean duplicateLast = !sink.isEmpty()
                                    && sink.get(sink.size() - 1).imageUrl().equals(url);
                            if (!duplicateLast) {
                                sink.add(new FilmstripFrame(sink.size() + 1, desc, res, url));
                            }
                        }
                    }
                }
            }
            if (step.has("children") && step.get("children").isJsonArray()) {
                collectFrames(step.getAsJsonArray("children"), sink);
            }
        }
    }

    private static String str(JsonObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) {
            return "";
        }
        return obj.get(key).getAsString();
    }
}
