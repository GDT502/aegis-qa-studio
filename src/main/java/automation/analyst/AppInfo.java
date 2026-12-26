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
    /** YYMM.<iteration> CalVer format: 2701.3 = January 2027, Iteration 3. */
    public static final String VERSION = "2701.3";
    public static final String RELEASE_LABEL = "January 2027 \u2022 Iteration 3";
    public static final String LICENSE = "MIT / Enterprise Internal";

    private AppInfo() {
    }

    public record EngineBadge(
            String id,
            String label,
            String language,
            boolean ready) {
    }

    public record RoadmapMilestone(
            String version,
            String title,
            String status,
            String targetWindow,
            List<String> highlights) {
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
            List<String> capabilities,
            List<RoadmapMilestone> roadmap) {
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
                        "The Conductor (Final Edition: Sweep, Auto-Heal, Blast-Radius, Drift Sensors & Certificates)",
                        "2-Week Agile Sprint Cycles, In-Sprint & Production Shipped Regression Pack",
                        "Multi-Engine Elastic Auto-Cloning Analysts",
                        "Story-to-Gherkin & Excel/Jira Import Validation",
                        "Inline 4-Tier Self-Healing Locators & Auto-Patcher",
                        "Synthetic Test Data Lineage Graph",
                        "Self-Test Lite (Startup) & Full Codebase Hardening Audit",
                        "Dedicated Failure Triage (Console + Network Capture) & Flaky Radar",
                        "Protected Custom Tests & Sandboxed Test Code Editor",
                        "GitHub Actions CI, PR Quality Gates & Slack / Teams / Discord Webhooks",
                        "Cross-Platform Native Windows, macOS & Linux Support",
                        "Unified Interactive HTML Reports, Filmstrips & RTM Hub"
                ),
                buildProductRoadmap()
        );
    }

    public static List<RoadmapMilestone> buildProductRoadmap() {
        return List.of(
                new RoadmapMilestone(
                        "v2612.1",
                        "Core Platform Hardening, Full Self-Test & Synthetic Data",
                        "SHIPPED",
                        "Dec 2026",
                        List.of(
                                "Startup Self-Test Lite & Full Codebase Hardening Audit",
                                "Dynamic Synthetic Test Data Graph (zero static test data)",
                                "Hardened Workspace Reset & Backup/Restore across all 5 engines"
                        )
                ),
                new RoadmapMilestone(
                        "v2612.2",
                        "Failure Evidence, Flaky Triage & Unified Execution Studio",
                        "SHIPPED",
                        "Dec 2026",
                        List.of(
                                "Automatic Browser Console, Failed XHR/Fetch & DOM Failure Evidence",
                                "Flaky Stability Radar, 8-Run Sparklines, Quarantine & Targeted Re-runs",
                                "Unified Execution Studio (Runner / Hybrid / Live Canvas) & RTM Timeframes",
                                "Java BDD Filmstrip Capture, Full-Screen Wallboard & 11-Step App Test Mode"
                        )
                ),
                new RoadmapMilestone(
                        "v2612.3",
                        "Protected Custom Tests, Test Code Editor & Cross-Platform",
                        "SHIPPED",
                        "Dec 2026",
                        List.of(
                                "Custom Test Locking protecting hand-tuned work from Flush & Autopilot",
                                "Sandboxed Test Code Editor: javac Auto-Fix, Highlighting, Diff, Find/Replace, "
                                        + "Save & Run, Safe Delete & Trash Restore",
                                "Dynamics-style Release Lifecycle Pipeline with 1-Click Stage Promotion",
                                "Hardware-Aware Elastic Scaling (CPU/RAM auto-detect up to 12 Cloud) "
                                        + "& Full Windows/macOS/Linux Support"
                        )
                ),
                new RoadmapMilestone(
                        "v2612.4",
                        "GitHub Actions CI, PR Quality Gates & Slack/Teams Webhooks",
                        "SHIPPED",
                        "Dec 2026",
                        List.of(
                                "One-click .github/workflows/qa-pipeline.yml CI & PR Quality Gate generator",
                                "Automated GitHub PR Quality Gate Markdown with Go/No-Go verdict & Failure Evidence",
                                "Auto-detected Slack Block Kit, MS Teams Adaptive Card & Discord webhooks "
                                        + "with delivery audit log"
                        )
                ),
                new RoadmapMilestone(
                        "v2701.1",
                        "Flagship: The Conductor v1, 2-Week Sprint Cycles & Calm UI",
                        "SHIPPED",
                        "Jan 2027",
                        List.of(
                                "The Conductor v1: Always-on Top-Bar Status Strip, Slide-Over Briefing Drawer & "
                                        + "3-Speed Autonomy Dial (Advisor / Co-Pilot / Autopilot)",
                                "2-Week Sprint & Test Cycles (Cycle 1 -> In-Sprint Regression -> Close Sprint & Ship "
                                        + "-> Production Shipped Regression)",
                                "Dedicated Regression Pack page grouped by capability with 1-click Full / In-Sprint / "
                                        + "Shipped runs",
                                "Dedicated Self-Healing Workbench with inline Fix & Verify progress bar (separated "
                                        + "from Failure Triage) & calm readable UI"
                        )
                ),
                new RoadmapMilestone(
                        "v2701.2",
                        "The Conductor v2: Bulk Auto-Heal, Blast-Radius Breaker & AI Triage",
                        "SHIPPED",
                        "Jan 2027",
                        List.of(
                                "Bulk Locator Grouping & Confidence-Gated Auto-Heal (>=90% bulk patch)",
                                "Blast-Radius Circuit Breaker (>=30% limit halts auto-healing on outages)",
                                "Ask-Conductor Root-Cause Assistant & Hardened Step Recommender",
                                "Scheduled Daily Morning Briefs, Latency Drift & Quality Certificates"
                        )
                ),
                new RoadmapMilestone(
                        "v2701.3",
                        "The Conductor — Final Edition (Sweep, Drift Sensors & Closed-Loop Tickets)",
                        "SHIPPED",
                        "Jan 2027 (Current)",
                        List.of(
                                "1-Click Run Conductor Sweep & Export/Import Policy JSON for team Git sharing",
                                "Quality Gate Drift Sensors (WCAG + Visual diff) in alerts & Certificate",
                                "Git-Diff Smart Impact Hook surfacing 1-click Run Impacted Slice in Conductor",
                                "Owner (@handle) & Ticket (JIRA-123) Closed-Loop Quarantine Graduation tracking"
                        )
                ),
                new RoadmapMilestone(
                        "v2702.1",
                        "Enterprise Team Governance & Performance Trend Alerts",
                        "UP_NEXT",
                        "Feb 2027 (Up Next)",
                        List.of(
                                "Multi-user Role-Based Access Control (Admin / QA Lead / Viewer)",
                                "Immutable compliance audit trail & signed PDF release certificates",
                                "Automated latency & memory regression alerts across builds"
                        )
                ),
                new RoadmapMilestone(
                        "v2703.1",
                        "Bi-Directional Jira, Linear & Azure DevOps Sync",
                        "VISION",
                        "Mar 2027",
                        List.of(
                                "1-click bug filing directly from Failure Evidence with screenshots & XHR logs",
                                "Auto-comment & auto-resolve linked bug tickets when regression tests pass",
                                "Live sprint board traceability synced directly with Release Lifecycle stages"
                        )
                ),
                new RoadmapMilestone(
                        "v2704.1",
                        "Autonomous AI Exploratory Crawler",
                        "VISION",
                        "Apr 2027",
                        List.of(
                                "Point Aegis at any staging URL with zero stories written to crawl live flows",
                                "Automatically detects broken buttons, HTTP 5xx errors, JS crashes & dead links",
                                "Drafts executable regression .feature files from discovered user journeys"
                        )
                ),
                new RoadmapMilestone(
                        "v2705.1",
                        "Native Mobile App Testing (iOS & Android — Engine #6)",
                        "VISION",
                        "May 2027",
                        List.of(
                                "Appium & Maestro native mobile execution alongside existing web & API engines",
                                "Local iOS Simulator / Android Emulator support plus BrowserStack & Sauce Labs grids",
                                "Unified filmstrip, failure evidence & self-healing across mobile and web"
                        )
                ),
                new RoadmapMilestone(
                        "v2706.1",
                        "Full-Scale Load & Stress Testing (k6 / Gatling Bridge)",
                        "VISION",
                        "Jun 2027",
                        List.of(
                                "Convert functional API or browser journeys into 500+ virtual-user load tests",
                                "p95 / p99 latency & error-rate budgets enforced in GitHub PR Quality Gates",
                                "Automated performance degradation alerts across release history"
                        )
                ),
                new RoadmapMilestone(
                        "v2707.1",
                        "Distributed Multi-Machine Worker Cluster",
                        "VISION",
                        "Q3 2027",
                        List.of(
                                "Connect spare Macs, Linux boxes or Docker worker nodes to one Aegis Coordinator",
                                "Elastic cross-node sharding to run 500+ test regression suites in minutes",
                                "Live cluster topology & node health telemetry on the Execution Canvas"
                        )
                ),
                new RoadmapMilestone(
                        "v2708.1",
                        "Enterprise SSO (OIDC / SAML) & Plugin Marketplace SDK",
                        "VISION",
                        "Q3–Q4 2027",
                        List.of(
                                "Single Sign-On via Okta, Microsoft Entra ID & Google Workspace (OIDC / SAML)",
                                "Open Plugin SDK for custom engines, reporters, data generators & hooks",
                                "Community & private enterprise plugin registry for zero-fork extensibility"
                        )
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
