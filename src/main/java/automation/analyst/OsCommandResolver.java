package automation.analyst;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * Central cross-platform OS command, binary, virtualenv, and path resolver supporting
 * Windows, macOS, and Linux natively with zero Unix-only path assumptions.
 */
public final class OsCommandResolver {

    private static final String OS_NAME = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    private static final boolean WINDOWS = OS_NAME.contains("win");
    private static final boolean MAC = OS_NAME.contains("mac");
    private static final Path BREW_JAVA_HOME =
            Path.of("/opt/homebrew/opt/openjdk/libexec/openjdk.jdk/Contents/Home");

    private OsCommandResolver() {
    }

    public static boolean isWindows() {
        return WINDOWS;
    }

    public static boolean isMac() {
        return MAC;
    }

    public static boolean isLinux() {
        return !WINDOWS && !MAC;
    }

    public static String osFamily() {
        return WINDOWS ? "Windows" : (MAC ? "macOS" : "Linux");
    }

    public static String resolveJavaBinary() {
        return resolveJavaBinary(WINDOWS);
    }

    static String resolveJavaBinary(boolean windows) {
        String exe = windows ? "java.exe" : "java";
        String javaHome = System.getProperty("java.home");
        if (javaHome != null && !javaHome.isBlank()) {
            Path candidate = Path.of(javaHome, "bin", exe);
            if (Files.isRegularFile(candidate)) {
                return candidate.toString();
            }
        }
        if (!windows && Files.isExecutable(BREW_JAVA_HOME.resolve("bin/java"))) {
            return BREW_JAVA_HOME.resolve("bin/java").toString();
        }
        return exe;
    }

    public static Path resolveNodeBin(Path projectRoot, String toolName) {
        return resolveNodeBin(projectRoot, toolName, WINDOWS);
    }

    static Path resolveNodeBin(Path projectRoot, String toolName, boolean windows) {
        String name = windows ? toolName + ".cmd" : toolName;
        return projectRoot.resolve("node_modules").resolve(".bin").resolve(name);
    }

    public static boolean isNodeToolInstalled(Path projectRoot, String toolName) {
        Path bin = resolveNodeBin(projectRoot, toolName);
        return isRunnableFile(bin);
    }

    public static Path resolveVenvPython(Path projectRoot) {
        return resolveVenvPython(projectRoot, WINDOWS);
    }

    static Path resolveVenvPython(Path projectRoot, boolean windows) {
        return windows
                ? projectRoot.resolve(".venv").resolve("Scripts").resolve("python.exe")
                : projectRoot.resolve(".venv").resolve("bin").resolve("python");
    }

    public static Path resolveVenvPytest(Path projectRoot) {
        return resolveVenvPytest(projectRoot, WINDOWS);
    }

    static Path resolveVenvPytest(Path projectRoot, boolean windows) {
        return windows
                ? projectRoot.resolve(".venv").resolve("Scripts").resolve("pytest.exe")
                : projectRoot.resolve(".venv").resolve("bin").resolve("pytest");
    }

    public static Optional<List<String>> resolvePytestBaseCommand(Path projectRoot, boolean allowPathFallback) {
        return resolvePytestBaseCommand(projectRoot, allowPathFallback, WINDOWS);
    }

    static Optional<List<String>> resolvePytestBaseCommand(
            Path projectRoot, boolean allowPathFallback, boolean windows) {
        Path venvPython = resolveVenvPython(projectRoot, windows);
        Path venvPytest = resolveVenvPytest(projectRoot, windows);
        if (isRunnableFile(venvPython, windows) && Files.exists(venvPytest)) {
            return Optional.of(List.of(venvPython.toString(), "-m", "pytest"));
        }
        if (isRunnableFile(venvPytest, windows)) {
            return Optional.of(List.of(venvPytest.toString()));
        }
        if (allowPathFallback && isBinaryOnPath("pytest")) {
            return Optional.of(List.of("pytest"));
        }
        return Optional.empty();
    }

    public static String resolveSystemPython(Path projectRoot) {
        Path venvPy = resolveVenvPython(projectRoot);
        if (isRunnableFile(venvPy)) {
            return venvPy.toString();
        }
        if (WINDOWS) {
            String py = resolveBinaryOnPath("python");
            return py.isEmpty() ? "python" : py;
        }
        String py3 = resolveBinaryOnPath("python3");
        if (!py3.isEmpty()) {
            return py3;
        }
        String py = resolveBinaryOnPath("python");
        return py.isEmpty() ? "python3" : py;
    }

    public static String resolveMavenExecutable(Path projectRoot) {
        return resolveMavenExecutable(projectRoot, WINDOWS);
    }

    static String resolveMavenExecutable(Path projectRoot, boolean windows) {
        Path wrapper = projectRoot.resolve(windows ? "mvnw.cmd" : "mvnw");
        if (isRunnableFile(wrapper, windows)) {
            return wrapper.toAbsolutePath().toString();
        }
        String onPath = resolveBinaryOnPath("mvn");
        return onPath.isEmpty() ? (windows ? "mvn.cmd" : "mvn") : onPath;
    }

    public static List<String> shellCommand(String command) {
        return shellCommand(command, WINDOWS);
    }

