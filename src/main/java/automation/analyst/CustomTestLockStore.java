package automation.analyst;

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
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persists the registry of promoted / locked custom test files so Autopilot, Story Import,
 * Flush Generated, and Clean-Slate resets never silently wipe hand-tuned tests.
 */
public final class CustomTestLockStore {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<LockedTestEntry>>() {
    }.getType();
    private static final String STORE_REL = ".analyst-data/locked-tests.json";

    private final Path projectRoot;
    private final Path storeFile;

    public CustomTestLockStore(Path projectRoot) {
        this.projectRoot = projectRoot.toAbsolutePath().normalize();
        this.storeFile = this.projectRoot.resolve(STORE_REL);
    }

    public record LockedTestEntry(
            String relativePath,
            String reason,
            String lockedBy,
            String lockedAt) {
    }

    public record LockToggleResult(
            boolean locked,
            String relativePath,
            int totalLocked,
            List<LockedTestEntry> entries) {
    }

    public synchronized List<LockedTestEntry> listLocked() {
        return new ArrayList<>(loadMap().values());
    }

    public synchronized Set<String> lockedPaths() {
        return new LinkedHashSet<>(loadMap().keySet());
    }

    public synchronized int count() {
        return loadMap().size();
    }

    public synchronized boolean isLocked(String rawPath) {
        String norm = normalizeRelative(rawPath);
        if (norm.isEmpty()) {
            return false;
        }
        return loadMap().containsKey(norm);
    }

    public synchronized boolean isLocked(Path path) {
        if (path == null) {
            return false;
        }
        Path abs = path.isAbsolute() ? path.normalize() : projectRoot.resolve(path).normalize();
        if (!abs.startsWith(projectRoot)) {
            return false;
        }
        String rel = projectRoot.relativize(abs).toString().replace('\\', '/');
        return isLocked(rel);
    }

    public synchronized LockedTestEntry lock(String rawPath, String reason, String lockedBy) throws IOException {
        String norm = normalizeRelative(rawPath);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Invalid test path to lock.");
        }
        Map<String, LockedTestEntry> map = loadMap();
        String safeReason = (reason == null || reason.isBlank()) ? "Promoted custom test" : reason.trim();
        String safeOwner = (lockedBy == null || lockedBy.isBlank()) ? "QA Engineer" : lockedBy.trim();
        LockedTestEntry entry = new LockedTestEntry(norm, safeReason, safeOwner, Instant.now().toString());
        map.put(norm, entry);
        saveMap(map);
        return entry;
    }

    public synchronized boolean unlock(String rawPath) throws IOException {
        String norm = normalizeRelative(rawPath);
        if (norm.isEmpty()) {
            return false;
        }
        Map<String, LockedTestEntry> map = loadMap();
        LockedTestEntry removed = map.remove(norm);
        if (removed != null) {
            saveMap(map);
            return true;
        }
        return false;
    }

    public synchronized LockToggleResult toggle(String rawPath, String reason, String lockedBy) throws IOException {
        String norm = normalizeRelative(rawPath);
        if (norm.isEmpty()) {
            throw new IllegalArgumentException("Invalid test path to toggle lock.");
        }
        Map<String, LockedTestEntry> map = loadMap();
        boolean nowLocked;
        if (map.containsKey(norm)) {
            map.remove(norm);
            nowLocked = false;
        } else {
            String safeReason = (reason == null || reason.isBlank()) ? "Promoted custom test" : reason.trim();
            String safeOwner = (lockedBy == null || lockedBy.isBlank()) ? "QA Engineer" : lockedBy.trim();
            map.put(norm, new LockedTestEntry(norm, safeReason, safeOwner, Instant.now().toString()));
            nowLocked = true;
        }
        saveMap(map);
        return new LockToggleResult(nowLocked, norm, map.size(), new ArrayList<>(map.values()));
    }

    public synchronized void clearAll() throws IOException {
        Files.deleteIfExists(storeFile);
    }

    public String normalizeRelative(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            return "";
        }
        String cleaned = rawPath.trim().replace('\\', '/');
        while (cleaned.startsWith("./")) {
            cleaned = cleaned.substring(2);
        }
        while (cleaned.startsWith("/")) {
            cleaned = cleaned.substring(1);
        }
        if (cleaned.contains("..")) {
            return "";
        }
        if (cleaned.startsWith("features/")) {
            cleaned = "src/test/resources/" + cleaned;
        } else if (cleaned.startsWith("karate/")) {
            cleaned = "src/test/resources/" + cleaned;
        }
        Path resolved = projectRoot.resolve(cleaned).normalize();
        if (!resolved.startsWith(projectRoot)) {
            return "";
        }
        return projectRoot.relativize(resolved).toString().replace('\\', '/');
    }

    private Map<String, LockedTestEntry> loadMap() {
        Map<String, LockedTestEntry> out = new LinkedHashMap<>();
        if (!Files.isRegularFile(storeFile)) {
            return out;
        }
        try {
            String raw = Files.readString(storeFile, StandardCharsets.UTF_8);
            List<LockedTestEntry> entries = GSON.fromJson(raw, LIST_TYPE);
            if (entries != null) {
                entries.stream()
                        .filter(e -> e != null && e.relativePath() != null && !e.relativePath().isBlank())
                        .sorted(Comparator.comparing(LockedTestEntry::relativePath))
                        .forEach(e -> {
                            String norm = normalizeRelative(e.relativePath());
                            if (!norm.isEmpty()) {
                                out.put(norm, new LockedTestEntry(
                                        norm, e.reason(), e.lockedBy(), e.lockedAt()));
                            }
                        });
            }
        } catch (IOException | JsonParseException ignored) {
            // Corrupt/empty file falls back cleanly
        }
        return out;
    }

    private void saveMap(Map<String, LockedTestEntry> map) throws IOException {
        Files.createDirectories(storeFile.getParent());
        List<LockedTestEntry> sorted = new ArrayList<>(map.values());
        sorted.sort(Comparator.comparing(LockedTestEntry::relativePath));
        Path tmp = storeFile.resolveSibling(storeFile.getFileName() + ".tmp");
        Files.writeString(tmp, GSON.toJson(sorted) + System.lineSeparator(), StandardCharsets.UTF_8);
        Files.move(tmp, storeFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
    }
}
