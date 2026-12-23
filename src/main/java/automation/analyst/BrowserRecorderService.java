package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BrowserRecorderService {

    private static final Gson GSON = new Gson();
    private static final Path HOMEBREW_JDK =
            Path.of("/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home");

    private final Path projectRoot;
    private final List<RecordedAction> actions = new CopyOnWriteArrayList<>();
    private final AtomicBoolean recording = new AtomicBoolean(false);
    private volatile Process activeProcess;
    private volatile String activeUrl = "https://www.saucedemo.com";
    private volatile String statusMessage = "Idle — click Launch Live Firefox Recorder or Record Sample Flow.";

    public BrowserRecorderService(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record RecordedAction(
            int stepNumber,
            String timestamp,
            String action,
            String selector,
            String label,
            String tag,
            String value,
            String url) {
    }

    public record RecorderSnapshot(
            boolean recording,
            String targetUrl,
            String statusMessage,
            int actionCount,
            List<RecordedAction> actions,
            String generatedFeature,
            String generatedScreenplayJava,
            String recommendedFilename) {
    }

    private record RawEvent(
            String action,
            String selector,
            String label,
            String tag,
            String value,
            String url) {
    }

    public synchronized RecorderSnapshot startLiveRecording(String rawUrl) {
        if (recording.get()) {
            return snapshot();
        }
        String url = LivePageInspector.validateUrl(rawUrl);
        this.activeUrl = url;
        this.actions.clear();
        try {
            String cp = ensureTestClasspath();
            ProcessBuilder pb = new ProcessBuilder(
                    resolveJavaExecutable(),
                    "-cp",
                    cp,
                    "automation.support.LiveRecorderMain",
                    url
            );
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            configureJavaEnv(pb);
            Process proc = pb.start();
            this.activeProcess = proc;
            this.recording.set(true);
            this.statusMessage = "Recording live in Firefox on " + url + " — interact with the page!";

            Thread readerThread = new Thread(() -> streamRecorderOutput(proc), "browser-recorder-reader");
            readerThread.setDaemon(true);
            readerThread.start();
            return snapshot();
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            this.recording.set(false);
            this.statusMessage = "Could not launch Firefox recorder: " + e.getMessage();
            return snapshot();
        }
    }

    public synchronized RecorderSnapshot stopRecording() {
        Process proc = this.activeProcess;
        this.activeProcess = null;
        this.recording.set(false);
        if (proc != null && proc.isAlive()) {
            proc.destroy();
            try {
                if (!proc.waitFor(2, TimeUnit.SECONDS)) {
                    proc.destroyForcibly();
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                proc.destroyForcibly();
            }
        }
        this.statusMessage = actions.isEmpty()
                ? "Recorder stopped (0 actions captured)."
                : "Recorder stopped — " + actions.size() + " action(s) compiled to Gherkin & Screenplay!";
        return snapshot();
    }

    public synchronized RecorderSnapshot clearActions() {
        actions.clear();
        statusMessage = "Cleared recorded steps.";
        return snapshot();
    }

    public synchronized RecorderSnapshot recordSampleCheckoutFlow(String rawUrl) {
        String url = (rawUrl == null || rawUrl.isBlank())
                ? "https://www.saucedemo.com" : LivePageInspector.validateUrl(rawUrl);
        this.activeUrl = url;
        actions.clear();
        addAction("NAVIGATE", "", "SauceDemo Login Page", "page", url, url);
        addAction("TYPE", "[data-test='username']", "Username field", "input", "standard_user", url);
        addAction("TYPE", "[data-test='password']", "Password field", "input", "secret_sauce", url);
        addAction("CLICK", "[data-test='login-button']", "Login button", "input", "", url);
        addAction("CLICK", "[data-test='add-to-cart-sauce-labs-backpack']",
                "Add Sauce Labs Backpack", "button", "", url + "/inventory.html");
        addAction("CLICK", "[data-test='shopping-cart-link']",
                "Shopping Cart link", "a", "", url + "/inventory.html");
        addAction("CLICK", "[data-test='checkout']", "Checkout button", "button", "", url + "/cart.html");
        statusMessage = "Captured 7 interactive actions and synthesized Gherkin + Screenplay targets.";
        return snapshot();
    }

    public synchronized RecorderSnapshot addManualAction(
            String action, String selector, String label, String value, String url) {
        addAction(action, selector, label, "element", value, url == null || url.isBlank() ? activeUrl : url);
        statusMessage = "Added step #" + actions.size() + " (" + action + ").";
        return snapshot();
    }

    public RecorderSnapshot snapshot() {
        List<RecordedAction> list = new ArrayList<>(actions);
        String feature = generateFeature(activeUrl, list);
        String javaCode = generateScreenplayJava(list);
        return new RecorderSnapshot(
                recording.get(),
                activeUrl,
                statusMessage,
                list.size(),
                list,
                feature,
                javaCode,
                "recorded_user_journey.feature"
        );
    }

    static String generateFeature(String startUrl, List<RecordedAction> steps) {
        StringBuilder sb = new StringBuilder();
        sb.append("@recorded @ready-for-qa\n");
        sb.append("Feature: Recorded browser user journey\n");
        sb.append("  Captured interactively via Aegis QA Click-to-Gherkin Recorder\n\n");
        sb.append("  Scenario: Verify recorded user flow on ").append(shortHost(startUrl)).append("\n");

        if (steps.isEmpty()) {
            sb.append("    Given Sarah opens \"").append(startUrl).append("\"\n");
            sb.append("    # Click around in Live Firefox Recorder to capture real steps here\n");
            return sb.toString();
        }

        boolean firstGiven = true;
        for (RecordedAction act : steps) {
            String keyword = firstGiven ? "Given" : "When";
            firstGiven = false;
            String sel = (act.selector() != null && !act.selector().isBlank())
                    ? act.selector() : cleanLabel(act.label(), act.selector());
            switch (act.action().toUpperCase(Locale.ROOT)) {
                case "NAVIGATE" -> sb.append("    ").append(keyword)
                        .append(" Sarah opens recorded URL \"").append(act.url()).append("\"\n");
                case "TYPE" -> sb.append("    ").append(keyword)
                        .append(" she types \"").append(escapeQuotes(act.value()))
                        .append("\" into recorded selector \"").append(escapeQuotes(sel)).append("\"\n");
                case "SELECT" -> sb.append("    ").append(keyword)
                        .append(" she selects \"").append(escapeQuotes(act.value()))
                        .append("\" in recorded selector \"").append(escapeQuotes(sel)).append("\"\n");
                default -> sb.append("    ").append(keyword)
                        .append(" she clicks recorded selector \"").append(escapeQuotes(sel)).append("\"\n");
            }
        }
        String lastUrl = steps.get(steps.size() - 1).url();
        sb.append("    Then the recorded browser URL should contain \"")
                .append(shortPathOrHost(lastUrl)).append("\"\n");
        return sb.toString();
    }

    static String generateScreenplayJava(List<RecordedAction> steps) {
        Map<String, String> uniqueTargets = new LinkedHashMap<>();
        for (RecordedAction act : steps) {
            if (act.selector() != null && !act.selector().isBlank()) {
                String constName = toConstantName(cleanLabel(act.label(), act.selector()));
                uniqueTargets.putIfAbsent(constName, act.selector());
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("package automation.ui;\n\n");
        sb.append("import net.serenitybdd.screenplay.targets.Target;\n");
        sb.append("import org.openqa.selenium.By;\n\n");
        sb.append("public final class RecordedJourneyPage {\n\n");
        sb.append("    private RecordedJourneyPage() {\n    }\n\n");
        if (uniqueTargets.isEmpty()) {
            sb.append("    // Record clicks or inputs to generate Screenplay Target locators\n");
        } else {
            for (Map.Entry<String, String> entry : uniqueTargets.entrySet()) {
                String readable = entry.getKey().toLowerCase(Locale.ROOT).replace('_', ' ');
                sb.append("    public static final Target ").append(entry.getKey())
                        .append(" = Target.the(\"").append(readable).append("\")\n")
                        .append("            .located(By.cssSelector(\"")
                        .append(entry.getValue().replace("\"", "\\\"")).append("\"));\n\n");
            }
        }
        sb.append("}\n");
        return sb.toString();
    }

    private void streamRecorderOutput(Process proc) {
        try (BufferedReader reader = new BufferedReader(
                new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("REC_EVENT:")) {
                    String json = line.substring("REC_EVENT:".length()).trim();
                    try {
                        RawEvent evt = GSON.fromJson(json, RawEvent.class);
                        if (evt != null && evt.action() != null) {
                            addAction(evt.action(), evt.selector(), evt.label(), evt.tag(), evt.value(), evt.url());
                        }
                    } catch (JsonParseException ignored) {
                        // Skip malformed telemetry lines.
                    }
                }
            }
        } catch (IOException ignored) {
            // Stream closed on process stop.
        } finally {
            recording.set(false);
            activeProcess = null;
            if (actions.isEmpty()) {
                statusMessage = "Firefox recorder closed.";
            } else {
                statusMessage = "Recording finished — captured " + actions.size() + " step(s).";
            }
        }
    }

    private void addAction(String action, String selector, String label, String tag, String value, String url) {
        int nextNum = actions.size() + 1;
        actions.add(new RecordedAction(
                nextNum,
                Instant.now().toString(),
                action == null ? "CLICK" : action.toUpperCase(Locale.ROOT),
                selector == null ? "" : selector,
                label == null ? "" : label,
                tag == null ? "element" : tag,
                value == null ? "" : value,
                url == null ? activeUrl : url
        ));
    }

    private String ensureTestClasspath() throws IOException, InterruptedException {
        Path cpFile = projectRoot.resolve("target/test-classpath.txt");
        Path mainClass = projectRoot.resolve("target/test-classes/automation/support/LiveRecorderMain.class");
        if (!Files.isRegularFile(cpFile) || !Files.isRegularFile(mainClass)) {
            ProcessBuilder pb = new ProcessBuilder(
                    "mvn", "--batch-mode", "test-compile", "dependency:build-classpath",
                    "-Dmdep.outputFile=target/test-classpath.txt",
                    "-DincludeScope=test", "-Dcheckstyle.skip=true"
            );
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            configureJavaEnv(pb);
            Process p = pb.start();
            p.getInputStream().readAllBytes();
            p.waitFor(60, TimeUnit.SECONDS);
        }
        String deps = Files.readString(cpFile, StandardCharsets.UTF_8).trim();
        String sep = File.pathSeparator;
        return projectRoot.resolve("target/test-classes") + sep
                + projectRoot.resolve("target/classes") + sep + deps;
    }

    private static String cleanLabel(String label, String selector) {
        if (label != null && !label.isBlank()) {
            return label.trim();
        }
        return selector == null || selector.isBlank() ? "element" : selector.trim();
    }

    private static String toConstantName(String raw) {
        String upper = raw.toUpperCase(Locale.ROOT)
                .replaceAll("[^A-Z0-9]+", "_")
                .replaceAll("^_+|_+$", "");
        if (upper.isEmpty()) {
            return "RECORDED_TARGET";
        }
        if (Character.isDigit(upper.charAt(0))) {
            return "EL_" + upper;
        }
        return upper.length() > 36 ? upper.substring(0, 36) : upper;
    }

    private static String shortHost(String url) {
        if (url == null || url.isBlank()) {
            return "target application";
        }
        return url.replaceFirst("^https?://", "").replaceFirst("/.*$", "");
    }

    private static String shortPathOrHost(String url) {
        if (url == null || url.isBlank()) {
            return "/";
        }
        String noScheme = url.replaceFirst("^https?://", "");
        int slash = noScheme.indexOf('/');
        return slash >= 0 && slash < noScheme.length() - 1 ? noScheme.substring(slash) : noScheme;
    }

    private static String escapeQuotes(String s) {
        return s == null ? "" : s.replace("\"", "'");
    }

    private static String resolveJavaExecutable() {
        Path homebrewJava = HOMEBREW_JDK.resolve("bin/java");
        if (Files.isExecutable(homebrewJava)) {
            return homebrewJava.toString();
        }
        String javaHome = System.getProperty("java.home", "");
        if (!javaHome.isBlank()) {
            Path homeJava = Path.of(javaHome, "bin", "java");
            if (Files.isExecutable(homeJava)) {
                return homeJava.toString();
            }
        }
        return "java";
    }

    private static void configureJavaEnv(ProcessBuilder pb) {
        if ((pb.environment().get("JAVA_HOME") == null || pb.environment().get("JAVA_HOME").isBlank())
                && Files.isDirectory(HOMEBREW_JDK)) {
            pb.environment().put("JAVA_HOME", HOMEBREW_JDK.toString());
            String existingPath = pb.environment().getOrDefault("PATH", "");
            pb.environment().put("PATH", HOMEBREW_JDK.resolve("bin") + ":" + existingPath);
        }
    }
}
