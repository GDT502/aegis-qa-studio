package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.RunHistoryStore.HistoryInsights;
import automation.analyst.RunHistoryStore.ScenarioStability;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Manages 2-week Agile Sprints, Test Cycles (Cycle 1, Cycle 2, ...),
 * In-Sprint Regression (features verified in earlier cycles of the active sprint),
 * and Production Shipped Regression (features shipped from closed sprints).
 */
public final class SprintCycleStore {

    private static final int DEFAULT_SPRINT_DAYS = 14;
    private static final int MAX_HISTORY = 20;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path stateFile;

    public SprintCycleStore(Path projectRoot) {
        this.stateFile = projectRoot.toAbsolutePath().normalize()
                .resolve(".analyst-data/sprint-cycle.json");
    }

    public record ClosedSprintRecord(
            int sprintNumber,
            String sprintName,
            int cyclesCompleted,
            int shippedFeatureCount,
            String closedAt) {
    }

    public record SprintState(
            int sprintNumber,
            String sprintName,
            int cycleNumber,
            String startDate,
            String endDate,
            String updatedAt,
            List<ClosedSprintRecord> closedSprints) {

        public static SprintState defaults() {
            LocalDate today = LocalDate.now();
            return new SprintState(
                    1,
                    "Sprint 1",
                    1,
                    today.toString(),
                    today.plusDays(DEFAULT_SPRINT_DAYS).toString(),
                    Instant.now().toString(),
                    List.of()
            );
        }
    }

    public record CycleFeatureItem(
            String relativePath,
            String title,
            String capability,
            String stage,
            int scenarioCount,
            String latestStatus,
            boolean flaky,
            boolean quarantined,
            boolean quarantineExpired) {
    }

    public record CapabilityRegressionGroup(
            String capability,
            int totalScenarios,
            int inSprintCount,
            int shippedCount,
            int passedCount,
            int failedCount,
            int flakyCount,
            int quarantinedCount,
            List<CycleFeatureItem> features) {
    }

    public record RegressionPackSnapshot(
            int totalScenarios,
            int inSprintScenarios,
            int shippedScenarios,
            int passedScenarios,
            int failedScenarios,
            int flakyCount,
            int activeQuarantinedCount,
            int expiredQuarantinedCount,
            String allRegressionTag,
            String inSprintTag,
            String shippedTag,
            List<CapabilityRegressionGroup> capabilities) {
    }

    public record SprintCycleSnapshot(
            SprintState state,
            int inDevCount,
            int currentCycleCount,
            int currentCyclePassed,
            int currentCycleFailed,
            int inSprintRegressionCount,
            int selfHealingCount,
            int shippedRegressionCount,
            String currentCycleTag,
            String cyclePlusRegressionTag,
            List<CycleFeatureItem> inDevFeatures,
            List<CycleFeatureItem> currentCycleFeatures,
            List<CycleFeatureItem> inSprintRegressionFeatures,
            List<CycleFeatureItem> selfHealingFeatures,
            RegressionPackSnapshot regressionPack) {
    }

    public record CycleActionResult(
            String action,
            int movedCount,
            List<String> movedFiles,
            String message,
            SprintCycleSnapshot snapshot) {
    }

    public synchronized SprintState loadState() {
        if (!Files.isRegularFile(stateFile)) {
            return SprintState.defaults();
        }
        try {
            SprintState parsed = GSON.fromJson(
                    Files.readString(stateFile, StandardCharsets.UTF_8), SprintState.class);
            if (parsed == null || parsed.sprintNumber() <= 0) {
                return SprintState.defaults();
            }
            String name = (parsed.sprintName() == null || parsed.sprintName().isBlank())
                    ? "Sprint " + parsed.sprintNumber() : parsed.sprintName().trim();
            int cycle = Math.max(1, parsed.cycleNumber());
            LocalDate today = LocalDate.now();
            String start = (parsed.startDate() == null || parsed.startDate().isBlank())
                    ? today.toString() : parsed.startDate().trim();
            String end = (parsed.endDate() == null || parsed.endDate().isBlank())
                    ? today.plusDays(DEFAULT_SPRINT_DAYS).toString() : parsed.endDate().trim();
            List<ClosedSprintRecord> closed = parsed.closedSprints() == null
                    ? List.of() : List.copyOf(parsed.closedSprints());
            return new SprintState(parsed.sprintNumber(), name, cycle, start, end,
                    parsed.updatedAt() == null ? "" : parsed.updatedAt(), closed);
        } catch (IOException | JsonParseException ignored) {
            return SprintState.defaults();
        }
    }

