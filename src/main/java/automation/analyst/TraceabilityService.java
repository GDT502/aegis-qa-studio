package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;

import java.time.Instant;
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
            String complianceStatus) {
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
            List<RtmRow> rows) {
    }

    public static RtmSnapshot buildMatrix(WorkspaceSnapshot snapshot) {
        Map<String, OutcomeSummary> outcomeByName = new LinkedHashMap<>();
        if (snapshot.latestRun() != null && snapshot.latestRun().outcomes() != null) {
            for (OutcomeSummary o : snapshot.latestRun().outcomes()) {
                if (o.name() != null) {
                    outcomeByName.put(normalizeKey(o.name()), o);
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
                OutcomeSummary match = findOutcome(outcomeByName, scenario);
                String result = match == null ? "NOT_RUN" : normalizeResult(match.result());
                int examples = match == null ? 1 : Math.max(1, match.exampleCount());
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
                        compliance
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
                Instant.now().toString(),
                engine,
                targetUrl,
                rows.size(),
                stories.size(),
                passed,
                failed,
                pending,
                notRun,
                coveragePct,
                rows
        );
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
        sb.append("Requirement_ID,Capability,Feature,Scenario,Sprint_Stage,Latest_Result,Examples,Compliance,File\n");
        for (RtmRow row : rtm.rows()) {
            sb.append(csvCell(row.requirementId())).append(',')
                    .append(csvCell(row.capability())).append(',')
                    .append(csvCell(row.featureTitle())).append(',')
                    .append(csvCell(row.scenarioTitle())).append(',')
                    .append(csvCell(row.sprintStage())).append(',')
                    .append(csvCell(row.latestResult())).append(',')
                    .append(row.exampleCount()).append(',')
                    .append(csvCell(row.complianceStatus())).append(',')
                    .append(csvCell(row.featurePath())).append('\n');
        }
        return sb.toString();
    }

    public static String toAuditHtml(RtmSnapshot rtm) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html lang=\"en\"><head><meta charset=\"UTF-8\">");
        sb.append("<title>Aegis QA — Requirements Traceability Matrix (RTM)</title>");
        sb.append("<style>body{font-family:system-ui,sans-serif;margin:28px;color:#0f172a;background:#f8fafc;}");
        sb.append("h1{margin:0 0 6px;} .meta{color:#475569;margin-bottom:16px;}");
        sb.append("table{border-collapse:collapse;width:100%;background:#fff;font-size:13px;}");
        sb.append("th,td{border:1px solid #cbd5e1;padding:8px 10px;text-align:left;}");
        sb.append("th{background:#0f172a;color:#f8fafc;} .PASSED{color:#15803d;font-weight:700;}");
        sb.append(".FAILED{color:#b91c1c;font-weight:700;} .PENDING{color:#b45309;font-weight:700;}");
        sb.append(".NOT_RUN{color:#64748b;}</style></head><body>");
        sb.append("<h1>Requirements Traceability Matrix (RTM)</h1>");
        sb.append("<div class=\"meta\">Generated: ").append(escHtml(rtm.generatedAt()))
                .append(" | Engine: ").append(escHtml(rtm.engine()))
                .append(rtm.targetUrl().isBlank() ? "" : " | Target: " + escHtml(rtm.targetUrl()))
                .append(" | Total Scenarios: ").append(rtm.totalRequirements())
                .append(" | Verified Passed: ").append(rtm.verifiedPassed())
                .append(" | Failed: ").append(rtm.failedOrBroken())
                .append(" | In-Dev Pending: ").append(rtm.pendingInDev())
                .append(" | Executable Coverage: ").append(rtm.coveragePercent()).append("%</div>");
        sb.append("<table><thead><tr><th>Req ID</th><th>Capability</th><th>Feature</th><th>Scenario</th>");
        sb.append("<th>Sprint Stage</th><th>Result</th><th>Compliance</th></tr></thead><tbody>");
        for (RtmRow row : rtm.rows()) {
            sb.append("<tr><td>").append(escHtml(row.requirementId())).append("</td>")
                    .append("<td>").append(escHtml(row.capability())).append("</td>")
                    .append("<td>").append(escHtml(row.featureTitle())).append("</td>")
                    .append("<td>").append(escHtml(row.scenarioTitle())).append("</td>")
                    .append("<td>").append(escHtml(row.sprintStage())).append("</td>")
                    .append("<td class=\"").append(escHtml(row.latestResult())).append("\">")
                    .append(escHtml(row.latestResult())).append("</td>")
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
        for (String t : tags) {
            String low = t.toLowerCase(Locale.ROOT);
            if ("@pending".equals(low) || "@wip".equals(low) || "@in-dev".equals(low)) {
                return "Stage 1: In Dev / Backlog";
            }
            if ("@ready-for-qa".equals(low)) {
                return "Stage 2: Ready in QA";
            }
            if ("@self-healing".equals(low)) {
                return "Self-Healing Resilience";
            }
        }
        return "Stage 3: Shipped Regression";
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
            case "SUCCESS" -> "PASSED";
            case "FAILURE", "ERROR", "COMPROMISED" -> "FAILED";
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
