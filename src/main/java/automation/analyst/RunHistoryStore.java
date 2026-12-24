package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class RunHistoryStore {

    private static final int MAX_HISTORY_ENTRIES = 50;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<RunHistoryEntry>>() {
    }.getType();

    private final Path historyFile;

    public RunHistoryStore(Path projectRoot) {
        this.historyFile = projectRoot.toAbsolutePath().normalize()
                .resolve(".analyst-data/run-history.json");
    }

    public record RunHistoryEntry(
            String runId,
            String timestamp,
            String browser,
            String tags,
            int totalScenarios,
            int passed,
            int failed,
            int pending,
            long durationSeconds,
            int analystsUsed,
            int clonesSpawned,
            int healingCount,
            List<String> failedScenarios,
            Map<String, String> scenarioResults) {
    }

    public record FlakyScenario(
            String scenarioName,
            int passes,
            int failures,
            String lastStatus) {
    }

    public record SpeedBenchmark(
            int singleAnalystRuns,
            double avgSecondsPerScenarioSingle,
            int multiAnalystRuns,
            double avgSecondsPerScenarioMulti,
            double estimatedSpeedupPercent,
            String summary) {
    }

    public record HistoryInsights(
            List<RunHistoryEntry> runs,
            List<FlakyScenario> flakyScenarios,
            List<String> latestFailedScenarios,
            SpeedBenchmark speedBenchmark) {
    }

    public synchronized void recordRun(RunHistoryEntry entry) {
        if (entry == null) {
            return;
        }
        List<RunHistoryEntry> entries = new ArrayList<>(loadRuns());
        entries.add(entry);
        while (entries.size() > MAX_HISTORY_ENTRIES) {
            entries.remove(0);
        }
        try {
            Files.createDirectories(historyFile.getParent());
            Path tmp = historyFile.resolveSibling(historyFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(entries) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, historyFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Non-fatal history persistence error
        }
    }

    public synchronized List<RunHistoryEntry> loadRuns() {
        if (!Files.isRegularFile(historyFile)) {
            return List.of();
        }
        try {
            String raw = Files.readString(historyFile, StandardCharsets.UTF_8);
            List<RunHistoryEntry> parsed = GSON.fromJson(raw, LIST_TYPE);
            return parsed == null ? List.of()
                    : parsed.stream().filter(java.util.Objects::nonNull).toList();
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }

    public synchronized HistoryInsights computeInsights() {
        List<RunHistoryEntry> runs = loadRuns();
        List<FlakyScenario> flaky = detectFlakyScenarios(runs);
        List<String> latestFailed = runs.isEmpty()
                ? List.of()
                : (runs.get(runs.size() - 1).failedScenarios() == null
                        ? List.of()
                        : runs.get(runs.size() - 1).failedScenarios());
        SpeedBenchmark benchmark = computeSpeedBenchmark(runs);
        return new HistoryInsights(runs, flaky, latestFailed, benchmark);
    }

    public static RunHistoryEntry createEntry(
            String browser,
            String tags,
            int totalScenarios,
            int passed,
            int failed,
            int pending,
            long durationSeconds,
            int analystsUsed,
            int clonesSpawned,
            int healingCount,
            List<String> failedScenarios,
            Map<String, String> scenarioResults) {
        String id = "RUN-" + Instant.now().toEpochMilli();
        return new RunHistoryEntry(
                id,
                Instant.now().toString(),
                browser == null ? "firefox" : browser,
                tags == null ? "" : tags,
                totalScenarios,
                passed,
                failed,
                pending,
                durationSeconds,
                Math.max(1, analystsUsed),
                Math.max(0, clonesSpawned),
                Math.max(0, healingCount),
                failedScenarios == null ? List.of() : List.copyOf(failedScenarios),
                scenarioResults == null ? Map.of() : Map.copyOf(scenarioResults)
        );
    }

    private static List<FlakyScenario> detectFlakyScenarios(List<RunHistoryEntry> runs) {
        Map<String, int[]> counts = new LinkedHashMap<>();
        Map<String, String> lastStatus = new LinkedHashMap<>();
        for (RunHistoryEntry run : runs) {
            if (run.scenarioResults() == null) {
                continue;
            }
            for (Map.Entry<String, String> e : run.scenarioResults().entrySet()) {
                String scenario = e.getKey();
                String status = e.getValue();
                int[] pf = counts.computeIfAbsent(scenario, k -> new int[2]);
                if ("SUCCESS".equalsIgnoreCase(status)) {
                    pf[0]++;
                } else if ("FAILURE".equalsIgnoreCase(status) || "ERROR".equalsIgnoreCase(status)) {
                    pf[1]++;
                }
                lastStatus.put(scenario, status);
            }
        }
        List<FlakyScenario> flaky = new ArrayList<>();
        for (Map.Entry<String, int[]> e : counts.entrySet()) {
            int passes = e.getValue()[0];
            int fails = e.getValue()[1];
            if (passes > 0 && fails > 0) {
                flaky.add(new FlakyScenario(
                        e.getKey(),
                        passes,
                        fails,
                        lastStatus.getOrDefault(e.getKey(), "UNKNOWN")
                ));
            }
        }
        return flaky;
    }

    private static SpeedBenchmark computeSpeedBenchmark(List<RunHistoryEntry> runs) {
        int singleRuns = 0;
        double singleTotalRate = 0.0;
        int multiRuns = 0;
        double multiTotalRate = 0.0;

        for (RunHistoryEntry run : runs) {
            if (run.totalScenarios() <= 0 || run.durationSeconds() <= 0) {
                continue;
            }
            double secPerScenario = (double) run.durationSeconds() / run.totalScenarios();
            if (run.analystsUsed() >= 2) {
                multiRuns++;
                multiTotalRate += secPerScenario;
            } else {
                singleRuns++;
                singleTotalRate += secPerScenario;
            }
        }

        double avgSingle = singleRuns > 0 ? round2(singleTotalRate / singleRuns) : 0.0;
        double avgMulti = multiRuns > 0 ? round2(multiTotalRate / multiRuns) : 0.0;
        double speedupPct = 0.0;
        String summary;

        if (singleRuns > 0 && multiRuns > 0 && avgSingle > 0) {
            speedupPct = round2(((avgSingle - avgMulti) / avgSingle) * 100.0);
            summary = speedupPct > 0
                    ? String.format("Multi-analyst cloning is %.1f%% faster per scenario (%.2fs vs %.2fs).",
                            speedupPct, avgMulti, avgSingle)
                    : String.format("Multi-analyst average %.2fs/scenario vs single-analyst %.2fs/scenario.",
                            avgMulti, avgSingle);
        } else if (multiRuns > 0) {
            summary = String.format("Multi-analyst average: %.2fs/scenario across %d run(s). "
                    + "Run once with 1 Analyst to compare speedup.", avgMulti, multiRuns);
        } else if (singleRuns > 0) {
            summary = String.format("Single-analyst average: %.2fs/scenario across %d run(s). "
                    + "Enable Runtime Auto-Clone to benchmark speedup.", avgSingle, singleRuns);
        } else {
            summary = "Run at least one suite to populate speed benchmarks and pass-rate trends.";
        }

        return new SpeedBenchmark(singleRuns, avgSingle, multiRuns, avgMulti, speedupPct, summary);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
