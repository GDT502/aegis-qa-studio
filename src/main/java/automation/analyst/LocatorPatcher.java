package automation.analyst;

import automation.analyst.AnalystModels.HealingRecord;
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
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class LocatorPatcher {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type HEALING_LIST_TYPE = new TypeToken<List<HealingRecord>>() {
    }.getType();

    private final Path projectRoot;

    public LocatorPatcher(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record PatchPreview(
            boolean found,
            String targetName,
            String relativePath,
            int lineNumber,
            String beforeLine,
            String afterLine,
            String failedJavaExpr,
            String healedJavaExpr,
            boolean demoFile,
            String commitMessage,
            String note) {
    }

    public record PatchResult(
            boolean applied,
            String relativePath,
            int lineNumber,
            String commitMessage,
            String message) {
    }

    public PatchPreview previewFix(String targetName, String failedLocator, String healedLocator) {
        String failedJava = toJavaByExpression(failedLocator);
        String healedJava = toJavaByExpression(healedLocator);
        String failedRaw = toQuotedCssSelector(failedLocator);
        String healedRaw = toQuotedCssSelector(healedLocator);
        String target = targetName == null ? "UI target" : targetName.trim();

        if (failedJava.isBlank() || healedJava.isBlank()) {
            return notFound(target, failedJava, healedJava,
                    "Could not convert Selenium By locator into patchable syntax.");
        }

        // 1. Search Java test/step files under src/test/java/automation
        Path automationDir = projectRoot.resolve("src/test/java/automation");
        if (Files.isDirectory(automationDir)) {
            List<Path> javaCandidates = listFiles(automationDir, ".java", true);
            for (Path file : javaCandidates) {
                PatchPreview hit = findInFile(file, target, failedJava, healedJava, false);
                if (hit != null) {
                    return hit;
                }
            }
        }

        // 2. Search Gherkin .feature files under src/test/resources/features (imported/Excel/recorded locators)
        Path featuresDir = projectRoot.resolve("src/test/resources/features");
        if (Files.isDirectory(featuresDir) && !failedRaw.isBlank() && !healedRaw.isBlank()) {
            List<Path> featureCandidates = listFiles(featuresDir, ".feature", false);
            for (Path file : featureCandidates) {
                PatchPreview hit = findInFile(file, target, failedRaw, healedRaw, true);
                if (hit != null) {
                    return hit;
                }
            }
        }

        return notFound(target, failedJava, healedJava,
                "Locator `" + failedJava + "` was not found in src/test/java/automation "
                        + "or src/test/resources/features (may already be fixed).");
    }

    public synchronized PatchResult applyFix(
            String targetName, String failedLocator, String healedLocator) throws IOException {
        PatchPreview preview = previewFix(targetName, failedLocator, healedLocator);
        if (!preview.found()) {
            return new PatchResult(false, "", 0, "", preview.note());
        }

        Path targetPath = projectRoot.resolve(preview.relativePath()).normalize();
        Path allowedJava = projectRoot.resolve("src/test/java/automation").normalize();
        Path allowedFeatures = projectRoot.resolve("src/test/resources/features").normalize();
        boolean inAllowedDir = Files.isRegularFile(targetPath)
                && (isInsideDir(targetPath, allowedJava) || isInsideDir(targetPath, allowedFeatures));
        if (!inAllowedDir) {
            throw new IllegalArgumentException(
                    "Refusing to modify file outside src/test/java/automation or src/test/resources/features.");
        }

        List<String> lines = Files.readAllLines(targetPath, StandardCharsets.UTF_8);
        int idx = preview.lineNumber() - 1;
        if (idx < 0 || idx >= lines.size() || !lines.get(idx).contains(preview.failedJavaExpr())) {
            return new PatchResult(false, preview.relativePath(), preview.lineNumber(), "",
                    "Source file changed since preview; please preview again.");
        }

        lines.set(idx, lines.get(idx).replace(preview.failedJavaExpr(), preview.healedJavaExpr()));
        String updated = String.join(System.lineSeparator(), lines) + System.lineSeparator();
        Path tmp = targetPath.resolveSibling(targetPath.getFileName() + ".tmp");
        Files.writeString(tmp, updated, StandardCharsets.UTF_8);
        Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING);

        markHealingReportPatched(targetName, failedLocator, healedLocator,
                preview.relativePath(), preview.lineNumber());

        return new PatchResult(
                true,
                preview.relativePath(),
                preview.lineNumber(),
                preview.commitMessage(),
                "Patched " + preview.relativePath() + " line " + preview.lineNumber() + " successfully."
        );
    }

    private void markHealingReportPatched(
            String targetName,
            String failedLocator,
            String healedLocator,
            String patchedFile,
            int patchedLine) {
        Path reportPath = projectRoot.resolve("target/healing-report.json");
        if (!Files.isRegularFile(reportPath)) {
            return;
        }
        try {
            String raw = Files.readString(reportPath, StandardCharsets.UTF_8);
            List<HealingRecord> events = GSON.fromJson(raw, HEALING_LIST_TYPE);
            if (events == null || events.isEmpty()) {
                return;
            }
            List<HealingRecord> updated = new ArrayList<>(events.size());
            boolean changed = false;
            for (HealingRecord e : events) {
                if (e == null) {
                    continue;
                }
                boolean sameFailed = failedLocator != null && failedLocator.equals(e.failedLocator());
                boolean sameHealed = healedLocator == null || healedLocator.isBlank()
                        || healedLocator.equals(e.healedLocator());
                boolean sameTarget = targetName == null || targetName.isBlank()
                        || targetName.equalsIgnoreCase(e.targetName());
                if (sameFailed && (sameHealed || sameTarget)) {
                    updated.add(new HealingRecord(
                            e.timestamp(), e.targetName(), e.failedLocator(), e.healedLocator(),
                            e.strategy(), e.confidence(), e.reason(), e.pageUrl(),
                            true, patchedFile, patchedLine));
                    changed = true;
                } else {
                    updated.add(e);
                }
            }
            if (changed) {
                Path tmp = reportPath.resolveSibling("healing-report.json.tmp");
                Files.writeString(tmp, GSON.toJson(updated) + System.lineSeparator(), StandardCharsets.UTF_8);
                Files.move(tmp, reportPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | JsonParseException ignored) {
            // Non-fatal healing report update
        }
    }

    private static boolean isInsideDir(Path target, Path root) throws IOException {
        if (!Files.isDirectory(root)) {
            return false;
        }
        return target.startsWith(root) && target.toRealPath().startsWith(root.toRealPath());
    }

    private static List<Path> listFiles(Path dir, String suffix, boolean excludeUnitTests) {
        try (Stream<Path> walk = Files.walk(dir)) {
            return walk
                    .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(suffix))
                    .filter(p -> !excludeUnitTests || !p.getFileName().toString().endsWith("Test.java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException ignored) {
            return List.of();
        }
    }

    private PatchPreview findInFile(
            Path file,
            String target,
            String failedToken,
            String healedToken,
            boolean isFeatureFile) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.contains(failedToken)) {
                    String relative = projectRoot.relativize(file).toString().replace('\\', '/');
                    String after = line.replace(failedToken, healedToken);
                    boolean isDemo = file.getFileName().toString().equals("SelfHealingSteps.java");
                    String commitMsg = String.format(
                            "fix(locators): heal '%s' selector to %s",
                            target,
                            healedToken
                    );
                    String note;
                    if (isDemo) {
                        note = "Heads up: SelfHealingSteps.java is the intentional self-healing demo. "
                                + "Applying this patch updates the broken demo locator (you can revert anytime).";
                    } else if (isFeatureFile) {
                        note = "Ready to permanently repair the drifted locator directly inside this Gherkin "
                                + ".feature file so future runs pass without healing.";
                    } else {
                        note = "Ready to patch primary locator cleanly in place.";
                    }
                    return new PatchPreview(
                            true,
                            target,
                            relative,
                            i + 1,
                            line.trim(),
                            after.trim(),
                            failedToken,
                            healedToken,
                            isDemo,
                            commitMsg,
                            note
                    );
                }
            }
        } catch (IOException ignored) {
            return null;
        }
        return null;
    }

    static String toQuotedCssSelector(String rawBy) {
        if (rawBy == null || rawBy.isBlank()) {
            return "";
        }
        String trimmed = rawBy.trim();
        int colon = trimmed.indexOf(':');
        if (colon < 0) {
            return "";
        }
        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String selector = trimmed.substring(colon + 1).trim();
        if (selector.isBlank()) {
            return "";
        }
        String css = switch (prefix) {
            case "by.cssselector" -> selector;
            case "by.id" -> "#" + selector;
            case "by.name" -> "[name='" + selector + "']";
            case "by.classname" -> "." + selector;
            case "by.tagname" -> selector;
            default -> selector;
        };
        return "\"" + css.replace("\"", "\\\"") + "\"";
    }

    static String toJavaByExpression(String rawBy) {
        if (rawBy == null || rawBy.isBlank()) {
            return "";
        }
        String trimmed = rawBy.trim();
        int colon = trimmed.indexOf(':');
        if (colon < 0) {
            return "";
        }
        String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
        String selector = trimmed.substring(colon + 1).trim();
        String escaped = selector.replace("\\", "\\\\").replace("\"", "\\\"");

        return switch (prefix) {
            case "by.cssselector" -> "By.cssSelector(\"" + escaped + "\")";
            case "by.id" -> "By.id(\"" + escaped + "\")";
            case "by.name" -> "By.name(\"" + escaped + "\")";
            case "by.xpath" -> "By.xpath(\"" + escaped + "\")";
            case "by.classname" -> "By.className(\"" + escaped + "\")";
            case "by.linktext" -> "By.linkText(\"" + escaped + "\")";
            case "by.tagname" -> "By.tagName(\"" + escaped + "\")";
            default -> "";
        };
    }

    private static PatchPreview notFound(String target, String failedJava, String healedJava, String note) {
        return new PatchPreview(false, target, "", 0, "", "", failedJava, healedJava, false, "", note);
    }
}
