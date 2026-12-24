package automation.analyst;

import automation.analyst.EnvironmentProfileStore.EnvironmentProfile;
import automation.analyst.PolyglotTestRunnerService.PolyglotEngineInfo;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

public final class AppInfo {

    public static final String APP_NAME = "Aegis QA Studio";
    public static final String TAGLINE = "Autonomous Quality Command Center";
    /** MMYY.<iteration> format: 1226.3 = December 2026, Iteration 3. */
    public static final String VERSION = "1226.3";
    public static final String RELEASE_LABEL = "December 2026 \u2022 Iteration 3";
    public static final String LICENSE = "MIT / Enterprise Internal";

    private AppInfo() {
    }

    public record EngineBadge(
            String id,
            String label,
            String language,
            boolean ready) {
    }

    public record AboutSnapshot(
            String appName,
            String tagline,
            String version,
            String versionDisplay,
            String releaseLabel,
            String author,
            String license,
            String gitBranch,
            String gitCommit,
            String javaVersion,
            String osInfo,
            long uptimeSeconds,
            String serverStartedAt,
            boolean aiConfigured,
            String aiModel,
            String activeEnvironment,
            String activeBaseUrl,
            int featureCount,
            int stepCount,
            List<EngineBadge> engines,
            List<String> techStack,
            List<String> capabilities) {
    }

    public static AboutSnapshot buildSnapshot(
            Path projectRoot,
            Instant serverStartedAt,
            GeminiAnalystClient analystClient,
            EnvironmentProfileStore envStore,
            PolyglotTestRunnerService polyglotRunner,
            WorkspaceScanner scanner) {
        String authorEnv = System.getenv("AEGIS_AUTHOR");
        String author = (authorEnv == null || authorEnv.isBlank()) ? "Graham Thomson" : authorEnv.trim();

        GitMeta git = readGitMeta(projectRoot);
        EnvironmentProfile env = envStore == null ? null : envStore.activeProfile();
        String envName = env == null ? "Default QA" : env.name();
        String envUrl = env == null ? "https://www.saucedemo.com" : env.baseUrl();

        int featureCount = scanner == null ? 0 : scanner.scanFeatures().size();
        int stepCount = scanner == null ? 0 : scanner.scanStepDefinitions().size();

        List<EngineBadge> engines = new ArrayList<>();
        engines.add(new EngineBadge("java-bdd", "Java \u2022 BDD", "Cucumber 8 + Selenium 4", true));
        if (polyglotRunner != null) {
            for (PolyglotEngineInfo info : polyglotRunner.inspectEngines()) {
                engines.add(new EngineBadge(info.id(), info.label(), info.language(), info.runtimeReady()));
            }
        }

        Instant started = serverStartedAt == null ? Instant.now() : serverStartedAt;
        long uptimeSeconds = Math.max(0L, Duration.between(started, Instant.now()).toSeconds());
        String javaVersion = System.getProperty("java.version", "17")
                + " (" + System.getProperty("java.vendor", "JDK") + ")";
        String osInfo = System.getProperty("os.name", "Unknown") + " "
                + System.getProperty("os.version", "") + " ("
                + System.getProperty("os.arch", "") + ")";

        return new AboutSnapshot(
                APP_NAME,
                TAGLINE,
                VERSION,
                "v" + VERSION,
                RELEASE_LABEL,
                author,
                LICENSE,
                git.branch(),
                git.commitShort(),
                javaVersion,
                osInfo.trim(),
                uptimeSeconds,
                started.toString(),
                analystClient != null && analystClient.isConfigured(),
                analystClient == null ? "Local Heuristic" : analystClient.configuredModel(),
                envName,
                envUrl,
                featureCount,
                stepCount,
                engines,
                List.of(
                        "Java 17 + Embedded HTTP Server",
                        "Cucumber 8 + Selenium WebDriver 4",
                        "TypeScript Playwright",
                        "JavaScript Cypress",
                        "Python Pytest + Playwright",
                        "Native Karate API DSL",
                        "Optional Gemini AI (Free Tier)"
                ),
                List.of(
                        "Multi-Engine Elastic Auto-Cloning Analysts",
                        "Story-to-Gherkin & Excel/Jira Import Validation",
                        "4-Tier Self-Healing Locators & Auto-Patcher",
                        "Synthetic Test Data Lineage Graph",
                        "Self-Test Lite (Startup) & Full Codebase Hardening Audit",
                        "Failure Evidence (Console + Network Capture) & Flaky Triage",
                        "Protected Custom Tests & Sandboxed Test Code Editor",
                        "Unified Interactive HTML Reports, Filmstrips & RTM Hub"
                )
        );
    }

    private record GitMeta(String branch, String commitShort) {
    }

    private static GitMeta readGitMeta(Path projectRoot) {
        if (projectRoot == null) {
            return new GitMeta("unknown", "unknown");
        }
        Path gitDir = projectRoot.resolve(".git");
        Path headFile = gitDir.resolve("HEAD");
        if (!Files.isRegularFile(headFile)) {
            return new GitMeta("detached", "local");
        }
        try {
            String head = Files.readString(headFile, StandardCharsets.UTF_8).trim();
            if (head.startsWith("ref:")) {
                String ref = head.substring(4).trim();
                String branch = ref.startsWith("refs/heads/") ? ref.substring("refs/heads/".length()) : ref;
                Path refFile = gitDir.resolve(ref);
                if (Files.isRegularFile(refFile)) {
                    String sha = Files.readString(refFile, StandardCharsets.UTF_8).trim();
                    return new GitMeta(branch, sha.length() >= 7 ? sha.substring(0, 7) : sha);
                }
                return new GitMeta(branch, "unknown");
            }
            return new GitMeta("detached", head.length() >= 7 ? head.substring(0, 7) : head);
        } catch (IOException ignored) {
            return new GitMeta("unknown", "unknown");
        }
    }
}
