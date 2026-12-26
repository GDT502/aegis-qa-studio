package automation.analyst;

import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.ScenarioStability;
import automation.analyst.SprintCycleStore.SprintCycleSnapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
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
 * The Conductor (v1) — Always-on in-house QA Supervisor for Aegis QA Studio.
 * Oversees 2-week Sprint & Test Cycle flow, Regression Pack health, Self-Healing readiness,
 * Failure Triage blockers, and 7-day Quarantine expiry/graduation lifecycle with
 * a 3-speed Autonomy Dial (advisor / copilot / autopilot) and deduplicated alerts.
 */
public final class ConductorService {

    public static final String MODE_ADVISOR = "advisor";
    public static final String MODE_COPILOT = "copilot";
    public static final String MODE_AUTOPILOT = "autopilot";
    public static final int DEFAULT_GRADUATION_PASSES = 3;
    public static final int DEFAULT_EXPIRY_WARNING_DAYS = 2;
    private static final int MAX_ACTIVITY_LOG = 25;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path stateFile;

    public ConductorService(Path projectRoot) {
        this.stateFile = projectRoot.toAbsolutePath().normalize()
                .resolve(".analyst-data/conductor-state.json");
    }

    public record ConductorConfig(
            String mode,
            int graduationPassStreak,
            int expiryWarningDays,
            boolean autoNotifyExpiringQuarantine,
            Map<String, String> snoozedUntilByAlertId,
            Map<String, String> notifiedAtByAlertId,
            List<String> activityLog) {

        public static ConductorConfig defaults() {
            return new ConductorConfig(
                    MODE_ADVISOR,
                    DEFAULT_GRADUATION_PASSES,
                    DEFAULT_EXPIRY_WARNING_DAYS,
                    true,
                    Map.of(),
                    Map.of(),
                    List.of()
            );
        }
    }

    public record ConductorAlert(
            String id,
            String severity,
            String category,
            String title,
            String detail,
            String actionType,
            String actionLabel,
            String actionTarget,
            boolean snoozed) {
    }

    public record ConductorBriefing(
            String mode,
            int graduationPassStreak,
            int expiryWarningDays,
            String headline,
            String sprintLabel,
            int actionCount,
            int criticalCount,
            int warningCount,
            int snoozedCount,
            List<ConductorAlert> alerts,
            List<String> recentActivity,
            String generatedAt) {
    }

    public synchronized ConductorConfig loadConfig() {
        if (!Files.isRegularFile(stateFile)) {
            return ConductorConfig.defaults();
        }
        try {
            ConductorConfig parsed = GSON.fromJson(
                    Files.readString(stateFile, StandardCharsets.UTF_8), ConductorConfig.class);
            if (parsed == null) {
                return ConductorConfig.defaults();
            }
            String mode = normalizeMode(parsed.mode());
            int streak = parsed.graduationPassStreak() <= 0
                    ? DEFAULT_GRADUATION_PASSES : Math.min(10, parsed.graduationPassStreak());
            int warnDays = parsed.expiryWarningDays() <= 0
                    ? DEFAULT_EXPIRY_WARNING_DAYS : Math.min(7, parsed.expiryWarningDays());
            return new ConductorConfig(
                    mode,
                    streak,
                    warnDays,
                    parsed.autoNotifyExpiringQuarantine(),
                    parsed.snoozedUntilByAlertId() == null
                            ? Map.of() : new LinkedHashMap<>(parsed.snoozedUntilByAlertId()),
                    parsed.notifiedAtByAlertId() == null
                            ? Map.of() : new LinkedHashMap<>(parsed.notifiedAtByAlertId()),
                    parsed.activityLog() == null ? List.of() : List.copyOf(parsed.activityLog())
            );
        } catch (IOException | JsonParseException ignored) {
            return ConductorConfig.defaults();
        }
    }

