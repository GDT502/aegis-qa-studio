package automation.analyst;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public final class LocatorPatcher {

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
        String target = targetName == null ? "UI target" : targetName.trim();

        if (failedJava.isBlank() || healedJava.isBlank()) {
            return notFound(target, failedJava, healedJava,
                    "Could not convert Selenium By locator into Java source syntax.");
        }

        Path automationDir = projectRoot.resolve("src/test/java/automation");
        if (!Files.isDirectory(automationDir)) {
            return notFound(target, failedJava, healedJava, "Test source directory not found.");
        }

        List<Path> candidates;
        try (Stream<Path> walk = Files.walk(automationDir)) {
            candidates = walk
                    .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                    .filter(p -> !p.getFileName().toString().endsWith("Test.java"))
                    .sorted(Comparator.comparing(Path::toString))
                    .toList();
        } catch (IOException e) {
            return notFound(target, failedJava, healedJava, "Unable to scan source files: " + e.getMessage());
        }

        for (Path file : candidates) {
            PatchPreview hit = findInFile(file, target, failedJava, healedJava);
            if (hit != null) {
                return hit;
            }
        }

        return notFound(target, failedJava, healedJava,
                "Locator `" + failedJava + "` was not found in src/test/java/automation (may already be fixed).");
    }

    public synchronized PatchResult applyFix(
            String targetName, String failedLocator, String healedLocator) throws IOException {
        PatchPreview preview = previewFix(targetName, failedLocator, healedLocator);
        if (!preview.found()) {
            return new PatchResult(false, "", 0, "", preview.note());
        }

        Path targetPath = projectRoot.resolve(preview.relativePath()).normalize();
        Path allowedRoot = projectRoot.resolve("src/test/java/automation").normalize();
        if (!targetPath.startsWith(allowedRoot) || !Files.isRegularFile(targetPath)
                || !targetPath.toRealPath().startsWith(allowedRoot.toRealPath())) {
            throw new IllegalArgumentException("Refusing to modify file outside src/test/java/automation.");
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
        Files.move(tmp, targetPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);

        return new PatchResult(
                true,
                preview.relativePath(),
                preview.lineNumber(),
                preview.commitMessage(),
                "Patched " + preview.relativePath() + " line " + preview.lineNumber() + " successfully."
        );
    }

    private PatchPreview findInFile(Path file, String target, String failedJava, String healedJava) {
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (int i = 0; i < lines.size(); i++) {
                String line = lines.get(i);
                if (line.contains(failedJava)) {
                    String relative = projectRoot.relativize(file).toString().replace('\\', '/');
                    String after = line.replace(failedJava, healedJava);
                    boolean isDemo = file.getFileName().toString().equals("SelfHealingSteps.java");
                    String commitMsg = String.format(
                            "fix(locators): heal '%s' selector to %s",
                            target,
                            healedJava
                    );
                    String note = isDemo
                            ? "Heads up: SelfHealingSteps.java is the intentional self-healing demo. "
                            + "Applying this patch updates the broken demo locator (you can revert anytime via git)."
                            : "Ready to patch primary locator cleanly in place.";
                    return new PatchPreview(
                            true,
                            target,
                            relative,
                            i + 1,
                            line.trim(),
                            after.trim(),
                            failedJava,
                            healedJava,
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
