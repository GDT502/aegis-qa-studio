package automation.analyst;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

public final class ExploratorySessionService {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private final Path storageFile;
    private ExploratorySession current;

    public ExploratorySessionService(Path projectRoot) {
        this.storageFile = projectRoot.toAbsolutePath().normalize().resolve("target/exploratory-session.json");
        this.current = loadOrDefault();
    }

    public record ExploratoryNote(
            String id,
            String timestamp,
            String category,
            String area,
            String note) {
    }

    public record ExploratorySession(
            String sessionId,
            String startedAt,
            String title,
            String mission,
            String testerName,
            int durationMinutes,
            List<ExploratoryNote> notes) {
    }

    public record ConvertedArtifacts(
            String sessionId,
            int bugCount,
            int scenarioCount,
            String gherkinFeature,
            String bugTicketsMarkdown) {
    }

    public synchronized ExploratorySession currentSession() {
        return current;
    }

    public synchronized ExploratorySession startCharter(
            String title, String mission, String testerName, int durationMinutes) {
        String safeTitle = (title == null || title.isBlank())
                ? "Checkout & Cart Edge-Case Charter" : title.trim();
        String safeMission = (mission == null || mission.isBlank())
                ? "Explore checkout totals, session handling, and rapid cart edits for UX or functional flaws."
                : mission.trim();
        String safeTester = (testerName == null || testerName.isBlank()) ? "QA Analyst" : testerName.trim();
        int mins = Math.max(5, Math.min(120, durationMinutes <= 0 ? 15 : durationMinutes));

        this.current = new ExploratorySession(
                "EXP-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase(Locale.ROOT),
                Instant.now().toString(),
                safeTitle,
                safeMission,
                safeTester,
                mins,
                new ArrayList<>()
        );
        persist();
        return current;
    }

    public synchronized ExploratorySession addNote(String category, String area, String noteText) {
        if (noteText == null || noteText.isBlank()) {
            throw new IllegalArgumentException("Please enter an observation note.");
        }
        String cat = normalizeCategory(category);
        String safeArea = (area == null || area.isBlank()) ? "General UI" : area.trim();
        List<ExploratoryNote> updated = new ArrayList<>(current.notes());
        updated.add(new ExploratoryNote(
                "N-" + (updated.size() + 1),
                Instant.now().toString(),
                cat,
                safeArea,
                noteText.trim()
        ));
        this.current = new ExploratorySession(
                current.sessionId(),
                current.startedAt(),
                current.title(),
                current.mission(),
                current.testerName(),
                current.durationMinutes(),
                updated
        );
        persist();
        return current;
    }

    public synchronized ExploratorySession deleteNote(String noteId) {
        List<ExploratoryNote> updated = current.notes().stream()
                .filter(n -> !n.id().equals(noteId))
                .toList();
        this.current = new ExploratorySession(
                current.sessionId(),
                current.startedAt(),
                current.title(),
                current.mission(),
                current.testerName(),
                current.durationMinutes(),
                new ArrayList<>(updated)
        );
        persist();
        return current;
    }

    public synchronized ConvertedArtifacts convertToBddAndTickets() {
        List<ExploratoryNote> notes = current.notes();
        List<ExploratoryNote> bugs = notes.stream()
                .filter(n -> "BUG".equals(n.category()) || "RISK".equals(n.category()))
                .toList();

        StringBuilder gherkin = new StringBuilder();
        gherkin.append("@exploratory @pending\n");
        gherkin.append("Feature: Exploratory charter — ").append(current.title()).append("\n");
        gherkin.append("  Charter Mission: ").append(current.mission()).append("\n");
        gherkin.append("  Session: ").append(current.sessionId())
                .append(" | Tester: ").append(current.testerName()).append("\n\n");

        if (notes.isEmpty()) {
            gherkin.append("  Scenario: Exploratory verification placeholder\n");
            gherkin.append("    Given Sarah is logged in as \"a standard user\"\n");
            gherkin.append("    Then she should see the product catalog\n");
        } else {
            int idx = 1;
            for (ExploratoryNote n : notes) {
                String tag = "BUG".equals(n.category()) ? "  @bug-repro\n" : "";
                gherkin.append(tag);
                gherkin.append("  Scenario: [").append(n.category()).append(" #").append(idx++)
                        .append("] Verify ").append(n.area()).append(" — ")
                        .append(shorten(n.note(), 64)).append("\n");
                gherkin.append("    Given Sarah is logged in as \"a standard user\"\n");
                gherkin.append("    # Exploratory observation: ").append(n.note()).append("\n");
                gherkin.append("    Then the \"").append(n.area().replace("\"", "'"))
                        .append("\" experience should satisfy acceptance expectations\n\n");
            }
        }

        StringBuilder tickets = new StringBuilder();
        tickets.append("# Exploratory Session Bug & Risk Tickets (").append(current.sessionId()).append(")\n");
        tickets.append("**Charter:** ").append(current.title()).append("\n");
        tickets.append("**Tester:** ").append(current.testerName()).append("\n\n");
        if (bugs.isEmpty()) {
            tickets.append("- No `BUG` or `RISK` notes logged yet. Log a BUG/RISK note to generate tickets.\n");
        } else {
            int bIdx = 1;
            for (ExploratoryNote b : bugs) {
                tickets.append("## Ticket #").append(bIdx++).append(" [").append(b.category())
                        .append("] ").append(b.area()).append("\n");
                tickets.append("- **Observed At:** ").append(b.timestamp()).append("\n");
                tickets.append("- **Summary:** ").append(b.note()).append("\n");
                tickets.append("- **Recommended Action:** Reproduce via generated `@exploratory` scenario "
                        + "and attach Serenity screenshot filmstrip.\n\n");
            }
        }

        return new ConvertedArtifacts(
                current.sessionId(),
                bugs.size(),
                Math.max(1, notes.size()),
                gherkin.toString().trim() + "\n",
                tickets.toString().trim() + "\n"
        );
    }

    private ExploratorySession loadOrDefault() {
        if (Files.isRegularFile(storageFile)) {
            try {
                ExploratorySession loaded = GSON.fromJson(
                        Files.readString(storageFile, StandardCharsets.UTF_8), ExploratorySession.class);
                if (loaded != null && loaded.notes() != null) {
                    return loaded;
                }
            } catch (Exception ignored) {
                // Fall back to fresh charter.
            }
        }
        return new ExploratorySession(
                "EXP-INIT01",
                Instant.now().toString(),
                "SauceDemo Checkout & Cart Exploratory Charter",
                "Probe cart badge sync, rapid checkout navigation, and error banner clarity.",
                "QA Analyst",
                15,
                new ArrayList<>()
        );
    }

    private void persist() {
        try {
            Files.createDirectories(storageFile.getParent());
            Files.writeString(storageFile, GSON.toJson(current), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            // Non-fatal persistence failure.
        }
    }

    private static String normalizeCategory(String raw) {
        if (raw == null) {
            return "BUG";
        }
        return switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "BUG", "UX", "QUESTION", "RISK", "IDEA" -> raw.trim().toUpperCase(Locale.ROOT);
            default -> "BUG";
        };
    }

    private static String shorten(String text, int max) {
        String clean = text.replaceAll("\\s+", " ").trim();
        return clean.length() <= max ? clean : clean.substring(0, max - 3) + "...";
    }
}