    public synchronized ConductorConfig updateConfig(
            String mode,
            Integer graduationPassStreak,
            Integer expiryWarningDays,
            Boolean autoNotifyExpiring) {
        ConductorConfig cur = loadConfig();
        String nextMode = (mode == null || mode.isBlank()) ? cur.mode() : normalizeMode(mode);
        int nextStreak = graduationPassStreak == null
                ? cur.graduationPassStreak() : Math.max(2, Math.min(10, graduationPassStreak));
        int nextWarn = expiryWarningDays == null
                ? cur.expiryWarningDays() : Math.max(1, Math.min(7, expiryWarningDays));
        boolean nextNotify = autoNotifyExpiring == null
                ? cur.autoNotifyExpiringQuarantine() : autoNotifyExpiring;
        List<String> log = appendLog(cur.activityLog(),
                "Conductor mode set to " + nextMode.toUpperCase(Locale.ROOT)
                        + " (auto-graduate streak: " + nextStreak + " passes)");
        ConductorConfig updated = new ConductorConfig(
                nextMode, nextStreak, nextWarn, nextNotify,
                cur.snoozedUntilByAlertId(), cur.notifiedAtByAlertId(), log);
        persist(updated);
        return updated;
    }

    public synchronized ConductorConfig snoozeAlert(String alertId, int hours) {
        if (alertId == null || alertId.isBlank()) {
            throw new IllegalArgumentException("alertId is required.");
        }
        int safeHours = Math.max(1, Math.min(168, hours));
        ConductorConfig cur = loadConfig();
        Map<String, String> snoozes = new LinkedHashMap<>(cur.snoozedUntilByAlertId());
        snoozes.put(alertId.trim(), Instant.now().plus(Duration.ofHours(safeHours)).toString());
        List<String> log = appendLog(cur.activityLog(),
                "Snoozed alert '" + alertId.trim() + "' for " + safeHours + "h.");
        ConductorConfig updated = new ConductorConfig(
                cur.mode(), cur.graduationPassStreak(), cur.expiryWarningDays(),
                cur.autoNotifyExpiringQuarantine(), snoozes, cur.notifiedAtByAlertId(), log);
        persist(updated);
        return updated;
    }

    public synchronized void recordActivity(String message) {
        if (message == null || message.isBlank()) {
            return;
        }
        ConductorConfig cur = loadConfig();
        List<String> log = appendLog(cur.activityLog(), message.trim());
        persist(new ConductorConfig(
                cur.mode(), cur.graduationPassStreak(), cur.expiryWarningDays(),
                cur.autoNotifyExpiringQuarantine(), cur.snoozedUntilByAlertId(),
                cur.notifiedAtByAlertId(), log));
    }

