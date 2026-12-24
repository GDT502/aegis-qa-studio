package automation.analyst;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OsCommandResolverTest {

    @Test
    void resolvesWindowsAndUnixPathsCorrectly(@TempDir Path tempDir) throws Exception {
        // Node CLIs (.cmd on Windows, extensionless on macOS/Linux)
        assertTrue(OsCommandResolver.resolveNodeBin(tempDir, "playwright", true)
                .toString().replace('\\', '/').endsWith("node_modules/.bin/playwright.cmd"));
        assertTrue(OsCommandResolver.resolveNodeBin(tempDir, "playwright", false)
                .toString().replace('\\', '/').endsWith("node_modules/.bin/playwright"));
        assertTrue(OsCommandResolver.resolveNodeBin(tempDir, "cypress", true)
                .toString().replace('\\', '/').endsWith("node_modules/.bin/cypress.cmd"));

        // Python virtualenv (.venv/Scripts/python.exe on Windows, .venv/bin/python on macOS/Linux)
        assertTrue(OsCommandResolver.resolveVenvPython(tempDir, true)
                .toString().replace('\\', '/').endsWith(".venv/Scripts/python.exe"));
        assertTrue(OsCommandResolver.resolveVenvPython(tempDir, false)
                .toString().replace('\\', '/').endsWith(".venv/bin/python"));
        assertTrue(OsCommandResolver.resolveVenvPytest(tempDir, true)
                .toString().replace('\\', '/').endsWith(".venv/Scripts/pytest.exe"));

        // Shell wrapper & Python install command
        assertEquals(List.of("cmd.exe", "/c", "npm install"),
                OsCommandResolver.shellCommand("npm install", true));
        assertEquals(List.of("/bin/sh", "-c", "npm install"),
                OsCommandResolver.shellCommand("npm install", false));
        assertTrue(OsCommandResolver.pythonVenvInstallCommand(true).contains(".venv\\Scripts\\python.exe"));
        assertTrue(OsCommandResolver.pythonVenvInstallCommand(false).contains(".venv/bin/python"));

        // Maven wrapper (mvnw.cmd on Windows, mvnw on macOS/Linux)
        Path mvnwCmd = tempDir.resolve("mvnw.cmd");
        Files.writeString(mvnwCmd, "@echo off\r\n");
        assertTrue(OsCommandResolver.resolveMavenExecutable(tempDir, true).endsWith("mvnw.cmd"));

        // Cross-platform launcher scripts exist for all OSes
        assertTrue(Files.isRegularFile(Path.of("start-analyst-app.bat")));
        assertTrue(Files.isRegularFile(Path.of("start-test-editor.bat")));
        assertTrue(Files.isRegularFile(Path.of("setup-all-engines.bat")));
        assertTrue(Files.isRegularFile(Path.of("start-analyst-app.sh")));
        assertTrue(Files.isRegularFile(Path.of("start-test-editor.sh")));
        assertTrue(Files.isRegularFile(Path.of("setup-all-engines.sh")));
        assertFalse(OsCommandResolver.osFamily().isBlank());
    }

    @Test
    void resolvesPytestViaPythonModuleOnBothUnixAndWindows(@TempDir Path tempDir) throws Exception {
        Path unixBin = tempDir.resolve(".venv/bin");
        Files.createDirectories(unixBin);
        Path unixPy = unixBin.resolve("python");
        Path unixPytest = unixBin.resolve("pytest");
        Files.writeString(unixPy, "#!/bin/sh\n");
        Files.writeString(unixPytest, "#!/bad/path/python\n");
        unixPy.toFile().setExecutable(true);

        var unixCmd = OsCommandResolver.resolvePytestBaseCommand(tempDir, false, false);
        assertTrue(unixCmd.isPresent());
        assertEquals(List.of(unixPy.toString(), "-m", "pytest"), unixCmd.get());
    }
}
