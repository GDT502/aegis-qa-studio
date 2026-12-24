package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public final class WorkspaceResetService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private static final Set<String> CORE_STARTER_FEATURES = Set.of(
            "authentication/login.feature",
            "authentication/password_input_security.feature",
            "shopping/cart_and_checkout.feature",
            "shopping/catalog_sorting.feature",
            "self_healing/self_healing_demo.feature",
            "quality/quality_gates.feature",
            "testdata/synthetic_data_journey.feature",
            "api/saucedemo_api_microservices.feature"
    );

    private static final Set<String> CORE_STARTER_STEPS = Set.of(
            "AuthenticationSteps.java",
            "ShoppingSteps.java",
            "UniversalWebSteps.java",
            "UniversalApiSteps.java",
            "UniversalShopSteps.java",
            "SelfHealingSteps.java",
            "QualityGateSteps.java",
            "SyntheticTestDataSteps.java",
            "ApiMicroserviceSteps.java",
            "PasswordPolicySteps.java",
            "ParameterDefinitions.java",
            "ViewportHooks.java",
            "RecordedJourneySteps.java"
    );

    private static final Set<String> INFRA_KEEP_STEPS = Set.of(
            "ParameterDefinitions.java",
            "ViewportHooks.java",
            "UniversalWebSteps.java",
            "UniversalApiSteps.java",
            "UniversalShopSteps.java"
    );

    private static final Set<String> LEGACY_DUPLICATE_SHOP_STEPS = Set.of(
            "AuthenticationSteps.java",
            "ShoppingSteps.java"
    );

    private static final String BACKUP_DIR_REL = ".analyst-data/reset-backup";
    private static final String LEGACY_BACKUP_DIR_REL = "target/aegis-reset-backup";

    private final Path projectRoot;
    private final CustomTestLockStore lockStore;

    public WorkspaceResetService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.lockStore = new CustomTestLockStore(this.projectRoot);
    }

    public record BackupMeta(
            String createdAt,
            String reason,
            int featureCount,
            int stepCount) {
    }

    public record ResetStatus(
            int totalFeatures,
            int generatedFeatures,
            int totalStepFiles,
            int generatedStepFiles,
            boolean hasBackup,
            String backupCreatedAt,
            int backupFeatureCount,
            int backupStepCount,
            int lockedTests) {
    }

    public record ResetResult(
            String action,
            int featuresRemoved,
            int stepsRemoved,
            int artifactsCleared,
            int restoredFiles,
            boolean backupCreated,
            String message,
            ResetStatus status) {
    }

    public ResetStatus inspectStatus() {
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        Path stepsDir = projectRoot.resolve("src/test/java/automation/stepdefinitions");

        List<Path> features = listFilesWithSuffix(featuresDir, ".feature");
        int generatedFeatures = (int) features.stream()
                .filter(p -> !CORE_STARTER_FEATURES.contains(relUnix(featuresDir, p))
                        && !lockStore.isLocked(p))
                .count();

        List<Path> steps = listFilesWithSuffix(stepsDir, ".java");
        int generatedSteps = (int) steps.stream()
                .filter(p -> !CORE_STARTER_STEPS.contains(p.getFileName().toString())
                        && !lockStore.isLocked(p))
                .count();

        BackupMeta meta = readBackupMeta();
        return new ResetStatus(
                features.size(),
                generatedFeatures,
                steps.size(),
                generatedSteps,
                meta != null,
                meta == null ? "" : meta.createdAt(),
                meta == null ? 0 : meta.featureCount(),
                meta == null ? 0 : meta.stepCount(),
                lockStore.count()
        );
    }

    public ResetResult flushGeneratedOnly() throws IOException {
        boolean backedUp = createBackup("Before flushing generated/imported tests");
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        Path stepsDir = projectRoot.resolve("src/test/java/automation/stepdefinitions");

        int removedFeatures = 0;
        int preservedLocked = 0;
        for (Path f : listFilesWithSuffix(featuresDir, ".feature")) {
            if (lockStore.isLocked(f)) {
                preservedLocked++;
                continue;
            }
            if (!CORE_STARTER_FEATURES.contains(relUnix(featuresDir, f))) {
                Files.deleteIfExists(f);
                removedFeatures++;
            }
        }
        pruneEmptyDirectories(featuresDir);

        int removedSteps = 0;
        for (Path s : listFilesWithSuffix(stepsDir, ".java")) {
            if (lockStore.isLocked(s)) {
                preservedLocked++;
                continue;
            }
            if (!CORE_STARTER_STEPS.contains(s.getFileName().toString())) {
                Files.deleteIfExists(s);
                removedSteps++;
            }
        }
        pruneEmptyDirectories(stepsDir);

        int artifacts = clearRunArtifacts(false);
        ResetStatus updated = inspectStatus();
        String lockedNote = preservedLocked > 0
                ? " Preserved " + preservedLocked + " locked custom test(s)."
                : "";
        return new ResetResult(
                "generated-only",
                removedFeatures,
                removedSteps,
                artifacts,
                0,
                backedUp,
                "Flushed " + removedFeatures + " generated feature(s), " + removedSteps
                        + " custom step file(s), Test Data Graph, Insights, Quality Gates & "
                        + artifacts + " artifact(s). Core starter suite preserved." + lockedNote,
                updated
        );
    }

    public ResetResult fullCleanSlateReset() throws IOException {
        return fullCleanSlateReset(true);
    }

    public ResetResult fullCleanSlateReset(boolean preserveLocked) throws IOException {
        boolean backedUp = createBackup("Before full clean-slate factory reset");
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        Path stepsDir = projectRoot.resolve("src/test/java/automation/stepdefinitions");

        int removedFeatures = 0;
        int preservedLocked = 0;
        for (Path f : listFilesWithSuffix(featuresDir, ".feature")) {
            if (preserveLocked && lockStore.isLocked(f)) {
                preservedLocked++;
                continue;
            }
            Files.deleteIfExists(f);
            removedFeatures++;
        }
        pruneEmptyDirectories(featuresDir);
        Files.createDirectories(featuresDir);

        int removedSteps = 0;
        for (Path s : listFilesWithSuffix(stepsDir, ".java")) {
            if (preserveLocked && lockStore.isLocked(s)) {
                preservedLocked++;
                continue;
            }
            if (!INFRA_KEEP_STEPS.contains(s.getFileName().toString())) {
                Files.deleteIfExists(s);
                removedSteps++;
            }
        }
        pruneEmptyDirectories(stepsDir);
        if (!preserveLocked) {
            lockStore.clearAll();
        }

        int artifacts = clearRunArtifacts(true);
        ResetStatus updated = inspectStatus();
        String backupNote = backedUp
                ? " Backup saved in " + BACKUP_DIR_REL + "."
                : " Existing backup preserved.";
        String lockedNote = preservedLocked > 0
                ? " Preserved " + preservedLocked + " locked custom test(s)."
                : "";
        return new ResetResult(
                "clean-slate",
                removedFeatures,
                removedSteps,
                artifacts,
                0,
                backedUp,
                "Clean-slate reset complete: removed " + removedFeatures + " feature(s), " + removedSteps
                        + " step file(s), Test Data Graph, Insights, Quality Gates & " + artifacts
                        + " artifact(s)." + lockedNote + backupNote,
                updated
        );
    }

    public ResetResult restoreLastBackup() throws IOException {
        Path backupRoot = resolveActiveBackupRoot();
        BackupMeta meta = readBackupMeta(backupRoot);
        if (meta == null || backupRoot == null || !Files.isDirectory(backupRoot)) {
            throw new IllegalStateException("No reset backup found to restore.");
        }

        int restored = 0;
        Path backupFeatures = backupRoot.resolve("features");
        Path targetFeatures = projectRoot.resolve("src/test/resources/features");
        if (Files.isDirectory(backupFeatures)) {
            restored += copyTree(backupFeatures, targetFeatures, Set.of());
        }

        Path backupSteps = backupRoot.resolve("stepdefinitions");
        Path targetSteps = projectRoot.resolve("src/test/java/automation/stepdefinitions");
        if (Files.isDirectory(backupSteps)) {
            boolean hasUniversalShop = Files.isRegularFile(targetSteps.resolve("UniversalShopSteps.java"))
                    || Files.isRegularFile(backupSteps.resolve("UniversalShopSteps.java"));
            Set<String> skipFiles = hasUniversalShop ? LEGACY_DUPLICATE_SHOP_STEPS : Set.of();
            restored += copyTree(backupSteps, targetSteps, skipFiles);
        }

        Path backupTestData = backupRoot.resolve("testdata");
        Path targetTestData = projectRoot.resolve("src/test/resources/testdata");
        if (Files.isDirectory(backupTestData)) {
            restored += copyTree(backupTestData, targetTestData, Set.of());
        }
        Files.deleteIfExists(projectRoot.resolve(".analyst-data/.testdata-cleared"));

        ResetStatus updated = inspectStatus();
        return new ResetResult(
                "restore",
                0,
                0,
                0,
                restored,
                false,
                "Restored " + restored + " file(s) from backup created at " + meta.createdAt() + ".",
                updated
        );
    }

    private boolean createBackup(String reason) throws IOException {
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        Path stepsDir = projectRoot.resolve("src/test/java/automation/stepdefinitions");
        List<Path> features = listFilesWithSuffix(featuresDir, ".feature");
        List<Path> steps = listFilesWithSuffix(stepsDir, ".java");
        boolean hasNonInfraSteps = steps.stream()
                .anyMatch(s -> !INFRA_KEEP_STEPS.contains(s.getFileName().toString()));
        // Never overwrite an existing backup when the workspace has no features or custom steps left
        if (features.isEmpty() && !hasNonInfraSteps) {
            return false;
        }

        Path backupRoot = projectRoot.resolve(BACKUP_DIR_REL);
        Path stagingRoot = projectRoot.resolve(BACKUP_DIR_REL + "-staging");
        deleteTree(stagingRoot);
        Files.createDirectories(stagingRoot);

        int fCount = Files.isDirectory(featuresDir)
                ? copyTree(featuresDir, stagingRoot.resolve("features"), Set.of()) : 0;
        int sCount = Files.isDirectory(stepsDir)
                ? copyTree(stepsDir, stagingRoot.resolve("stepdefinitions"), Set.of()) : 0;
        Path testDataDir = projectRoot.resolve("src/test/resources/testdata");
        if (Files.isDirectory(testDataDir)) {
            copyTree(testDataDir, stagingRoot.resolve("testdata"), Set.of());
        }

        BackupMeta meta = new BackupMeta(Instant.now().toString(), reason, fCount, sCount);
        Files.writeString(stagingRoot.resolve("backup-meta.json"), GSON.toJson(meta), StandardCharsets.UTF_8);

        deleteTree(backupRoot);
        Files.move(stagingRoot, backupRoot, StandardCopyOption.REPLACE_EXISTING);
        return true;
    }

    private Path resolveActiveBackupRoot() {
        Path primary = projectRoot.resolve(BACKUP_DIR_REL);
        if (Files.isRegularFile(primary.resolve("backup-meta.json"))) {
            return primary;
        }
        Path legacy = projectRoot.resolve(LEGACY_BACKUP_DIR_REL);
        if (Files.isRegularFile(legacy.resolve("backup-meta.json"))) {
            return legacy;
        }
        return null;
    }

    private BackupMeta readBackupMeta() {
        return readBackupMeta(resolveActiveBackupRoot());
    }

    private BackupMeta readBackupMeta(Path backupRoot) {
        if (backupRoot == null) {
            return null;
        }
        Path metaFile = backupRoot.resolve("backup-meta.json");
        if (!Files.isRegularFile(metaFile)) {
            return null;
        }
        try {
            return GSON.fromJson(Files.readString(metaFile, StandardCharsets.UTF_8), BackupMeta.class);
        } catch (IOException | JsonParseException ignored) {
            return null;
        }
    }

    private int clearRunArtifacts(boolean includeVisualBaselines) {
        int cleared = 0;
        List<Path> dirsToWipe = new java.util.ArrayList<>(List.of(
                projectRoot.resolve("target/site/aegis-reports"),
                projectRoot.resolve("target/aegis-generated"),
                projectRoot.resolve("target/universal-reports"),
                projectRoot.resolve("cypress/screenshots"),
                projectRoot.resolve(".analyst-data/visual-latest")
        ));
        if (includeVisualBaselines) {
            dirsToWipe.add(projectRoot.resolve(".analyst-data/visual-baselines"));
        }
        for (Path dir : dirsToWipe) {
            if (Files.exists(dir)) {
                cleared += deleteTree(dir);
            }
        }
        // Clear saved synthetic test data JSON fixtures so Test Data Graph starts fresh
        Path testDataDir = projectRoot.resolve("src/test/resources/testdata");
        for (Path td : listFilesWithSuffix(testDataDir, ".json")) {
            try {
                if (Files.deleteIfExists(td)) {
                    cleared++;
                }
            } catch (IOException ignored) {
                // Best effort
            }
        }
        List<Path> filesToDelete = new java.util.ArrayList<>(List.of(
                projectRoot.resolve("target/healing-report.json"),
                projectRoot.resolve("target/run-history.json"),
                projectRoot.resolve("target/quality-a11y-report.json"),
                projectRoot.resolve("target/quality-visual-report.json"),
                projectRoot.resolve(".analyst-data/run-history.json"),
                projectRoot.resolve(".analyst-data/active-triage.json")
        ));
        if (includeVisualBaselines) {
            filesToDelete.add(projectRoot.resolve(".analyst-data/quarantine.json"));
        }
        for (Path f : filesToDelete) {
            try {
                if (Files.deleteIfExists(f)) {
                    cleared++;
                }
            } catch (IOException ignored) {
                // Best effort
            }
        }
        try {
            Path marker = projectRoot.resolve(".analyst-data/.testdata-cleared");
            Files.createDirectories(marker.getParent());
            Files.writeString(marker, Instant.now().toString(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Best effort
        }
        return cleared;
    }

    private static List<Path> listFilesWithSuffix(Path root, String suffix) {
        if (!Files.isDirectory(root)) {
            return List.of();
        }
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                    .filter(p -> Files.isRegularFile(p) && p.getFileName().toString().endsWith(suffix))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private static int copyTree(Path srcRoot, Path destRoot, Set<String> skipFilenames) throws IOException {
        int count = 0;
        try (Stream<Path> walk = Files.walk(srcRoot)) {
            for (Path src : walk.filter(Files::isRegularFile).toList()) {
                if (skipFilenames.contains(src.getFileName().toString())) {
                    continue;
                }
                Path rel = srcRoot.relativize(src);
                Path dest = destRoot.resolve(rel);
                if (dest.getParent() != null) {
                    Files.createDirectories(dest.getParent());
                }
                Files.copy(src, dest, StandardCopyOption.REPLACE_EXISTING);
                count++;
            }
        }
        return count;
    }

    private static int deleteTree(Path root) {
        if (!Files.exists(root)) {
            return 0;
        }
        int deleted = 0;
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path p : walk.sorted(Comparator.reverseOrder()).toList()) {
                boolean wasFile = Files.isRegularFile(p);
                Files.deleteIfExists(p);
                if (wasFile) {
                    deleted++;
                }
            }
        } catch (IOException ignored) {
            // Best effort
        }
        return deleted;
    }

    private static void pruneEmptyDirectories(Path root) {
        if (!Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            for (Path dir : walk.filter(Files::isDirectory)
                    .sorted(Comparator.reverseOrder())
                    .toList()) {
                if (!dir.equals(root)) {
                    try (Stream<Path> children = Files.list(dir)) {
                        if (children.findAny().isEmpty()) {
                            Files.deleteIfExists(dir);
                        }
                    } catch (IOException ignored) {
                        // Ignore non-empty
                    }
                }
            }
        } catch (IOException ignored) {
            // Ignore
        }
    }

    private static String relUnix(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }
}