    /**
     * Evaluates live workspace state, Sprint/Cycle progress, Self-Healing status, Failure Triage,
     * and 7-day Quarantine timers. In Co-Pilot / Autopilot mode, automatically graduates
     * quarantined scenarios that have achieved the required consecutive clean pass streak.
     */
    public synchronized ConductorBriefing evaluateBriefing(
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            RunHistoryStore historyStore,
            int activeFailureCount) {
        ConductorConfig cfg = loadConfig();
        Instant now = Instant.now();

        // Co-Pilot / Autopilot housekeeping: auto-graduate quarantined tests after N clean passes
        HistoryInsights effectiveHistory = history;
        if ((MODE_COPILOT.equals(cfg.mode()) || MODE_AUTOPILOT.equals(cfg.mode()))
                && history != null && historyStore != null && history.scenarioStability() != null) {
            for (ScenarioStability st : history.scenarioStability()) {
                if (st.quarantined() && !st.quarantineExpired()
                        && trailingSuccessStreak(st.recentTrend()) >= cfg.graduationPassStreak()) {
                    effectiveHistory = historyStore.setQuarantined(st.scenarioName(), false, "");
                    recordActivity("Co-Pilot auto-graduated '" + st.scenarioName()
                            + "' out of quarantine after " + cfg.graduationPassStreak() + " clean passes.");
                }
            }
            cfg = loadConfig();
        }

        List<ConductorAlert> alerts = new ArrayList<>();

        // 1. Quarantine Watchdog: Expired (CRITICAL), Expiring Soon (WARNING), Ready to Graduate (ACTION)
        if (effectiveHistory != null && effectiveHistory.scenarioStability() != null) {
            for (ScenarioStability st : effectiveHistory.scenarioStability()) {
                if (!st.quarantined()) {
                    continue;
                }
                String slug = slugOf(st.scenarioName());
                if (st.quarantineExpired()) {
                    String id = "quarantine-expired:" + slug;
                    alerts.add(new ConductorAlert(
                            id,
                            "CRITICAL",
                            "QUARANTINE",
                            "Quarantine expired: " + st.scenarioName(),
                            "7-day quarantine has expired — this test is now blocking releases as NO-GO. "
                                    + "Re-run to verify fix, extend +7d, or release.",
                            "extend-quarantine",
                            "Extend +7d",
                            st.scenarioName(),
                            isSnoozed(cfg, id, now)
                    ));
                    continue;
                }
                int streak = trailingSuccessStreak(st.recentTrend());
                if (streak >= cfg.graduationPassStreak()) {
                    String id = "quarantine-graduate:" + slug;
                    alerts.add(new ConductorAlert(
                            id,
                            "ACTION",
                            "QUARANTINE",
                            "Ready to graduate out of quarantine: " + st.scenarioName(),
                            "Passed " + streak + " consecutive run(s) cleanly! Release it back into active "
                                    + "Regression Pack protection.",
                            "release-quarantine",
                            "Graduate (Release)",
                            st.scenarioName(),
                            isSnoozed(cfg, id, now)
                    ));
                } else if (st.quarantineDaysRemaining() <= cfg.expiryWarningDays()) {
                    String id = "quarantine-expiring:" + slug;
                    long days = Math.max(1L, st.quarantineDaysRemaining());
                    alerts.add(new ConductorAlert(
                            id,
                            "WARNING",
                            "QUARANTINE",
                            "Quarantine expiring in " + days + "d: " + st.scenarioName(),
                            "Reason: " + (st.quarantineReason().isBlank()
                                    ? "Investigating flake" : st.quarantineReason())
                                    + ". Re-run now or extend before it blocks CI.",
                            "rerun-scenario",
                            "Re-run Now",
                            st.scenarioName(),
                            isSnoozed(cfg, id, now)
                    ));
                }
            }
        }

        // 2. Active Real App / API / JS Failures in Failure Triage (CRITICAL)
        if (activeFailureCount > 0) {
            String id = "triage-failures";
            alerts.add(new ConductorAlert(
                    id,
                    "CRITICAL",
                    "FAILURE_TRIAGE",
                    activeFailureCount + " app/API failure(s) need investigation",
                    "Real application, backend HTTP, or JavaScript failures captured with console & network "
                            + "evidence in Failure Triage.",
                    "open-tab",
                    "Open Failure Triage",
                    "triage",
                    isSnoozed(cfg, id, now)
            ));
        }

        // 3. Self-Healing Shepherd: Unpatched locators vs. Verified fixes ready to promote
        List<HealingRecord> heals = workspace == null || workspace.healingEvents() == null
                ? List.of() : workspace.healingEvents();
        long unpatchedHeals = heals.stream().filter(h -> h != null && !h.patched()).count();
        long patchedHeals = heals.size() - unpatchedHeals;
        if (unpatchedHeals > 0) {
            String id = "healing-unpatched";
            alerts.add(new ConductorAlert(
                    id,
                    "WARNING",
                    "SELF_HEALING",
                    unpatchedHeals + " broken UI locator(s) awaiting inline Fix & Verify",
                    "Open Self-Healing to preview diffs and run inline Fix & Verify — clean fixes graduate "
                            + "automatically without leaving the screen.",
                    "open-tab",
                    "Open Self-Healing",
                    "healing",
                    isSnoozed(cfg, id, now)
            ));
        } else if (patchedHeals > 0 && sprint != null && sprint.selfHealingCount() > 0) {
            String id = "healing-verify-all";
            alerts.add(new ConductorAlert(
                    id,
                    "ACTION",
                    "SELF_HEALING",
                    patchedHeals + " patched locator(s) ready to Verify & Graduate",
                    "All broken locators are patched on disk — run Verify All Fixed inside Self-Healing to "
                            + "graduate them into Regression.",
                    "open-tab",
                    "Verify in Self-Healing",
                    "healing",
                    isSnoozed(cfg, id, now)
            ));
        }

        // 4. Sprint & Test Cycle Shepherd
        String sprintLabel = "Sprint 1 · Cycle 1";
        if (sprint != null && sprint.state() != null) {
            sprintLabel = sprint.state().sprintName() + " · Cycle " + sprint.state().cycleNumber();
            if (sprint.currentCycleCount() > 0
                    && sprint.currentCyclePassed() >= sprint.currentCycleCount()
                    && sprint.currentCycleFailed() == 0) {
                if (sprint.inDevCount() > 0) {
                    String id = "sprint-next-cycle:" + sprint.state().sprintNumber() + ":"
                            + sprint.state().cycleNumber();
                    alerts.add(new ConductorAlert(
                            id,
                            "ACTION",
                            "SPRINT_CYCLE",
                            "Cycle " + sprint.state().cycleNumber() + " passed — ready for Cycle "
                                    + (sprint.state().cycleNumber() + 1),
                            "All " + sprint.currentCycleCount() + " current-cycle scenario(s) passed while "
                                    + sprint.inDevCount() + " test(s) wait in In Dev. Move Cycle "
                                    + sprint.state().cycleNumber() + " to In-Sprint Regression "
                                    + "and start the next cycle.",
                            "start-next-cycle",
                            "Start Cycle " + (sprint.state().cycleNumber() + 1),
                            "pull-in-dev",
                            isSnoozed(cfg, id, now)
                    ));
                } else {
                    String id = "sprint-close:" + sprint.state().sprintNumber();
                    alerts.add(new ConductorAlert(
                            id,
                            "ACTION",
                            "SPRINT_CYCLE",
                            sprint.state().sprintName() + " is green — ready to Close Sprint & Ship!",
                            "All Current Cycle & In-Sprint Regression features passed with 0 waiting In Dev. "
                                    + "Close Sprint to graduate them to Production Shipped Regression.",
                            "close-sprint",
                            "Close Sprint & Ship",
                            "",
                            isSnoozed(cfg, id, now)
                    ));
                }
            } else if (sprint.inSprintRegressionCount() > 0 && sprint.currentCycleCount() == 0
                    && sprint.inDevCount() == 0) {
                String id = "sprint-close-in-sprint:" + sprint.state().sprintNumber();
                alerts.add(new ConductorAlert(
                        id,
                        "ACTION",
                        "SPRINT_CYCLE",
                        sprint.inSprintRegressionCount() + " In-Sprint Regression test(s) ready to Ship",
                        "No remaining work in Current Cycle or In Dev — close " + sprint.state().sprintName()
                                + " to roll everything into Production Shipped Regression.",
                        "close-sprint",
                        "Close Sprint & Ship",
                        "",
                        isSnoozed(cfg, id, now)
                ));
            } else if (sprint.inDevCount() > 0 && sprint.currentCycleCount() == 0) {
                String id = "sprint-pull-indev";
                alerts.add(new ConductorAlert(
                        id,
                        "INFO",
                        "SPRINT_CYCLE",
                        sprint.inDevCount() + " test(s) waiting in In Dev",
                        "Current Cycle is empty. Pull ready stories from In Dev into Cycle "
                                + sprint.state().cycleNumber() + " when developers finish.",
                        "pull-in-dev",
                        "Pull into Cycle " + sprint.state().cycleNumber(),
                        "",
                        isSnoozed(cfg, id, now)
                ));
            }
        }

        // Check if any Ready in QA / Self-Healing stage has verified promotable items
        if (workspace != null && workspace.sprintStages() != null) {
            for (StageSummary st : workspace.sprintStages()) {
                if ("self_healing".equals(st.key()) && st.promotableCount() > 0) {
                    String id = "promote-verified-healing";
                    alerts.add(new ConductorAlert(
                            id,
                            "ACTION",
                            "SELF_HEALING",
                            st.promotableCount() + " verified self-healing test(s) ready to promote",
                            "These tests passed cleanly with 0 healing needed — promote them into Regression.",
                            "promote-healing",
                            "Promote " + st.promotableCount() + " to Regression",
                            "self_healing",
                            isSnoozed(cfg, id, now)
                    ));
                }
            }
        }

        int critical = 0;
        int warning = 0;
        int activeActions = 0;
        int snoozed = 0;
        for (ConductorAlert a : alerts) {
            if (a.snoozed()) {
                snoozed++;
                continue;
            }
            activeActions++;
            if ("CRITICAL".equals(a.severity())) {
                critical++;
            } else if ("WARNING".equals(a.severity())) {
                warning++;
            }
        }

        String headline = buildHeadline(sprintLabel, sprint, activeActions, critical, warning, alerts);

        return new ConductorBriefing(
                cfg.mode(),
                cfg.graduationPassStreak(),
                cfg.expiryWarningDays(),
                headline,
                sprintLabel,
                activeActions,
                critical,
                warning,
                snoozed,
                List.copyOf(alerts),
                cfg.activityLog(),
                now.toString()
        );
    }

