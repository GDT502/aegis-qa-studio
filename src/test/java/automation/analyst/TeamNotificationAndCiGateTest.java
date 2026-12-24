package automation.analyst;

import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.CiPackService.CiPackSnapshot;
import automation.analyst.CiPackService.WorkflowOptions;
import automation.analyst.FailureEvidenceStore.ConsoleEntry;
import automation.analyst.FailureEvidenceStore.NetworkFailure;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.RunHistoryStore.FlakyScenario;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.RunHistoryEntry;
import automation.analyst.RunHistoryStore.SpeedBenchmark;
import automation.analyst.TeamNotificationService.NotificationBundle;
import automation.analyst.TeamNotificationService.RunSummaryContext;
import automation.analyst.TeamNotificationService.WebhookConfigSnapshot;
import automation.analyst.TeamNotificationService.WebhookDeliveryRecord;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeamNotificationAndCiGateTest {

    @Test
    void detectsSlackTeamsDiscordAndGenericPlatformsFromUrls() {
        assertEquals("slack",
                TeamNotificationService.detectPlatform("https://hooks.slack.com/services/T000/B000/XXX"));
        assertEquals("teams",
                TeamNotificationService.detectPlatform("https://contoso.webhook.office.com/webhookb2/abc"));
        assertEquals("teams",
                TeamNotificationService.detectPlatform("https://prod-12.westus.logic.azure.com/workflows/123"));
        assertEquals("discord",
                TeamNotificationService.detectPlatform("https://discord.com/api/webhooks/12345/secret"));
        assertEquals("generic",
                TeamNotificationService.detectPlatform("https://hooks.internal.company.local/qa"));
        assertEquals("teams",
                TeamNotificationService.resolvePlatform("teams", "https://hooks.slack.com/services/A/B/C"));
    }

    @Test
    void buildsRichPrMarkdownSlackBlockKitTeamsAdaptiveCardAndDiscordEmbed(@TempDir Path tempDir) {
        TeamNotificationService svc = new TeamNotificationService(tempDir);
        RunSummaryContext ctx = svc.buildContext(
                sampleSnapshot(3, 1),
                sampleHistory(),
                new QualitySnapshot(List.of(), List.of()),
                sampleEvidence()
        );

        assertEquals("NO-GO", ctx.verdict());
        assertEquals(75, ctx.passRatePercent());
        assertEquals(1, ctx.topFailures().size());
        assertEquals(1, ctx.topFlaky().size());

        String prMd = svc.buildGitHubPrSummary(ctx, true, true);
        assertTrue(prMd.contains(TeamNotificationService.PR_COMMENT_MARKER));
        assertTrue(prMd.contains("NO-GO"));
        assertTrue(prMd.contains("Failure Evidence Highlights"));
        assertTrue(prMd.contains("Checkout fails on HTTP 500"));
        assertTrue(prMd.contains("Flaky Stability Radar"));
        assertTrue(prMd.contains("Release Lifecycle Pipeline"));

        JsonObject slack = JsonParser.parseString(
                svc.buildSlackBlockKitPayload(ctx, true, true)).getAsJsonObject();
        assertTrue(slack.has("text"));
        assertTrue(slack.getAsJsonArray("attachments").size() == 1);
        JsonObject slackAtt = slack.getAsJsonArray("attachments").get(0).getAsJsonObject();
        assertEquals("#ef4444", slackAtt.get("color").getAsString());
        assertTrue(slackAtt.getAsJsonArray("blocks").size() >= 4);

        JsonObject teams = JsonParser.parseString(
                svc.buildTeamsAdaptiveCardPayload(ctx, true, true)).getAsJsonObject();
        assertEquals("message", teams.get("type").getAsString());
        JsonObject card = teams.getAsJsonArray("attachments").get(0).getAsJsonObject()
                .getAsJsonObject("content");
        assertEquals("AdaptiveCard", card.get("type").getAsString());
        assertEquals("1.4", card.get("version").getAsString());
        assertTrue(card.getAsJsonArray("body").size() >= 4);

        JsonObject discord = JsonParser.parseString(
                svc.buildDiscordEmbedPayload(ctx, true, true)).getAsJsonObject();
        assertEquals("Aegis QA Studio", discord.get("username").getAsString());
        assertEquals(1, discord.getAsJsonArray("embeds").size());
    }

    @Test
    void persistsConfigDispatchesLiveRichWebhookAndRecordsAuditLog(@TempDir Path tempDir) throws IOException {
        AtomicReference<String> receivedPayload = new AtomicReference<>("");
        HttpServer mockHook = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mockHook.createContext("/hook", ex -> {
            receivedPayload.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, resp.length);
            ex.getResponseBody().write(resp);
            ex.close();
        });
        mockHook.start();

        try {
            String url = "http://127.0.0.1:" + mockHook.getAddress().getPort() + "/hook";
            TeamNotificationService svc = new TeamNotificationService(tempDir);

            WebhookConfigSnapshot saved = svc.saveConfig(url, "teams", true, false, true, true);
            assertTrue(saved.configured());
            assertEquals("teams", saved.detectedPlatform());
            assertTrue(saved.maskedUrl().contains("127.0.0.1"));

            RunSummaryContext goCtx = svc.buildContext(
                    sampleSnapshot(4, 0),
                    sampleHistory(),
                    new QualitySnapshot(List.of(), List.of()),
                    List.of()
            );
            assertEquals("GO", goCtx.verdict());

            WebhookDeliveryRecord rec = svc.dispatchRichWebhook("", "", goCtx);
            assertTrue(rec.delivered());
            assertEquals(200, rec.statusCode());
            assertEquals("teams", rec.platform());
            assertTrue(receivedPayload.get().contains("AdaptiveCard"));
            assertTrue(receivedPayload.get().contains("GO"));

            WebhookConfigSnapshot reloaded = svc.readConfigSnapshot();
            assertEquals(1, reloaded.recentDeliveries().size());
            assertEquals(200, reloaded.recentDeliveries().get(0).statusCode());

            // Failure-only filter suppresses GO alert when enabled
            svc.saveConfig(url, "slack", true, true, true, true);
            WebhookDeliveryRecord suppressed = svc.notifyOnRunCompletionIfConfigured("", 0, goCtx);
            assertEquals(null, suppressed);

            // Reject invalid non-http(s) webhook scheme
            assertThrows(IllegalArgumentException.class,
                    () -> svc.saveConfig("ftp://invalid.local/hook", "auto", true, false, true, true));
        } finally {
            mockHook.stop(0);
        }
    }

    @Test
    void writesGitHubActionsWorkflowWithPrCommentAndWebhookSecret(@TempDir Path tempDir) throws IOException {
        CiPackService ciPack = new CiPackService(tempDir);
        CiPackSnapshot snap = ciPack.writeGitHubActionsWorkflow(
                new WorkflowOptions("develop", "@smoke", true, true, true));

        Path wfFile = tempDir.resolve(CiPackService.GITHUB_WORKFLOW_REL_PATH);
        assertTrue(Files.isRegularFile(wfFile));
        String yaml = Files.readString(wfFile, StandardCharsets.UTF_8);
        assertTrue(yaml.contains("branches: [ develop ]"));
        assertTrue(yaml.contains("pull-requests: write"));
        assertTrue(yaml.contains("TeamNotificationService"));
        assertTrue(yaml.contains("AEGIS_WEBHOOK_URL"));
        assertTrue(yaml.contains(TeamNotificationService.PR_COMMENT_MARKER));
        assertTrue(yaml.contains("actions/github-script@v7"));
        assertTrue(snap.artifacts().stream().anyMatch(a -> "github_actions".equals(a.id()) && a.present()));

        // Verify PR comment step can be toggled off cleanly
        String noCommentYaml = ciPack.generateGitHubActionsWorkflow(
                new WorkflowOptions("main", "@smoke", false, false, true));
        assertFalse(noCommentYaml.contains("pull-requests: write"));
        assertFalse(noCommentYaml.contains("AEGIS_WEBHOOK_URL"));
    }

    @Test
    void buildsCompleteNotificationBundleForApiConsumers(@TempDir Path tempDir) {
        TeamNotificationService svc = new TeamNotificationService(tempDir);
        NotificationBundle bundle = svc.buildNotificationBundle(
                sampleSnapshot(2, 1),
                sampleHistory(),
                new QualitySnapshot(List.of(), List.of()),
                sampleEvidence(),
                "https://hooks.slack.com/services/T1/B2/C3",
                "auto"
        );
        assertEquals("NO-GO", bundle.verdict());
        assertEquals("slack", bundle.detectedPlatform());
        assertTrue(bundle.githubPrMarkdown().contains("Aegis QA Studio"));
        assertTrue(bundle.slackPayloadJson().contains("\"blocks\""));
        assertTrue(bundle.teamsPayloadJson().contains("AdaptiveCard"));
        assertTrue(bundle.discordPayloadJson().contains("\"embeds\""));
        assertTrue(bundle.genericPayloadJson().contains("\"metrics\""));
    }

    private static WorkspaceSnapshot sampleSnapshot(int passed, int failed) {
        int total = passed + failed;
        TestRunSummary run = new TestRunSummary(
                total, passed, failed, 0, 0, true, true,
                List.of(new OutcomeSummary("Checkout fails on HTTP 500", "Shopping", "FAILURE", 1200L, "HTTP 500")),
                "Java • BDD", "http://localhost:8080/playground", "2026-12-24T19:00:00Z"
        );
        List<StageSummary> stages = List.of(
                new StageSummary("ready_in_qa", "Stage 2: Ready in QA", "@stage:Ready_in_QA",
                        "QA handoff", total, passed, failed, 0, List.of("Checkout"))
        );
        List<HealingRecord> heals = List.of();
        return new WorkspaceSnapshot(
                false, "Local", List.of(), List.of(), List.of("@smoke"), stages, run, heals);
    }

    private static HistoryInsights sampleHistory() {
        RunHistoryEntry entry = new RunHistoryEntry(
                "RUN-1", "2026-12-24T19:00:00Z", "firefox", "@smoke", 4, 3, 1, 0,
                14L, 4, 2, 1, List.of("Checkout fails on HTTP 500"),
                Map.of("Checkout fails on HTTP 500", "FAILURE")
        );
        FlakyScenario flaky = new FlakyScenario("Gateway flake", 2, 2, "FAILURE", 50.0, 2, 60,
                List.of("PASS", "FAIL", "PASS", "FAIL"), false, "");
        return new HistoryInsights(
                List.of(entry),
                List.of(flaky),
                List.of("Checkout fails on HTTP 500"),
                new SpeedBenchmark(1, 5.0, 1, 2.5, 50.0, "2.0x faster with Elastic Analysts"),
                List.of(),
                80.0,
                1,
                1,
                0
        );
    }

    private static List<ScenarioEvidence> sampleEvidence() {
        return List.of(new ScenarioEvidence(
                "ev-1",
                "Checkout fails on HTTP 500",
                "Shopping",
                "Java • BDD",
                "2026-12-24T19:00:00Z",
                "http://localhost:8080/playground",
                "Playground Store",
                "",
                List.of(new ConsoleEntry("SEVERE", "TypeError: payment gateway 500", "app.js", "")),
                List.of(new NetworkFailure("POST", "/playground/api/checkout", 500, "Internal Server Error",
                        115L, "fetch", "Gateway timeout")),
                "<button id='checkout'>Checkout</button>",
                "POST /playground/api/checkout returned HTTP 500"
        ));
    }
}
