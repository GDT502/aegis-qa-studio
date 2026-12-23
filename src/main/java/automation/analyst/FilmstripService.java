package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

public final class FilmstripService {

    private static final Gson GSON = new Gson();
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
