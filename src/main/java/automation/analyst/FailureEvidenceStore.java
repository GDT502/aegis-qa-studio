package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class FailureEvidenceStore {

    public static final String EVIDENCE_REL_DIR = "target/site/aegis-reports/evidence";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path projectRoot;
    private final Path evidenceDir;

    public FailureEvidenceStore(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.evidenceDir = this.projectRoot.resolve(EVIDENCE_REL_DIR);
    }

    public record ConsoleEntry(
            String level,
            String message,
            String source,
            String timestamp) {
    }

    public record NetworkFailure(
            String method,
            String url,
            int status,
            String statusText,
            long durationMs,
            String resourceType,
            String errorText) {
    }

    public record ScenarioEvidence(
            String id,
            String scenarioName,
            String featureName,
            String engine,
            String capturedAt,
            String pageUrl,
            String pageTitle,
            String screenshotUrl,
            List<ConsoleEntry> consoleErrors,
            List<NetworkFailure> networkFailures,
            String domSnippet,
            String summary) {

        public boolean hasSignals() {
            return (consoleErrors != null && !consoleErrors.isEmpty())
                    || (networkFailures != null && !networkFailures.isEmpty())
                    || (domSnippet != null && !domSnippet.isBlank())
                    || (pageUrl != null && !pageUrl.isBlank());
        }
    }

    public Path evidenceDir() {
        return evidenceDir;
    }

    public void save(ScenarioEvidence evidence) throws IOException {
        if (evidence == null) {
            return;
        }
        Files.createDirectories(evidenceDir);
        String slug = toSlug(evidence.id() == null || evidence.id().isBlank()
                ? evidence.scenarioName() : evidence.id());
        Path target = evidenceDir.resolve(slug + ".json");
        Path tmp = evidenceDir.resolve(slug + ".json.tmp");
        Files.writeString(tmp, GSON.toJson(evidence) + System.lineSeparator(), StandardCharsets.UTF_8);
        Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
    }

    public List<ScenarioEvidence> loadAll() {
        if (!Files.isDirectory(evidenceDir)) {
            return List.of();
        }
        List<ScenarioEvidence> results = new ArrayList<>();
        try (Stream<Path> files = Files.list(evidenceDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
            for (Path file : jsonFiles) {
                ScenarioEvidence ev = parseFile(file);
                if (ev != null) {
                    results.add(ev);
                }
            }
        } catch (IOException ignored) {
            return List.of();
        }
        return results;
    }

    public ScenarioEvidence findForScenario(String scenarioName) {
        return matchEvidence(scenarioName, loadAll());
    }

    public boolean deleteForScenario(String scenarioName) {
        if (scenarioName == null || scenarioName.isBlank() || !Files.isDirectory(evidenceDir)) {
            return false;
        }
        String targetNorm = UnifiedHtmlReportGenerator.normalizeName(scenarioName);
        boolean deletedAny = false;
        try (Stream<Path> files = Files.list(evidenceDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .toList();
            for (Path file : jsonFiles) {
                ScenarioEvidence ev = parseFile(file);
                if (ev != null) {
                    String evNorm = UnifiedHtmlReportGenerator.normalizeName(ev.scenarioName());
                    if (UnifiedHtmlReportGenerator.namesMatch(targetNorm, evNorm)) {
                        Files.deleteIfExists(file);
                        String base = file.getFileName().toString().replaceFirst("\\.json$", "");
                        Files.deleteIfExists(evidenceDir.resolve(base + ".png"));
                        deletedAny = true;
                    }
                }
            }
        } catch (IOException ignored) {
            return deletedAny;
        }
        return deletedAny;
    }

    public static ScenarioEvidence matchEvidence(String scenarioName, List<ScenarioEvidence> all) {
        if (scenarioName == null || scenarioName.isBlank() || all == null || all.isEmpty()) {
            return null;
        }
        String targetNorm = UnifiedHtmlReportGenerator.normalizeName(scenarioName);
        for (ScenarioEvidence ev : all) {
            if (ev != null) {
                String evNorm = UnifiedHtmlReportGenerator.normalizeName(ev.scenarioName());
                if (UnifiedHtmlReportGenerator.namesMatch(targetNorm, evNorm)) {
                    return ev;
                }
            }
        }
        return null;
    }

    public static String buildSummary(
            List<ConsoleEntry> consoleErrors,
            List<NetworkFailure> networkFailures) {
        List<String> parts = new ArrayList<>();
        if (networkFailures != null && !networkFailures.isEmpty()) {
            NetworkFailure first = networkFailures.get(0);
            String label = first.status() > 0
                    ? first.status() + " " + safe(first.method()) + " " + shortenUrl(first.url())
                    : "FAILED " + safe(first.method()) + " " + shortenUrl(first.url());
            parts.add(networkFailures.size() + " failed network call(s) (" + label.trim() + ")");
        }
        if (consoleErrors != null && !consoleErrors.isEmpty()) {
            long severe = consoleErrors.stream()
                    .filter(c -> c != null && c.level() != null
                            && !"WARN".equalsIgnoreCase(c.level()) && !"WARNING".equalsIgnoreCase(c.level()))
                    .count();
            if (severe > 0) {
                parts.add(severe + " JS/console error(s)");
            } else {
                parts.add(consoleErrors.size() + " console warning(s)");
            }
        }
        return parts.isEmpty() ? "DOM / page snapshot captured at failure" : String.join(" \u2022 ", parts);
    }

    public static String toSlug(String raw) {
        if (raw == null || raw.isBlank()) {
            return "scenario-evidence";
        }
        String slug = raw.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty()) {
            return "scenario-evidence";
        }
        return slug.length() > 72 ? slug.substring(0, 72) : slug;
    }

    private ScenarioEvidence parseFile(Path file) {
        try {
            ScenarioEvidence parsed = GSON.fromJson(
                    Files.readString(file, StandardCharsets.UTF_8), ScenarioEvidence.class);
            if (parsed == null) {
                return null;
            }
            List<ConsoleEntry> console = parsed.consoleErrors() == null ? List.of() : parsed.consoleErrors();
            List<NetworkFailure> net = parsed.networkFailures() == null ? List.of() : parsed.networkFailures();
            String summary = (parsed.summary() == null || parsed.summary().isBlank())
                    ? buildSummary(console, net) : parsed.summary();
            return new ScenarioEvidence(
                    safe(parsed.id()),
                    safe(parsed.scenarioName()),
                    safe(parsed.featureName()),
                    safe(parsed.engine()),
                    safe(parsed.capturedAt()),
                    safe(parsed.pageUrl()),
                    safe(parsed.pageTitle()),
                    safe(parsed.screenshotUrl()),
                    console,
                    net,
                    safe(parsed.domSnippet()),
                    summary
            );
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private static String shortenUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String trimmed = url.trim();
        int idx = trimmed.indexOf("://");
        if (idx > 0) {
            int slash = trimmed.indexOf('/', idx + 3);
            if (slash > 0) {
                trimmed = trimmed.substring(slash);
            }
        }
        return trimmed.length() > 64 ? trimmed.substring(0, 61) + "..." : trimmed;
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
