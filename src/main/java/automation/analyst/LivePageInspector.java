package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.JsonParseException;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

public final class LivePageInspector {

    private static final Gson GSON = new Gson();
    private static final Path HOMEBREW_JDK =
            Path.of("/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home");

    private final Path projectRoot;

    public LivePageInspector(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
    }

    public record DomElementInfo(
            String tag,
            String dataTest,
            String id,
            String name,
            String ariaLabel,
            String type,
            String text,
            String selector) {
    }

    public record PageInspectionResult(
            boolean success,
            String url,
            String title,
            int elementCount,
            List<DomElementInfo> elements,
            String devContextSnippet,
            String message) {
    }

    private record RawScanPayload(String url, String title, List<DomElementInfo> elements) {
    }

    public PageInspectionResult inspectUrl(String rawUrl, boolean loginAsStandardUser) {
        String url = validateUrl(rawUrl);
        try {
            String classpath = ensureTestClasspath();
            List<String> cmd = List.of(
                    resolveJavaExecutable(),
                    "-cp",
                    classpath,
                    "automation.support.LiveDomScannerMain",
                    url,
                    String.valueOf(loginAsStandardUser)
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(projectRoot.toFile());
            pb.redirectErrorStream(true);
            configureJavaEnv(pb);

            Process proc = pb.start();
            StringBuilder output = new StringBuilder();
            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    output.append(line).append('\n');
                }
            }
            boolean finished = proc.waitFor(45, TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                return new PageInspectionResult(false, url, "", 0, List.of(), "",
                        "Live page inspection timed out after 45 seconds.");
            }
            if (proc.exitValue() != 0) {
                return new PageInspectionResult(false, url, "", 0, List.of(), "",
                        "Browser scan failed: " + extractLastLine(output.toString()));
            }

            RawScanPayload payload = parseScanOutput(output.toString());
            List<DomElementInfo> elements = payload.elements() == null ? List.of() : payload.elements();
            String snippet = formatDevContextSnippet(payload.url(), payload.title(), elements);
            return new PageInspectionResult(
                    true,
                    payload.url(),
                    payload.title(),
                    elements.size(),
                    elements,
                    snippet,
                    "Scanned " + elements.size() + " live interactive element(s) on " + payload.url()
            );
        } catch (IOException | InterruptedException | JsonParseException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new PageInspectionResult(false, url, "", 0, List.of(), "",
                    "Live inspection error: " + e.getMessage());
        }
    }

    static String formatDevContextSnippet(String url, String title, List<DomElementInfo> elements) {
        StringBuilder sb = new StringBuilder();
        sb.append("// Live QA DOM Scan — ").append(title == null ? "" : title)
                .append(" (").append(url == null ? "" : url).append(")\n");
        for (DomElementInfo el : elements) {
            sb.append("<").append(el.tag());
            if (el.dataTest() != null && !el.dataTest().isBlank()) {
                sb.append(" data-test=\"").append(el.dataTest()).append("\"");
            }
            if (el.id() != null && !el.id().isBlank()) {
                sb.append(" id=\"").append(el.id()).append("\"");
            }
            if (el.name() != null && !el.name().isBlank()) {
                sb.append(" name=\"").append(el.name()).append("\"");
            }
            if (el.ariaLabel() != null && !el.ariaLabel().isBlank()) {
                sb.append(" aria-label=\"").append(el.ariaLabel()).append("\"");
            }
            sb.append(">");
            if (el.text() != null && !el.text().isBlank()) {
                sb.append(el.text());
            }
            sb.append("</").append(el.tag()).append(">\n");
        }
        return sb.toString().trim();
    }

    static String validateUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new IllegalArgumentException("Please enter a valid http(s) URL to scan.");
        }
        URI uri = URI.create(rawUrl.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Only http:// and https:// URLs are supported.");
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("URL must contain a valid hostname.");
        }
        return uri.toString();
    }

    private String ensureTestClasspath() throws IOException, InterruptedException {
        Path cpFile = projectRoot.resolve("target/test-classpath.txt");
        Path scannerClass = projectRoot.resolve("target/test-classes/automation/support/LiveDomScannerMain.class");
        if (!Files.isRegularFile(cpFile) || !Files.isRegularFile(scannerClass)) {
            List<String> cmd = List.of(
                    "mvn",
                    "--batch-mode",
                    "test-compile",
                    "dependency:build-classpath",
                    "-Dmdep.outputFile=target/test-classpath.txt",
                    "-DincludeScope=test",
                    "-Dcheckstyle.skip=true"
            );
            ProcessBuilder pb = new ProcessBuilder(cmd);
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

    private static RawScanPayload parseScanOutput(String rawOutput) {
        String startMarker = "===DOM_SCAN_JSON_START===";
        String endMarker = "===DOM_SCAN_JSON_END===";
        int start = rawOutput.indexOf(startMarker);
        int end = rawOutput.indexOf(endMarker);
        if (start < 0 || end <= start) {
            throw new JsonParseException("Scanner did not return DOM JSON markers.");
        }
        String json = rawOutput.substring(start + startMarker.length(), end).trim();
        RawScanPayload payload = GSON.fromJson(json, RawScanPayload.class);
        if (payload == null) {
            return new RawScanPayload("", "", new ArrayList<>());
        }
        return payload;
    }

    private static String extractLastLine(String text) {
        String[] lines = text.trim().split("\\R");
        return lines.length == 0 ? "Unknown error" : lines[lines.length - 1];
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
