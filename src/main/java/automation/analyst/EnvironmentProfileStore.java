package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class EnvironmentProfileStore {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private final Path file;
    private EnvironmentState state;

    public EnvironmentProfileStore(Path projectRoot) {
        this.file = projectRoot.toAbsolutePath().normalize().resolve(".analyst-data/environments.json");
        this.state = loadOrDefault();
    }

    public record EnvironmentProfile(
            String id,
            String name,
            String baseUrl,
            String defaultTags,
            String notes) {
    }

    public record EnvironmentState(
            String activeId,
            List<EnvironmentProfile> profiles) {
    }

    public synchronized EnvironmentState getState() {
        return state;
    }

    public synchronized EnvironmentProfile activeProfile() {
        for (EnvironmentProfile p : state.profiles()) {
            if (p.id().equals(state.activeId())) {
                return p;
            }
        }
        return state.profiles().get(0);
    }

    public synchronized EnvironmentState select(String id) {
        boolean found = state.profiles().stream().anyMatch(p -> p.id().equals(id));
        if (!found) {
            throw new IllegalArgumentException("Environment profile not found: " + id);
        }
        state = new EnvironmentState(id, state.profiles());
        persist();
        return state;
    }

    public synchronized EnvironmentState saveProfile(
            String rawId,
            String name,
            String baseUrl,
            String defaultTags,
            String notes) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Environment name is required.");
        }
        String validatedUrl = LivePageInspector.validateUrl(baseUrl);
        String id = (rawId == null || rawId.isBlank())
                ? name.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
                : rawId.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9-]+", "");
        if (id.isBlank()) {
            id = "env-" + System.currentTimeMillis();
        }

        List<EnvironmentProfile> updated = new ArrayList<>();
        boolean replaced = false;
        EnvironmentProfile incoming = new EnvironmentProfile(
                id,
                name.trim(),
                validatedUrl,
                defaultTags == null ? "" : defaultTags.trim(),
                notes == null ? "" : notes.trim()
        );
        for (EnvironmentProfile existing : state.profiles()) {
            if (existing.id().equals(id)) {
                updated.add(incoming);
                replaced = true;
            } else {
                updated.add(existing);
            }
        }
        if (!replaced) {
            updated.add(incoming);
        }
        state = new EnvironmentState(id, List.copyOf(updated));
        persist();
        return state;
    }

    public synchronized EnvironmentState deleteProfile(String id) {
        if ("qa".equals(id)) {
            throw new IllegalArgumentException("Cannot delete default QA profile.");
        }
        List<EnvironmentProfile> remaining = state.profiles().stream()
                .filter(p -> !p.id().equals(id))
                .toList();
        if (remaining.isEmpty()) {
            remaining = defaultProfiles();
        }
        String nextActive = remaining.stream().anyMatch(p -> p.id().equals(state.activeId()))
                ? state.activeId() : remaining.get(0).id();
        state = new EnvironmentState(nextActive, remaining);
        persist();
        return state;
    }

    private EnvironmentState loadOrDefault() {
        if (Files.isRegularFile(file)) {
            try {
                EnvironmentState parsed = GSON.fromJson(
                        Files.readString(file, StandardCharsets.UTF_8), EnvironmentState.class);
                if (parsed != null && parsed.profiles() != null) {
                    List<EnvironmentProfile> valid = parsed.profiles().stream()
                            .filter(p -> p != null && p.id() != null && !p.id().isBlank())
                            .toList();
                    if (!valid.isEmpty()) {
                        String active = parsed.activeId() == null ? valid.get(0).id() : parsed.activeId();
                        return new EnvironmentState(active, valid);
                    }
                }
            } catch (IOException | JsonParseException ignored) {
                // Fall back to defaults
            }
        }
        return new EnvironmentState("qa", defaultProfiles());
    }

    private static List<EnvironmentProfile> defaultProfiles() {
        return List.of(
                new EnvironmentProfile("qa", "QA — SauceDemo", "https://www.saucedemo.com", "",
                        "Primary QA storefront environment"),
                new EnvironmentProfile("staging", "Staging — SauceDemo", "https://www.saucedemo.com", "@smoke",
                        "Pre-release smoke gate environment"),
                new EnvironmentProfile("local", "Local Dev", "http://localhost:3000", "@smoke",
                        "Local developer app instance")
        );
    }

    private void persist() {
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(state) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Non-fatal persistence
        }
    }
}
