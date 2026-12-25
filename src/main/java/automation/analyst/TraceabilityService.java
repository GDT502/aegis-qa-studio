package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.RunHistoryStore.RunHistoryEntry;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class TraceabilityService {

    private static final Pattern STORY_TAG = Pattern.compile(
            "@(?:story[:_-])?([A-Za-z]{2,12}[-_]\\d+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern AC_PREFIX = Pattern.compile("\\b(AC\\d+[a-z]?)\\b", Pattern.CASE_INSENSITIVE);

    private TraceabilityService() {
    }

    public record TimeframeBucket(
            String key,
            String label,
            int runCount,
            int totalExecutions,
            int passed,
            int failed,
            int passRatePercent) {
    }

    public record RtmRow(
            String requirementId,
            String capability,
            String featureTitle,
            String featurePath,
            String scenarioTitle,
            String sprintStage,
            List<String> tags,
            String latestResult,
            int exampleCount,
            String complianceStatus,
            int runsInPeriod,
            int passesInPeriod,
            int failuresInPeriod,
            int passRatePercent,
            String lastExecutedAt) {

        public RtmRow(
                String requirementId,
                String capability,
                String featureTitle,
                String featurePath,
                String scenarioTitle,
                String sprintStage,
                List<String> tags,
                String latestResult,
                int exampleCount,
                String complianceStatus) {
            this(requirementId, capability, featureTitle, featurePath, scenarioTitle, sprintStage,
                    tags, latestResult, exampleCount, complianceStatus, 0, 0, 0, 0, "");
        }
    }

    public record RtmSnapshot(
            String generatedAt,
            String engine,
            String targetUrl,
            int totalRequirements,
            int uniqueStories,
            int verifiedPassed,
            int failedOrBroken,
            int pendingInDev,
            int notRunYet,
            int coveragePercent,
            List<RtmRow> rows,
            String timeframe,
            String timeframeLabel,
            int runsInPeriod,
            List<TimeframeBucket> timeframeBreakdown) {

        public RtmSnapshot(
                String generatedAt,
                String engine,
                String targetUrl,
                int totalRequirements,
                int uniqueStories,
                int verifiedPassed,
                int failedOrBroken,
                int pendingInDev,
                int notRunYet,
                int coveragePercent,
                List<RtmRow> rows) {
            this(generatedAt, engine, targetUrl, totalRequirements, uniqueStories, verifiedPassed,
                    failedOrBroken, pendingInDev, notRunYet, coveragePercent, rows,
                    "all", "All Time", 0, List.of());
        }
    }

    public static RtmSnapshot buildMatrix(WorkspaceSnapshot snapshot) {
        return buildMatrix(snapshot, List.of(), "all");
    }

    public static RtmSnapshot buildMatrix(
            WorkspaceSnapshot snapshot,
            List<RunHistoryEntry> allRuns,
            String rawTimeframe) {
        String tfKey = normalizeTimeframe(rawTimeframe);
        String tfLabel = timeframeLabel(tfKey);
        Instant now = Instant.now();
        List<RunHistoryEntry> safeRuns = allRuns == null ? List.of() : allRuns;
        List<RunHistoryEntry> periodRuns = filterRunsByTimeframe(safeRuns, tfKey, now);
        List<TimeframeBucket> breakdown = computeTimeframeBreakdown(safeRuns, now);

        Map<String, PeriodStats> historyByName = new LinkedHashMap<>();
        for (RunHistoryEntry run : periodRuns) {
            if (run == null || run.scenarioResults() == null) {
                continue;
            }
            for (Map.Entry<String, String> e : run.scenarioResults().entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank()) {
                    continue;
                }
                String normKey = normalizeKey(e.getKey());
                PeriodStats stats = historyByName.computeIfAbsent(normKey, k -> new PeriodStats());
                String res = normalizeResult(e.getValue());
                if ("PASSED".equals(res)) {
                    stats.passes++;
                    stats.latestResult = "PASSED";
                    stats.lastExecutedAt = run.timestamp() == null ? "" : run.timestamp();
                } else if ("FAILED".equals(res)) {
                    stats.failures++;
                    stats.latestResult = "FAILED";
                    stats.lastExecutedAt = run.timestamp() == null ? "" : run.timestamp();
                } else if ("PENDING".equals(res)) {
                    stats.latestResult = "PENDING";
                    stats.lastExecutedAt = run.timestamp() == null ? "" : run.timestamp();
                }
            }
        }

        Map<String, OutcomeSummary> latestRunByName = new LinkedHashMap<>();
        boolean includeLatestFallback = safeRuns.isEmpty() || "all".equals(tfKey) || "today".equals(tfKey);
        if (includeLatestFallback && snapshot.latestRun() != null && snapshot.latestRun().outcomes() != null) {
            for (OutcomeSummary o : snapshot.latestRun().outcomes()) {
                if (o.name() != null) {
                    latestRunByName.put(normalizeKey(o.name()), o);
                }
            }
        }

        List<RtmRow> rows = new ArrayList<>();
        Set<String> stories = new LinkedHashSet<>();
        int passed = 0;
        int failed = 0;
        int pending = 0;
        int notRun = 0;

        for (FeatureSummary feature : snapshot.features()) {
            String storyId = extractStoryId(feature.tags(), feature.capability());
            stories.add(storyId);
            String stage = inferStage(feature.tags());
            int acIdx = 1;
            for (String scenario : feature.scenarios()) {
                String reqId = deriveRequirementId(storyId, scenario, acIdx++);
                PeriodStats pStats = findPeriodStats(historyByName, scenario);
                OutcomeSummary latestMatch = findOutcome(latestRunByName, scenario);

                String result;
                int runsCount = 0;
                int passesCount = 0;
                int failsCount = 0;
                int passRate = 0;
                String lastExec = "";
                int examples = latestMatch == null ? 1 : Math.max(1, latestMatch.exampleCount());

                if (pStats != null && (pStats.passes + pStats.failures > 0 || !"NOT_RUN".equals(pStats.latestResult))) {
                    result = pStats.latestResult;
                    runsCount = pStats.passes + pStats.failures;
                    passesCount = pStats.passes;
                    failsCount = pStats.failures;
                    passRate = runsCount > 0 ? (int) Math.round((passesCount * 100.0) / runsCount) : 0;
                    lastExec = pStats.lastExecutedAt;
                } else if (latestMatch != null) {
                    result = normalizeResult(latestMatch.result());
                    if ("PASSED".equals(result)) {
                        runsCount = 1;
                        passesCount = 1;
                        passRate = 100;
                    } else if ("FAILED".equals(result)) {
                        runsCount = 1;
                        failsCount = 1;
                        passRate = 0;
                    }
                    lastExec = snapshot.latestRun() != null && snapshot.latestRun().executedAt() != null
                            ? snapshot.latestRun().executedAt() : "";
                } else {
                    result = "NOT_RUN";
                }

                String compliance;
                switch (result) {
                    case "PASSED" -> {
                        passed++;
                        compliance = "VERIFIED";
                    }
                    case "FAILED" -> {
                        failed++;
                        compliance = "ACTION_REQUIRED";
                    }
                    case "PENDING" -> {
                        pending++;
                        compliance = "IN_DEV_SPEC";
                    }
                    default -> {
                        notRun++;
                        compliance = "UNVERIFIED";
                    }
                }
                rows.add(new RtmRow(
                        reqId,
                        feature.capability(),
                        feature.featureTitle(),
                        feature.relativePath(),
                        scenario,
                        stage,
                        feature.tags(),
                        result,
                        examples,
                        compliance,
                        runsCount,
                        passesCount,
                        failsCount,
                        passRate,
                        lastExec
                ));
            }
        }

        rows.sort(Comparator.comparingInt(r -> resultPriority(r.latestResult())));

        int runnable = Math.max(1, rows.size() - pending);
        int coveragePct = Math.min(100, (int) Math.round((passed * 100.0) / runnable));
        String engine = snapshot.latestRun() != null && snapshot.latestRun().engine() != null
                && !snapshot.latestRun().engine().isBlank()
                ? snapshot.latestRun().engine() : "Java • BDD";
        String targetUrl = snapshot.latestRun() != null && snapshot.latestRun().targetUrl() != null
                ? snapshot.latestRun().targetUrl() : "";

        return new RtmSnapshot(
                now.toString(),
                engine,
                targetUrl,
                rows.size(),
                stories.size(),
                passed,
                failed,
                pending,
                notRun,
                coveragePct,
                rows,
                tfKey,
                tfLabel,
                periodRuns.size(),
                breakdown
        );
    }

    public static String normalizeTimeframe(String raw) {
        if (raw == null || raw.isBlank()) {
            return "all";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "today", "1d", "day" -> "today";
            case "month", "30d", "1m" -> "month";
            case "3m", "3month", "3months", "quarter", "90d" -> "3m";
            case "6m", "6month", "6months", "180d" -> "6m";
            case "12m", "year", "1y", "365d" -> "12m";
            default -> "all";
        };
    }

    public static String timeframeLabel(String key) {
        return switch (normalizeTimeframe(key)) {
            case "today" -> "Today";
            case "month" -> "Last 30 Days";
            case "3m" -> "Last 3 Months";
            case "6m" -> "Last 6 Months";
            case "12m" -> "Last 12 Months";
            default -> "All Time";
        };
    }

    private static List<TimeframeBucket> computeTimeframeBreakdown(List<RunHistoryEntry> runs, Instant now) {
        List<String> keys = List.of("today", "month", "3m", "6m", "12m", "all");
        List<TimeframeBucket> buckets = new ArrayList<>();
        for (String key : keys) {
            List<RunHistoryEntry> filtered = filterRunsByTimeframe(runs, key, now);
            int totalExec = 0;
            int totalPass = 0;
            int totalFail = 0;
            for (RunHistoryEntry r : filtered) {
                totalPass += Math.max(0, r.passed());
                totalFail += Math.max(0, r.failed());
                totalExec += Math.max(0, r.passed() + r.failed());
            }
            int pct = totalExec > 0 ? (int) Math.round((totalPass * 100.0) / totalExec) : 0;
            buckets.add(new TimeframeBucket(
                    key, timeframeLabel(key), filtered.size(), totalExec, totalPass, totalFail, pct));
        }
        return buckets;
    }

    private static List<RunHistoryEntry> filterRunsByTimeframe(
            List<RunHistoryEntry> runs,
            String key,
            Instant now) {
        if ("all".equals(key)) {
            return runs;
        }
        Instant cutoff = switch (key) {
            case "today" -> LocalDate.ofInstant(now, ZoneOffset.UTC).atStartOfDay().toInstant(ZoneOffset.UTC);
            case "month" -> now.minus(30, ChronoUnit.DAYS);
            case "3m" -> now.minus(90, ChronoUnit.DAYS);
            case "6m" -> now.minus(180, ChronoUnit.DAYS);
            case "12m" -> now.minus(365, ChronoUnit.DAYS);
            default -> Instant.EPOCH;
        };
        List<RunHistoryEntry> matched = new ArrayList<>();
        for (RunHistoryEntry r : runs) {
            if (r == null || r.timestamp() == null || r.timestamp().isBlank()) {
                continue;
            }
            try {
                Instant ts = Instant.parse(r.timestamp().trim());
                if (!ts.isBefore(cutoff)) {
                    matched.add(r);
                }
            } catch (DateTimeParseException ignored) {
                // Skip malformed timestamp
            }
        }
        return matched;
    }

    private static final class PeriodStats {
        int passes;
        int failures;
        String latestResult = "NOT_RUN";
        String lastExecutedAt = "";
    }

    private static PeriodStats findPeriodStats(Map<String, PeriodStats> map, String scenario) {
        String key = normalizeKey(scenario);
        PeriodStats exact = map.get(key);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, PeriodStats> e : map.entrySet()) {
            if (UnifiedHtmlReportGenerator.namesMatch(e.getKey(), key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static int resultPriority(String result) {
        if (result == null) {
            return 3;
        }
        return switch (result) {
            case "FAILED" -> 0;
            case "PASSED" -> 1;
            case "PENDING" -> 2;
            default -> 3;
        };
    }

    public static String toCsv(RtmSnapshot rtm) {
        StringBuilder sb = new StringBuilder();
        sb.append("Requirement_ID,Capability,Feature,Scenario,Sprint_Stage,Latest_Result,")
                .append("Runs_In_Period,Pass_Rate_Pct,Last_Executed,Timeframe,Examples,Compliance,File\n");
        String tf = rtm.timeframeLabel() == null ? "All Time" : rtm.timeframeLabel();
        for (RtmRow row : rtm.rows()) {
            sb.append(csvCell(row.requirementId())).append(',')
                    .append(csvCell(row.capability())).append(',')
                    .append(csvCell(row.featureTitle())).append(',')
                    .append(csvCell(row.scenarioTitle())).append(',')
                    .append(csvCell(row.sprintStage())).append(',')
                    .append(csvCell(row.latestResult())).append(',')
                    .append(row.runsInPeriod()).append(',')
                    .append(row.passRatePercent()).append(',')
                    .append(csvCell(row.lastExecutedAt())).append(',')
                    .append(csvCell(tf)).append(',')
                    .append(row.exampleCount()).append(',')
                    .append(csvCell(row.complianceStatus())).append(',')
                    .append(csvCell(row.featurePath())).append('\n');
        }
        return sb.toString();
    }

    public static String toAuditHtml(RtmSnapshot rtm) {
        StringBuilder sb = new StringBuilder();
        String tf = rtm.timeframeLabel() == null ? "All Time" : rtm.timeframeLabel();
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">");
        sb.append("<title>Aegis QA — Requirements Traceability Matrix (RTM) — ").append(escHtml(tf)).append("</title>");
        sb.append("<style>body{font-family:system-ui,sans-serif;margin:28px;color:#0f172a;background:#f8fafc;}");
        sb.append("h1{margin:0 0 6px;} .meta{color:#475569;margin-bottom:16px;}");
        sb.append("table{border-collapse:collapse;width:100%;background:#fff;font-size:13px;}");
        sb.append("th,td{border:1px solid #cbd5e1;padding:8px 10px;text-align:left;}");
        sb.append("th{background:#0f172a;color:#f8fafc;} .PASSED{color:#15803d;font-weight:700;}");
        sb.append(".FAILED{color:#b91c1c;font-weight:700;} .PENDING{color:#b45309;font-weight:700;}");
        sb.append(".NOT_RUN{color:#64748b;}</style></head><body>");
        sb.append("<h1>Requirements Traceability Matrix (RTM) &mdash; ").append(escHtml(tf)).append("</h1>");
        sb.append("<div class=\"meta\">Generated: ").append(escHtml(rtm.generatedAt()))
                .append(" | Window: ").append(escHtml(tf))
                .append(" (").append(rtm.runsInPeriod()).append(" run(s))")
                .append(" | Engine: ").append(escHtml(rtm.engine()))
                .append(rtm.targetUrl().isBlank() ? "" : " | Target: " + escHtml(rtm.targetUrl()))
                .append(" | Total Scenarios: ").append(rtm.totalRequirements())
                .append(" | Verified Passed: ").append(rtm.verifiedPassed())
                .append(" | Failed: ").append(rtm.failedOrBroken())
                .append(" | In-Dev Pending: ").append(rtm.pendingInDev())
                .append(" | Executable Coverage: ").append(rtm.coveragePercent()).append("%</div>");
        sb.append("<table><thead><tr><th>Req ID</th><th>Capability</th><th>Feature</th><th>Scenario</th>");
        sb.append("<th>Sprint Stage</th><th>Result</th><th>Period Pass Rate</th><th>Last Run</th>")
                .append("<th>Compliance</th></tr></thead><tbody>");
        for (RtmRow row : rtm.rows()) {
            String periodRate = row.runsInPeriod() > 0
                    ? row.passRatePercent() + "% (" + row.passesInPeriod() + "/" + row.runsInPeriod() + ")"
                    : "—";
            sb.append("<tr><td>").append(escHtml(row.requirementId())).append("</td>")
                    .append("<td>").append(escHtml(row.capability())).append("</td>")
                    .append("<td>").append(escHtml(row.featureTitle())).append("</td>")
                    .append("<td>").append(escHtml(row.scenarioTitle())).append("</td>")
                    .append("<td>").append(escHtml(row.sprintStage())).append("</td>")
                    .append("<td class=\"").append(escHtml(row.latestResult())).append("\">")
                    .append(escHtml(row.latestResult())).append("</td>")
                    .append("<td>").append(escHtml(periodRate)).append("</td>")
                    .append("<td>").append(escHtml(row.lastExecutedAt())).append("</td>")
                    .append("<td>").append(escHtml(row.complianceStatus())).append("</td></tr>");
        }
        sb.append("</tbody></table></body></html>");
        return sb.toString();
    }

    private static String extractStoryId(List<String> tags, String capability) {
        for (String tag : tags) {
            Matcher m = STORY_TAG.matcher(tag);
            if (m.find()) {
                return m.group(1).toUpperCase(Locale.ROOT);
            }
        }
        String cap = (capability == null || capability.isBlank()) ? "CORE" : capability.toUpperCase(Locale.ROOT);
        return "REQ-" + cap.replaceAll("[^A-Z0-9]+", "_");
    }

    private static String deriveRequirementId(String storyId, String scenario, int fallbackIndex) {
        Matcher m = AC_PREFIX.matcher(scenario == null ? "" : scenario);
        if (m.find()) {
            return storyId + "-" + m.group(1).toUpperCase(Locale.ROOT);
        }
        return storyId + "-SC" + fallbackIndex;
    }

    private static String inferStage(List<String> tags) {
        boolean isPending = false;
        boolean isShipped = false;
        boolean isHealing = false;
        boolean isReady = false;
        for (String t : tags) {
            String low = t.toLowerCase(Locale.ROOT);
            if ("@pending".equals(low) || "@wip".equals(low) || low.contains("in_dev") || "@in-dev".equals(low)) {
                isPending = true;
            } else if (low.contains("shipped_regression") || low.contains("shipped regression")) {
                isShipped = true;
            } else if ("@self-healing".equals(low) || low.contains("self_healing")) {
                isHealing = true;
            } else if ("@ready-for-qa".equals(low) || low.contains("ready_in_qa")) {
                isReady = true;
            }
        }
        if (isPending) {
            return "Stage 1: In Dev / Backlog";
        }
        if (isShipped) {
            return "Stage 4: Shipped Regression";
        }
        if (isHealing) {
            return "Stage 3: Self-Healing";
        }
        if (isReady) {
            return "Stage 2: Ready in QA";
        }
        return "Stage 4: Shipped Regression";
    }

    private static OutcomeSummary findOutcome(Map<String, OutcomeSummary> map, String scenario) {
        String key = normalizeKey(scenario);
        OutcomeSummary exact = map.get(key);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, OutcomeSummary> e : map.entrySet()) {
            if (UnifiedHtmlReportGenerator.namesMatch(e.getKey(), key)) {
                return e.getValue();
            }
        }
        return null;
    }

    private static String normalizeResult(String raw) {
        if (raw == null) {
            return "NOT_RUN";
        }
        return switch (raw.toUpperCase(Locale.ROOT)) {
            case "SUCCESS", "PASSED" -> "PASSED";
            case "FAILURE", "FAILED", "ERROR", "COMPROMISED" -> "FAILED";
            case "PENDING", "IGNORED", "SKIPPED" -> "PENDING";
            default -> "NOT_RUN";
        };
    }

    private static String normalizeKey(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String csvCell(String value) {
        String clean = value == null ? "" : value.replace("\"", "\"\"");
        return "\"" + clean + "\"";
    }

    private static String escHtml(String value) {
        return value == null ? "" : value
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }
}
