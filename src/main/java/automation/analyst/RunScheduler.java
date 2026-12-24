package automation.analyst;

import automation.analyst.TestRunManager.RunRequest;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;
import com.google.gson.reflect.TypeToken;

import java.io.IOException;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class RunScheduler {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();
    private static final Type LIST_TYPE = new TypeToken<List<ScheduleEntry>>() {
    }.getType();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8)).build();

    private final Path schedulesFile;
    private final TestRunManager runManager;
    private final ScheduledExecutorService timer;
    private final List<ScheduleEntry> schedules = new ArrayList<>();

    public RunScheduler(Path projectRoot, TestRunManager runManager) {
        this.schedulesFile = projectRoot.toAbsolutePath().normalize()
                .resolve(".analyst-data/schedules.json");
        this.runManager = runManager;
        this.timer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "qa-run-scheduler");
            t.setDaemon(true);
            return t;
        });
        load();
    }

    public record ScheduleEntry(
            String id,
            String name,
            String tags,
            String viewport,
            int intervalMinutes,
            boolean enabled,
            String webhookUrl,
            String lastTriggeredAt,
            String lastOutcome) {
    }

    public void start() {
        timer.scheduleAtFixedRate(this::tick, 30, 30, TimeUnit.SECONDS);
    }

    public void stop() {
        timer.shutdownNow();
    }

    public synchronized List<ScheduleEntry> list() {
        return List.copyOf(schedules);
    }

    public synchronized ScheduleEntry addSchedule(
            String name,
            String tags,
            String viewport,
            int intervalMinutes,
            String webhookUrl) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Schedule name is required.");
        }
        int safeInterval = Math.max(1, Math.min(1440, intervalMinutes));
        ScheduleEntry entry = new ScheduleEntry(
                "SCH-" + Instant.now().toEpochMilli(),
                name.trim(),
                tags == null ? "@smoke" : tags.trim(),
                viewport == null || viewport.isBlank() ? "desktop" : viewport.trim(),
                safeInterval,
                true,
                webhookUrl == null ? "" : webhookUrl.trim(),
                "",
                "Scheduled"
        );
        schedules.add(entry);
        persist();
        return entry;
    }

    public synchronized ScheduleEntry toggleSchedule(String id) {
        for (int i = 0; i < schedules.size(); i++) {
            ScheduleEntry s = schedules.get(i);
            if (s.id().equals(id)) {
                ScheduleEntry updated = new ScheduleEntry(
                        s.id(), s.name(), s.tags(), s.viewport(), s.intervalMinutes(),
                        !s.enabled(), s.webhookUrl(), s.lastTriggeredAt(),
                        s.enabled() ? "Paused" : "Scheduled"
                );
                schedules.set(i, updated);
                persist();
                return updated;
            }
        }
        throw new IllegalArgumentException("Schedule not found: " + id);
    }

    public synchronized void deleteSchedule(String id) {
        schedules.removeIf(s -> s.id().equals(id));
        persist();
    }

    public static String sendWebhookNotification(String webhookUrl, String text) {
        if (webhookUrl == null || webhookUrl.isBlank()) {
            throw new IllegalArgumentException("Please enter a Slack, Teams, or Discord webhook URL.");
        }
        URI uri = URI.create(webhookUrl.trim());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (!"https".equals(scheme) && !"http".equals(scheme)) {
            throw new IllegalArgumentException("Webhook URL must start with http:// or https://");
        }
        try {
            String body = GSON.toJson(Map.of("text", text, "content", text));
            HttpRequest req = HttpRequest.newBuilder(uri)
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body))
                    .build();
            HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
            return "Webhook delivered (HTTP " + res.statusCode() + ").";
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "Webhook delivery failed: " + e.getMessage();
        }
    }

    synchronized void tick() {
        if (runManager == null || runManager.status().running()) {
            return;
        }
        Instant now = Instant.now();
        for (int i = 0; i < schedules.size(); i++) {
            ScheduleEntry s = schedules.get(i);
            if (!s.enabled()) {
                continue;
            }
            boolean due = s.lastTriggeredAt() == null || s.lastTriggeredAt().isBlank();
            if (!due) {
                try {
                    Instant last = Instant.parse(s.lastTriggeredAt());
                    due = Duration.between(last, now).toMinutes() >= s.intervalMinutes();
                } catch (Exception ignored) {
                    due = true;
                }
            }
            if (due) {
                try {
                    RunRequest req = new RunRequest(
                            "firefox", s.tags(), "heuristic-first", true, false, false,
                            "runtime-auto", false, RuntimeAutoscaler.DEFAULT_SLA_SECONDS,
                            RuntimeAutoscaler.DEFAULT_MAX_ANALYSTS, s.viewport(), s.webhookUrl()
                    );
                    runManager.startRun(req);
                    schedules.set(i, new ScheduleEntry(
                            s.id(), s.name(), s.tags(), s.viewport(), s.intervalMinutes(),
                            s.enabled(), s.webhookUrl(), now.toString(), "Triggered"
                    ));
                    persist();
                    return;
                } catch (RuntimeException ex) {
                    schedules.set(i, new ScheduleEntry(
                            s.id(), s.name(), s.tags(), s.viewport(), s.intervalMinutes(),
                            s.enabled(), s.webhookUrl(), now.toString(),
                            "Skipped: " + (ex.getMessage() == null ? ex.getClass().getSimpleName() : ex.getMessage())
                    ));
                    persist();
                    return;
                }
            }
        }
    }

    private void load() {
        if (!Files.isRegularFile(schedulesFile)) {
            return;
        }
        try {
            List<ScheduleEntry> loaded = GSON.fromJson(
                    Files.readString(schedulesFile, StandardCharsets.UTF_8), LIST_TYPE);
            if (loaded != null) {
                schedules.addAll(loaded);
            }
        } catch (IOException | JsonParseException ignored) {
            // Start with empty schedule list
        }
    }

    private void persist() {
        try {
            Files.createDirectories(schedulesFile.getParent());
            Path tmp = schedulesFile.resolveSibling(schedulesFile.getFileName() + ".tmp");
            Files.writeString(tmp, GSON.toJson(schedules) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, schedulesFile, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException ignored) {
            // Best-effort persistence
        }
    }
}