    public synchronized SprintState updateState(String sprintName, Integer cycleNumber, String startDate,
            String endDate) {
        SprintState cur = loadState();
        String nextName = (sprintName == null || sprintName.isBlank()) ? cur.sprintName() : sprintName.trim();
        int nextCycle = cycleNumber == null ? cur.cycleNumber() : Math.max(1, Math.min(20, cycleNumber));
        String nextStart = (startDate == null || startDate.isBlank()) ? cur.startDate() : startDate.trim();
        String nextEnd = (endDate == null || endDate.isBlank()) ? cur.endDate() : endDate.trim();
        SprintState updated = new SprintState(
                cur.sprintNumber(), nextName, nextCycle, nextStart, nextEnd,
                Instant.now().toString(), cur.closedSprints());
        persist(updated);
        return updated;
    }

    public synchronized SprintCycleSnapshot buildSnapshot(
            WorkspaceScanner scanner,
            TestRunSummary latestRun,
            HistoryInsights history) {
        SprintState st = loadState();
        List<FeatureSummary> features = scanner == null ? List.of() : scanner.scanFeatures();

        Map<String, OutcomeSummary> outcomeByNorm = new LinkedHashMap<>();
        if (latestRun != null && latestRun.outcomes() != null) {
            for (OutcomeSummary o : latestRun.outcomes()) {
                if (o != null && o.name() != null) {
                    outcomeByNorm.put(UnifiedHtmlReportGenerator.normalizeName(o.name()), o);
                }
            }
        }
        Map<String, ScenarioStability> stabilityByNorm = new LinkedHashMap<>();
        if (history != null && history.scenarioStability() != null) {
            for (ScenarioStability s : history.scenarioStability()) {
                if (s != null && s.scenarioName() != null) {
                    stabilityByNorm.put(UnifiedHtmlReportGenerator.normalizeName(s.scenarioName()), s);
                }
            }
        }

        List<CycleFeatureItem> inDev = new ArrayList<>();
        List<CycleFeatureItem> currentCycle = new ArrayList<>();
        List<CycleFeatureItem> inSprintReg = new ArrayList<>();
        List<CycleFeatureItem> selfHealing = new ArrayList<>();
        List<CycleFeatureItem> shippedReg = new ArrayList<>();

        int inDevCount = 0;
        int currentCycleCount = 0;
        int currentCyclePassed = 0;
        int currentCycleFailed = 0;
        int inSprintCount = 0;
        int selfHealingCount = 0;
        int shippedCount = 0;

        for (FeatureSummary f : features) {
            String stage = WorkspaceScanner.classifyFeatureStage(f.tags());
            int scCount = Math.max(1, f.scenarios() == null ? 1 : f.scenarios().size());
            String status = "UNRUN";
            boolean anyPass = false;
            boolean anyFail = false;
            boolean flaky = false;
            boolean quarantined = false;
            boolean qExpired = false;

            if (f.scenarios() != null) {
                for (String sc : f.scenarios()) {
                    String norm = UnifiedHtmlReportGenerator.normalizeName(sc);
                    OutcomeSummary match = findOutcome(outcomeByNorm, norm);
                    if (match != null && match.result() != null) {
                        if ("SUCCESS".equalsIgnoreCase(match.result())) {
                            anyPass = true;
                        } else if ("FAILURE".equalsIgnoreCase(match.result())
                                || "ERROR".equalsIgnoreCase(match.result())
                                || "BROKEN".equalsIgnoreCase(match.result())) {
                            anyFail = true;
                        }
                    }
                    ScenarioStability stab = findStability(stabilityByNorm, norm);
                    if (stab != null) {
                        if ("FLAKY".equalsIgnoreCase(stab.classification())) {
                            flaky = true;
                        }
                        if (stab.quarantined()) {
                            quarantined = true;
                            if (stab.quarantineExpired()) {
                                qExpired = true;
                            }
                        }
                    }
                }
            }
            if (anyFail) {
                status = "FAILED";
            } else if (anyPass) {
                status = "PASSED";
            }

            CycleFeatureItem item = new CycleFeatureItem(
                    f.relativePath(),
                    f.featureTitle(),
                    f.capability() == null || f.capability().isBlank() ? "general" : f.capability(),
                    stage,
                    scCount,
                    status,
                    flaky,
                    quarantined,
                    qExpired
            );

            switch (stage) {
                case "in_dev" -> {
                    inDev.add(item);
                    inDevCount += scCount;
                }
                case "ready_in_qa" -> {
                    currentCycle.add(item);
                    currentCycleCount += scCount;
                    if ("PASSED".equals(status)) {
                        currentCyclePassed += scCount;
                    } else if ("FAILED".equals(status)) {
                        currentCycleFailed += scCount;
                    }
                }
                case "in_sprint_regression" -> {
                    inSprintReg.add(item);
                    inSprintCount += scCount;
                }
                case "self_healing" -> {
                    selfHealing.add(item);
                    selfHealingCount += scCount;
                }
                default -> {
                    shippedReg.add(item);
                    shippedCount += scCount;
                }
            }
        }

        // Build Regression Pack grouped by capability (combining In-Sprint + Production Shipped Regression)
        Map<String, List<CycleFeatureItem>> byCap = new LinkedHashMap<>();
        for (CycleFeatureItem item : inSprintReg) {
            byCap.computeIfAbsent(item.capability(), k -> new ArrayList<>()).add(item);
        }
        for (CycleFeatureItem item : shippedReg) {
            byCap.computeIfAbsent(item.capability(), k -> new ArrayList<>()).add(item);
        }

        List<CapabilityRegressionGroup> capGroups = new ArrayList<>();
        int regPassed = 0;
        int regFailed = 0;
        int regFlaky = 0;
        int regActiveQ = 0;
        int regExpiredQ = 0;

        for (Map.Entry<String, List<CycleFeatureItem>> entry : byCap.entrySet()) {
            int capTotal = 0;
            int capInSprint = 0;
            int capShipped = 0;
            int capPass = 0;
            int capFail = 0;
            int capFlaky = 0;
            int capQ = 0;
            for (CycleFeatureItem item : entry.getValue()) {
                capTotal += item.scenarioCount();
                if ("in_sprint_regression".equals(item.stage())) {
                    capInSprint += item.scenarioCount();
                } else {
                    capShipped += item.scenarioCount();
                }
                if ("PASSED".equals(item.latestStatus())) {
                    capPass += item.scenarioCount();
                    regPassed += item.scenarioCount();
                } else if ("FAILED".equals(item.latestStatus())) {
                    capFail += item.scenarioCount();
                    regFailed += item.scenarioCount();
                }
                if (item.flaky()) {
                    capFlaky++;
                    regFlaky++;
                }
                if (item.quarantined()) {
                    capQ++;
                    if (item.quarantineExpired()) {
                        regExpiredQ++;
                    } else {
                        regActiveQ++;
                    }
                }
            }
            capGroups.add(new CapabilityRegressionGroup(
                    entry.getKey(), capTotal, capInSprint, capShipped,
                    capPass, capFail, capFlaky, capQ, List.copyOf(entry.getValue())));
        }

        RegressionPackSnapshot regPack = new RegressionPackSnapshot(
                inSprintCount + shippedCount,
                inSprintCount,
                shippedCount,
                regPassed,
                regFailed,
                regFlaky,
                regActiveQ,
                regExpiredQ,
                "@stage:In_Sprint_Regression or @stage:Shipped_Regression",
                "@stage:In_Sprint_Regression",
                "@stage:Shipped_Regression",
                capGroups
        );

        String currentCycleTag = "@stage:Ready_in_QA and not @self_healing and not @self-healing";
        String cyclePlusRegTag = "(@stage:Ready_in_QA or @stage:In_Sprint_Regression or @stage:Shipped_Regression) "
                + "and not @self_healing and not @self-healing";

        return new SprintCycleSnapshot(
                st,
                inDevCount,
                currentCycleCount,
                currentCyclePassed,
                currentCycleFailed,
                inSprintCount,
                selfHealingCount,
                shippedCount,
                currentCycleTag,
                cyclePlusRegTag,
                List.copyOf(inDev),
                List.copyOf(currentCycle),
                List.copyOf(inSprintReg),
                List.copyOf(selfHealing),
                regPack
        );
    }

