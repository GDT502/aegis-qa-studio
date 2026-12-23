package automation.analyst;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Stream;

public final class TestQualityAuditorService {

    private static final Pattern BRITTLE_XPATH = Pattern.compile("By\\.xpath\\(\"[^\"]*\\[\\d+\\]");
    private static final Pattern THREAD_SLEEP = Pattern.compile("Thread\\.sleep\\s*\\(");
    private static final Pattern ASSERTION_TOKEN = Pattern.compile(
            "(Ensure\\.that|assertThat|assertEquals|assertTrue|assertFalse|assertNotNull|\\.should\\()"
    );

    private final Path projectRoot;

    public TestQualityAuditorService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record QualityIssue(
            String severity,
            String category,
            String file,
            String message,
            String suggestion) {
    }

    public record FeatureStrength(
            String featureFile,
            int scenarioCount,
            int assertionSteps,
            boolean hasNegativeCoverage,
            int strengthScore,
            String rating) {
    }

    public record TestQualityReport(
            String auditedAt,
            int overallScore,
            String grade,
            int featuresAnalyzed,
            int stepFilesAnalyzed,
            int totalAssertionsFound,
            int highIssues,
            int mediumIssues,
            String summary,
            List<FeatureStrength> featureScores,
            List<QualityIssue> issues) {
    }

    public TestQualityReport auditSuite() {
        List<QualityIssue> issues = new ArrayList<>();
        List<FeatureStrength> featureScores = new ArrayList<>();
        int stepFilesCount = 0;
        int totalAssertions = 0;

        Path featuresRoot = projectRoot.resolve("src/test/resources/features");
        if (Files.isDirectory(featuresRoot)) {
            try (Stream<Path> walk = Files.walk(featuresRoot)) {
                List<Path> files = walk
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".feature"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
                for (Path file : files) {
                    FeatureStrength fs = inspectFeature(file, issues);
                    featureScores.add(fs);
                }
            } catch (IOException ignored) {
                // Non-fatal scan error.
            }
        }

        Path stepsRoot = projectRoot.resolve("src/test/java/automation/stepdefinitions");
        if (Files.isDirectory(stepsRoot)) {
            try (Stream<Path> walk = Files.walk(stepsRoot)) {
                List<Path> files = walk
                        .filter(p -> Files.isRegularFile(p) && p.toString().endsWith(".java"))
                        .sorted(Comparator.comparing(Path::toString))
                        .toList();
                for (Path file : files) {
                    stepFilesCount++;
                    totalAssertions += inspectStepFile(file, issues);
                }
            } catch (IOException ignored) {
                // Non-fatal scan error.
            }
        }

        int avgFeatureScore = featureScores.isEmpty() ? 0
                : (int) Math.round(featureScores.stream()
                        .mapToInt(FeatureStrength::strengthScore).average().orElse(0));
        int highCount = (int) issues.stream().filter(i -> "HIGH".equals(i.severity())).count();
        int medCount = (int) issues.stream().filter(i -> "MEDIUM".equals(i.severity())).count();
        int penalty = (highCount * 8) + (medCount * 3);
        int overall = Math.max(0, Math.min(100, avgFeatureScore - Math.min(35, penalty)));
        String grade = computeGrade(overall);

        String summary = String.format(
                "Mutation Readiness Grade %s (%d/100) across %d feature(s) and %d step file(s): "
                        + "%d assertion(s) verified, %d high / %d medium improvement(s).",
                grade, overall, featureScores.size(), stepFilesCount, totalAssertions, highCount, medCount
        );

        return new TestQualityReport(
                Instant.now().toString(),
                overall,
                grade,
                featureScores.size(),
                stepFilesCount,
                totalAssertions,
                highCount,
                medCount,
                summary,
                featureScores,
                issues
        );
    }

    private FeatureStrength inspectFeature(Path file, List<QualityIssue> issues) throws IOException {
        String rel = projectRoot.relativize(file).toString().replace('\\', '/');
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);

        int scenarios = 0;
        int thenCount = 0;
        int currentSteps = 0;
        boolean currentHasThen = false;
        String currentScenarioName = "";
        boolean hasNegative = false;
        int score = 100;