    static List<String> shellCommand(String command, boolean windows) {
        return windows
                ? List.of("cmd.exe", "/c", command)
                : List.of("/bin/sh", "-c", command);
    }

    public static String pythonVenvInstallCommand() {
        return pythonVenvInstallCommand(WINDOWS);
    }

    static String pythonVenvInstallCommand(boolean windows) {
        if (windows) {
            return "python -m venv .venv && .venv\\Scripts\\python.exe -m pip install --upgrade pip "
                    + "&& .venv\\Scripts\\python.exe -m pip install -r pytest-tests\\requirements.txt "
                    + "&& .venv\\Scripts\\python.exe -m playwright install firefox";
        }
        return "python3 -m venv .venv && .venv/bin/python -m pip install --upgrade pip "
                + "&& .venv/bin/python -m pip install -r pytest-tests/requirements.txt "
                + "&& .venv/bin/python -m playwright install firefox";
    }

    public static boolean isBinaryOnPath(String binary) {
        return !resolveBinaryOnPath(binary).isEmpty();
    }

    public static String resolveBinaryOnPath(String binary) {
        if (binary == null || binary.isBlank()) {
            return "";
        }
        List<String> names = WINDOWS
                ? List.of(binary, binary + ".exe", binary + ".cmd", binary + ".bat")
                : List.of(binary);

        if (!WINDOWS) {
            for (String dir : List.of(
                    "/opt/homebrew/opt/openjdk/bin",
                    "/opt/homebrew/bin",
                    "/usr/local/bin",
                    "/usr/bin",
                    "/bin")) {
                for (String n : names) {
                    Path p = Path.of(dir, n);
                    if (isRunnableFile(p)) {
                        return p.toString();
                    }
                }
            }
        }

        String envPath = System.getenv("PATH");
        if (envPath != null && !envPath.isBlank()) {
            for (String dir : envPath.split(java.util.regex.Pattern.quote(File.pathSeparator))) {
                if (dir.isBlank()) {
                    continue;
                }
                for (String n : names) {
                    try {
                        Path p = Path.of(dir.trim(), n);
                        if (isRunnableFile(p)) {
                            return p.toString();
                        }
                    } catch (Exception ignored) {
                        // Ignore malformed PATH entry
                    }
                }
            }
        }
        return "";
    }

    public static void enrichProcessEnvironment(Map<String, String> env) {
        if (env == null || WINDOWS) {
            return;
        }
        String curPath = env.getOrDefault("PATH", "");
        String prefix = "/opt/homebrew/opt/openjdk/bin:/opt/homebrew/bin:/usr/local/bin";
        if (!curPath.contains("/opt/homebrew/bin")) {
            env.put("PATH", curPath.isBlank() ? prefix : prefix + ":" + curPath);
        }
        if (Files.isDirectory(BREW_JAVA_HOME)
                && (env.get("JAVA_HOME") == null || env.get("JAVA_HOME").isBlank())) {
            env.put("JAVA_HOME", BREW_JAVA_HOME.toString());
        }
    }

    /**
     * Links a read-only asset into a shadow workspace in a cross-platform way:
     * - macOS/Linux: POSIX symbolic link
     * - Windows: tries symbolic link, falls back to unprivileged NTFS Directory Junction (mklink /J)
     *   for directories, or file copy for individual files.
     */
    public static void linkOrCopyReadOnlyAsset(Path linkPath, Path targetPath) throws IOException {
        try {
            Files.createSymbolicLink(linkPath, targetPath);
            return;
        } catch (IOException | UnsupportedOperationException ignored) {
            // Expected on Windows without Developer Mode / Administrator privilege
        }
        if (WINDOWS && Files.isDirectory(targetPath)) {
            try {
                Process p = new ProcessBuilder(
                        "cmd.exe", "/c", "mklink", "/J",
                        linkPath.toAbsolutePath().toString(),
                        targetPath.toAbsolutePath().toString())
                        .redirectErrorStream(true).start();
                p.waitFor(10, TimeUnit.SECONDS);
                if (p.exitValue() == 0 && Files.exists(linkPath)) {
                    return;
                }
            } catch (Exception ignored) {
                if (ignored instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            }
        }
        if (Files.isRegularFile(targetPath)) {
            Files.copy(targetPath, linkPath, StandardCopyOption.REPLACE_EXISTING);
        } else if (Files.isDirectory(targetPath)) {
            copyDirectoryTree(targetPath, linkPath);
        }
    }

    public static boolean isRunnableFile(Path path) {
        return isRunnableFile(path, WINDOWS);
    }

    static boolean isRunnableFile(Path path, boolean windows) {
        if (path == null || !Files.isRegularFile(path)) {
            return false;
        }
        return windows || Files.isExecutable(path);
    }

    private static void copyDirectoryTree(Path src, Path dst) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(dst.resolve(src.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dst.resolve(src.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    public static List<String> buildCommand(String executable, List<String> args) {
        List<String> cmd = new ArrayList<>();
        if (WINDOWS && executable.toLowerCase(Locale.ROOT).endsWith(".cmd")) {
            cmd.add("cmd.exe");
            cmd.add("/c");
        }
        cmd.add(executable);
        cmd.addAll(args);
        return cmd;
    }
}