    /**
     * Advances from Cycle N to Cycle N+1:
     * 1. Promotes all passing Current Cycle (ready_in_qa) features into In-Sprint Regression
     *    so they are protected as regression during Cycle N+1.
     * 2. Optionally pulls In Dev features into Current Cycle (ready_in_qa) when devs hand them off.
     */
    public synchronized CycleActionResult startNextCycle(
            WorkspaceScanner scanner,
            TestRunSummary latestRun,
            HistoryInsights history,
            boolean pullInDevToCycle) throws IOException {
        SprintState cur = loadState();
        List<String> moved = new ArrayList<>();

        WorkspaceScanner.StagePromotionResult promo = scanner.promotePassedToTargetStage(
                latestRun, "ready_in_qa", "", "in_sprint_regression");
        moved.addAll(promo.promotedFiles());

        int pulled = 0;
        if (pullInDevToCycle) {
            WorkspaceScanner.StagePromotionResult pullRes = scanner.promoteAllInStage("in_dev", "ready_in_qa");
            pulled = pullRes.promotedCount();
            moved.addAll(pullRes.promotedFiles());
        }

        int nextCycle = cur.cycleNumber() + 1;
        SprintState next = new SprintState(
                cur.sprintNumber(),
                cur.sprintName(),
                nextCycle,
                cur.startDate(),
                cur.endDate(),
                Instant.now().toString(),
                cur.closedSprints()
        );
        persist(next);

        StringBuilder msg = new StringBuilder();
        msg.append("Started ").append(next.sprintName()).append(" · Cycle ").append(nextCycle).append("! ");
        msg.append(promo.promotedCount()).append(" passing Cycle ").append(cur.cycleNumber())
                .append(" feature(s) moved to In-Sprint Regression");
        if (pulled > 0) {
            msg.append(" and ").append(pulled).append(" In-Dev feature(s) pulled into Cycle ").append(nextCycle);
        }
        msg.append(".");
        return new CycleActionResult(
                "next-cycle", moved.size(), List.copyOf(moved), msg.toString(),
                buildSnapshot(scanner, latestRun, history));
    }