        for (String raw : lines) {
            String trimmed = raw.trim();
            String low = trimmed.toLowerCase(Locale.ROOT);
            if (low.contains("@negative") || low.contains("invalid") || low.contains("error")
                    || low.contains("missing") || low.contains("locked") || low.contains("rejected")
                    || low.contains("blocked") || low.contains("broken")) {
                hasNegative = true;
            }
            if (trimmed.startsWith("Scenario:") || trimmed.startsWith("Scenario Outline:")) {
                if (scenarios > 0) {
                    score -= finalizeScenarioCheck(rel, currentScenarioName, currentSteps, currentHasThen, issues);
                }
                scenarios++;
                currentScenarioName = trimmed;
                currentSteps = 0;
                currentHasThen = false;
            } else if (trimmed.startsWith("Given ") || trimmed.startsWith("When ")
                    || trimmed.startsWith("And ") || trimmed.startsWith("But ")) {
                currentSteps++;
            } else if (trimmed.startsWith("Then ")) {
                currentSteps++;
                thenCount++;
                currentHasThen = true;
            }
        }
        if (scenarios > 0) {
            score -= finalizeScenarioCheck(rel, currentScenarioName, currentSteps, currentHasThen, issues);
        }

        if (!hasNegative) {
            score -= 10;
            issues.add(new QualityIssue(
                    "LOW",
                    "Mutation Coverage",
                    rel,
                    "Feature has happy-path scenarios only (no negative or boundary check detected).",
                    "Add at least one @negative or boundary validation scenario to catch silent regressions."
            ));
        }

        int finalScore = Math.max(20, Math.min(100, score));
        String rating = finalScore >= 85 ? "STRONG" : (finalScore >= 65 ? "GOOD" : "NEEDS_HARDENING");
        return new FeatureStrength(rel, scenarios, thenCount, hasNegative, finalScore, rating);
    }

    private int finalizeScenarioCheck(
            String rel, String name, int steps, boolean hasThen, List<QualityIssue> issues) {
        int deduction = 0;
        if (!hasThen) {
            deduction += 20;
            issues.add(new QualityIssue(
                    "HIGH",
                    "Missing Assertion",
                    rel,
                    name + " has no explicit 'Then' assertion step.",
                    "Add a measurable 'Then' step so regressions cannot silently pass."
            ));
        }
        if (steps > 10) {
            deduction += 5;
            issues.add(new QualityIssue(
                    "MEDIUM",
                    "Long Scenario",
                    rel,
                    name + " has " + steps + " steps (high maintenance surface).",
                    "Split into focused scenarios or compose higher-level Screenplay Tasks."
            ));
        }
        return deduction;
    }

    private int inspectStepFile(Path file, List<QualityIssue> issues) throws IOException {
        String rel = projectRoot.relativize(file).toString().replace('\\', '/');
        String content = Files.readString(file, StandardCharsets.UTF_8);

        int assertions = 0;
        var m = ASSERTION_TOKEN.matcher(content);
        while (m.find()) {
            assertions++;
        }

        if (THREAD_SLEEP.matcher(content).find()) {
            issues.add(new QualityIssue(
                    "HIGH",
                    "Flaky Anti-Pattern",
                    rel,
                    "Hard-coded Thread.sleep() detected in step definitions.",
                    "Replace Thread.sleep() with Serenity WaitUntil / WebElementState matchers."
            ));
        }
        if (BRITTLE_XPATH.matcher(content).find()) {
            issues.add(new QualityIssue(
                    "MEDIUM",
                    "Brittle Locator",
                    rel,
                    "Indexed XPath locator detected (fragile against DOM changes).",
                    "Prefer [data-test='...'] or semantic CSS selectors."
            ));
        }
        if (content.contains("@Then(") && assertions == 0 && !content.contains("PendingException")) {
            issues.add(new QualityIssue(
                    "MEDIUM",
                    "Weak @Then Glue",
                    rel,
                    "File defines @Then step(s) without an explicit Ensure/assert call directly in the class.",
                    "Verify the delegated Screenplay Question performs an explicit assertion."
            ));
        }
        return assertions;
    }

    private static String computeGrade(int score) {
        if (score >= 95) {
            return "A+";
        }
        if (score >= 85) {
            return "A";
        }
        if (score >= 72) {
            return "B";
        }
        if (score >= 58) {
            return "C";
        }
        return "D";
    }
}
