package automation.analyst;

import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.QualityGateService.A11yPageReport;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.RunHistoryStore.FlakyScenario;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.RunHistoryEntry;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Generates GitHub Pull Request Quality Gate Markdown summaries and rich
 * Slack Block Kit, Microsoft Teams Adaptive Card, Discord Embed, and Generic JSON
 * webhook notifications — plus manages team webhook settings and delivery audit logs.
 */
public final class TeamNotificationService {

    public static final String PR_COMMENT_MARKER = "<!-- aegis-qa-pr-summary -->";
    public static final String PLATFORM_AUTO = "auto";
    public static final String PLATFORM_SLACK = "slack";
    public static final String PLATFORM_TEAMS = "teams";
    public static final String PLATFORM_DISCORD = "discord";
    public static final String PLATFORM_GENERIC = "generic";

    private static final int MAX_DELIVERY_HISTORY = 25;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type DELIVERY_LIST_TYPE = new TypeToken<List<WebhookDeliveryRecord>>() {
    }.getType();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    private final Path projectRoot;
    private final Path configFile;
    private final Path deliveriesFile;

    public TeamNotificationService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.configFile = this.projectRoot.resolve(".analyst-data/team-webhooks.json");
        this.deliveriesFile = this.projectRoot.resolve(".analyst-data/webhook-deliveries.json");
    }

    public record FailureHighlight(
            String scenarioName,
            String engine,
            int networkFailureCount,
            int consoleErrorCount,
            String summary) {
    }

    public record FlakyHighlight(
            String scenarioName,
            int passes,
            int failures,
            int flipCount,
            String lastStatus) {
    }

    public record RunSummaryContext(
            String verdict,
            int passed,
            int failed,
            int pending,
            int total,
            int passRatePercent,
            String engine,
            String targetUrl,
            String analystsSummary,
            long durationSeconds,
            int healingCount,
            int flakyCount,
            int quarantinedCount,
            int a11yCritical,
            long visualDrifts,
            String gitBranch,
            String gitCommit,
            String aegisVersion,
            String generatedAt,
            List<StageSummary> stages,
            List<FailureHighlight> topFailures,
            List<FlakyHighlight> topFlaky) {
    }

    public record TeamWebhookConfig(
            String webhookUrl,
            String platform,
            boolean notifyOnRunComplete,
            boolean notifyOnFailureOnly,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar,
            String updatedAt) {

        public static TeamWebhookConfig defaults() {
            return new TeamWebhookConfig("", PLATFORM_AUTO, true, false, true, true, "");
        }
    }

    public record WebhookDeliveryRecord(
            String id,
            String timestamp,
            String platform,
            String targetMasked,
            String verdict,
            boolean delivered,
            int statusCode,
            long latencyMs,
            String message) {
    }

    public record WebhookConfigSnapshot(
            TeamWebhookConfig config,
            String detectedPlatform,
            String maskedUrl,
            boolean configured,
            List<WebhookDeliveryRecord> recentDeliveries) {
    }

    public record NotificationBundle(
            String verdict,
            String detectedPlatform,
            String githubPrMarkdown,
            String slackPayloadJson,
            String teamsPayloadJson,
            String discordPayloadJson,
            String genericPayloadJson,
            RunSummaryContext context) {
    }

    public static String detectPlatform(String urlOrPlatform) {
        if (urlOrPlatform == null || urlOrPlatform.isBlank()) {
            return PLATFORM_GENERIC;
        }
        String lower = urlOrPlatform.trim().toLowerCase(Locale.ROOT);
        if (PLATFORM_SLACK.equals(lower) || lower.contains("hooks.slack.com") || lower.contains("slack.com/api")) {
            return PLATFORM_SLACK;
        }
        if (PLATFORM_TEAMS.equals(lower)
                || lower.contains("webhook.office.com")
                || lower.contains("logic.azure.com")
                || lower.contains("powerplatform.com")
                || lower.contains("outlook.office.com")
                || lower.contains("office365.com")) {
            return PLATFORM_TEAMS;
        }
        if (PLATFORM_DISCORD.equals(lower)
                || lower.contains("discord.com/api/webhooks")
                || lower.contains("discordapp.com/api/webhooks")) {
            return PLATFORM_DISCORD;
        }
        return PLATFORM_GENERIC;
    }

    public static String resolvePlatform(String platformOverride, String webhookUrl) {
        if (platformOverride != null && !platformOverride.isBlank()
                && !PLATFORM_AUTO.equalsIgnoreCase(platformOverride.trim())) {
            String normalized = platformOverride.trim().toLowerCase(Locale.ROOT);
            if (PLATFORM_SLACK.equals(normalized)
                    || PLATFORM_TEAMS.equals(normalized)
                    || PLATFORM_DISCORD.equals(normalized)
                    || PLATFORM_GENERIC.equals(normalized)) {
                return normalized;
            }
        }
        return detectPlatform(webhookUrl);
    }

    public static String maskWebhookUrl(String url) {
        if (url == null || url.isBlank()) {
            return "";
        }
        String trimmed = url.trim();
        try {
            URI uri = URI.create(trimmed);
            String host = uri.getHost() == null ? "webhook" : uri.getHost();
            String port = uri.getPort() > 0 ? ":" + uri.getPort() : "";
            String path = uri.getPath() == null ? "" : uri.getPath();
            String tail = path.length() > 8 ? "/.../" + path.substring(path.length() - 6) : path;
            return uri.getScheme() + "://" + host + port + tail;
        } catch (IllegalArgumentException ignored) {
            return trimmed.length() <= 16 ? "***" : trimmed.substring(0, 12) + "...***";
        }
    }

    public synchronized TeamWebhookConfig readConfig() {
        if (!Files.isRegularFile(configFile)) {
            return TeamWebhookConfig.defaults();
        }
        try {
            TeamWebhookConfig loaded = GSON.fromJson(
                    Files.readString(configFile, StandardCharsets.UTF_8), TeamWebhookConfig.class);
            if (loaded == null) {
                return TeamWebhookConfig.defaults();
            }
            return new TeamWebhookConfig(
                    safeText(loaded.webhookUrl()),
                    loaded.platform() == null || loaded.platform().isBlank() ? PLATFORM_AUTO : loaded.platform(),
                    loaded.notifyOnRunComplete(),
                    loaded.notifyOnFailureOnly(),
                    loaded.includeFailureEvidence(),
                    loaded.includeFlakyRadar(),
                    safeText(loaded.updatedAt())
            );
        } catch (IOException | JsonParseException ignored) {
            return TeamWebhookConfig.defaults();
        }
    }

    public synchronized WebhookConfigSnapshot readConfigSnapshot() {
        TeamWebhookConfig cfg = readConfig();
        boolean configured = !cfg.webhookUrl().isBlank();
        String detected = configured ? resolvePlatform(cfg.platform(), cfg.webhookUrl()) : PLATFORM_AUTO;
        return new WebhookConfigSnapshot(
                cfg,
                detected,
                maskWebhookUrl(cfg.webhookUrl()),
                configured,
                readDeliveries()
        );
    }

    public synchronized WebhookConfigSnapshot saveConfig(
            String webhookUrl,
            String platform,
            boolean notifyOnRunComplete,
            boolean notifyOnFailureOnly,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        String cleanUrl = webhookUrl == null ? "" : webhookUrl.trim();
        if (!cleanUrl.isBlank()) {
            validateWebhookUrl(cleanUrl);
        }
        String cleanPlatform = platform == null || platform.isBlank()
                ? PLATFORM_AUTO
                : platform.trim().toLowerCase(Locale.ROOT);
        if (!List.of(PLATFORM_AUTO, PLATFORM_SLACK, PLATFORM_TEAMS, PLATFORM_DISCORD, PLATFORM_GENERIC)
                .contains(cleanPlatform)) {
            cleanPlatform = PLATFORM_AUTO;
        }
        TeamWebhookConfig cfg = new TeamWebhookConfig(
                cleanUrl,
                cleanPlatform,
                notifyOnRunComplete,
                notifyOnFailureOnly,
                includeFailureEvidence,
                includeFlakyRadar,
                Instant.now().toString()
        );
        persistAtomic(configFile, GSON.toJson(cfg) + System.lineSeparator());
        return readConfigSnapshot();
    }

    public synchronized List<WebhookDeliveryRecord> readDeliveries() {
        if (!Files.isRegularFile(deliveriesFile)) {
            return List.of();
        }
        try {
            List<WebhookDeliveryRecord> list = GSON.fromJson(
                    Files.readString(deliveriesFile, StandardCharsets.UTF_8), DELIVERY_LIST_TYPE);
            return list == null ? List.of() : List.copyOf(list);
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }

    public RunSummaryContext buildContext(
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality,
            List<ScenarioEvidence> evidences) {
        TestRunSummary run = snapshot == null || snapshot.latestRun() == null
                ? new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of(), "Java • BDD", "", "")
                : snapshot.latestRun();
        int failed = run.failed() + run.broken();
        RunHistoryStore.GateFailureSplit gateSplit = RunHistoryStore.evaluateGateFailures(run, history);
        int passed = run.passed();
        int pending = run.pending();
        int total = run.total();
        int passRate = total <= 0 ? 0 : (int) Math.round((passed * 100.0) / total);
        int healings = snapshot == null || snapshot.healingEvents() == null ? 0 : snapshot.healingEvents().size();
        int a11yCritical = quality == null ? 0
                : quality.accessibilityReports().stream().mapToInt(A11yPageReport::criticalCount).sum();
        long visualDrifts = quality == null ? 0
                : quality.visualReports().stream()
                        .filter(v -> "VISUAL_DRIFT".equalsIgnoreCase(v.status())).count();

        String verdict;
        if (total == 0) {
            verdict = "NOT RUN";
        } else if (gateSplit.blockingFailures() > 0 || a11yCritical > 0 || visualDrifts > 0) {
            verdict = "NO-GO";
        } else if (gateSplit.activeQuarantinedFailures() > 0 || healings > 0 || pending > 0) {
            verdict = "CONDITIONAL GO";
        } else {
            verdict = "GO";
        }

        RunHistoryEntry lastEntry = history != null && history.runs() != null && !history.runs().isEmpty()
                ? history.runs().get(history.runs().size() - 1)
                : null;
        long durationSeconds = lastEntry == null ? 0L : Math.max(0L, lastEntry.durationSeconds());
        String analystsSummary = lastEntry == null
                ? "Local Hardware-Aware Pool"
                : lastEntry.analystsUsed() + " Analyst(s) (" + lastEntry.clonesSpawned()
                        + " clone(s)) in " + durationSeconds + "s";

        String engine = safeOrDefault(run.engine(), "Java • BDD");
        String targetUrl = safeOrDefault(run.targetUrl(), "Active QA Target");

        List<FailureHighlight> failureHighlights = collectFailureHighlights(run, evidences);
        List<FlakyHighlight> flakyHighlights = new ArrayList<>();
        int flakyCount = history == null ? 0 : history.flakyCount();
        int quarantinedCount = history == null ? 0 : history.quarantinedCount();
        if (history != null && history.flakyScenarios() != null) {
            if (flakyCount == 0 && !history.flakyScenarios().isEmpty()) {
                flakyCount = history.flakyScenarios().size();
            }
            for (FlakyScenario f : history.flakyScenarios()) {
                if (flakyHighlights.size() >= 5) {
                    break;
                }
                int flips = f.flipCount() > 0 ? f.flipCount() : Math.min(f.passes(), f.failures());
                flakyHighlights.add(new FlakyHighlight(
                        f.scenarioName(), f.passes(), f.failures(), flips, safeOrDefault(f.lastStatus(), "UNKNOWN")));
            }
        }

        AppInfo.AboutSnapshot about = AppInfo.buildSnapshot(projectRoot, null, null, null, null, null);
        List<StageSummary> stages = snapshot == null || snapshot.sprintStages() == null
                ? List.of() : snapshot.sprintStages();

        return new RunSummaryContext(
                verdict,
                passed,
                failed,
                pending,
                total,
                passRate,
                engine,
                targetUrl,
                analystsSummary,
                durationSeconds,
                healings,
                flakyCount,
                quarantinedCount,
                a11yCritical,
                visualDrifts,
                safeOrDefault(about.gitBranch(), "main"),
                safeOrDefault(about.gitCommit(), "local"),
                "v" + AppInfo.VERSION,
                Instant.now().toString(),
                stages,
                failureHighlights,
                flakyHighlights
        );
    }

    public NotificationBundle buildNotificationBundle(
            WorkspaceSnapshot snapshot,
            HistoryInsights history,
            QualitySnapshot quality,
            List<ScenarioEvidence> evidences,
            String webhookUrlOverride,
            String platformOverride) {
        RunSummaryContext ctx = buildContext(snapshot, history, quality, evidences);
        TeamWebhookConfig cfg = readConfig();
        String effectiveUrl = (webhookUrlOverride != null && !webhookUrlOverride.isBlank())
                ? webhookUrlOverride.trim() : cfg.webhookUrl();
        String detected = resolvePlatform(platformOverride, effectiveUrl);
        return new NotificationBundle(
                ctx.verdict(),
                detected,
                buildGitHubPrSummary(ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar()),
                buildSlackBlockKitPayload(ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar()),
                buildTeamsAdaptiveCardPayload(ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar()),
                buildDiscordEmbedPayload(ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar()),
                buildGenericPayload(ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar()),
                ctx
        );
    }

    public String buildGitHubPrSummary(
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        String badge = switch (ctx.verdict()) {
            case "GO" -> "🟢 **GO — Ready to Merge**";
            case "CONDITIONAL GO" -> "🟡 **CONDITIONAL GO — Review Warnings**";
            case "NO-GO" -> "🔴 **NO-GO — Release Gate Blocked**";
            default -> "⚪ **NOT RUN — Execute Suite to Evaluate Gate**";
        };

        StringBuilder md = new StringBuilder();
        md.append(PR_COMMENT_MARKER).append("\n");
        md.append("## 🛡️ Aegis QA Studio — PR Quality Gate Summary\n\n");
        md.append("> **Verdict:** ").append(badge).append(" &nbsp;|&nbsp; ")
                .append("**Pass Rate:** `").append(ctx.passRatePercent()).append("%` ")
                .append("(").append(ctx.passed()).append("/").append(ctx.total()).append(") &nbsp;|&nbsp; ")
                .append("**Engine:** `").append(ctx.engine()).append("`\n\n");

        md.append("| Metric | Value |\n");
        md.append("| :--- | :--- |\n");
        md.append("| **Passed / Failed / Pending** | ✅ ").append(ctx.passed())
                .append(" passed &nbsp;·&nbsp; ❌ ").append(ctx.failed())
                .append(" failed &nbsp;·&nbsp; ⏸️ ").append(ctx.pending()).append(" pending |\n");
        md.append("| **Target Environment** | `").append(ctx.targetUrl()).append("` |\n");
        md.append("| **Elastic Analysts** | ").append(ctx.analystsSummary()).append(" |\n");
        md.append("| **Self-Healing Events** | ").append(ctx.healingCount()).append(" locator(s) healed |\n");
        md.append("| **Flaky / Quarantined** | ").append(ctx.flakyCount()).append(" flaky &nbsp;·&nbsp; ")
                .append(ctx.quarantinedCount()).append(" quarantined |\n");
        md.append("| **Quality Gates** | WCAG Critical: `").append(ctx.a11yCritical())
                .append("` &nbsp;·&nbsp; Visual Drift: `").append(ctx.visualDrifts()).append("` |\n");
        md.append("| **Branch / Commit** | `").append(ctx.gitBranch()).append("` @ `")
                .append(ctx.gitCommit()).append("` |\n\n");

        if (includeFailureEvidence && !ctx.topFailures().isEmpty()) {
            md.append("<details open>\n");
            md.append("<summary><strong>🔍 Failure Evidence Highlights (")
                    .append(ctx.topFailures().size()).append(")</strong></summary>\n\n");
            md.append("| Scenario | Engine | Network Errors | Console Errors | Root Cause Signal |\n");
            md.append("| :--- | :--- | ---: | ---: | :--- |\n");
            for (FailureHighlight f : ctx.topFailures()) {
                md.append("| ").append(escapeMd(f.scenarioName()))
                        .append(" | `").append(escapeMd(f.engine())).append("`")
                        .append(" | ").append(f.networkFailureCount())
                        .append(" | ").append(f.consoleErrorCount())
                        .append(" | ").append(escapeMd(truncate(f.summary(), 110))).append(" |\n");
            }
            md.append("\n</details>\n\n");
        }

        if (includeFlakyRadar && !ctx.topFlaky().isEmpty()) {
            md.append("<details>\n");
            md.append("<summary><strong>⚡ Flaky Stability Radar (")
                    .append(ctx.topFlaky().size()).append(" tracked)</strong></summary>\n\n");
            for (FlakyHighlight f : ctx.topFlaky()) {
                md.append("- **").append(escapeMd(f.scenarioName())).append("** — ")
                        .append(f.passes()).append("P / ").append(f.failures())
                        .append("F (last: `").append(f.lastStatus()).append("`)\n");
            }
            md.append("\n</details>\n\n");
        }

        if (!ctx.stages().isEmpty()) {
            md.append("### Release Lifecycle Pipeline\n\n");
            md.append("| Stage | Tag | Scenarios | Passed | Failed | Pending |\n");
            md.append("| :--- | :--- | ---: | ---: | ---: | ---: |\n");
            for (StageSummary st : ctx.stages()) {
                md.append("| ").append(escapeMd(st.label()))
                        .append(" | `").append(escapeMd(st.tagName())).append("`")
                        .append(" | ").append(st.totalScenarios())
                        .append(" | ").append(st.latestPassed())
                        .append(" | ").append(st.latestFailed())
                        .append(" | ").append(st.latestPending()).append(" |\n");
            }
            md.append("\n");
        }

        md.append("---\n");
        md.append("_Generated by **Aegis QA Studio ").append(ctx.aegisVersion())
                .append("** at ").append(ctx.generatedAt()).append("_\n");
        return md.toString();
    }

    public String buildWebhookPayload(
            String platform,
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        return switch (platform == null ? PLATFORM_GENERIC : platform.toLowerCase(Locale.ROOT)) {
            case PLATFORM_SLACK -> buildSlackBlockKitPayload(ctx, includeFailureEvidence, includeFlakyRadar);
            case PLATFORM_TEAMS -> buildTeamsAdaptiveCardPayload(ctx, includeFailureEvidence, includeFlakyRadar);
            case PLATFORM_DISCORD -> buildDiscordEmbedPayload(ctx, includeFailureEvidence, includeFlakyRadar);
            default -> buildGenericPayload(ctx, includeFailureEvidence, includeFlakyRadar);
        };
    }

    public String buildSlackBlockKitPayload(
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        String accent = verdictHexColor(ctx.verdict());
        String fallback = String.format(
                "Aegis QA Studio %s — Verdict: %s (%d/%d passed, %d failed) on %s",
                ctx.aegisVersion(), ctx.verdict(), ctx.passed(), ctx.total(), ctx.failed(), ctx.engine());

        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(Map.of(
                "type", "header",
                "text", Map.of(
                        "type", "plain_text",
                        "text", verdictEmoji(ctx.verdict()) + " Aegis QA Quality Gate — " + ctx.verdict(),
                        "emoji", true
                )
        ));

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(mrkdwnField("*Pass Rate*\n" + ctx.passRatePercent() + "% ("
                + ctx.passed() + "/" + ctx.total() + ")"));
        fields.add(mrkdwnField("*Failures / Pending*\n" + ctx.failed() + " failed · " + ctx.pending() + " pending"));
        fields.add(mrkdwnField("*Engine*\n" + ctx.engine()));
        fields.add(mrkdwnField("*Elastic Analysts*\n" + ctx.analystsSummary()));
        fields.add(mrkdwnField("*Self-Healing & Flaky*\n" + ctx.healingCount() + " healed · "
                + ctx.flakyCount() + " flaky"));
        fields.add(mrkdwnField("*Branch / Commit*\n`" + ctx.gitBranch() + "` @ `" + ctx.gitCommit() + "`"));
        blocks.add(Map.of("type", "section", "fields", fields));

        if (includeFailureEvidence && !ctx.topFailures().isEmpty()) {
            StringBuilder failText = new StringBuilder("*Failure Evidence Highlights:*\n");
            for (FailureHighlight f : ctx.topFailures()) {
                failText.append("• *").append(f.scenarioName()).append("* — ")
                        .append(truncate(f.summary(), 90));
                if (f.networkFailureCount() > 0 || f.consoleErrorCount() > 0) {
                    failText.append(" _(HTTP: ").append(f.networkFailureCount())
                            .append(", Console: ").append(f.consoleErrorCount()).append(")_");
                }
                failText.append("\n");
            }
            blocks.add(Map.of("type", "divider"));
            blocks.add(Map.of("type", "section", "text", mrkdwnField(failText.toString().trim())));
        }

        if (includeFlakyRadar && !ctx.topFlaky().isEmpty()) {
            StringBuilder flakyText = new StringBuilder("*Flaky Radar:* ");
            List<String> names = new ArrayList<>();
            for (FlakyHighlight f : ctx.topFlaky()) {
                names.add(f.scenarioName() + " (" + f.passes() + "P/" + f.failures() + "F)");
            }
            flakyText.append(String.join(" · ", names));
            blocks.add(Map.of("type", "section", "text", mrkdwnField(truncate(flakyText.toString(), 400))));
        }

        blocks.add(Map.of(
                "type", "context",
                "elements", List.of(mrkdwnField(
                        "Aegis QA Studio " + ctx.aegisVersion() + " · Target: `" + ctx.targetUrl()
                                + "` · " + ctx.generatedAt()))
        ));

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("color", accent);
        attachment.put("blocks", blocks);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("text", fallback);
        root.put("attachments", List.of(attachment));
        return GSON.toJson(root);
    }

    public String buildTeamsAdaptiveCardPayload(
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        String colorStyle = switch (ctx.verdict()) {
            case "GO" -> "Good";
            case "NO-GO" -> "Attention";
            case "CONDITIONAL GO" -> "Warning";
            default -> "Default";
        };

        List<Map<String, Object>> body = new ArrayList<>();
        body.add(Map.of(
                "type", "TextBlock",
                "size", "Large",
                "weight", "Bolder",
                "color", colorStyle,
                "wrap", true,
                "text", verdictEmoji(ctx.verdict()) + " Aegis QA Quality Gate — " + ctx.verdict()
        ));
        body.add(Map.of(
                "type", "TextBlock",
                "isSubtle", true,
                "spacing", "None",
                "wrap", true,
                "text", ctx.engine() + " · Target: " + ctx.targetUrl()
                        + " · Branch: " + ctx.gitBranch() + " (" + ctx.gitCommit() + ")"
        ));

        List<Map<String, String>> facts = List.of(
                Map.of("title", "Pass Rate", "value",
                        ctx.passRatePercent() + "% (" + ctx.passed() + "/" + ctx.total() + ")"),
                Map.of("title", "Failures / Pending", "value",
                        ctx.failed() + " failed · " + ctx.pending() + " pending"),
                Map.of("title", "Elastic Analysts", "value", ctx.analystsSummary()),
                Map.of("title", "Self-Healed / Flaky", "value",
                        ctx.healingCount() + " healed · " + ctx.flakyCount() + " flaky · "
                                + ctx.quarantinedCount() + " quarantined"),
                Map.of("title", "Quality Gates", "value",
                        "WCAG Critical: " + ctx.a11yCritical() + " · Visual Drift: " + ctx.visualDrifts())
        );
        body.add(Map.of("type", "FactSet", "facts", facts));

        if (includeFailureEvidence && !ctx.topFailures().isEmpty()) {
            StringBuilder failLines = new StringBuilder("**Failure Evidence Highlights**\n");
            for (FailureHighlight f : ctx.topFailures()) {
                failLines.append("- **").append(f.scenarioName()).append("**: ")
                        .append(truncate(f.summary(), 90)).append("\n");
            }
            body.add(Map.of(
                    "type", "TextBlock",
                    "wrap", true,
                    "separator", true,
                    "text", failLines.toString().trim()
            ));
        }

        if (includeFlakyRadar && !ctx.topFlaky().isEmpty()) {
            StringBuilder flakyLines = new StringBuilder("**Flaky Stability Radar**\n");
            for (FlakyHighlight f : ctx.topFlaky()) {
                flakyLines.append("- ").append(f.scenarioName())
                        .append(" (").append(f.passes()).append("P / ").append(f.failures()).append("F)\n");
            }
            body.add(Map.of(
                    "type", "TextBlock",
                    "wrap", true,
                    "separator", true,
                    "text", flakyLines.toString().trim()
            ));
        }

        body.add(Map.of(
                "type", "TextBlock",
                "isSubtle", true,
                "size", "Small",
                "wrap", true,
                "separator", true,
                "text", "Aegis QA Studio " + ctx.aegisVersion() + " · " + ctx.generatedAt()
        ));

        Map<String, Object> card = new LinkedHashMap<>();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        card.put("body", body);

        Map<String, Object> attachment = new LinkedHashMap<>();
        attachment.put("contentType", "application/vnd.microsoft.card.adaptive");
        attachment.put("contentUrl", null);
        attachment.put("content", card);

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("type", "message");
        root.put("attachments", List.of(attachment));
        return GSON.toJson(root);
    }

    public String buildDiscordEmbedPayload(
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        int decimalColor = switch (ctx.verdict()) {
            case "GO" -> 0x22C55E;
            case "NO-GO" -> 0xEF4444;
            case "CONDITIONAL GO" -> 0xF59E0B;
            default -> 0x6366F1;
        };

        List<Map<String, Object>> fields = new ArrayList<>();
        fields.add(Map.of("name", "Pass Rate",
                "value", ctx.passRatePercent() + "% (" + ctx.passed() + "/" + ctx.total() + ")", "inline", true));
        fields.add(Map.of("name", "Failed / Pending",
                "value", ctx.failed() + " failed · " + ctx.pending() + " pending", "inline", true));
        fields.add(Map.of("name", "Engine", "value", ctx.engine(), "inline", true));
        fields.add(Map.of("name", "Analysts", "value", ctx.analystsSummary(), "inline", true));
        fields.add(Map.of("name", "Healed / Flaky",
                "value", ctx.healingCount() + " healed · " + ctx.flakyCount() + " flaky", "inline", true));
        fields.add(Map.of("name", "Branch", "value", ctx.gitBranch() + " @ " + ctx.gitCommit(), "inline", true));

        if (includeFailureEvidence && !ctx.topFailures().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (FailureHighlight f : ctx.topFailures()) {
                sb.append("• **").append(f.scenarioName()).append("**: ")
                        .append(truncate(f.summary(), 80)).append("\n");
            }
            fields.add(Map.of("name", "Failure Evidence", "value", truncate(sb.toString().trim(), 900),
                    "inline", false));
        }

        if (includeFlakyRadar && !ctx.topFlaky().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (FlakyHighlight f : ctx.topFlaky()) {
                sb.append("• ").append(f.scenarioName())
                        .append(" (").append(f.passes()).append("P/").append(f.failures()).append("F)\n");
            }
            fields.add(Map.of("name", "Flaky Radar", "value", truncate(sb.toString().trim(), 500),
                    "inline", false));
        }

        Map<String, Object> embed = new LinkedHashMap<>();
        embed.put("title", verdictEmoji(ctx.verdict()) + " Aegis QA Quality Gate — " + ctx.verdict());
        embed.put("description", "Target: `" + ctx.targetUrl() + "`");
        embed.put("color", decimalColor);
        embed.put("fields", fields);
        embed.put("footer", Map.of("text", "Aegis QA Studio " + ctx.aegisVersion()));
        embed.put("timestamp", ctx.generatedAt());

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("username", "Aegis QA Studio");
        root.put("content", "Aegis QA Gate: **" + ctx.verdict() + "** (" + ctx.passed() + "/" + ctx.total() + ")");
        root.put("embeds", List.of(embed));
        return GSON.toJson(root);
    }

    public String buildGenericPayload(
            RunSummaryContext ctx,
            boolean includeFailureEvidence,
            boolean includeFlakyRadar) {
        String plainSummary = String.format(
                "Aegis QA Studio %s — Verdict: %s | %d/%d passed (%d%%), %d failed, %d pending | %s (%s)",
                ctx.aegisVersion(), ctx.verdict(), ctx.passed(), ctx.total(),
                ctx.passRatePercent(), ctx.failed(), ctx.pending(), ctx.engine(), ctx.targetUrl());

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("source", "aegis-qa-studio");
        root.put("version", ctx.aegisVersion());
        root.put("verdict", ctx.verdict());
        root.put("text", plainSummary);
        root.put("content", plainSummary);
        root.put("metrics", Map.of(
                "passed", ctx.passed(),
                "failed", ctx.failed(),
                "pending", ctx.pending(),
                "total", ctx.total(),
                "passRatePercent", ctx.passRatePercent(),
                "healingCount", ctx.healingCount(),
                "flakyCount", ctx.flakyCount(),
                "quarantinedCount", ctx.quarantinedCount(),
                "a11yCritical", ctx.a11yCritical(),
                "visualDrifts", ctx.visualDrifts()
        ));
        root.put("engine", ctx.engine());
        root.put("targetUrl", ctx.targetUrl());
        root.put("branch", ctx.gitBranch());
        root.put("commit", ctx.gitCommit());
        root.put("generatedAt", ctx.generatedAt());
        if (includeFailureEvidence) {
            root.put("failures", ctx.topFailures());
        }
        if (includeFlakyRadar) {
            root.put("flaky", ctx.topFlaky());
        }
        root.put("markdown", buildGitHubPrSummary(ctx, includeFailureEvidence, includeFlakyRadar));
        return GSON.toJson(root);
    }

    public WebhookDeliveryRecord dispatchRichWebhook(
            String webhookUrl,
            String platformOverride,
            RunSummaryContext ctx) {
        TeamWebhookConfig cfg = readConfig();
        String targetUrl = (webhookUrl != null && !webhookUrl.isBlank()) ? webhookUrl.trim() : cfg.webhookUrl();
        validateWebhookUrl(targetUrl);

        String effectivePlatform = resolvePlatform(
                (platformOverride != null && !platformOverride.isBlank()) ? platformOverride : cfg.platform(),
                targetUrl);
        String payload = buildWebhookPayload(
                effectivePlatform, ctx, cfg.includeFailureEvidence(), cfg.includeFlakyRadar());

        long started = System.currentTimeMillis();
        int statusCode = 0;
        boolean delivered = false;
        String message;
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(targetUrl))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("User-Agent", "Aegis-QA-Studio/" + AppInfo.VERSION)
                    .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            statusCode = res.statusCode();
            delivered = statusCode >= 200 && statusCode < 300;
            message = delivered
                    ? "Delivered " + platformLabel(effectivePlatform) + " alert (HTTP " + statusCode + ")."
                    : "Webhook returned HTTP " + statusCode + " (" + platformLabel(effectivePlatform) + ").";
        } catch (IOException | InterruptedException ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            message = "Delivery failed: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage());
        }
        long latencyMs = Math.max(1L, System.currentTimeMillis() - started);

        WebhookDeliveryRecord record = new WebhookDeliveryRecord(
                "WH-" + Instant.now().toEpochMilli(),
                Instant.now().toString(),
                effectivePlatform,
                maskWebhookUrl(targetUrl),
                ctx.verdict(),
                delivered,
                statusCode,
                latencyMs,
                message
        );
        appendDelivery(record);
        return record;
    }

    /**
     * Dispatches automatic post-run webhook notification when either a per-run URL is given
     * or the saved Team Webhook has auto-notify enabled.
     */
    public WebhookDeliveryRecord notifyOnRunCompletionIfConfigured(
            String perRunWebhookUrl,
            int exitCode,
            RunSummaryContext ctx) {
        TeamWebhookConfig cfg = readConfig();
        boolean hasPerRun = perRunWebhookUrl != null && !perRunWebhookUrl.isBlank();
        if (!hasPerRun) {
            if (cfg.webhookUrl().isBlank() || !cfg.notifyOnRunComplete()) {
                return null;
            }
            if (cfg.notifyOnFailureOnly() && exitCode == 0 && ctx.failed() == 0) {
                return null;
            }
        }
        String targetUrl = hasPerRun ? perRunWebhookUrl.trim() : cfg.webhookUrl();
        try {
            return dispatchRichWebhook(targetUrl, hasPerRun ? PLATFORM_AUTO : cfg.platform(), ctx);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Standalone CLI entrypoint used by GitHub Actions (.github/workflows/qa-pipeline.yml)
     * to generate target/aegis-pr-summary.md and optionally send a rich Slack/Teams/Discord webhook.
     */
    public static void main(String[] args) throws IOException {
        Path root = Path.of(".").toAbsolutePath().normalize();
        Path writePrSummary = null;
        String webhookUrl = "";
        String platform = PLATFORM_AUTO;

        for (int i = 0; i < args.length; i++) {
            switch (args[i]) {
                case "--project-root" -> {
                    if (i + 1 < args.length) {
                        root = Path.of(args[++i]).toAbsolutePath().normalize();
                    }
                }
                case "--write-pr-summary" -> {
                    if (i + 1 < args.length) {
                        writePrSummary = Path.of(args[++i]);
                    }
                }
                case "--webhook-url" -> {
                    if (i + 1 < args.length) {
                        webhookUrl = args[++i];
                    }
                }
                case "--platform" -> {
                    if (i + 1 < args.length) {
                        platform = args[++i];
                    }
                }
                default -> {
                    // Ignore unknown flags for forward compatibility
                }
            }
        }

        if (webhookUrl == null || webhookUrl.isBlank()) {
            String envHook = System.getenv("AEGIS_WEBHOOK_URL");
            if (envHook != null && !envHook.isBlank()) {
                webhookUrl = envHook.trim();
            }
        }

        WorkspaceScanner scanner = new WorkspaceScanner(root);
        RunHistoryStore historyStore = new RunHistoryStore(root);
        QualityGateService qualityService = new QualityGateService(root);
        FailureEvidenceStore evidenceStore = new FailureEvidenceStore(root);
        TeamNotificationService service = new TeamNotificationService(root);

        RunSummaryContext ctx = service.buildContext(
                scanner.scan(false, "GitHub Actions CI"),
                historyStore.computeInsights(),
                qualityService.readSnapshot(),
                evidenceStore.loadAll()
        );
        String markdown = service.buildGitHubPrSummary(ctx, true, true);
        if (writePrSummary != null) {
            Path target = writePrSummary.isAbsolute() ? writePrSummary : root.resolve(writePrSummary);
            if (target.getParent() != null) {
                Files.createDirectories(target.getParent());
            }
            Files.writeString(target, markdown, StandardCharsets.UTF_8);
            System.out.println("[AEGIS CI] Wrote PR Quality Gate summary -> " + target);
        } else {
            System.out.println(markdown);
        }

        if (webhookUrl != null && !webhookUrl.isBlank()) {
            WebhookDeliveryRecord rec = service.dispatchRichWebhook(webhookUrl, platform, ctx);
            System.out.println("[AEGIS CI] " + rec.message());
        }
    }

    private synchronized void appendDelivery(WebhookDeliveryRecord record) {
        List<WebhookDeliveryRecord> current = new ArrayList<>(readDeliveries());
        current.add(0, record);
        if (current.size() > MAX_DELIVERY_HISTORY) {
            current = new ArrayList<>(current.subList(0, MAX_DELIVERY_HISTORY));
        }
        persistAtomic(deliveriesFile, GSON.toJson(current) + System.lineSeparator());
    }

    private void persistAtomic(Path file, String content) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, content, StandardCharsets.UTF_8);
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }

    private static List<FailureHighlight> collectFailureHighlights(
            TestRunSummary run,
            List<ScenarioEvidence> evidences) {
        List<FailureHighlight> highlights = new ArrayList<>();
        if (evidences != null && !evidences.isEmpty()) {
            for (ScenarioEvidence ev : evidences) {
                if (highlights.size() >= 5) {
                    break;
                }
                int netCount = ev.networkFailures() == null ? 0 : ev.networkFailures().size();
                int conCount = ev.consoleErrors() == null ? 0 : ev.consoleErrors().size();
                String summary = safeOrDefault(ev.summary(),
                        netCount > 0 ? netCount + " failed network request(s)"
                                : conCount > 0 ? conCount + " browser console error(s)"
                                        : "Assertion or step timeout");
                highlights.add(new FailureHighlight(
                        safeOrDefault(ev.scenarioName(), "Unnamed Scenario"),
                        safeOrDefault(ev.engine(), "Java • BDD"),
                        netCount,
                        conCount,
                        summary
                ));
            }
        }
        if (highlights.isEmpty() && run != null && run.outcomes() != null) {
            for (AnalystModels.OutcomeSummary item : run.outcomes()) {
                if (highlights.size() >= 5) {
                    break;
                }
                String status = item.result() == null ? "" : item.result().toUpperCase(Locale.ROOT);
                if ("FAILURE".equals(status) || "FAILED".equals(status)
                        || "ERROR".equals(status) || "BROKEN".equals(status)) {
                    highlights.add(new FailureHighlight(
                            safeOrDefault(item.name(), "Failed Scenario"),
                            safeOrDefault(run.engine(), "Java • BDD"),
                            0,
                            0,
                            safeOrDefault(item.errorMessage(), "Test assertion failed")
                    ));
                }
            }
        }
        return highlights;
    }

    private static void validateWebhookUrl(String url) {
        if (url == null || url.isBlank()) {
            throw new IllegalArgumentException("Please enter a Slack, Teams, Discord, or custom webhook URL.");
        }
        URI uri;
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Invalid webhook URL format: " + ex.getMessage());
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new IllegalArgumentException("Webhook URL must start with https:// or http://");
        }
        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("Webhook URL must include a valid hostname.");
        }
        if (uri.getRawUserInfo() != null && !uri.getRawUserInfo().isBlank()) {
            throw new IllegalArgumentException("Webhook URL must not contain embedded credentials.");
        }
        String lowHost = host.trim().toLowerCase(Locale.ROOT);
        if ("169.254.169.254".equals(lowHost)
                || "metadata.google.internal".equals(lowHost)
                || "metadata.goog".equals(lowHost)
                || lowHost.startsWith("169.254.")) {
            throw new IllegalArgumentException("Cloud metadata / link-local webhook endpoints are blocked.");
        }
    }

    private static Map<String, Object> mrkdwnField(String text) {
        return Map.of("type", "mrkdwn", "text", text);
    }

    private static String platformLabel(String platform) {
        return switch (platform) {
            case PLATFORM_SLACK -> "Slack Block Kit";
            case PLATFORM_TEAMS -> "Microsoft Teams Adaptive Card";
            case PLATFORM_DISCORD -> "Discord Embed";
            default -> "Generic JSON";
        };
    }

    private static String verdictHexColor(String verdict) {
        return switch (verdict) {
            case "GO" -> "#22c55e";
            case "NO-GO" -> "#ef4444";
            case "CONDITIONAL GO" -> "#f59e0b";
            default -> "#6366f1";
        };
    }

    private static String verdictEmoji(String verdict) {
        return switch (verdict) {
            case "GO" -> "✅";
            case "NO-GO" -> "🚨";
            case "CONDITIONAL GO" -> "⚠️";
            default -> "ℹ️";
        };
    }

    private static String escapeMd(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ").trim();
    }

    private static String truncate(String value, int maxLen) {
        if (value == null) {
            return "";
        }
        String clean = value.replace("\r", " ").replace("\n", " ").trim();
        if (clean.length() <= maxLen) {
            return clean;
        }
        return clean.substring(0, Math.max(0, maxLen - 1)) + "…";
    }

    private static String safeText(String value) {
        return value == null ? "" : value.trim();
    }

    private static String safeOrDefault(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }
}