    public String buildDigestMarkdown(ConductorBriefing briefing) {
        StringBuilder sb = new StringBuilder();
        sb.append("### 🎼 Aegis Conductor Brief — ").append(briefing.sprintLabel())
                .append(" (").append(briefing.mode().toUpperCase(Locale.ROOT)).append(")\n\n");
        sb.append("> ").append(briefing.headline()).append("\n\n");
        List<ConductorAlert> active = briefing.alerts().stream().filter(a -> !a.snoozed()).toList();
        if (active.isEmpty()) {
            sb.append("- ✅ All clear — no expiring quarantines, unfixed locators, or sprint blockers.\n");
        } else {
            for (ConductorAlert a : active) {
                String icon = switch (a.severity()) {
                    case "CRITICAL" -> "🚨";
                    case "WARNING" -> "⚠️";
                    case "ACTION" -> "🎯";
                    default -> "ℹ️";
                };
                sb.append("- ").append(icon).append(" **").append(a.title()).append("** — ")
                        .append(a.detail()).append("\n");
            }
        }
        return sb.toString();
    }

    private static String buildHeadline(
            String sprintLabel,
            SprintCycleSnapshot sprint,
            int activeActions,
            int critical,
            int warning,
            List<ConductorAlert> alerts) {
        if (activeActions == 0) {
            int regTotal = sprint == null || sprint.regressionPack() == null
                    ? 0 : sprint.regressionPack().totalScenarios();
            return sprintLabel + " — All clear! " + regTotal + " regression test(s) guarded.";
        }
        ConductorAlert top = alerts.stream().filter(a -> !a.snoozed()).findFirst().orElse(null);
        String lead = top == null ? "" : top.title();
        if (activeActions == 1) {
            return sprintLabel + " — " + lead;
        }
        if (critical > 0) {
            return sprintLabel + " — " + critical + " blocker(s) & "
                    + (activeActions - critical) + " action(s): " + lead;
        }
        if (warning > 0) {
            return sprintLabel + " — " + activeActions + " item(s) need attention: " + lead;
        }
        return sprintLabel + " — " + activeActions + " suggested next step(s): " + lead;
    }

