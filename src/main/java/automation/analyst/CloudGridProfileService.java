package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

public final class CloudGridProfileService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path stateFile;
    private volatile String activeProviderId = "local";
    private volatile String activeMatrixId = "local-firefox";
    private volatile String customRemoteHubUrl = "http://localhost:4444/wd/hub";

    public CloudGridProfileService(Path projectRoot) {
        this.stateFile = projectRoot.toAbsolutePath().normalize().resolve("target/cloud-grid-state.json");
        loadState();
    }

    public record CloudGridProvider(
            String id,
            String name,
            String hubTemplate,
            String requiredEnvVars,
            boolean credentialsConfigured,
            String statusNote) {
    }

    public record DeviceMatrixPreset(
            String id,
            String label,
            String os,
            String browser,
            String deviceType) {
    }

    public record CloudGridSnapshot(
            String activeProviderId,
            String activeMatrixId,
            String customRemoteHubUrl,
            String resolvedCliFlags,
            List<CloudGridProvider> providers,
            List<DeviceMatrixPreset> matrices) {
    }

    private record PersistedGrid(String activeProviderId, String activeMatrixId, String customRemoteHubUrl) {
    }

    public synchronized CloudGridSnapshot snapshot() {
        List<CloudGridProvider> providers = buildProviders();
        List<DeviceMatrixPreset> matrices = defaultMatrices();
        String flags = buildCliFlags(activeProviderId, activeMatrixId, customRemoteHubUrl);
        return new CloudGridSnapshot(
                activeProviderId,
                activeMatrixId,
                customRemoteHubUrl,
                flags,
                providers,
                matrices
        );
    }

    public synchronized CloudGridSnapshot select(String providerId, String matrixId, String remoteUrl) {
        if (providerId != null && !providerId.isBlank()) {
            this.activeProviderId = normalizeProvider(providerId);
        }
        if (matrixId != null && !matrixId.isBlank()) {
            this.activeMatrixId = matrixId.trim();
        }
        if (remoteUrl != null && !remoteUrl.isBlank()) {
            String validated = LivePageInspector.validateUrl(remoteUrl);
            if (!validated.matches("^https?://[A-Za-z0-9._:/-]+$")) {
                throw new IllegalArgumentException("Remote Grid Hub URL contains disallowed shell characters.");
            }
            this.customRemoteHubUrl = validated;
        }
        persistState();
        return snapshot();
    }

    public static String buildCliFlags(String providerId, String matrixId, String customHub) {
        String provider = normalizeProvider(providerId);
        DeviceMatrixPreset matrix = defaultMatrices().stream()
                .filter(m -> m.id().equals(matrixId))
                .findFirst()
                .orElse(defaultMatrices().get(0));

        return switch (provider) {
            case "browserstack" -> "-Denvironment=remote -Dwebdriver.driver=remote "
                    + "-Dwebdriver.remote.url=https://${BROWSERSTACK_USERNAME}:${BROWSERSTACK_ACCESS_KEY}"
                    + "@hub-cloud.browserstack.com/wd/hub "
                    + "-Dwebdriver.remote.os=\"" + matrix.os() + "\" "
                    + "-Dwebdriver.remote.driver=" + matrix.browser();
            case "saucelabs" -> "-Denvironment=remote -Dwebdriver.driver=remote "
                    + "-Dwebdriver.remote.url=https://${SAUCE_USERNAME}:${SAUCE_ACCESS_KEY}"
                    + "@ondemand.us-west-1.saucelabs.com/wd/hub "
                    + "-Dwebdriver.remote.os=\"" + matrix.os() + "\" "
                    + "-Dwebdriver.remote.driver=" + matrix.browser();
            case "lambdatest" -> "-Denvironment=remote -Dwebdriver.driver=remote "
                    + "-Dwebdriver.remote.url=https://${LT_USERNAME}:${LT_ACCESS_KEY}"
                    + "@hub.lambdatest.com/wd/hub "
                    + "-Dwebdriver.remote.os=\"" + matrix.os() + "\" "
                    + "-Dwebdriver.remote.driver=" + matrix.browser();
            case "remote-grid" -> "-Denvironment=remote -Dwebdriver.driver=remote "
                    + "-Dwebdriver.remote.url=" + (customHub == null || customHub.isBlank()
                    ? "http://localhost:4444/wd/hub" : customHub)
                    + " -Dwebdriver.remote.driver=" + matrix.browser();
            default -> "-Denvironment=" + ("firefox".equals(matrix.browser()) ? "firefox" : "chrome");
        };
    }

    private List<CloudGridProvider> buildProviders() {
        boolean bsOk = hasEnv("BROWSERSTACK_USERNAME") && hasEnv("BROWSERSTACK_ACCESS_KEY");
        boolean sauceOk = hasEnv("SAUCE_USERNAME") && hasEnv("SAUCE_ACCESS_KEY");
        boolean ltOk = hasEnv("LT_USERNAME") && hasEnv("LT_ACCESS_KEY");
        return List.of(
                new CloudGridProvider("local", "Local Browser ($0)", "local://native-driver",
                        "None required", true, "Fastest local execution (zero cloud cost)."),
                new CloudGridProvider("browserstack", "BrowserStack Automate",
                        "https://hub-cloud.browserstack.com/wd/hub",
                        "BROWSERSTACK_USERNAME, BROWSERSTACK_ACCESS_KEY", bsOk,
                        bsOk ? "Credentials detected in environment."
                                : "Export BROWSERSTACK_USERNAME & BROWSERSTACK_ACCESS_KEY to execute."),
                new CloudGridProvider("saucelabs", "Sauce Labs Cloud",
                        "https://ondemand.us-west-1.saucelabs.com/wd/hub",
                        "SAUCE_USERNAME, SAUCE_ACCESS_KEY", sauceOk,
                        sauceOk ? "Credentials detected in environment."
                                : "Export SAUCE_USERNAME & SAUCE_ACCESS_KEY to execute."),
                new CloudGridProvider("lambdatest", "LambdaTest HyperGrid",
                        "https://hub.lambdatest.com/wd/hub",
                        "LT_USERNAME, LT_ACCESS_KEY", ltOk,
                        ltOk ? "Credentials detected in environment."
                                : "Export LT_USERNAME & LT_ACCESS_KEY to execute."),
                new CloudGridProvider("remote-grid", "Self-Hosted Selenium Grid (Docker/K8s)",
                        customRemoteHubUrl,
                        "Optional GRID_URL", true,
                        "Point to AWS/Azure/GCP Kubernetes or Docker Selenium Grid.")
        );
    }

    private static List<DeviceMatrixPreset> defaultMatrices() {
        return List.of(
                new DeviceMatrixPreset("local-firefox", "Desktop • Firefox", "macOS", "firefox", "desktop"),
                new DeviceMatrixPreset("macos-chrome", "macOS Sonoma • Chrome", "OS X", "chrome", "desktop"),
                new DeviceMatrixPreset("win11-edge", "Windows 11 • Edge", "Windows 11", "edge", "desktop"),
                new DeviceMatrixPreset("ios-safari", "iPhone 15 Pro • Safari", "iOS 17", "safari", "mobile"),
                new DeviceMatrixPreset("android-chrome", "Pixel 8 • Chrome", "Android 14", "chrome", "mobile")
        );
    }

    private static String normalizeProvider(String raw) {
        if (raw == null) {
            return "local";
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "browserstack", "saucelabs", "lambdatest", "remote-grid" -> raw.trim().toLowerCase(Locale.ROOT);
            default -> "local";
        };
    }

    private static boolean hasEnv(String name) {
        String val = System.getenv(name);
        return val != null && !val.isBlank();
    }

    private void loadState() {
        if (Files.isRegularFile(stateFile)) {
            try {
                PersistedGrid p = GSON.fromJson(
                        Files.readString(stateFile, StandardCharsets.UTF_8), PersistedGrid.class);
                if (p != null) {
                    this.activeProviderId = normalizeProvider(p.activeProviderId());
                    if (p.activeMatrixId() != null && !p.activeMatrixId().isBlank()) {
                        this.activeMatrixId = p.activeMatrixId();
                    }
                    if (p.customRemoteHubUrl() != null && !p.customRemoteHubUrl().isBlank()) {
                        this.customRemoteHubUrl = p.customRemoteHubUrl();
                    }
                }
            } catch (Exception ignored) {
                // Keep defaults.
            }
        }
    }

    private void persistState() {
        try {
            Files.createDirectories(stateFile.getParent());
            Files.writeString(stateFile, GSON.toJson(new PersistedGrid(
                    activeProviderId, activeMatrixId, customRemoteHubUrl)), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Non-fatal persistence error.
        }
    }
}
