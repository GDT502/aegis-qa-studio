package automation.analyst;

import automation.analyst.AnalystModels.FeatureSummary;
import automation.analyst.AnalystModels.HealingRecord;
import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.AnalystModels.StageSummary;
import automation.analyst.AnalystModels.StepPattern;
import automation.analyst.AnalystModels.WorkspaceSnapshot;
import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class WorkspaceScanner {

    private static final Gson GSON = new Gson();
    private static final Pattern STEP_ANNOTATION =
            Pattern.compile("@(Given|When|Then)\\(\"([^\"]+)\"\\)");
    private static final Pattern TAG_PATTERN = Pattern.compile("@[A-Za-z0-9_:-]+");
    private static final Pattern SAFE_SEGMENT = Pattern.compile("^[a-z0-9][a-z0-9_-]*$");
    private static final Pattern SAFE_STEP_CLASS = Pattern.compile("^[A-Z][A-Za-z0-9]{2,60}Steps$");
    private static final Set<String> PROTECTED_STEP_CLASSES = Set.of(
            "AuthenticationSteps",
            "ShoppingSteps",
            "UniversalWebSteps",
            "UniversalApiSteps",
            "UniversalShopSteps",
            "ParameterDefinitions",
            "ViewportHooks",
            "SelfHealingSteps"
    );

    private final Path projectRoot;

    public WorkspaceScanner(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public WorkspaceSnapshot scan(boolean geminiConfigured, String geminiModel) {
        List<FeatureSummary> features = scanFeatures();
        List<StepPattern> steps = scanStepDefinitions();
        Set<String> tags = new LinkedHashSet<>();
        for (FeatureSummary feature : features) {
            tags.addAll(feature.tags());
        }
        TestRunSummary latestRun = scanTestOutcomes();
        List<StageSummary> sprintStages = buildSprintStageBreakdown(features, latestRun);
        List<HealingRecord> healingEvents = readHealingEvents();
        return new WorkspaceSnapshot(
                geminiConfigured,
                geminiModel,
                features,
                steps,
                List.copyOf(tags),
                sprintStages,
                latestRun,
                healingEvents
        );
    }

    public List<StageSummary> scanSprintStages() {
        return buildSprintStageBreakdown(
                scanFeatures(),
                new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of())
        );
    }

    public record WorkBatch(
            String id,
            String label,
            List<String> featureTargets,
            int scenarioCount) {
    }

    public List<WorkBatch> buildExecutionQueue(String rawTags, boolean includePending) {
        List<FeatureSummary> features = scanFeatures();
        List<WorkBatch> batches = new ArrayList<>();
        int batchSeq = 1;

        for (FeatureSummary feature : features) {
            List<ScenarioEntry> matching = new ArrayList<>();
            for (ScenarioEntry entry : parseScenarioEntries(feature.content())) {
                if (matchesTagSelection(entry.tags(), rawTags, includePending)) {
                    matching.add(entry);
                }
            }
            if (matching.isEmpty()) {
                continue;
            }

            String fullPath = "src/test/resources/features/" + feature.relativePath();
            List<String> currentTargets = new ArrayList<>();
            int currentCount = 0;
            String firstLabel = "";

            for (ScenarioEntry entry : matching) {
                if (currentCount > 0 && currentCount + entry.weight() > 2) {
                    batches.add(new WorkBatch(
                            "B" + batchSeq++,
                            feature.featureTitle() + " — " + firstLabel,
                            List.copyOf(currentTargets),
                            currentCount
                    ));
                    currentTargets.clear();
                    currentCount = 0;
                    firstLabel = "";
                }
                if (firstLabel.isBlank()) {
                    firstLabel = entry.title();
                }
                currentTargets.add(fullPath + ":" + entry.lineNumber());
                currentCount += entry.weight();
            }

            if (!currentTargets.isEmpty()) {
                batches.add(new WorkBatch(
                        "B" + batchSeq++,
                        feature.featureTitle() + " — " + firstLabel,
                        List.copyOf(currentTargets),
                        currentCount
                ));
            }
        }
        return batches;
    }

    public List<String> findShippedScenarioTargets(List<String> failedScenarioNames) {
        if (failedScenarioNames == null || failedScenarioNames.isEmpty()) {
            return List.of();
        }
        List<String> targets = new ArrayList<>();
        for (FeatureSummary feature : scanFeatures()) {
            String fullPath = "src/test/resources/features/" + feature.relativePath();
            for (ScenarioEntry entry : parseScenarioEntries(feature.content())) {
                if (!"shipped".equals(classifyTagsToStage(entry.tags()))) {
                    continue;
                }
                String entryNorm = UnifiedHtmlReportGenerator.normalizeName(entry.title());
                boolean matched = failedScenarioNames.stream()
                        .anyMatch(n -> UnifiedHtmlReportGenerator.namesMatch(
                                entryNorm, UnifiedHtmlReportGenerator.normalizeName(n)));
                if (matched) {
                    targets.add(fullPath + ":" + entry.lineNumber());
                }
            }
        }
        return List.copyOf(targets);
    }

    public int estimateExecutableScenarios(String rawTags, boolean includePending) {
        int total = 0;
        for (WorkBatch batch : buildExecutionQueue(rawTags, includePending)) {
            total += batch.scenarioCount();
        }
        return Math.max(1, total);
    }

    private static boolean matchesTagSelection(List<String> scenarioTags, String rawTags, boolean includePending) {
        String filter = rawTags == null ? "" : rawTags.trim().toLowerCase(Locale.ROOT);
        boolean isPending = scenarioTags.stream()
                .anyMatch(t -> "@pending".equalsIgnoreCase(t) || "@wip".equalsIgnoreCase(t));
        if (isPending && !includePending && !filter.contains("@pending") && !filter.contains("@wip")) {
            return false;
        }
        if (filter.isBlank()) {
            return true;
        }
        Set<String> tagSet = new LinkedHashSet<>();
        for (String tag : scenarioTags) {
            tagSet.add(tag.toLowerCase(Locale.ROOT));
        }
        String coreFilter = filter;
        int closeParen = filter.lastIndexOf(')');
        if (filter.startsWith("(") && closeParen > 0 && closeParen < filter.length() - 1) {
            String suffix = filter.substring(closeParen + 1).trim();
            if (suffix.startsWith("and ")) {
                String[] trailingTerms = suffix.substring(4).trim().split("\\s+and\\s+");
                for (String rawTerm : trailingTerms) {
                    String term = rawTerm.trim();
                    if (term.startsWith("not ") && tagSet.contains(term.substring(4).trim())) {
                        return false;
                    } else if (term.startsWith("@") && !tagSet.contains(term)) {
                        return false;
                    }
                }
                coreFilter = filter.substring(1, closeParen).trim();
            }
        }
        String[] orClauses = coreFilter.split("\\s+or\\s+");
        for (String orClause : orClauses) {
            boolean andMatched = true;
            String[] andTerms = orClause.replace("(", " ").replace(")", " ").trim().split("\\s+and\\s+");
            for (String rawTerm : andTerms) {
                String term = rawTerm.trim();
                if (term.isEmpty()) {
                    continue;
                }
                if (term.startsWith("not ")) {
                    String negated = term.substring(4).trim();
                    if (tagSet.contains(negated)) {
                        andMatched = false;
                        break;
                    }
                } else if (term.startsWith("@") && !tagSet.contains(term)) {
                    andMatched = false;
                    break;
                }
            }
            if (andMatched) {
                return true;
            }
        }
        return false;
    }

    private List<StageSummary> buildSprintStageBreakdown(
            List<FeatureSummary> features,
            TestRunSummary latestRun) {
        int inDevTotal = 0;
        int readyTotal = 0;
        int inSprintTotal = 0;
        int shippedTotal = 0;
        int healingTotal = 0;
        Set<String> inDevFeatures = new LinkedHashSet<>();
        Set<String> readyFeatures = new LinkedHashSet<>();
        Set<String> inSprintFeatures = new LinkedHashSet<>();
        Set<String> shippedFeatures = new LinkedHashSet<>();
        Set<String> healingFeatures = new LinkedHashSet<>();

        for (FeatureSummary feature : features) {
            for (ScenarioEntry entry : parseScenarioEntries(feature.content())) {
                String stage = classifyTagsToStage(entry.tags());
                switch (stage) {
                    case "in_dev" -> {
                        inDevTotal += entry.weight();
                        inDevFeatures.add(feature.featureTitle());
                    }
                    case "ready_in_qa" -> {
                        readyTotal += entry.weight();
                        readyFeatures.add(feature.featureTitle());
                    }
                    case "in_sprint_regression" -> {
                        inSprintTotal += entry.weight();
                        inSprintFeatures.add(feature.featureTitle());
                    }
                    case "self_healing" -> {
                        healingTotal += entry.weight();
                        healingFeatures.add(feature.featureTitle());
                    }
                    default -> {
                        shippedTotal += entry.weight();
                        shippedFeatures.add(feature.featureTitle());
                    }
                }
            }
        }

        int[] inDevCounts = countOutcomesForStage(latestRun, "in_dev");
        int[] readyCounts = countOutcomesForStage(latestRun, "ready_in_qa");
        int[] inSprintCounts = countOutcomesForStage(latestRun, "in_sprint_regression");
        int[] shippedCounts = countOutcomesForStage(latestRun, "shipped");
        int[] healingCounts = countOutcomesForStage(latestRun, "self_healing");

        PromotionReadiness readyPromo = evaluatePromotionReadiness(features, latestRun, "ready_in_qa");
        PromotionReadiness healingPromo = evaluatePromotionReadiness(features, latestRun, "self_healing");

        return List.of(
                new StageSummary(
                        "in_dev",
                        "Stage 1: In Dev / Backlog",
                        "@stage:In_Dev_Backlog",
                        "Upcoming stories waiting on development (@pending). Excluded from default green CI.",
                        inDevTotal,
                        inDevCounts[0],
                        inDevCounts[1],
                        inDevCounts[2],
                        List.copyOf(inDevFeatures),
                        0,
                        false
                ),
                new StageSummary(
                        "ready_in_qa",
                        "Stage 2: Current Cycle (QA)",
                        "@stage:Ready_in_QA and not @self_healing and not @self-healing",
                        "Current sprint cycle stories ready for QA verification.",
                        readyTotal,
                        readyCounts[0],
                        readyCounts[1],
                        readyCounts[2],
                        List.copyOf(readyFeatures),
                        readyPromo.promotableFiles().size(),
                        readyPromo.rerunRequired()
                ),
                new StageSummary(
                        "in_sprint_regression",
                        "In-Sprint Regression",
                        "@stage:In_Sprint_Regression",
                        "Features verified green in earlier cycles of this sprint — protected until Close Sprint.",
                        inSprintTotal,
                        inSprintCounts[0],
                        inSprintCounts[1],
                        inSprintCounts[2],
                        List.copyOf(inSprintFeatures),
                        inSprintFeatures.size(),
                        false
                ),
                new StageSummary(
                        "self_healing",
                        "Stage 3: Self-Healing",
                        "(@self_healing or @self-healing or @stage:Self_Healing_Demo) "
                                + "and not @stage:Shipped_Regression and not @stage:In_Sprint_Regression",
                        "Drifted UI selectors caught in the safety net — fix & verify inline before graduating.",
                        healingTotal,
                        healingCounts[0],
                        healingCounts[1],
                        healingCounts[2],
                        List.copyOf(healingFeatures),
                        healingPromo.promotableFiles().size(),
                        healingPromo.rerunRequired()
                ),
                new StageSummary(
                        "shipped",
                        "Stage 4: Shipped Regression",
                        "@stage:Shipped_Regression",
                        "Production regression suite from closed sprints — protected on every release.",
                        shippedTotal,
                        shippedCounts[0],
                        shippedCounts[1],
                        shippedCounts[2],
                        List.copyOf(shippedFeatures),
                        0,
                        false
                )
        );
    }

    private static int[] countOutcomesForStage(TestRunSummary run, String stageKey) {
        int passed = 0;
        int failed = 0;
        int pending = 0;
        for (OutcomeSummary outcome : run.outcomes()) {
            if (stageKey.equals(classifyTagsToStage(outcome.tags()))) {
                int weight = Math.max(1, outcome.exampleCount());
                switch (outcome.result()) {
                    case "SUCCESS" -> passed += weight;
                    case "FAILURE", "ERROR", "COMPROMISED" -> failed += weight;
                    default -> pending += weight;
                }
            }
        }
        return new int[]{passed, failed, pending};
    }

    public record StagePromotionResult(
            int promotedCount,
            String targetStage,
            List<String> promotedFiles,
            String message) {
    }

    public synchronized StagePromotionResult updateFeatureStage(
            String rawRelativePath, String rawTargetStage) throws IOException {
        String targetStage = normalizeStageKey(rawTargetStage);
        String cleaned = rawRelativePath == null ? "" : rawRelativePath.trim().replace('\\', '/');
        if (cleaned.startsWith("src/test/resources/features/")) {
            cleaned = cleaned.substring("src/test/resources/features/".length());
        } else if (cleaned.startsWith("features/")) {
            cleaned = cleaned.substring("features/".length());
        }
        if (cleaned.isBlank() || cleaned.contains("..") || cleaned.startsWith("/")
                || !cleaned.toLowerCase(Locale.ROOT).endsWith(".feature")) {
            throw new IllegalArgumentException("Invalid feature path.");
        }
        Path featuresRoot = projectRoot.resolve("src/test/resources/features").toAbsolutePath().normalize();
        Path file = featuresRoot.resolve(cleaned).normalize();
        if (!file.startsWith(featuresRoot) || !Files.isRegularFile(file)) {
            throw new IllegalArgumentException("Feature file not found: " + cleaned);
        }
        if (!file.toRealPath().startsWith(featuresRoot.toRealPath())) {
            throw new IllegalArgumentException("Feature path escapes workspace sandbox: " + cleaned);
        }
        String updated = rewriteFeatureStageTags(Files.readString(file, StandardCharsets.UTF_8), targetStage);
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, updated, StandardCharsets.UTF_8);
        Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        String rel = projectRoot.relativize(file).toString().replace('\\', '/');
        return new StagePromotionResult(
                1,
                targetStage,
                List.of(rel),
                "Moved " + file.getFileName() + " -> " + stageDisplayName(targetStage)
        );
    }

    private record PromotionReadiness(List<String> promotableFiles, boolean rerunRequired) {
    }

    private PromotionReadiness evaluatePromotionReadiness(
            List<FeatureSummary> features,
            TestRunSummary latestRun,
            String sourceFilter) {
        List<OutcomeSummary> outcomes = latestRun == null || latestRun.outcomes() == null
                ? List.of() : latestRun.outcomes();
        java.time.Instant lastRunAt = parseRunTimestamp(latestRun);
        List<HealingRecord> healingEvents = readHealingEvents();
        List<String> promotable = new ArrayList<>();
        boolean rerunRequired = false;

        for (FeatureSummary feature : features) {
            List<ScenarioEntry> entries = parseScenarioEntries(feature.content());
            if (entries.isEmpty()) {
                continue;
            }
            boolean eligibleStage = entries.stream().allMatch(e -> {
                String st = classifyTagsToStage(e.tags());
                if (!sourceFilter.isEmpty()) {
                    return sourceFilter.equals(st);
                }
                return "ready_in_qa".equals(st) || "self_healing".equals(st);
            });
            if (!eligibleStage) {
                continue;
            }
            boolean isHealingStage = entries.stream()
                    .anyMatch(e -> "self_healing".equals(classifyTagsToStage(e.tags())));
            int passedCount = 0;
            int failedCount = 0;
            for (ScenarioEntry entry : entries) {
                String entryNorm = UnifiedHtmlReportGenerator.normalizeName(entry.title());
                for (OutcomeSummary o : outcomes) {
                    if (o == null || o.name() == null) {
                        continue;
                    }
                    String oNorm = UnifiedHtmlReportGenerator.normalizeName(o.name());
                    if (UnifiedHtmlReportGenerator.namesMatch(entryNorm, oNorm)) {
                        if ("SUCCESS".equalsIgnoreCase(o.result())) {
                            passedCount++;
                        } else if ("FAILURE".equalsIgnoreCase(o.result())
                                || "ERROR".equalsIgnoreCase(o.result())) {
                            failedCount++;
                        }
                    }
                }
            }
            boolean blockedByHealing = isHealingStage
                    && featureHasUnresolvedOrUnverifiedHealing(feature, healingEvents, lastRunAt);
            if (passedCount > 0 && failedCount == 0) {
                boolean modifiedAfterRun = isFeatureModifiedAfterRun(feature.relativePath(), lastRunAt);
                if (modifiedAfterRun || blockedByHealing) {
                    rerunRequired = true;
                } else {
                    promotable.add(feature.relativePath());
                }
            } else if (blockedByHealing) {
                rerunRequired = true;
            }
        }
        return new PromotionReadiness(List.copyOf(promotable), rerunRequired);
    }

    private java.time.Instant parseRunTimestamp(TestRunSummary latestRun) {
        if (latestRun != null && latestRun.executedAt() != null && !latestRun.executedAt().isBlank()) {
            try {
                return java.time.Instant.parse(latestRun.executedAt().trim());
            } catch (Exception ignored) {
                // Fall back to report file mtime
            }
        }
        Path poly = projectRoot.resolve(UnifiedHtmlReportGenerator.POLYGLOT_SUMMARY_JSON);
        if (Files.isRegularFile(poly)) {
            try {
                return Files.getLastModifiedTime(poly).toInstant();
            } catch (IOException ignored) {
                return null;
            }
        }
        return null;
    }

    private boolean isFeatureModifiedAfterRun(String relativePath, java.time.Instant lastRunAt) {
        if (lastRunAt == null || relativePath == null || relativePath.isBlank()) {
            return false;
        }
        Path featuresDir = projectRoot.resolve("src/test/resources/features").normalize();
        Path file = featuresDir.resolve(relativePath).normalize();
        if (!file.startsWith(featuresDir) || !Files.isRegularFile(file)) {
            return false;
        }
        try {
            return Files.getLastModifiedTime(file).toInstant().isAfter(lastRunAt.plusSeconds(1));
        } catch (IOException ignored) {
            return false;
        }
    }

    private boolean featureHasUnresolvedOrUnverifiedHealing(
            FeatureSummary feature,
            List<HealingRecord> healingEvents,
            java.time.Instant lastRunAt) {
        if (feature == null || healingEvents == null || healingEvents.isEmpty()) {
            return false;
        }
        String content = feature.content() == null ? "" : feature.content();
        String relNorm = feature.relativePath() == null ? "" : feature.relativePath().replace('\\', '/');

        for (HealingRecord rec : healingEvents) {
            if (rec == null || !healingRecordAppliesToFeature(rec, relNorm, content)) {
                continue;
            }
            // Unpatched runtime heal for THIS feature -> MUST apply fix and re-run cleanly first!
            if (!rec.patched()) {
                return true;
            }
            if (lastRunAt == null) {
                continue;
            }
            if (rec.patchedFile() != null && !rec.patchedFile().isBlank()) {
                Path patchedPath = projectRoot.resolve(rec.patchedFile()).normalize();
                if (patchedPath.startsWith(projectRoot) && Files.isRegularFile(patchedPath)) {
                    try {
                        if (Files.getLastModifiedTime(patchedPath).toInstant()
                                .isAfter(lastRunAt.plusSeconds(1))) {
                            return true;
                        }
                    } catch (IOException ignored) {
                        // Ignore unreadable file
                    }
                }
            }
            if (rec.timestamp() != null && !rec.timestamp().isBlank()) {
                try {
                    if (java.time.Instant.parse(rec.timestamp().trim()).isAfter(lastRunAt.plusSeconds(1))) {
                        return true;
                    }
                } catch (Exception ignored) {
                    // Ignore non-ISO timestamp
                }
            }
        }
        return false;
    }

    private static boolean healingRecordAppliesToFeature(
            HealingRecord rec,
            String featureRelPath,
            String featureContent) {
        String patchedFile = rec.patchedFile() == null ? "" : rec.patchedFile().replace('\\', '/');
        if (!patchedFile.isBlank()) {
            if (patchedFile.equalsIgnoreCase(featureRelPath)
                    || patchedFile.endsWith("/" + featureRelPath)) {
                return true;
            }
            // If patched directly in a shared Java page object / step file, treat as applicable
            if (patchedFile.endsWith(".java")) {
                return true;
            }
        }
        String rawSelector = stripLocatorPrefix(rec.failedLocator());
        if (!rawSelector.isBlank()) {
            if (featureContent.contains(rawSelector)
                    || featureContent.contains(rawSelector.replace("'", "\""))
                    || featureContent.contains(rawSelector.replace("\"", "'"))
                    || featureContent.contains(rawSelector.replace("\"", "\\\""))) {
                return true;
            }
        }
        String target = rec.targetName() == null ? "" : rec.targetName().trim();
        if (!target.isBlank()
                && featureContent.contains("\"" + target + "\"")
                && featureContent.toLowerCase(Locale.ROOT).contains("using locator")) {
            return true;
        }
        return false;
    }

    private static String stripLocatorPrefix(String rawLocator) {
        if (rawLocator == null) {
            return "";
        }
        String clean = rawLocator.trim();
        int idx = clean.indexOf(':');
        if (clean.startsWith("By.") && idx > 0 && idx + 1 < clean.length()) {
            return clean.substring(idx + 1).trim();
        }
        return clean;
    }

    public StagePromotionResult promotePassedQaToShipped(TestRunSummary latestRun) throws IOException {
        return promotePassedToShipped(latestRun, "", "");
    }

    public StagePromotionResult promotePassedToShipped(TestRunSummary latestRun, String rawSourceStage)
            throws IOException {
        return promotePassedToShipped(latestRun, rawSourceStage, "");
    }

    public StagePromotionResult promotePassedToShipped(
            TestRunSummary latestRun,
            String rawSourceStage,
            String onlyFeaturePath) throws IOException {
        return promotePassedToTargetStage(latestRun, rawSourceStage, onlyFeaturePath, "shipped");
    }

    public StagePromotionResult promotePassedToTargetStage(
            TestRunSummary latestRun,
            String rawSourceStage,
            String onlyFeaturePath,
            String rawTargetStage) throws IOException {
        String sourceFilter = (rawSourceStage == null || rawSourceStage.isBlank())
                ? "" : normalizeStageKey(rawSourceStage);
        String targetStage = (rawTargetStage == null || rawTargetStage.isBlank())
                ? "shipped" : normalizeStageKey(rawTargetStage);
        String targetFilter = normalizeOptionalFeaturePath(onlyFeaturePath);
        List<FeatureSummary> features = scanFeatures();
        PromotionReadiness readiness = evaluatePromotionReadiness(features, latestRun, sourceFilter);
        List<String> promoted = new ArrayList<>();
        for (String relPath : readiness.promotableFiles()) {
            if (!targetFilter.isEmpty()) {
                String normRel = relPath.replace('\\', '/');
                if (!normRel.equalsIgnoreCase(targetFilter)
                        && !targetFilter.endsWith("/" + normRel)) {
                    continue;
                }
            }
            updateFeatureStage(relPath, targetStage);
            promoted.add(relPath);
        }
        String label = "self_healing".equals(sourceFilter) ? "Self-Healing" : "QA / Self-Healing";
        String targetLabel = stageDisplayName(targetStage);
        String msg;
        if (!promoted.isEmpty()) {
            msg = "Promoted " + promoted.size() + " passing " + label + " feature(s) to " + targetLabel + "!";
        } else if (readiness.rerunRequired()) {
            boolean hasUnpatched = readHealingEvents().stream().anyMatch(r -> !r.patched());
            msg = hasUnpatched
                    ? "Unpatched self-healing locator(s) remain — apply fix(es) in Self-Healing "
                            + "and verify cleanly before promoting to " + targetLabel + "."
                    : "Fix applied — re-run " + label
                            + " and confirm all scenarios pass before promoting to " + targetLabel + ".";
        } else {
            msg = "No green passing " + label + " features found to promote yet — run the stage first.";
        }
        return new StagePromotionResult(promoted.size(), targetStage, promoted, msg);
    }

    private static String normalizeOptionalFeaturePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String norm = rawPath.trim().replace('\\', '/');
        String prefix = "src/test/resources/features/";
        if (norm.startsWith(prefix)) {
            return norm.substring(prefix.length());
        }
        return norm;
    }

    public StagePromotionResult promoteAllInStage(String fromStage, String toStage) throws IOException {
        String src = normalizeStageKey(fromStage);
        String dst = normalizeStageKey(toStage);
        List<String> promoted = new ArrayList<>();
        for (FeatureSummary feature : scanFeatures()) {
            List<ScenarioEntry> entries = parseScenarioEntries(feature.content());
            if (!entries.isEmpty() && entries.stream().anyMatch(e -> src.equals(classifyTagsToStage(e.tags())))) {
                updateFeatureStage(feature.relativePath(), dst);
                promoted.add(feature.relativePath());
            }
        }
        String msg = promoted.isEmpty()
                ? "No features found in " + stageDisplayName(src) + "."
                : "Promoted " + promoted.size() + " feature(s) to " + stageDisplayName(dst) + "!";
        return new StagePromotionResult(promoted.size(), dst, promoted, msg);
    }

    private static String normalizeStageKey(String raw) {
        String low = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        return switch (low) {
            case "in_dev", "in-dev", "backlog", "stage:in_dev_backlog" -> "in_dev";
            case "ready_in_qa", "ready-in-qa", "qa", "stage:ready_in_qa" -> "ready_in_qa";
            case "in_sprint_regression", "in-sprint-regression", "sprint_regression",
                    "stage:in_sprint_regression" -> "in_sprint_regression";
            case "self_healing", "self-healing", "healing", "stage:self_healing_demo" -> "self_healing";
            case "shipped", "shipped_regression", "regression", "stage:shipped_regression" -> "shipped";
            default -> throw new IllegalArgumentException("Unknown lifecycle stage: " + raw);
        };
    }

    private static String stageDisplayName(String key) {
        return switch (key) {
            case "in_dev" -> "In Dev / Backlog";
            case "ready_in_qa" -> "Current Cycle (QA)";
            case "in_sprint_regression" -> "In-Sprint Regression";
            case "self_healing" -> "Self-Healing";
            default -> "Shipped Regression";
        };
    }

    private static String stageTagFor(String key) {
        return switch (key) {
            case "in_dev" -> "@pending @stage:In_Dev_Backlog";
            case "ready_in_qa" -> "@stage:Ready_in_QA";
            case "in_sprint_regression" -> "@stage:In_Sprint_Regression";
            case "self_healing" -> "@self-healing @stage:Self_Healing_Demo";
            default -> "@stage:Shipped_Regression";
        };
    }

    private static String rewriteFeatureStageTags(String content, String targetStage) {
        String targetTag = stageTagFor(targetStage);
        String normalized = content.replace("\r\n", "\n").replace("\r", "\n");
        String[] lines = normalized.split("\n", -1);
        List<String> out = new ArrayList<>();
        boolean insertedAtFeature = false;
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("@")) {
                String[] tokens = trimmed.split("\\s+");
                List<String> kept = new ArrayList<>();
                for (String tok : tokens) {
                    String low = tok.toLowerCase(Locale.ROOT);
                    if (low.startsWith("@stage:") || low.equals("@pending") || low.equals("@wip")) {
                        continue;
                    }
                    if (!"self_healing".equals(targetStage)
                            && (low.equals("@self-healing") || low.equals("@self_healing"))) {
                        continue;
                    }
                    kept.add(tok);
                }
                if (!insertedAtFeature) {
                    kept.add(targetTag);
                    insertedAtFeature = true;
                }
                if (!kept.isEmpty()) {
                    String indent = line.substring(0, line.indexOf('@'));
                    out.add(indent + String.join(" ", kept));
                }
                continue;
            }
            if (trimmed.startsWith("Feature:") && !insertedAtFeature) {
                out.add(targetTag);
                insertedAtFeature = true;
            }
            out.add(line);
        }
        String joined = String.join("\n", out);
        return joined.endsWith("\n") ? joined : joined + "\n";
    }

    public static String classifyFeatureStage(List<String> tags) {
        return classifyTagsToStage(tags);
    }

    private static String classifyTagsToStage(List<String> tags) {
        boolean hasExplicitPending = false;
        boolean hasInDevStage = false;
        boolean hasInSprintReg = false;
        boolean hasShippedStage = false;
        boolean hasExplicitReady = false;
        boolean hasImplicitReady = false;
        boolean isHealing = false;
        for (String tag : tags) {
            String lower = tag.toLowerCase(Locale.ROOT);
            if (lower.equals("@pending") || lower.equals("@wip")) {
                hasExplicitPending = true;
            } else if (lower.contains("in_dev") || lower.contains("in dev")) {
                hasInDevStage = true;
            } else if (lower.contains("in_sprint_regression") || lower.contains("in sprint regression")) {
                hasInSprintReg = true;
            } else if (lower.contains("shipped_regression") || lower.contains("shipped regression")) {
                hasShippedStage = true;
            } else if (lower.equals("@self-healing") || lower.contains("self_healing")
                    || lower.contains("self healing")) {
                isHealing = true;
            } else if (lower.contains("ready_in_qa") || lower.contains("ready in qa")) {
                hasExplicitReady = true;
            } else if (lower.equals("@automated") || lower.startsWith("@story:")) {
                hasImplicitReady = true;
            }
        }
        if (hasExplicitPending || hasInDevStage) {
            return "in_dev";
        }
        if (hasShippedStage) {
            return "shipped";
        }
        if (hasInSprintReg) {
            return "in_sprint_regression";
        }
        if (isHealing) {
            return "self_healing";
        }
        if (hasExplicitReady || hasImplicitReady) {
            return "ready_in_qa";
        }
        return "shipped";
    }

    private static List<ScenarioEntry> parseScenarioEntries(String content) {
        List<ScenarioEntry> entries = new ArrayList<>();
        Set<String> featureTags = new LinkedHashSet<>();
        Set<String> pendingTags = new LinkedHashSet<>();
        boolean seenFeature = false;
        boolean inExamples = false;
        boolean skippedHeader = false;
        ScenarioEntry currentOutline = null;
        int exampleRows = 0;

        int lineNum = 0;
        for (String rawLine : content.split("\\R")) {
            lineNum++;
            String line = rawLine.trim();
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            if (line.startsWith("@")) {
                if (currentOutline != null) {
                    entries.add(new ScenarioEntry(
                            currentOutline.tags(), Math.max(1, exampleRows),
                            currentOutline.lineNumber(), currentOutline.title()));
                    currentOutline = null;
                    inExamples = false;
                }
                Matcher matcher = TAG_PATTERN.matcher(line);
                while (matcher.find()) {
                    if (!seenFeature) {
                        featureTags.add(matcher.group());
                    } else {
                        pendingTags.add(matcher.group());
                    }
                }
            } else if (line.startsWith("Feature:")) {
                seenFeature = true;
            } else if (line.startsWith("Scenario Outline:")) {
                if (currentOutline != null) {
                    entries.add(new ScenarioEntry(
                            currentOutline.tags(), Math.max(1, exampleRows),
                            currentOutline.lineNumber(), currentOutline.title()));
                }
                List<String> combined = new ArrayList<>(featureTags);
                combined.addAll(pendingTags);
                pendingTags.clear();
                String title = line.substring("Scenario Outline:".length()).trim();
                currentOutline = new ScenarioEntry(combined, 1, lineNum, title);
                inExamples = false;
                skippedHeader = false;
                exampleRows = 0;
            } else if (line.startsWith("Scenario:")) {
                if (currentOutline != null) {
                    entries.add(new ScenarioEntry(
                            currentOutline.tags(), Math.max(1, exampleRows),
                            currentOutline.lineNumber(), currentOutline.title()));
                    currentOutline = null;
                    inExamples = false;
                }
                List<String> combined = new ArrayList<>(featureTags);
                combined.addAll(pendingTags);
                pendingTags.clear();
                String title = line.substring("Scenario:".length()).trim();
                entries.add(new ScenarioEntry(combined, 1, lineNum, title));
            } else if (line.startsWith("Examples:")) {
                inExamples = true;
                skippedHeader = false;
            } else if (inExamples && line.startsWith("|")) {
                if (!skippedHeader) {
                    skippedHeader = true;
                } else {
                    exampleRows++;
                }
            }
        }
        if (currentOutline != null) {
            entries.add(new ScenarioEntry(
                    currentOutline.tags(), Math.max(1, exampleRows),
                    currentOutline.lineNumber(), currentOutline.title()));
        }
        return entries;
    }

    private record ScenarioEntry(List<String> tags, int weight, int lineNumber, String title) {
    }

    public List<FeatureSummary> scanFeatures() {
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        if (!Files.isDirectory(featuresDir)) {
            return List.of();
        }
        List<FeatureSummary> results = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(featuresDir)) {
            walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".feature"))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(path -> parseFeature(featuresDir, path).ifPresent(results::add));
        } catch (IOException ignored) {
            return List.of();
        }
        return results;
    }

    public List<StepPattern> scanStepDefinitions() {
        Path stepsDir = projectRoot.resolve("src/test/java/automation/stepdefinitions");
        if (!Files.isDirectory(stepsDir)) {
            return List.of();
        }
        List<StepPattern> patterns = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(stepsDir)) {
            walk.filter(path -> Files.isRegularFile(path) && path.toString().endsWith(".java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .forEach(path -> extractStepsFromFile(path, patterns));
        } catch (IOException ignored) {
            return List.of();
        }
        return patterns;
    }

    public TestRunSummary scanTestOutcomes() {
        Path aegisDir = projectRoot.resolve("target/site/aegis-reports");
        boolean interactiveAvailable = Files.isRegularFile(aegisDir.resolve("index.html"));
        boolean summaryAvailable = Files.isRegularFile(aegisDir.resolve("executive-summary.html"));
        if (!Files.isDirectory(aegisDir)) {
            return new TestRunSummary(0, 0, 0, 0, 0, false, false, List.of());
        }

        Path polyglotRunJson = aegisDir.resolve(UnifiedHtmlReportGenerator.POLYGLOT_SUMMARY_JSON);
        if (Files.isRegularFile(polyglotRunJson)) {
            try {
                TestRunSummary poly = new com.google.gson.Gson().fromJson(
                        Files.readString(polyglotRunJson, StandardCharsets.UTF_8),
                        TestRunSummary.class
                );
                if (poly != null) {
                    String eng = (poly.engine() == null || poly.engine().isBlank())
                            ? "Polyglot Engine" : poly.engine();
                    String url = poly.targetUrl() == null ? "" : poly.targetUrl();
                    String ts = (poly.executedAt() == null || poly.executedAt().isBlank())
                            ? Files.getLastModifiedTime(polyglotRunJson).toInstant().toString()
                            : poly.executedAt();
                    return new TestRunSummary(
                            poly.total(),
                            poly.passed(),
                            poly.failed(),
                            poly.broken(),
                            poly.pending(),
                            interactiveAvailable,
                            summaryAvailable,
                            poly.outcomes() == null ? List.of() : poly.outcomes(),
                            eng,
                            url,
                            ts
                    );
                }
            } catch (Exception ignored) {
                // Fall back to standard Aegis JSON scan.
            }
        }

        List<OutcomeSummary> outcomes = new ArrayList<>();
        int passed = 0;
        int failed = 0;
        int broken = 0;
        int pending = 0;
        String latestTs = "";

        try (Stream<Path> files = Files.list(aegisDir)) {
            List<Path> jsonFiles = files
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(".json"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();

            for (Path jsonFile : jsonFiles) {
                String ft = Files.getLastModifiedTime(jsonFile).toInstant().toString();
                if (ft.compareTo(latestTs) > 0) {
                    latestTs = ft;
                }
                OutcomeSummary outcome = parseTestOutcome(jsonFile);
                if (outcome != null) {
                    outcomes.add(outcome);
                    int weight = Math.max(1, outcome.exampleCount());
                    switch (outcome.result()) {
                        case "SUCCESS" -> passed += weight;
                        case "FAILURE" -> failed += weight;
                        case "ERROR", "COMPROMISED" -> broken += weight;
                        default -> pending += weight;
                    }
                }
            }
        } catch (IOException ignored) {
            return new TestRunSummary(0, 0, 0, 0, 0, interactiveAvailable, summaryAvailable, List.of());
        }

        int totalCount = passed + failed + broken + pending;
        return new TestRunSummary(
                totalCount,
                passed,
                failed,
                broken,
                pending,
                interactiveAvailable,
                summaryAvailable,
                outcomes,
                "Java • BDD",
                "",
                latestTs
        );
    }

    public List<HealingRecord> readHealingEvents() {
        Path reportFile = projectRoot.resolve("target/healing-report.json");
        if (!Files.isRegularFile(reportFile)) {
            return List.of();
        }
        try {
            String raw = Files.readString(reportFile, StandardCharsets.UTF_8);
            Type listType = new TypeToken<List<HealingRecord>>() {
            }.getType();
            List<HealingRecord> parsed = GSON.fromJson(raw, listType);
            return parsed == null ? List.of()
                    : parsed.stream().filter(java.util.Objects::nonNull).toList();
        } catch (IOException | JsonParseException ignored) {
            return List.of();
        }
    }

    public Path saveFeatureFile(String capability, String filename, String content) throws IOException {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Feature content must not be empty");
        }
        String safeCapability = sanitizeSegment(capability, "custom");
        String baseName = filename == null ? "" : filename.trim().toLowerCase(Locale.ROOT);
        if (baseName.endsWith(".feature")) {
            baseName = baseName.substring(0, baseName.length() - ".feature".length());
        }
        String safeName = sanitizeSegment(baseName, "generated_feature");

        Path featuresRoot = projectRoot.resolve("src/test/resources/features").normalize();
        Path targetPath = featuresRoot.resolve(safeCapability).resolve(safeName + ".feature").normalize();
        if (!targetPath.startsWith(featuresRoot)) {
            throw new IllegalArgumentException("Invalid feature path");
        }
        if (new CustomTestLockStore(projectRoot).isLocked(targetPath)) {
            throw new IllegalStateException(
                    "Cannot overwrite locked custom test '"
                            + projectRoot.relativize(targetPath).toString().replace('\\', '/')
                            + "'. Unlock it in Coverage Explorer or edit it in the Test Code Editor (:8081).");
        }

        Files.createDirectories(targetPath.getParent());
        String normalizedContent = content.endsWith("\n") ? content : content + System.lineSeparator();
        Files.writeString(targetPath, normalizedContent, StandardCharsets.UTF_8);
        return projectRoot.relativize(targetPath);
    }

    public Path saveStepDefinitionFile(String className, String javaSource) throws IOException {
        if (javaSource == null || javaSource.isBlank()) {
            throw new IllegalArgumentException("Step definition Java source must not be empty");
        }
        String cleanedClass = className == null ? "" : className.trim().replaceAll("\\.java$", "");
        if (!SAFE_STEP_CLASS.matcher(cleanedClass).matches()) {
            throw new IllegalArgumentException(
                    "Step class name must be PascalCase ending in 'Steps' (e.g. PasswordValidationSteps)");
        }
        if (PROTECTED_STEP_CLASSES.contains(cleanedClass)) {
            throw new IllegalArgumentException(
                    "Cannot overwrite core step definition class '" + cleanedClass
                            + "'. Choose a new *Steps class name.");
        }

        Path stepsRoot = projectRoot.resolve("src/test/java/automation/stepdefinitions").normalize();
        Path targetPath = stepsRoot.resolve(cleanedClass + ".java").normalize();
        if (!targetPath.startsWith(stepsRoot)) {
            throw new IllegalArgumentException("Invalid step definition path");
        }
        if (new CustomTestLockStore(projectRoot).isLocked(targetPath)) {
            throw new IllegalStateException(
                    "Cannot overwrite locked custom step file '"
                            + projectRoot.relativize(targetPath).toString().replace('\\', '/')
                            + "'. Edit it in the Test Code Editor (:8081) or unlock it first.");
        }

        String targetFileName = cleanedClass + ".java";
        List<StepPattern> existingOtherSteps = scanStepDefinitions().stream()
                .filter(p -> !p.sourceFile().equals(targetFileName))
                .toList();
        Matcher incomingMatcher = STEP_ANNOTATION.matcher(javaSource);
        while (incomingMatcher.find()) {
            String expr = incomingMatcher.group(2).trim();
            for (StepPattern existing : existingOtherSteps) {
                if (StepDefinitionScaffolder.matchesExistingPattern(expr, existing.expression())) {
                    throw new IllegalArgumentException(
                            "Duplicate or ambiguous step \"" + expr + "\" conflicts with \""
                                    + existing.expression() + "\" in "
                                    + existing.sourceFile() + ". Remove it before saving.");
                }
            }
        }

        Files.createDirectories(stepsRoot);
        String normalizedSource = javaSource.endsWith("\n") ? javaSource : javaSource + System.lineSeparator();
        Files.writeString(targetPath, normalizedSource, StandardCharsets.UTF_8);
        return projectRoot.relativize(targetPath);
    }

    private java.util.Optional<FeatureSummary> parseFeature(Path featuresRoot, Path file) {
        try {
            String content = Files.readString(file, StandardCharsets.UTF_8);
            String title = file.getFileName().toString();
            Set<String> tags = new LinkedHashSet<>();
            List<String> scenarios = new ArrayList<>();

            for (String rawLine : content.split("\\R")) {
                String line = rawLine.trim();
                if (line.startsWith("@")) {
                    Matcher matcher = TAG_PATTERN.matcher(line);
                    while (matcher.find()) {
                        tags.add(matcher.group());
                    }
                } else if (line.startsWith("Feature:")) {
                    title = line.substring("Feature:".length()).trim();
                } else if (line.startsWith("Scenario Outline:")) {
                    scenarios.add(line.substring("Scenario Outline:".length()).trim());
                } else if (line.startsWith("Scenario:")) {
                    scenarios.add(line.substring("Scenario:".length()).trim());
                }
            }

            Path rel = featuresRoot.relativize(file);
            String capability = rel.getNameCount() > 1 ? rel.getName(0).toString() : "root";
            return java.util.Optional.of(new FeatureSummary(
                    rel.toString().replace('\\', '/'),
                    capability,
                    title,
                    List.copyOf(tags),
                    scenarios,
                    content
            ));
        } catch (IOException e) {
            return java.util.Optional.empty();
        }
    }

    private void extractStepsFromFile(Path javaFile, List<StepPattern> sink) {
        try {
            String source = Files.readString(javaFile, StandardCharsets.UTF_8);
            Matcher matcher = STEP_ANNOTATION.matcher(source);
            String fileName = javaFile.getFileName().toString();
            while (matcher.find()) {
                sink.add(new StepPattern(matcher.group(1), matcher.group(2), fileName));
            }
        } catch (IOException ignored) {
            // Skip unreadable file
        }
    }

    private OutcomeSummary parseTestOutcome(Path jsonFile) {
        try {
            String raw = Files.readString(jsonFile, StandardCharsets.UTF_8);
            JsonObject obj = GSON.fromJson(raw, JsonObject.class);
            if (obj == null || !obj.has("title") || !obj.has("result")) {
                return null;
            }
            String name = stringField(obj, "title");
            String result = stringField(obj, "result");
            long duration = obj.has("duration") && obj.get("duration").isJsonPrimitive()
                    ? obj.get("duration").getAsLong()
                    : 0L;
            String featureName = "";
            if (obj.has("userStory") && obj.get("userStory").isJsonObject()) {
                featureName = stringField(obj.getAsJsonObject("userStory"), "storyName");
            }
            String errorMessage = "";
            if (obj.has("testFailureMessage") && !obj.get("testFailureMessage").isJsonNull()) {
                errorMessage = obj.get("testFailureMessage").getAsString();
            }
            List<String> outcomeTags = new ArrayList<>();
            if (obj.has("tags") && obj.get("tags").isJsonArray()) {
                JsonArray tagArray = obj.getAsJsonArray("tags");
                for (JsonElement tagEl : tagArray) {
                    if (tagEl.isJsonObject()) {
                        JsonObject tagObj = tagEl.getAsJsonObject();
                        String typeVal = stringField(tagObj, "type");
                        String nameVal = stringField(tagObj, "name");
                        if (!nameVal.isBlank()) {
                            if ("tag".equalsIgnoreCase(typeVal)) {
                                outcomeTags.add("@" + nameVal.replaceFirst("^@+", ""));
                            } else if ("stage".equalsIgnoreCase(typeVal) || "story".equalsIgnoreCase(typeVal)) {
                                outcomeTags.add("@" + typeVal.toLowerCase(Locale.ROOT) + ":"
                                        + nameVal.replace(' ', '_'));
                            }
                        }
                    }
                }
            }
            int exampleCount = 1;
            if (obj.has("dataTable") && obj.get("dataTable").isJsonObject()) {
                JsonObject dt = obj.getAsJsonObject("dataTable");
                if (dt.has("rows") && dt.get("rows").isJsonArray()) {
                    int rowCount = dt.getAsJsonArray("rows").size();
                    if (rowCount > 0) {
                        exampleCount = rowCount;
                    }
                }
            }
            return new OutcomeSummary(
                    name, featureName, result, duration, errorMessage, outcomeTags, exampleCount);
        } catch (IOException | JsonParseException | IllegalStateException e) {
            return null;
        }
    }

    private static String sanitizeSegment(String input, String fallback) {
        if (input == null || input.isBlank()) {
            return fallback;
        }
        String cleaned = input.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9_-]+", "_")
                .replaceAll("^_+|_+$", "");
        return SAFE_SEGMENT.matcher(cleaned).matches() ? cleaned : fallback;
    }

    private static String stringField(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return el == null || el.isJsonNull() ? "" : el.getAsString();
    }
}
