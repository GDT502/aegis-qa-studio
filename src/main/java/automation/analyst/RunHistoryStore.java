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
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class RunHistoryStore {

    private static final int MAX_HISTORY_ENTRIES = 50;
    private static final int RECENT_TREND_WINDOW = 8;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<RunHistoryEntry>>() {
    }.getType();
    private static final Type QUARANTINE_MAP_TYPE = new TypeToken<Map<String, QuarantineRecord>>() {
    }.getType();

    private final Path historyFile;
    private final Path quarantineFile;

    public RunHistoryStore(Path projectRoot) {
        Path normalized = projectRoot.toAbsolutePath().normalize();
        this.historyFile = normalized.resolve(".analyst-data/run-history.json");
        this.quarantineFile = normalized.resolve(".analyst-data/quarantine.json");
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

    public static final int DEFAULT_QUARANTINE_DAYS = 7;

    private static final java.util.regex.Pattern TICKET_ID_PATTERN =
            java.util.regex.Pattern.compile("\\b([A-Z]{2,10}-\\d{1,7})\\b");
    private static final java.util.regex.Pattern OWNER_HANDLE_PATTERN =
            java.util.regex.Pattern.compile("(@[a-zA-Z0-9._-]{2,40})");

    public record QuarantineRecord(
            String scenarioName,
            String reason,
            String quarantinedAt,
            String expiresAt,
            String owner,
            String ticketId) {

        public QuarantineRecord(String scenarioName, String reason, String quarantinedAt) {
            this(scenarioName, reason, quarantinedAt,
                    defaultExpiryFrom(quarantinedAt, DEFAULT_QUARANTINE_DAYS), "", "");
        }

        public QuarantineRecord(
                String scenarioName, String reason, String quarantinedAt, String expiresAt) {
            this(scenarioName, reason, quarantinedAt, expiresAt, "", "");
        }

        public String effectiveOwner() {
            return owner == null ? "" : owner.trim();
        }

        public String effectiveTicketId() {
            return ticketId == null ? "" : ticketId.trim();
        }

        public String effectiveExpiresAt() {
            if (expiresAt != null && !expiresAt.isBlank()) {
                return expiresAt;
            }
            return defaultExpiryFrom(quarantinedAt, DEFAULT_QUARANTINE_DAYS);
        }

        public boolean isExpired() {
            return isExpiredAt(Instant.now());
        }

        public boolean isExpiredAt(Instant now) {
            try {
                return !now.isBefore(Instant.parse(effectiveExpiresAt()));
            } catch (Exception ignored) {
                return false;
            }
        }

        public long daysRemaining() {
            try {
                Instant exp = Instant.parse(effectiveExpiresAt());
                long seconds = java.time.Duration.between(Instant.now(), exp).getSeconds();
                if (seconds <= 0L) {
                    return 0L;
                }
                return Math.max(1L, (seconds + 86399L) / 86400L);
            } catch (Exception ignored) {
                return DEFAULT_QUARANTINE_DAYS;
            }
        }
    }

    public record GateFailureSplit(
            int blockingFailures,
            int activeQuarantinedFailures,
            int expiredQuarantinedFailures) {
    }

    public record FlakyScenario(
            String scenarioName,
            int passes,
            int failures,
            String lastStatus,
            double passRatePercent,
            int flipCount,
            int flakinessScore,
            List<String> recentTrend,
            boolean quarantined,
            String quarantineReason) {

        public FlakyScenario(String scenarioName, int passes, int failures, String lastStatus) {
            this(scenarioName, passes, failures, lastStatus,
                    (passes + failures) > 0 ? Math.round((passes * 1000.0) / (passes + failures)) / 10.0 : 0.0,
                    0, 0, List.of(), false, "");
        }
    }

    public record ScenarioStability(
            String scenarioName,
            int passes,
            int failures,
            int totalRuns,
            double passRatePercent,
            int flipCount,
            int flakinessScore,
            String classification,
            String lastStatus,
            List<String> recentTrend,
            boolean quarantined,
            String quarantineReason,
            String quarantinedAt,
            String quarantineExpiresAt,
            boolean quarantineExpired,
            long quarantineDaysRemaining,
            String quarantineOwner,
            String quarantineTicketId) {

        public ScenarioStability(
                String scenarioName,
                int passes,
                int failures,
                int totalRuns,
                double passRatePercent,
                int flipCount,
                int flakinessScore,
                String classification,
                String lastStatus,
                List<String> recentTrend,
                boolean quarantined,
                String quarantineReason,
                String quarantinedAt) {
            this(scenarioName, passes, failures, totalRuns, passRatePercent, flipCount,
                    flakinessScore, classification, lastStatus, recentTrend,
                    quarantined, quarantineReason, quarantinedAt, "", false, 0L, "", "");
        }

        public ScenarioStability(
                String scenarioName,
                int passes,
                int failures,
                int totalRuns,
                double passRatePercent,
                int flipCount,
                int flakinessScore,
                String classification,
                String lastStatus,
                List<String> recentTrend,
                boolean quarantined,
                String quarantineReason,
                String quarantinedAt,
                String quarantineExpiresAt,
                boolean quarantineExpired,
                long quarantineDaysRemaining) {
            this(scenarioName, passes, failures, totalRuns, passRatePercent, flipCount,
                    flakinessScore, classification, lastStatus, recentTrend,
                    quarantined, quarantineReason, quarantinedAt,
                    quarantineExpiresAt, quarantineExpired, quarantineDaysRemaining, "", "");
        }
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
            SpeedBenchmark speedBenchmark,
            List<ScenarioStability> scenarioStability,
            double suiteStabilityScore,
            int flakyCount,
            int chronicFailureCount,
            int quarantinedCount,
            int expiredQuarantineCount) {

        public HistoryInsights(
                List<RunHistoryEntry> runs,
                List<FlakyScenario> flakyScenarios,
                List<String> latestFailedScenarios,
                SpeedBenchmark speedBenchmark,
                List<ScenarioStability> scenarioStability,
                double suiteStabilityScore,
                int flakyCount,
                int chronicFailureCount,
                int quarantinedCount) {
            this(runs, flakyScenarios, latestFailedScenarios, speedBenchmark,
                    scenarioStability, suiteStabilityScore, flakyCount,
                    chronicFailureCount, quarantinedCount, 0);
        }

        public HistoryInsights(
                List<RunHistoryEntry> runs,
                List<FlakyScenario> flakyScenarios,
                List<String> latestFailedScenarios,
                SpeedBenchmark speedBenchmark) {
            this(runs, flakyScenarios, latestFailedScenarios, speedBenchmark,
                    List.of(), 100.0, flakyScenarios == null ? 0 : flakyScenarios.size(), 0, 0, 0);
        }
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
        writeJsonAtomically(historyFile, entries);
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

    public synchronized Map<String, QuarantineRecord> loadQuarantined() {
        if (!Files.isRegularFile(quarantineFile)) {
            return Map.of();
        }
        try {
            String raw = Files.readString(quarantineFile, StandardCharsets.UTF_8);
            Map<String, QuarantineRecord> parsed = GSON.fromJson(raw, QUARANTINE_MAP_TYPE);
            if (parsed == null) {
                return Map.of();
            }
            Map<String, QuarantineRecord> clean = new LinkedHashMap<>();
            for (Map.Entry<String, QuarantineRecord> e : parsed.entrySet()) {
                if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                    clean.put(e.getKey(), e.getValue());
                }
            }
            return clean;
        } catch (IOException | JsonParseException ignored) {
            return Map.of();
        }
    }

    public synchronized QuarantineRecord getQuarantineRecord(String scenarioName) {
        if (scenarioName == null || scenarioName.isBlank()) {
            return null;
        }
        String cleaned = scenarioName.trim();
        Map<String, QuarantineRecord> current = loadQuarantined();
        QuarantineRecord direct = current.get(normalizeKey(cleaned));
        if (direct != null) {
            return direct;
        }
        for (QuarantineRecord qr : current.values()) {
            if (qr != null && cleaned.equalsIgnoreCase(qr.scenarioName())) {
                return qr;
            }
        }
        return null;
    }

    public synchronized HistoryInsights setQuarantined(
            String scenarioName,
            boolean quarantined,
            String reason) {
        return setQuarantined(scenarioName, quarantined, reason, DEFAULT_QUARANTINE_DAYS, null, null);
    }

    public synchronized HistoryInsights setQuarantined(
            String scenarioName,
            boolean quarantined,
            String reason,
            int expiryDays) {
        return setQuarantined(scenarioName, quarantined, reason, expiryDays, null, null);
    }

    public synchronized HistoryInsights setQuarantined(
            String scenarioName,
            boolean quarantined,
            String reason,
            int expiryDays,
            String owner,
            String ticketId) {
        if (scenarioName == null || scenarioName.isBlank()) {
            throw new IllegalArgumentException("Scenario name is required for quarantine action.");
        }
        int safeDays = expiryDays <= 0 ? DEFAULT_QUARANTINE_DAYS : Math.min(30, expiryDays);
        String cleanedName = scenarioName.trim();
        String key = normalizeKey(cleanedName);
        Map<String, QuarantineRecord> current = new LinkedHashMap<>(loadQuarantined());
        if (quarantined) {
            String cleanReason = (reason == null || reason.isBlank())
                    ? "Quarantined for flakiness investigation"
                    : reason.trim();
            if (cleanReason.length() > 240) {
                cleanReason = cleanReason.substring(0, 240);
            }
            String resolvedOwner = sanitizeOwner(owner, cleanReason);
            String resolvedTicket = sanitizeTicketId(ticketId, cleanReason);
            Instant now = Instant.now();
            Instant exp = now.plus(java.time.Duration.ofDays(safeDays));
            current.put(key, new QuarantineRecord(
                    cleanedName, cleanReason, now.toString(), exp.toString(),
                    resolvedOwner, resolvedTicket));
        } else {
            current.remove(key);
            current.entrySet().removeIf(e -> cleanedName.equalsIgnoreCase(e.getValue().scenarioName()));
        }
        writeJsonAtomically(quarantineFile, current);
        return computeInsights();
    }

    static String sanitizeOwner(String explicitOwner, String reason) {
        if (explicitOwner != null && !explicitOwner.isBlank()) {
            String clean = explicitOwner.trim().replaceAll("[\\r\\n]+", " ");
            if (clean.length() > 48) {
                clean = clean.substring(0, 48);
            }
            return clean.startsWith("@") ? clean : "@" + clean;
        }
        if (reason != null && !reason.isBlank()) {
            var m = OWNER_HANDLE_PATTERN.matcher(reason);
            if (m.find()) {
                return m.group(1);
            }
        }
        return "";
    }

    static String sanitizeTicketId(String explicitTicket, String reason) {
        if (explicitTicket != null && !explicitTicket.isBlank()) {
            String clean = explicitTicket.trim().toUpperCase(Locale.ROOT)
                    .replaceAll("[^A-Z0-9_-]", "");
            return clean.length() > 32 ? clean.substring(0, 32) : clean;
        }
        if (reason != null && !reason.isBlank()) {
            var m = TICKET_ID_PATTERN.matcher(reason);
            if (m.find()) {
                return m.group(1);
            }
        }
        return "";
    }

    public static GateFailureSplit evaluateGateFailures(
            AnalystModels.TestRunSummary run,
            HistoryInsights history) {
        if (run == null) {
            return new GateFailureSplit(0, 0, 0);
        }
        int rawFailures = run.failed() + run.broken();
        if (rawFailures <= 0) {
            return new GateFailureSplit(0, 0, 0);
        }
        if (history == null || history.scenarioStability() == null || history.scenarioStability().isEmpty()
                || run.outcomes() == null || run.outcomes().isEmpty()) {
            return new GateFailureSplit(rawFailures, 0, 0);
        }
        Map<String, ScenarioStability> byNorm = new LinkedHashMap<>();
        for (ScenarioStability st : history.scenarioStability()) {
            byNorm.put(UnifiedHtmlReportGenerator.normalizeName(st.scenarioName()), st);
        }
        int blocking = 0;
        int activeQ = 0;
        int expiredQ = 0;
        for (AnalystModels.OutcomeSummary outcome : run.outcomes()) {
            if (outcome == null || outcome.result() == null) {
                continue;
            }
            String res = outcome.result().trim().toUpperCase(Locale.ROOT);
            if (!"FAILURE".equals(res) && !"FAILED".equals(res)
                    && !"ERROR".equals(res) && !"BROKEN".equals(res) && !"COMPROMISED".equals(res)) {
                continue;
            }
            int weight = Math.max(1, outcome.exampleCount());
            String norm = UnifiedHtmlReportGenerator.normalizeName(outcome.name());
            ScenarioStability match = byNorm.get(norm);
            if (match == null) {
                for (Map.Entry<String, ScenarioStability> e : byNorm.entrySet()) {
                    if (UnifiedHtmlReportGenerator.namesMatch(norm, e.getKey())) {
                        match = e.getValue();
                        break;
                    }
                }
            }
            if (match != null && match.quarantined()) {
                if (match.quarantineExpired()) {
                    blocking += weight;
                    expiredQ += weight;
                } else {
                    activeQ += weight;
                }
            } else {
                blocking += weight;
            }
        }
        if (blocking + activeQ == 0) {
            return new GateFailureSplit(rawFailures, 0, 0);
        }
        return new GateFailureSplit(blocking, activeQ, expiredQ);
    }

    public synchronized HistoryInsights computeInsights() {
        List<RunHistoryEntry> runs = loadRuns();
        Map<String, QuarantineRecord> quarantinedMap = loadQuarantined();
        List<ScenarioStability> stability = computeScenarioStability(runs, quarantinedMap);

        List<FlakyScenario> flaky = new ArrayList<>();
        int flakyCount = 0;
        int chronicFailCount = 0;
        int stableCount = 0;

        for (ScenarioStability s : stability) {
            if ("FLAKY".equals(s.classification()) || "RECOVERED".equals(s.classification())) {
                flaky.add(new FlakyScenario(
                        s.scenarioName(),
                        s.passes(),
                        s.failures(),
                        s.lastStatus(),
                        s.passRatePercent(),
                        s.flipCount(),
                        s.flakinessScore(),
                        s.recentTrend(),
                        s.quarantined(),
                        s.quarantineReason()
                ));
            }
            if ("FLAKY".equals(s.classification())) {
                flakyCount++;
            } else if ("CHRONIC_FAIL".equals(s.classification())) {
                chronicFailCount++;
            } else if ("STABLE".equals(s.classification()) || "RECOVERED".equals(s.classification())) {
                stableCount++;
            }
        }

        double suiteScore = stability.isEmpty()
                ? 100.0
                : round1((stableCount * 100.0) / stability.size());

        List<String> latestFailed = runs.isEmpty()
                ? List.of()
                : (runs.get(runs.size() - 1).failedScenarios() == null
                        ? List.of()
                        : runs.get(runs.size() - 1).failedScenarios());
        SpeedBenchmark benchmark = computeSpeedBenchmark(runs);
        int activeQuarantinedCount = 0;
        int expiredQuarantinedCount = 0;
        for (QuarantineRecord qr : quarantinedMap.values()) {
            if (qr.isExpired()) {
                expiredQuarantinedCount++;
            } else {
                activeQuarantinedCount++;
            }
        }

        return new HistoryInsights(
                runs,
                flaky,
                latestFailed,
                benchmark,
                stability,
                suiteScore,
                flakyCount,
                chronicFailCount,
                activeQuarantinedCount,
                expiredQuarantinedCount
        );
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

    private static List<ScenarioStability> computeScenarioStability(
            List<RunHistoryEntry> runs,
            Map<String, QuarantineRecord> quarantinedMap) {
        Map<String, String> displayNames = new LinkedHashMap<>();
        Map<String, List<String>> timelineByKey = new LinkedHashMap<>();

        for (RunHistoryEntry run : runs) {
            if (run.scenarioResults() == null) {
                continue;
            }
            for (Map.Entry<String, String> e : run.scenarioResults().entrySet()) {
                String rawName = e.getKey();
                String status = normalizeStatus(e.getValue());
                if (rawName == null || rawName.isBlank() || status == null) {
                    continue;
                }
                String key = normalizeKey(rawName);
                displayNames.put(key, rawName);
                timelineByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(status);
            }
        }

        // Ensure manually quarantined scenarios with no runs yet still appear
        for (Map.Entry<String, QuarantineRecord> q : quarantinedMap.entrySet()) {
            displayNames.putIfAbsent(q.getKey(), q.getValue().scenarioName());
            timelineByKey.putIfAbsent(q.getKey(), new ArrayList<>());
        }

        List<ScenarioStability> results = new ArrayList<>();
        for (Map.Entry<String, List<String>> entry : timelineByKey.entrySet()) {
            String key = entry.getKey();
            String name = displayNames.getOrDefault(key, key);
            List<String> timeline = entry.getValue();

            int passes = 0;
            int failures = 0;
            int flips = 0;
            int trailingPasses = 0;
            String prev = null;
            for (String st : timeline) {
                if ("SUCCESS".equals(st)) {
                    passes++;
                    trailingPasses++;
                } else {
                    failures++;
                    trailingPasses = 0;
                }
                if (prev != null && !prev.equals(st)) {
                    flips++;
                }
                prev = st;
            }

            int total = passes + failures;
            double passRate = total > 0 ? round1((passes * 100.0) / total) : 0.0;
            int flakinessScore = 0;
            if (passes > 0 && failures > 0 && total > 1) {
                double flipRatio = (double) flips / (total - 1);
                double balance = (double) Math.min(passes, failures) / total;
                flakinessScore = (int) Math.min(100, Math.round(flipRatio * 75.0 + balance * 50.0));
            }

            String classification;
            if (passes > 0 && failures > 0) {
                classification = trailingPasses >= 3 ? "RECOVERED" : "FLAKY";
            } else if (passes == 0 && failures >= 2) {
                classification = "CHRONIC_FAIL";
            } else if (passes == 0 && failures == 1) {
                classification = "NEW_FAILURE";
            } else {
                classification = "STABLE";
            }

            String lastStatus = timeline.isEmpty() ? "UNKNOWN" : timeline.get(timeline.size() - 1);
            int startIdx = Math.max(0, timeline.size() - RECENT_TREND_WINDOW);
            List<String> recentTrend = List.copyOf(timeline.subList(startIdx, timeline.size()));

            QuarantineRecord qr = quarantinedMap.get(key);
            boolean isQuarantined = qr != null;
            boolean isExpired = isQuarantined && qr.isExpired();
            String expAt = isQuarantined ? qr.effectiveExpiresAt() : "";
            long daysLeft = isQuarantined ? qr.daysRemaining() : 0L;
            results.add(new ScenarioStability(
                    name,
                    passes,
                    failures,
                    total,
                    passRate,
                    flips,
                    flakinessScore,
                    classification,
                    lastStatus,
                    recentTrend,
                    isQuarantined,
                    qr == null ? "" : qr.reason(),
                    qr == null ? "" : qr.quarantinedAt(),
                    expAt,
                    isExpired,
                    daysLeft,
                    qr == null ? "" : qr.effectiveOwner(),
                    qr == null ? "" : qr.effectiveTicketId()
            ));
        }

        results.sort(Comparator
                .comparingInt((ScenarioStability s) -> classificationRank(s.classification(), s.quarantined()))
                .thenComparing(Comparator.comparingInt(ScenarioStability::flakinessScore).reversed())
                .thenComparing(Comparator.comparingInt(ScenarioStability::failures).reversed())
                .thenComparing(ScenarioStability::scenarioName, String.CASE_INSENSITIVE_ORDER));
        return results;
    }

    private static int classificationRank(String cls, boolean quarantined) {
        if ("FLAKY".equals(cls)) {
            return 0;
        }
        if ("CHRONIC_FAIL".equals(cls)) {
            return 1;
        }
        if ("NEW_FAILURE".equals(cls)) {
            return 2;
        }
        if (quarantined) {
            return 3;
        }
        if ("RECOVERED".equals(cls)) {
            return 4;
        }
        return 5;
    }

    private static String normalizeStatus(String raw) {
        if (raw == null) {
            return null;
        }
        String upper = raw.trim().toUpperCase(Locale.ROOT);
        if ("SUCCESS".equals(upper) || "PASSED".equals(upper)) {
            return "SUCCESS";
        }
        if ("FAILURE".equals(upper) || "FAILED".equals(upper)
                || "ERROR".equals(upper) || "COMPROMISED".equals(upper)) {
            return "FAILURE";
        }
        return null;
    }

    private static String defaultExpiryFrom(String quarantinedAt, int days) {
        Instant base;
        try {
            base = (quarantinedAt == null || quarantinedAt.isBlank())
                    ? Instant.now() : Instant.parse(quarantinedAt.trim());
        } catch (Exception ignored) {
            base = Instant.now();
        }
        return base.plus(java.time.Duration.ofDays(Math.max(1, days))).toString();
    }

    private static String normalizeKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
    }

    private static void writeJsonAtomically(Path file, Object data) {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(data) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Non-fatal persistence error
        }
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

    private static double round1(double value) {
        return Math.round(value * 10.0) / 10.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
