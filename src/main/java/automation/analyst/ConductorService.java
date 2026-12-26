package automation.analyst;

import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import automation.analyst.ImpactAnalyzer.ImpactAnalysisResult;
import automation.analyst.ImpactAnalyzer.ImpactedFeature;
import automation.analyst.LocatorPatcher.BulkPatchResult;
import automation.analyst.LocatorPatcher.LocatorGroup;
import automation.analyst.QualityGateService.A11yPageReport;
import automation.analyst.QualityGateService.QualitySnapshot;
import automation.analyst.QualityGateService.VisualPageReport;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.RunHistoryEntry;
import automation.analyst.RunHistoryStore.ScenarioStability;
import automation.analyst.SprintCycleStore.SprintCycleSnapshot;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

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
    public static final int DEFAULT_AUTO_HEAL_CONFIDENCE = 90;
    public static final int DEFAULT_BLAST_RADIUS_PERCENT = 30;
    public static final String DEFAULT_MORNING_BRIEF_TIME = "09:00";
    private static final int MAX_ACTIVITY_LOG = 30;

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path stateFile;
    private volatile ScheduledExecutorService briefScheduler;

    public ConductorService(Path projectRoot) {
        this.stateFile = projectRoot.toAbsolutePath().normalize()
                .resolve(".analyst-data/conductor-state.json");
    }

    public record ConductorConfig(
            String mode,
            int graduationPassStreak,
            int expiryWarningDays,
            boolean autoNotifyExpiringQuarantine,
            int autoHealConfidencePercent,
            int blastRadiusThresholdPercent,
            boolean morningBriefEnabled,
            String morningBriefTime,
            String lastMorningBriefDate,
            Map<String, String> snoozedUntilByAlertId,
            Map<String, String> notifiedAtByAlertId,
            List<String> activityLog) {

        public static ConductorConfig defaults() {
            return new ConductorConfig(
                    MODE_ADVISOR,
                    DEFAULT_GRADUATION_PASSES,
                    DEFAULT_EXPIRY_WARNING_DAYS,
                    true,
                    DEFAULT_AUTO_HEAL_CONFIDENCE,
                    DEFAULT_BLAST_RADIUS_PERCENT,
                    false,
                    DEFAULT_MORNING_BRIEF_TIME,
                    "",
                    Map.of(),
                    Map.of(),
                    List.of()
            );
        }
    }

    public record BlastRadiusStatus(
            boolean tripped,
            int affectedPercent,
            int thresholdPercent,
            int affectedCount,
            int totalScenarios,
            String summary) {
    }

    public record AutoHealSummary(
            boolean blockedByBreaker,
            int groupsEligible,
            int groupsPatched,
            int filesPatched,
            int occurrencesPatched,
            List<String> patchedFiles,
            String message) {
    }

    public record RootCauseDiagnosis(
            String scenarioName,
            String category,
            String severity,
            String rootCause,
            String developerFix,
            String suggestedStep,
            String engine) {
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

    public record QualityDriftSnapshot(
            int wcagCriticalCount,
            int visualDriftCount,
            String summary) {
    }

    public record ImpactHint(
            int changedFilesCount,
            int impactedScenariosCount,
            String recommendedTagExpression,
            List<String> impactedFeatures,
            String summary) {
    }

    public record ConductorSweepResult(
            boolean breakerTripped,
            int graduatedCount,
            int autoHealedFiles,
            int driftIssues,
            int impactedScenarios,
            List<String> closedLoopTickets,
            String summary) {
    }

    public record ConductorPolicySnapshot(
            String mode,
            int graduationPassStreak,
            int expiryWarningDays,
            boolean autoNotifyExpiringQuarantine,
            int autoHealConfidencePercent,
            int blastRadiusThresholdPercent,
            boolean morningBriefEnabled,
            String morningBriefTime) {
    }

    public record ConductorBriefing(
            String mode,
            int graduationPassStreak,
            int expiryWarningDays,
            int autoHealConfidencePercent,
            int blastRadiusThresholdPercent,
            boolean morningBriefEnabled,
            String morningBriefTime,
            BlastRadiusStatus blastRadius,
            QualityDriftSnapshot qualityDrift,
            ImpactHint impactHint,
            List<LocatorGroup> locatorGroups,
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
            int healConf = parsed.autoHealConfidencePercent() <= 0
                    ? DEFAULT_AUTO_HEAL_CONFIDENCE
                    : Math.max(70, Math.min(99, parsed.autoHealConfidencePercent()));
            int blastPct = parsed.blastRadiusThresholdPercent() <= 0
                    ? DEFAULT_BLAST_RADIUS_PERCENT
                    : Math.max(15, Math.min(80, parsed.blastRadiusThresholdPercent()));
            String briefTime = normalizeBriefTime(parsed.morningBriefTime());
            return new ConductorConfig(
                    mode,
                    streak,
                    warnDays,
                    parsed.autoNotifyExpiringQuarantine(),
                    healConf,
                    blastPct,
                    parsed.morningBriefEnabled(),
                    briefTime,
                    parsed.lastMorningBriefDate() == null ? "" : parsed.lastMorningBriefDate(),
                    parsed.snoozedUntilByAlertId() == null
                            ? Map.of() : sanitizeStringMap(parsed.snoozedUntilByAlertId()),
                    parsed.notifiedAtByAlertId() == null
                            ? Map.of() : sanitizeStringMap(parsed.notifiedAtByAlertId()),
                    parsed.activityLog() == null
                            ? List.of()
                            : parsed.activityLog().stream().filter(java.util.Objects::nonNull).toList()
            );
        } catch (IOException | RuntimeException ignored) {
            return ConductorConfig.defaults();
        }
    }

    private static Map<String, String> sanitizeStringMap(Map<String, String> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : raw.entrySet()) {
            if (e.getKey() != null && !e.getKey().isBlank() && e.getValue() != null) {
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    private static Map<String, String> pruneExpiredSnoozes(Map<String, String> snoozes) {
        Map<String, String> active = new LinkedHashMap<>();
        Instant now = Instant.now();
        for (Map.Entry<String, String> e : snoozes.entrySet()) {
            try {
                if (e.getKey() != null && e.getValue() != null
                        && now.isBefore(Instant.parse(e.getValue()))) {
                    active.put(e.getKey(), e.getValue());
                }
            } catch (Exception ignored) {
                // Drop corrupt timestamp
            }
        }
        return active;
    }

    public synchronized ConductorConfig updateConfig(
            String mode,
            Integer graduationPassStreak,
            Integer expiryWarningDays,
            Boolean autoNotifyExpiring) {
        return updateConfig(mode, graduationPassStreak, expiryWarningDays, autoNotifyExpiring,
                null, null, null, null);
    }

    public synchronized ConductorConfig updateConfig(
            String mode,
            Integer graduationPassStreak,
            Integer expiryWarningDays,
            Boolean autoNotifyExpiring,
            Integer autoHealConfidencePercent,
            Integer blastRadiusThresholdPercent,
            Boolean morningBriefEnabled,
            String morningBriefTime) {
        ConductorConfig cur = loadConfig();
        String nextMode = (mode == null || mode.isBlank()) ? cur.mode() : normalizeMode(mode);
        int nextStreak = graduationPassStreak == null
                ? cur.graduationPassStreak() : Math.max(2, Math.min(10, graduationPassStreak));
        int nextWarn = expiryWarningDays == null
                ? cur.expiryWarningDays() : Math.max(1, Math.min(7, expiryWarningDays));
        boolean nextNotify = autoNotifyExpiring == null
                ? cur.autoNotifyExpiringQuarantine() : autoNotifyExpiring;
        int nextHealConf = autoHealConfidencePercent == null
                ? cur.autoHealConfidencePercent()
                : Math.max(70, Math.min(99, autoHealConfidencePercent));
        int nextBlast = blastRadiusThresholdPercent == null
                ? cur.blastRadiusThresholdPercent()
                : Math.max(15, Math.min(80, blastRadiusThresholdPercent));
        boolean nextBriefOn = morningBriefEnabled == null
                ? cur.morningBriefEnabled() : morningBriefEnabled;
        String nextBriefTime = (morningBriefTime == null || morningBriefTime.isBlank())
                ? cur.morningBriefTime() : normalizeBriefTime(morningBriefTime);
        List<String> log = appendLog(cur.activityLog(),
                "Conductor mode set to " + nextMode.toUpperCase(Locale.ROOT)
                        + " (auto-heal >=" + nextHealConf + "%, blast-radius " + nextBlast + "%"
                        + (nextBriefOn ? ", morning brief " + nextBriefTime : "") + ")");
        ConductorConfig updated = new ConductorConfig(
                nextMode, nextStreak, nextWarn, nextNotify,
                nextHealConf, nextBlast, nextBriefOn, nextBriefTime, cur.lastMorningBriefDate(),
                pruneExpiredSnoozes(cur.snoozedUntilByAlertId()), cur.notifiedAtByAlertId(), log);
        persist(updated);
        return updated;
    }

    public synchronized ConductorConfig snoozeAlert(String alertId, int hours) {
        if (alertId == null || alertId.isBlank()) {
            throw new IllegalArgumentException("alertId is required.");
        }
        int safeHours = Math.max(1, Math.min(168, hours));
        ConductorConfig cur = loadConfig();
        Map<String, String> snoozes = pruneExpiredSnoozes(cur.snoozedUntilByAlertId());
        snoozes.put(alertId.trim(), Instant.now().plus(Duration.ofHours(safeHours)).toString());
        List<String> log = appendLog(cur.activityLog(),
                "Snoozed alert '" + alertId.trim() + "' for " + safeHours + "h.");
        ConductorConfig updated = new ConductorConfig(
                cur.mode(), cur.graduationPassStreak(), cur.expiryWarningDays(),
                cur.autoNotifyExpiringQuarantine(), cur.autoHealConfidencePercent(),
                cur.blastRadiusThresholdPercent(), cur.morningBriefEnabled(),
                cur.morningBriefTime(), cur.lastMorningBriefDate(),
                snoozes, cur.notifiedAtByAlertId(), log);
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
                cur.autoNotifyExpiringQuarantine(), cur.autoHealConfidencePercent(),
                cur.blastRadiusThresholdPercent(), cur.morningBriefEnabled(),
                cur.morningBriefTime(), cur.lastMorningBriefDate(),
                cur.snoozedUntilByAlertId(), cur.notifiedAtByAlertId(), log));
    }

    public synchronized void startMorningBriefScheduler(BooleanSupplier dispatcher) {
        stop();
        if (dispatcher == null) {
            return;
        }
        ScheduledExecutorService exec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "aegis-conductor-brief");
            t.setDaemon(true);
            return t;
        });
        this.briefScheduler = exec;
        exec.scheduleAtFixedRate(() -> {
            try {
                ConductorConfig cfg = loadConfig();
                if (!cfg.morningBriefEnabled()) {
                    return;
                }
                String today = LocalDate.now().toString();
                if (today.equals(cfg.lastMorningBriefDate())) {
                    return;
                }
                String hhmm = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"));
                if (hhmm.compareTo(cfg.morningBriefTime()) >= 0 && dispatcher.getAsBoolean()) {
                    markMorningBriefSent(today);
                }
            } catch (RuntimeException ignored) {
                // Keep daemon alive
            }
        }, 60, 60, TimeUnit.SECONDS);
    }

    public synchronized void stop() {
        ScheduledExecutorService exec = this.briefScheduler;
        this.briefScheduler = null;
        if (exec != null) {
            exec.shutdownNow();
        }
    }

    private synchronized void markMorningBriefSent(String dateStr) {
        ConductorConfig cur = loadConfig();
        List<String> log = appendLog(cur.activityLog(),
                "Dispatched scheduled Morning Brief (" + cur.morningBriefTime() + ").");
        persist(new ConductorConfig(
                cur.mode(), cur.graduationPassStreak(), cur.expiryWarningDays(),
                cur.autoNotifyExpiringQuarantine(), cur.autoHealConfidencePercent(),
                cur.blastRadiusThresholdPercent(), cur.morningBriefEnabled(),
                cur.morningBriefTime(), dateStr,
                cur.snoozedUntilByAlertId(), cur.notifiedAtByAlertId(), log));
    }

    /**
     * Evaluates the Blast-Radius Circuit Breaker. When &gt;= thresholdPercent of scenarios
     * fail or require healing (with at least 3 scenarios executed), trips the breaker to
     * protect against masking an environment/auth outage.
     */
    public BlastRadiusStatus evaluateBlastRadius(WorkspaceSnapshot workspace, int thresholdPercent) {
        int safeThreshold = Math.max(15, Math.min(80, thresholdPercent));
        TestRunSummary run = workspace == null ? null : workspace.latestRun();
        int total = run == null ? 0 : Math.max(0, run.total());
        int failed = run == null ? 0 : Math.max(0, run.failed() + run.broken());
        long unpatchedHeals = (workspace == null || workspace.healingEvents() == null)
                ? 0L
                : workspace.healingEvents().stream().filter(h -> h != null && !h.patched()).count();
        int affected = Math.min(total, (int) Math.max(failed, Math.min(total, failed + unpatchedHeals)));
        int pct = total <= 0 ? 0 : (int) Math.round((affected * 100.0) / total);
        boolean tripped = total >= 3 && pct >= safeThreshold;
        String summary = tripped
                ? "TRIPPED (" + pct + "% affected: " + affected + "/" + total
                        + " scenarios >= " + safeThreshold + "% limit) — auto-healing paused!"
                : "Healthy (" + pct + "% affected, limit " + safeThreshold + "%)";
        return new BlastRadiusStatus(tripped, pct, safeThreshold, affected, total, summary);
    }

    /**
     * Runs confidence-gated bulk auto-healing across all eligible unpatched locator groups
     * unless blocked by the Blast-Radius Circuit Breaker.
     */
    public synchronized AutoHealSummary runConfidenceGatedAutoHeal(
            WorkspaceSnapshot workspace,
            LocatorPatcher patcher) throws IOException {
        ConductorConfig cfg = loadConfig();
        BlastRadiusStatus breaker = evaluateBlastRadius(workspace, cfg.blastRadiusThresholdPercent());
        if (breaker.tripped()) {
            String msg = "Blocked by Blast-Radius Circuit Breaker (" + breaker.affectedPercent()
                    + "% affected >= " + breaker.thresholdPercent()
                    + "%). Investigate environment/deployment outage first.";
            recordActivity(msg);
            return new AutoHealSummary(true, 0, 0, 0, 0, List.of(), msg);
        }
        if (patcher == null || workspace == null) {
            return new AutoHealSummary(false, 0, 0, 0, 0, List.of(), "No workspace or patcher available.");
        }
        List<LocatorGroup> groups = patcher.groupBrokenLocators(workspace.healingEvents());
        double minConf = cfg.autoHealConfidencePercent() / 100.0;
        int eligible = 0;
        int patchedGroups = 0;
        int filesPatched = 0;
        int occurrences = 0;
        List<String> files = new ArrayList<>();
        for (LocatorGroup g : groups) {
            if (!g.allPatched() && g.maxConfidence() >= minConf) {
                eligible++;
                BulkPatchResult res = patcher.applyBulkFix(
                        g.targetName(), g.failedLocator(), g.healedLocator());
                if (res.applied()) {
                    patchedGroups++;
                    filesPatched += res.filesPatched();
                    occurrences += res.occurrencesPatched();
                    for (String f : res.patchedFiles()) {
                        if (!files.contains(f)) {
                            files.add(f);
                        }
                    }
                }
            }
        }
        String msg = patchedGroups > 0
                ? "Confidence-Gated Auto-Heal (>=" + cfg.autoHealConfidencePercent() + "%) patched "
                        + occurrences + " occurrence(s) across " + filesPatched
                        + " file(s) (" + patchedGroups + " locator group(s))."
                : (eligible == 0
                        ? "No unpatched locator groups met the >=" + cfg.autoHealConfidencePercent()
                                + "% confidence threshold."
                        : "Eligible locator groups were already patched on disk.");
        if (patchedGroups > 0) {
            recordActivity(msg);
        }
        return new AutoHealSummary(false, eligible, patchedGroups, filesPatched, occurrences,
                List.copyOf(files), msg);
    }

    public synchronized ConductorPolicySnapshot exportPolicy() {
        ConductorConfig cfg = loadConfig();
        return new ConductorPolicySnapshot(
                cfg.mode(),
                cfg.graduationPassStreak(),
                cfg.expiryWarningDays(),
                cfg.autoNotifyExpiringQuarantine(),
                cfg.autoHealConfidencePercent(),
                cfg.blastRadiusThresholdPercent(),
                cfg.morningBriefEnabled(),
                cfg.morningBriefTime()
        );
    }

    public synchronized ConductorConfig importPolicy(ConductorPolicySnapshot policy) {
        if (policy == null) {
            throw new IllegalArgumentException("Policy payload is required.");
        }
        ConductorConfig updated = updateConfig(
                policy.mode(),
                policy.graduationPassStreak() <= 0 ? null : policy.graduationPassStreak(),
                policy.expiryWarningDays() <= 0 ? null : policy.expiryWarningDays(),
                policy.autoNotifyExpiringQuarantine(),
                policy.autoHealConfidencePercent() <= 0 ? null : policy.autoHealConfidencePercent(),
                policy.blastRadiusThresholdPercent() <= 0 ? null : policy.blastRadiusThresholdPercent(),
                policy.morningBriefEnabled(),
                policy.morningBriefTime());
        recordActivity("Imported Conductor policy JSON (mode=" + updated.mode().toUpperCase(Locale.ROOT)
                + ", auto-heal >=" + updated.autoHealConfidencePercent()
                + "%, blast-radius " + updated.blastRadiusThresholdPercent() + "%).");
        return loadConfig();
    }

    public QualityDriftSnapshot evaluateQualityDrift(QualitySnapshot quality) {
        if (quality == null) {
            return new QualityDriftSnapshot(0, 0, "0 WCAG critical · 0 visual drift");
        }
        int wcagCritical = 0;
        if (quality.accessibilityReports() != null) {
            for (A11yPageReport r : quality.accessibilityReports()) {
                if (r != null) {
                    wcagCritical += Math.max(0, r.criticalCount());
                }
            }
        }
        int visualDrift = 0;
        if (quality.visualReports() != null) {
            for (VisualPageReport v : quality.visualReports()) {
                if (v != null && v.status() != null) {
                    String st = v.status().trim().toUpperCase(Locale.ROOT);
                    if ("DRIFT".equals(st) || "FAIL".equals(st) || "FAILED".equals(st)) {
                        visualDrift++;
                    }
                }
            }
        }
        String summary = wcagCritical == 0 && visualDrift == 0
                ? "All quality gates clear (0 WCAG critical · 0 visual drift)"
                : wcagCritical + " WCAG critical · " + visualDrift + " visual drift";
        return new QualityDriftSnapshot(wcagCritical, visualDrift, summary);
    }

    public ImpactHint evaluateImpactHint(ImpactAnalysisResult impact) {
        if (impact == null || impact.changedFiles() == null || impact.changedFiles().isEmpty()) {
            return new ImpactHint(0, 0, "", List.of(), "No local git diff changes detected");
        }
        List<String> features = impact.impactedFeatures() == null
                ? List.of()
                : impact.impactedFeatures().stream()
                        .filter(java.util.Objects::nonNull)
                        .map(ImpactedFeature::featureTitle)
                        .limit(5)
                        .toList();
        int changed = impact.changedFiles().size();
        int impacted = Math.max(0, impact.impactedScenarios());
        String expr = impact.recommendedTagExpression() == null ? "" : impact.recommendedTagExpression().trim();
        String summary = impacted > 0
                ? changed + " changed file(s) -> " + impacted + " impacted scenario(s) ("
                        + (expr.isBlank() ? "targeted run" : expr) + ")"
                : changed + " changed file(s) with 0 mapped feature impacts";
        return new ImpactHint(changed, impacted, expr, features, summary);
    }

    /**
     * Executes a full supervised Conductor housekeeping sweep:
     * Blast-Radius gate check -> Confidence-Gated Auto-Heal -> Quarantine Auto-Graduation
     * with closed-loop Ticket tracking -> Quality Drift &amp; Git Impact check.
     */
    public synchronized ConductorSweepResult runConductorSweep(
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            RunHistoryStore historyStore,
            int activeFailureCount,
            LocatorPatcher locatorPatcher,
            QualitySnapshot qualitySnapshot,
            ImpactAnalysisResult impactResult) throws IOException {
        ConductorConfig cfg = loadConfig();
        BlastRadiusStatus breaker = evaluateBlastRadius(workspace, cfg.blastRadiusThresholdPercent());
        int healedFiles = 0;
        if (!breaker.tripped() && locatorPatcher != null && workspace != null) {
            AutoHealSummary healRes = runConfidenceGatedAutoHeal(workspace, locatorPatcher);
            healedFiles = healRes.filesPatched();
        }
        int graduated = 0;
        List<String> closedLoopTickets = new ArrayList<>();
        if (history != null && historyStore != null && history.scenarioStability() != null) {
            for (ScenarioStability st : history.scenarioStability()) {
                if (st.quarantined() && !st.quarantineExpired()
                        && trailingSuccessStreak(st.recentTrend()) >= cfg.graduationPassStreak()) {
                    historyStore.setQuarantined(st.scenarioName(), false, "");
                    graduated++;
                    String ticketTag = formatOwnerTicketTag(st.quarantineTicketId(), st.quarantineOwner());
                    if (st.quarantineTicketId() != null && !st.quarantineTicketId().isBlank()) {
                        closedLoopTickets.add(st.quarantineTicketId()
                                + (st.quarantineOwner() != null && !st.quarantineOwner().isBlank()
                                        ? " (" + st.quarantineOwner() + ")" : ""));
                        recordActivity("Closed-loop ready: Ticket " + st.quarantineTicketId()
                                + (st.quarantineOwner() != null && !st.quarantineOwner().isBlank()
                                        ? " (" + st.quarantineOwner() + ")" : "")
                                + " can now be closed — '" + st.scenarioName()
                                + "' graduated during Conductor Sweep.");
                    } else {
                        recordActivity("Conductor Sweep graduated '" + st.scenarioName()
                                + "'" + (ticketTag.isBlank() ? "" : " " + ticketTag)
                                + " after " + cfg.graduationPassStreak() + " clean passes.");
                    }
                }
            }
        }
        QualityDriftSnapshot drift = evaluateQualityDrift(qualitySnapshot);
        ImpactHint impact = evaluateImpactHint(impactResult);
        int driftIssues = drift.wcagCriticalCount() + drift.visualDriftCount();
        String summary = "Conductor Sweep complete: "
                + (breaker.tripped() ? "Breaker TRIPPED (auto-heal paused)" : healedFiles + " file(s) auto-healed")
                + " · " + graduated + " quarantine(s) graduated"
                + (closedLoopTickets.isEmpty() ? "" : " · tickets ready to close: "
                        + String.join(", ", closedLoopTickets))
                + " · " + driftIssues + " quality drift issue(s)"
                + " · " + impact.impactedScenariosCount() + " git-impacted scenario(s).";
        recordActivity(summary);
        return new ConductorSweepResult(
                breaker.tripped(),
                graduated,
                healedFiles,
                driftIssues,
                impact.impactedScenariosCount(),
                List.copyOf(closedLoopTickets),
                summary
        );
    }

    public ConductorBriefing evaluateBriefing(
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            RunHistoryStore historyStore,
            int activeFailureCount) {
        return evaluateBriefing(workspace, sprint, history, historyStore, activeFailureCount, null, null, null);
    }

    public ConductorBriefing evaluateBriefing(
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            RunHistoryStore historyStore,
            int activeFailureCount,
            LocatorPatcher locatorPatcher) {
        return evaluateBriefing(
                workspace, sprint, history, historyStore, activeFailureCount, locatorPatcher, null, null);
    }

    /**
     * Evaluates live workspace state, Sprint/Cycle progress, Self-Healing bulk groups,
     * Blast-Radius Circuit Breaker, Quality Gate Drift, Git-Diff Smart Impact, Latency Drift,
     * Failure Triage, and 7-day Quarantine timers (with Owner &amp; Ticket closed-loop tracking).
     */
    public synchronized ConductorBriefing evaluateBriefing(
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            RunHistoryStore historyStore,
            int activeFailureCount,
            LocatorPatcher locatorPatcher,
            QualitySnapshot qualitySnapshot,
            ImpactAnalysisResult impactResult) {
        ConductorConfig cfg = loadConfig();
        Instant now = Instant.now();

        // 0. Blast-Radius Circuit Breaker evaluation
        BlastRadiusStatus breaker = evaluateBlastRadius(workspace, cfg.blastRadiusThresholdPercent());
        QualityDriftSnapshot qualityDrift = evaluateQualityDrift(qualitySnapshot);
        ImpactHint impactHint = evaluateImpactHint(impactResult);

        // Autopilot housekeeping: confidence-gated bulk auto-heal when breaker is NOT tripped
        final int initialHealConf = cfg.autoHealConfidencePercent();
        if (MODE_AUTOPILOT.equals(cfg.mode()) && !breaker.tripped() && locatorPatcher != null
                && workspace != null && workspace.healingEvents() != null) {
            boolean hasEligible = workspace.healingEvents().stream()
                    .anyMatch(h -> h != null && !h.patched()
                            && (h.confidence() * 100.0) >= initialHealConf);
            if (hasEligible) {
                try {
                    runConfidenceGatedAutoHeal(workspace, locatorPatcher);
                } catch (IOException ignored) {
                    // Best-effort autopilot healing
                }
            }
        }

        // Co-Pilot / Autopilot housekeeping: auto-graduate quarantined tests after N clean passes
        HistoryInsights effectiveHistory = history;
        if ((MODE_COPILOT.equals(cfg.mode()) || MODE_AUTOPILOT.equals(cfg.mode()))
                && history != null && historyStore != null && history.scenarioStability() != null) {
            for (ScenarioStability st : history.scenarioStability()) {
                if (st.quarantined() && !st.quarantineExpired()
                        && trailingSuccessStreak(st.recentTrend()) >= cfg.graduationPassStreak()) {
                    effectiveHistory = historyStore.setQuarantined(st.scenarioName(), false, "");
                    if (st.quarantineTicketId() != null && !st.quarantineTicketId().isBlank()) {
                        String ownerPart = (st.quarantineOwner() != null && !st.quarantineOwner().isBlank())
                                ? " (" + st.quarantineOwner() + ")" : "";
                        recordActivity("Closed-loop ready: Ticket " + st.quarantineTicketId() + ownerPart
                                + " can now be closed — '" + st.scenarioName()
                                + "' auto-graduated after " + cfg.graduationPassStreak() + " clean passes.");
                    } else {
                        recordActivity("Co-Pilot auto-graduated '" + st.scenarioName()
                                + "' out of quarantine after " + cfg.graduationPassStreak() + " clean passes.");
                    }
                }
            }
            cfg = loadConfig();
        }

        List<ConductorAlert> alerts = new ArrayList<>();

        // 0. Blast-Radius Circuit Breaker alert (CRITICAL)
        if (breaker.tripped()) {
            String id = "blast-radius-breaker";
            alerts.add(new ConductorAlert(
                    id,
                    "CRITICAL",
                    "CIRCUIT_BREAKER",
                    "Blast-Radius Circuit Breaker Tripped (" + breaker.affectedPercent() + "% affected)",
                    breaker.affectedCount() + " of " + breaker.totalScenarios()
                            + " scenario(s) failed or drifted (>=" + breaker.thresholdPercent()
                            + "% limit). Auto-healing is paused to avoid masking an environment or auth outage.",
                    "open-tab",
                    "Inspect Failure Triage",
                    "triage",
                    isSnoozed(cfg, id, now)
            ));
        }

        // 1. Quarantine Watchdog: Expired (CRITICAL), Expiring Soon (WARNING), Ready to Graduate (ACTION)
        if (effectiveHistory != null && effectiveHistory.scenarioStability() != null) {
            for (ScenarioStability st : effectiveHistory.scenarioStability()) {
                if (!st.quarantined()) {
                    continue;
                }
                String slug = slugOf(st.scenarioName());
                String tag = formatOwnerTicketTag(st.quarantineTicketId(), st.quarantineOwner());
                String tagSuffix = tag.isBlank() ? "" : " " + tag;
                if (st.quarantineExpired()) {
                    String id = "quarantine-expired:" + slug;
                    alerts.add(new ConductorAlert(
                            id,
                            "CRITICAL",
                            "QUARANTINE",
                            "Quarantine expired" + tagSuffix + ": " + st.scenarioName(),
                            "7-day quarantine has expired — this test is now blocking releases as NO-GO. "
                                    + (tag.isBlank() ? "" : "Owner/Ticket: " + tag + ". ")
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
                            "Ready to graduate" + tagSuffix + ": " + st.scenarioName(),
                            "Passed " + streak + " consecutive run(s) cleanly! Release it back into active "
                                    + "Regression Pack protection"
                                    + (st.quarantineTicketId() != null && !st.quarantineTicketId().isBlank()
                                            ? " and close " + st.quarantineTicketId() + "." : "."),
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
                            "Quarantine expiring in " + days + "d" + tagSuffix + ": " + st.scenarioName(),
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

        List<LocatorGroup> locatorGroups = locatorPatcher == null
                ? List.of() : locatorPatcher.groupBrokenLocators(heals);
        final int activeHealConf = cfg.autoHealConfidencePercent();
        long highConfGroups = locatorGroups.stream()
                .filter(g -> !g.allPatched()
                        && (g.maxConfidence() * 100.0) >= activeHealConf)
                .count();
        if (highConfGroups > 0 && !breaker.tripped()) {
            String id = "healing-auto-eligible";
            alerts.add(new ConductorAlert(
                    id,
                    "ACTION",
                    "SELF_HEALING",
                    highConfGroups + " high-confidence locator group(s) ready for 1-click Bulk Auto-Heal",
                    "Grouped broken selectors meet your >=" + cfg.autoHealConfidencePercent()
                            + "% confidence gate. Auto-patch all occurrences across affected files in 1 click.",
                    "run-auto-heal",
                    "Auto-Heal >=" + cfg.autoHealConfidencePercent() + "% Now",
                    "",
                    isSnoozed(cfg, id, now)
            ));
        }

        // 5. Performance Latency Drift Watchdog (runs are oldest-first; index size-1 is latest)
        if (effectiveHistory != null && effectiveHistory.runs() != null
                && effectiveHistory.runs().size() >= 4) {
            List<RunHistoryEntry> recent = effectiveHistory.runs();
            int n = recent.size();
            long latestSec = recent.get(n - 1).durationSeconds();
            double baselineSec = recent.subList(Math.max(0, n - 6), n - 1).stream()
                    .mapToLong(RunHistoryEntry::durationSeconds)
                    .average().orElse(0.0);
            if (baselineSec >= 3.0 && latestSec >= baselineSec * 1.4 && (latestSec - baselineSec) >= 5.0) {
                String id = "perf-latency-drift";
                int pctSlower = (int) Math.round(((latestSec - baselineSec) * 100.0) / baselineSec);
                alerts.add(new ConductorAlert(
                        id,
                        "WARNING",
                        "PERFORMANCE",
                        "Suite latency spiked +" + pctSlower + "% (" + latestSec + "s vs "
                                + Math.round(baselineSec) + "s baseline)",
                        "Latest execution ran significantly slower than the recent 5-run baseline. "
                                + "Check Performance Observability for slow scenarios or API bottlenecks.",
                        "open-tab",
                        "Open Performance",
                        "performance",
                        isSnoozed(cfg, id, now)
                ));
            }
        }

        // 6. Quality Gate Drift Sensors (WCAG critical + Visual Baseline pixel diff)
        if (qualityDrift.wcagCriticalCount() > 0) {
            String id = "quality-wcag-drift";
            alerts.add(new ConductorAlert(
                    id,
                    "WARNING",
                    "QUALITY_GATE",
                    qualityDrift.wcagCriticalCount() + " critical WCAG accessibility violation(s) detected",
                    "Accessibility audit found critical WCAG issues. Review details and remediate in "
                            + "Insights & Quality before shipping.",
                    "open-tab",
                    "Inspect Quality Gates",
                    "insights",
                    isSnoozed(cfg, id, now)
            ));
        }
        if (qualityDrift.visualDriftCount() > 0) {
            String id = "quality-visual-drift";
            alerts.add(new ConductorAlert(
                    id,
                    "WARNING",
                    "QUALITY_GATE",
                    qualityDrift.visualDriftCount() + " page(s) show Visual Baseline pixel drift",
                    "Visual regression detected pixel differences beyond tolerance. Accept updated baselines "
                            + "or fix UI regressions in Insights & Quality.",
                    "open-tab",
                    "Review Visual Diffs",
                    "insights",
                    isSnoozed(cfg, id, now)
            ));
        }

        // 7. Git-Diff Smart Impact Hook
        if (impactHint.impactedScenariosCount() > 0 && !impactHint.recommendedTagExpression().isBlank()) {
            String id = "git-impact-slice";
            alerts.add(new ConductorAlert(
                    id,
                    "ACTION",
                    "SMART_IMPACT",
                    "Git diff impacts " + impactHint.impactedScenariosCount()
                            + " scenario(s) (" + impactHint.changedFilesCount() + " changed file(s))",
                    "Run only the impacted slice (" + impactHint.recommendedTagExpression()
                            + ") for instant PR feedback instead of the full suite.",
                    "run-impacted",
                    "Run Impacted Slice",
                    impactHint.recommendedTagExpression(),
                    isSnoozed(cfg, id, now)
            ));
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
                cfg.autoHealConfidencePercent(),
                cfg.blastRadiusThresholdPercent(),
                cfg.morningBriefEnabled(),
                cfg.morningBriefTime(),
                breaker,
                qualityDrift,
                impactHint,
                locatorGroups,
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

    /**
     * Ask-Conductor Root-Cause &amp; Hardened Step Assistant — classifies real app/API/auth/JS
     * failures into plain-English explanations, dev fixes, and resilient Gherkin/Java steps.
     */
    public RootCauseDiagnosis diagnoseFailure(
            String scenarioName,
            String errorMessage,
            List<String> networkFailures,
            List<String> consoleErrors) {
        String name = (scenarioName == null || scenarioName.isBlank()) ? "Failed Scenario" : scenarioName.trim();
        String err = errorMessage == null ? "" : errorMessage;
        String netJoined = networkFailures == null ? "" : String.join(" | ", networkFailures);
        String conJoined = consoleErrors == null ? "" : String.join(" | ", consoleErrors);
        String combined = (err + " " + netJoined + " " + conJoined).toLowerCase(Locale.ROOT);

        if (combined.contains("500") || combined.contains("502") || combined.contains("503")
                || combined.contains("internal server error")) {
            return new RootCauseDiagnosis(
                    name,
                    "BACKEND_5XX",
                    "CRITICAL",
                    "Backend service returned an HTTP 5xx server error during '" + name
                            + "'. The UI assertion failed as a downstream symptom — this is a real server defect.",
                    "Inspect server logs & stack trace for the failing endpoint ("
                            + (netJoined.isBlank() ? "API endpoint" : netJoined)
                            + "), add a regression unit test, and return a handled response.",
                    "Then the API should respond with HTTP 200 within 3000 ms",
                    "Conductor Local Root-Cause Engine"
            );
        }
        if (combined.contains("401") || combined.contains("403") || combined.contains("unauthorized")
                || combined.contains("session expired")) {
            return new RootCauseDiagnosis(
                    name,
                    "AUTH_401_403",
                    "HIGH",
                    "Authentication or session token was rejected (HTTP 401/403) during '" + name + "'.",
                    "Verify session cookie/JWT refresh logic and ensure test credentials/roles match "
                            + "the target environment.",
                    "Given the user authenticates with a valid session before checkout",
                    "Conductor Local Root-Cause Engine"
            );
        }
        if (combined.contains("typeerror") || combined.contains("referenceerror")
                || combined.contains("uncaught") || combined.contains("undefined")) {
            return new RootCauseDiagnosis(
                    name,
                    "FRONTEND_JS_CRASH",
                    "HIGH",
                    "Uncaught JavaScript runtime exception crashed client-side rendering in '" + name + "'.",
                    "Guard against null/undefined state in the frontend handler reported in browser console "
                            + "errors and add a frontend component unit test.",
                    "Then the page should render with 0 uncaught console errors",
                    "Conductor Local Root-Cause Engine"
            );
        }
        if (combined.contains("nosuchelement") || combined.contains("selector") || combined.contains("locator")) {
            return new RootCauseDiagnosis(
                    name,
                    "LOCATOR_DRIFT",
                    "MEDIUM",
                    "UI selector could not be located on the page in '" + name + "'.",
                    "Add a stable data-test attribute to the interactive element, or use Self-Healing "
                            + "inline Fix & Verify to patch the selector cleanly.",
                    "When I click \"Submit\" using locator \"[data-test='submit-btn']\"",
                    "Conductor Local Root-Cause Engine"
            );
        }
        if (combined.contains("expected") || combined.contains("total:") || combined.contains("$")) {
            return new RootCauseDiagnosis(
                    name,
                    "PRICING_ASSERTION_BUG",
                    "HIGH",
                    "Rendered business value did not match expected acceptance criteria in '" + name
                            + "' (possible pricing, calculation, or copy regression).",
                    "Verify business calculation logic on both backend API payload and UI subtotal formatter.",
                    "Then I should see \"Order Confirmed — Total: $99.00\"",
                    "Conductor Local Root-Cause Engine"
            );
        }
        return new RootCauseDiagnosis(
                name,
                "TIMING_OR_ASSERTION",
                "MEDIUM",
                "Scenario '" + name + "' failed waiting for expected UI/API state: "
                        + (err.isBlank() ? "check captured screenshot & logs." : err),
                "Inspect captured screenshot and network trace in Failure Triage; if intermittent, "
                        + "quarantine under 7-day SLA while stabilizing async waits.",
                "Then I should see the expected confirmation state within 10 seconds",
                "Conductor Local Root-Cause Engine"
        );
    }

    /**
     * Generates a printable, auditable HTML Release Quality Certificate with SHA-256 stamp.
     */
    public String buildReleaseCertificateHtml(
            ConductorBriefing briefing,
            WorkspaceSnapshot workspace,
            SprintCycleSnapshot sprint,
            HistoryInsights history,
            String appVersion) {
        String sprintLabel = (briefing == null || briefing.sprintLabel() == null)
                ? "Sprint 1 · Cycle 1" : briefing.sprintLabel();
        String modeLabel = (briefing == null || briefing.mode() == null)
                ? MODE_ADVISOR : briefing.mode();
        String generatedAt = (briefing == null || briefing.generatedAt() == null)
                ? Instant.now().toString() : briefing.generatedAt();
        String headline = (briefing == null || briefing.headline() == null)
                ? "Release quality audit complete." : briefing.headline();
        BlastRadiusStatus blast = briefing == null ? null : briefing.blastRadius();
        QualityDriftSnapshot drift = briefing == null || briefing.qualityDrift() == null
                ? new QualityDriftSnapshot(0, 0, "0 WCAG critical · 0 visual drift")
                : briefing.qualityDrift();
        int warnCount = briefing == null ? 0 : briefing.warningCount();

        TestRunSummary run = workspace == null ? null : workspace.latestRun();
        int total = run == null ? 0 : run.total();
        int passed = run == null ? 0 : run.passed();
        int failed = run == null ? 0 : run.failed() + run.broken();
        int passRate = total > 0 ? (int) Math.round((passed * 100.0) / total) : 0;
        int regTotal = (sprint == null || sprint.regressionPack() == null)
                ? 0 : sprint.regressionPack().totalScenarios();
        int expiredQ = history == null ? 0 : history.expiredQuarantineCount();
        int activeQ = history == null ? 0 : history.quarantinedCount();
        boolean breakerTripped = blast != null && blast.tripped();
        String verdict = breakerTripped || expiredQ > 0 || failed > 0
                ? "NO-GO"
                : (warnCount > 0 || activeQ > 0 || drift.wcagCriticalCount() > 0 || drift.visualDriftCount() > 0
                        ? "GO WITH CAUTION" : "GO — APPROVED");
        String verdictColor = verdict.startsWith("NO-GO") ? "#dc2626"
                : (verdict.contains("CAUTION") ? "#d97706" : "#059669");
        String payloadToHash = appVersion + "|" + sprintLabel + "|" + verdict
                + "|" + passed + "/" + total + "|reg=" + regTotal
                + "|q=" + activeQ + "/" + expiredQ + "|breaker=" + breakerTripped
                + "|wcag=" + drift.wcagCriticalCount() + "|vis=" + drift.visualDriftCount()
                + "|" + generatedAt;
        String sha = shortSha256(payloadToHash);

        return """
                <!DOCTYPE html>
                <html lang="en">
                <head>
                  <meta charset="UTF-8">
                  <title>Aegis Release Quality Certificate — %s</title>
                  <style>
                    body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
                           background:#f8fafc; color:#0f172a; margin:32px; }
                    .cert { max-width:860px; margin:0 auto; background:#fff; border:2px solid #1e293b;
                            border-radius:14px; padding:32px 36px; box-shadow:0 12px 30px rgba(15,23,42,.08); }
                    .top { display:flex; justify-content:space-between; align-items:center;
                           border-bottom:2px solid #e2e8f0; padding-bottom:16px; margin-bottom:20px; }
                    .stamp { padding:8px 18px; border-radius:999px; font-weight:800; color:#fff;
                             background:%s; font-size:14px; letter-spacing:.04em; }
                    .grid { display:grid; grid-template-columns:repeat(4,1fr); gap:12px; margin:18px 0; }
                    .kpi { background:#f1f5f9; border:1px solid #cbd5e1; border-radius:10px; padding:12px; }
                    .kpi span { display:block; font-size:11px; color:#64748b; text-transform:uppercase; }
                    .kpi strong { font-size:22px; color:#0f172a; }
                    .meta { font-size:13px; color:#475569; line-height:1.6; }
                    .sig { margin-top:24px; padding-top:14px; border-top:1px dashed #cbd5e1;
                           font-family:ui-monospace, Menlo, monospace; font-size:12px; color:#475569; }
                  </style>
                </head>
                <body>
                  <div class="cert">
                    <div class="top">
                      <div>
                        <h1 style="margin:0; font-size:24px;">Aegis QA Studio — Release Quality Certificate</h1>
                        <div class="meta">%s &bull; Engine Version v%s &bull; Conductor Mode: %s</div>
                      </div>
                      <span class="stamp">%s</span>
                    </div>
                    <div class="grid">
                      <div class="kpi"><span>Execution Pass Rate</span><strong>%d%% (%d/%d)</strong></div>
                      <div class="kpi"><span>Regression Pack</span><strong>%d tests</strong></div>
                      <div class="kpi"><span>Quarantine SLAs</span><strong>%d active / %d exp</strong></div>
                      <div class="kpi"><span>Blast-Radius Gate</span><strong>%s</strong></div>
                    </div>
                    <p class="meta"><strong>Conductor Summary:</strong> %s</p>
                    <p class="meta"><strong>Blast-Radius Status:</strong> %s</p>
                    <p class="meta"><strong>Quality Gates (WCAG &amp; Visual):</strong> %s</p>
                    <div class="sig">
                      Issued At: %s<br>
                      Integrity Digest (SHA-256): %s
                    </div>
                  </div>
                </body>
                </html>
                """.formatted(
                escHtml(sprintLabel),
                verdictColor,
                escHtml(sprintLabel),
                escHtml(appVersion),
                escHtml(modeLabel.toUpperCase(Locale.ROOT)),
                escHtml(verdict),
                passRate, passed, total,
                regTotal,
                activeQ, expiredQ,
                breakerTripped ? "TRIPPED" : "CLEAR",
                escHtml(headline),
                escHtml(blast == null ? "Healthy" : blast.summary()),
                escHtml(drift.summary()),
                escHtml(generatedAt),
                sha
        );
    }

    static String formatOwnerTicketTag(String ticketId, String owner) {
        String t = ticketId == null ? "" : ticketId.trim();
        String o = owner == null ? "" : owner.trim();
        if (!t.isBlank() && !o.isBlank()) {
            return "[" + t + " · " + o + "]";
        }
        if (!t.isBlank()) {
            return "[" + t + "]";
        }
        if (!o.isBlank()) {
            return "[" + o + "]";
        }
        return "";
    }

    private static String normalizeBriefTime(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT_MORNING_BRIEF_TIME;
        }
        String trimmed = raw.trim();
        return trimmed.matches("^([01]\\d|2[0-3]):[0-5]\\d$") ? trimmed : DEFAULT_MORNING_BRIEF_TIME;
    }

    private static String shortSha256(String input) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash).substring(0, 32);
        } catch (NoSuchAlgorithmException e) {
            return "unavailable";
        }
    }

    private static String escHtml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;")
                .replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;");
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