    static int trailingSuccessStreak(List<String> trend) {
        if (trend == null || trend.isEmpty()) {
            return 0;
        }
        int streak = 0;
        for (int i = trend.size() - 1; i >= 0; i--) {
            if ("SUCCESS".equalsIgnoreCase(trend.get(i))) {
                streak++;
            } else {
                break;
            }
        }
        return streak;
    }

    private static boolean isSnoozed(ConductorConfig cfg, String alertId, Instant now) {
        String until = cfg.snoozedUntilByAlertId().get(alertId);
        if (until == null || until.isBlank()) {
            return false;
        }
        try {
            return now.isBefore(Instant.parse(until));
        } catch (Exception ignored) {
            return false;
        }
    }

    private static String normalizeMode(String raw) {
        if (raw == null) {
            return MODE_ADVISOR;
        }
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if (MODE_COPILOT.equals(low) || MODE_AUTOPILOT.equals(low)) {
            return low;
        }
        return MODE_ADVISOR;
    }

    private static List<String> appendLog(List<String> existing, String entry) {
        List<String> list = new ArrayList<>();
        list.add(Instant.now().toString().substring(11, 19) + " UTC — " + entry);
        if (existing != null) {
            list.addAll(existing);
        }
        if (list.size() > MAX_ACTIVITY_LOG) {
            list = new ArrayList<>(list.subList(0, MAX_ACTIVITY_LOG));
        }
        return List.copyOf(list);
    }

    private static String slugOf(String raw) {
        if (raw == null) {
            return "item";
        }
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
    }

    private void persist(ConductorConfig config) {
        try {
            if (stateFile.getParent() != null) {
                Files.createDirectories(stateFile.getParent());
            }
            Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(config) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }
}