    /**
     * Closes the 2-week Sprint & Ships to Production:
     * 1. Promotes all In-Sprint Regression features + any passing Current Cycle features into Shipped Regression.
     * 2. Archives the closed sprint record, increments Sprint N -> N+1, resets Cycle -> 1 with a fresh 14-day window.
     */
    public synchronized CycleActionResult closeSprintAndShip(
            WorkspaceScanner scanner,
            TestRunSummary latestRun,
            HistoryInsights history) throws IOException {
        SprintState cur = loadState();
        List<String> shipped = new ArrayList<>();

        WorkspaceScanner.StagePromotionResult fromInSprint =
                scanner.promoteAllInStage("in_sprint_regression", "shipped");
        shipped.addAll(fromInSprint.promotedFiles());

        WorkspaceScanner.StagePromotionResult fromCycle =
                scanner.promotePassedToTargetStage(latestRun, "ready_in_qa", "", "shipped");
        shipped.addAll(fromCycle.promotedFiles());

        List<ClosedSprintRecord> archive = new ArrayList<>(cur.closedSprints());
        archive.add(0, new ClosedSprintRecord(
                cur.sprintNumber(),
                cur.sprintName(),
                cur.cycleNumber(),
                shipped.size(),
                Instant.now().toString()
        ));
        if (archive.size() > MAX_HISTORY) {
            archive = new ArrayList<>(archive.subList(0, MAX_HISTORY));
        }

        int nextSprintNum = cur.sprintNumber() + 1;
        LocalDate today = LocalDate.now();
        SprintState next = new SprintState(
                nextSprintNum,
                "Sprint " + nextSprintNum,
                1,
                today.toString(),
                today.plusDays(DEFAULT_SPRINT_DAYS).toString(),
                Instant.now().toString(),
                List.copyOf(archive)
        );
        persist(next);

        String msg = "Closed " + cur.sprintName() + " & shipped " + shipped.size()
                + " feature(s) to Production Shipped Regression! Now on " + next.sprintName() + " · Cycle 1.";
        return new CycleActionResult(
                "close-sprint", shipped.size(), List.copyOf(shipped), msg,
                buildSnapshot(scanner, latestRun, history));
    }

    private static OutcomeSummary findOutcome(Map<String, OutcomeSummary> map, String norm) {
        OutcomeSummary exact = map.get(norm);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, OutcomeSummary> e : map.entrySet()) {
            if (UnifiedHtmlReportGenerator.namesMatch(norm, e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private static ScenarioStability findStability(Map<String, ScenarioStability> map, String norm) {
        ScenarioStability exact = map.get(norm);
        if (exact != null) {
            return exact;
        }
        for (Map.Entry<String, ScenarioStability> e : map.entrySet()) {
            if (UnifiedHtmlReportGenerator.namesMatch(norm, e.getKey())) {
                return e.getValue();
            }
        }
        return null;
    }

    private void persist(SprintState state) {
        try {
            if (stateFile.getParent() != null) {
                Files.createDirectories(stateFile.getParent());
            }
            Path tmp = stateFile.resolveSibling(stateFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(state) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, stateFile, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }
}
