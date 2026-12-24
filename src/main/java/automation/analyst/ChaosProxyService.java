package automation.analyst;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class ChaosProxyService {

    private static final int MAX_LOG_ENTRIES = 30;
    private static final String LOOP_HEADER = "X-Aegis-Chaos-Hop";
    private static final com.google.gson.Gson GSON = new com.google.gson.Gson();
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build();

    private volatile HttpServer proxyServer;
    private volatile ExecutorService proxyExecutor;
    private volatile int proxyPort;
    private volatile ChaosConfig config = new ChaosConfig(
            false,
            "https://www.saucedemo.com",
            "*",
            0,
            0,
            503,
            false
    );

    private final AtomicInteger totalRequests = new AtomicInteger(0);
    private final AtomicInteger injectedFaults = new AtomicInteger(0);
    private final AtomicInteger passedThrough = new AtomicInteger(0);
    private final AtomicLong totalAddedLatencyMs = new AtomicLong(0);
    private final Deque<ChaosLogEntry> recentLogs = new ConcurrentLinkedDeque<>();

    public record ChaosConfig(
            boolean enabled,
            String upstreamBaseUrl,
            String urlPattern,
            int latencyMs,
            int errorRatePercent,
            int faultStatusCode,
            boolean offlineMode) {
    }

    public record ChaosLogEntry(
            String timestamp,
            String method,
            String path,
            int statusCode,
            long durationMs,
            String action,
            String note) {
    }

    public record ChaosSnapshot(
            boolean running,
            String proxyUrl,
            ChaosConfig config,
            int totalRequests,
            int injectedFaults,
            int passedThrough,
            long avgAddedLatencyMs,
            List<ChaosLogEntry> recentLogs) {
    }

    public record ChaosProbeResult(
            int totalSent,
            int faultsObserved,
            int succeeded,
            long avgLatencyMs,
            String proxyUrl,
            String summary,
            List<ChaosLogEntry> samples) {
    }

    public synchronized ChaosSnapshot configure(ChaosConfig incoming) {
        String upstream = (incoming.upstreamBaseUrl() == null || incoming.upstreamBaseUrl().isBlank())
                ? config.upstreamBaseUrl()
                : LivePageInspector.validateUrl(incoming.upstreamBaseUrl());
        String pattern = (incoming.urlPattern() == null || incoming.urlPattern().isBlank())
                ? "*" : incoming.urlPattern().trim();
        int latency = Math.max(0, Math.min(5000, incoming.latencyMs()));
        int errorRate = Math.max(0, Math.min(100, incoming.errorRatePercent()));
        int statusCode = sanitizeFaultCode(incoming.faultStatusCode());

        this.config = new ChaosConfig(
                incoming.enabled(),
                upstream.replaceAll("/+$", ""),
                pattern,
                latency,
                errorRate,
                statusCode,
                incoming.offlineMode()
        );

        if (this.config.enabled()) {
            ensureProxyRunning();
        } else {
            stopProxy();
        }
        return snapshot();
    }

    public synchronized ChaosSnapshot resetCounters() {
        totalRequests.set(0);
        injectedFaults.set(0);
        passedThrough.set(0);
        totalAddedLatencyMs.set(0);
        recentLogs.clear();
        return snapshot();
    }

    public synchronized void stopProxy() {
        if (proxyServer != null) {
            proxyServer.stop(0);
            proxyServer = null;
            proxyPort = 0;
        }
        if (proxyExecutor != null) {
            proxyExecutor.shutdownNow();
            proxyExecutor = null;
        }
        ChaosConfig cur = this.config;
        this.config = new ChaosConfig(
                false,
                cur.upstreamBaseUrl(),
                cur.urlPattern(),
                cur.latencyMs(),
                cur.errorRatePercent(),
                cur.faultStatusCode(),
                cur.offlineMode()
        );
    }

    public ChaosSnapshot snapshot() {
        boolean running = proxyServer != null && proxyPort > 0;
        int total = totalRequests.get();
        long avgLat = total > 0 ? totalAddedLatencyMs.get() / total : 0L;
        return new ChaosSnapshot(
                running,
                running ? "http://127.0.0.1:" + proxyPort : "",
                config,
                total,
                injectedFaults.get(),
                passedThrough.get(),
                avgLat,
                new ArrayList<>(recentLogs)
        );
    }

    public ChaosProbeResult runResilienceProbe(int requestedCount) {
        int count = Math.max(1, Math.min(12, requestedCount));
        boolean startedTemporarily = false;
        int activePort;
        synchronized (this) {
            if (proxyServer == null) {
                ensureProxyRunning();
                startedTemporarily = true;
            }
            activePort = this.proxyPort;
        }
        String baseUrl = "http://127.0.0.1:" + activePort;
        int faults = 0;
        int ok = 0;
        long totalMs = 0L;
        List<ChaosLogEntry> samples = new ArrayList<>();

        try {
            for (int i = 0; i < count; i++) {
                String path = i % 2 == 0 ? "/" : "/chaos-health-probe";
                long start = System.nanoTime();
                HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                        .timeout(Duration.ofSeconds(8))
                        .GET()
                        .build();
                HttpResponse<String> res = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
                long elapsed = Math.max(1L, (System.nanoTime() - start) / 1_000_000L);
                totalMs += elapsed;
                boolean isFault = res.statusCode() >= 400;
                if (isFault) {
                    faults++;
                } else {
                    ok++;
                }
                samples.add(new ChaosLogEntry(
                        Instant.now().toString(),
                        "GET",
                        path,
                        res.statusCode(),
                        elapsed,
                        isFault ? "FAULT_INJECTED" : "PASS_THROUGH",
                        isFault ? "Simulated chaos failure HTTP " + res.statusCode()
                                : "Upstream healthy HTTP " + res.statusCode()
                ));
            }
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            faults++;
            samples.add(new ChaosLogEntry(
                    Instant.now().toString(), "GET", "/", 503, 1L,
                    "ERROR", "Probe error: " + e.getMessage()
            ));
        } finally {
            if (startedTemporarily && !config.enabled()) {
                stopProxy();
            }
        }

        long avgMs = count > 0 ? totalMs / count : 0L;
        String summary = String.format(
                "Sent %d live probe(s) via Chaos Proxy: %d fault(s) injected, %d succeeded (avg %d ms).",
                count, faults, ok, avgMs
        );
        return new ChaosProbeResult(count, faults, ok, avgMs, baseUrl, summary, samples);
    }

    private void ensureProxyRunning() {
        if (proxyServer != null) {
            return;
        }
        try {
            HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            srv.createContext("/", this::handleProxiedRequest);
            ExecutorService exec = Executors.newFixedThreadPool(16, r -> {
                Thread t = new Thread(r, "aegis-chaos-proxy");
                t.setDaemon(true);
                return t;
            });
            srv.setExecutor(exec);
            srv.start();
            this.proxyServer = srv;
            this.proxyExecutor = exec;
            this.proxyPort = srv.getAddress().getPort();
        } catch (IOException e) {
            throw new IllegalStateException("Unable to bind Chaos Proxy: " + e.getMessage(), e);
        }
    }

    private void handleProxiedRequest(HttpExchange exchange) throws IOException {
        long start = System.nanoTime();
        String method = exchange.getRequestMethod();
        String path = exchange.getRequestURI().getRawPath();
        if (path == null || path.isBlank()) {
            path = "/";
        }
        if (exchange.getRequestHeaders().containsKey(LOOP_HEADER)) {
            byte[] loopBody = GSON.toJson(java.util.Map.of(
                    "chaos", "LOOP_DETECTED",
                    "message", "Chaos Proxy blocked self-forwarding request loop")).getBytes(StandardCharsets.UTF_8);
            sendRaw(exchange, 508, "application/json", loopBody);
            recordLog(method, path, 508, elapsedMs(start), "LOOP_BLOCKED", "Blocked recursive proxy loop");
            return;
        }
        ChaosConfig cur = this.config;
        totalRequests.incrementAndGet();

        boolean matchesPattern = "*".equals(cur.urlPattern()) || path.contains(cur.urlPattern());

        if (matchesPattern && cur.latencyMs() > 0) {
            try {
                Thread.sleep(cur.latencyMs());
                totalAddedLatencyMs.addAndGet(cur.latencyMs());
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
        }

        if (matchesPattern && cur.offlineMode()) {
            injectedFaults.incrementAndGet();
            byte[] body = "{\"chaos\":\"OFFLINE_SIMULATED\",\"message\":\"Network offline injected by Chaos Proxy\"}"
                    .getBytes(StandardCharsets.UTF_8);
            sendRaw(exchange, 503, "application/json", body);
            recordLog(method, path, 503, elapsedMs(start), "OFFLINE_DROP", "Offline mode blocked request");
            return;
        }

        if (matchesPattern && cur.errorRatePercent() > 0
                && ThreadLocalRandom.current().nextInt(100) < cur.errorRatePercent()) {
            injectedFaults.incrementAndGet();
            int code = cur.faultStatusCode();
            byte[] body = GSON.toJson(java.util.Map.of(
                    "chaos", "FAULT_INJECTED",
                    "status", code,
                    "path", path)).getBytes(StandardCharsets.UTF_8);
            sendRaw(exchange, code, "application/json", body);
            recordLog(method, path, code, elapsedMs(start), "FAULT_INJECTED",
                    "Injected HTTP " + code + " (" + cur.errorRatePercent() + "% rate)");
            return;
        }

        if ("/chaos-health-probe".equals(path)) {
            passedThrough.incrementAndGet();
            byte[] okBody = "{\"status\":\"UP\",\"proxy\":\"Aegis Chaos Proxy\"}"
                    .getBytes(StandardCharsets.UTF_8);
            sendRaw(exchange, 200, "application/json", okBody);
            recordLog(method, path, 200, elapsedMs(start), "PASS_THROUGH",
                    cur.latencyMs() > 0 ? "Added +" + cur.latencyMs() + "ms latency" : "Clean pass-through");
            return;
        }

        try {
            String target = cur.upstreamBaseUrl() + path;
            HttpRequest upstreamReq = HttpRequest.newBuilder(URI.create(target))
                    .timeout(Duration.ofSeconds(8))
                    .header(LOOP_HEADER, "1")
                    .GET()
                    .build();
            HttpResponse<byte[]> upstreamRes = HTTP.send(upstreamReq, HttpResponse.BodyHandlers.ofByteArray());
            passedThrough.incrementAndGet();
            String ctype = upstreamRes.headers().firstValue("Content-Type").orElse("text/html; charset=UTF-8");
            sendRaw(exchange, upstreamRes.statusCode(), ctype, upstreamRes.body());
            recordLog(method, path, upstreamRes.statusCode(), elapsedMs(start), "PASS_THROUGH",
                    "Forwarded to " + cur.upstreamBaseUrl());
        } catch (IOException | InterruptedException | IllegalArgumentException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            passedThrough.incrementAndGet();
            byte[] fallback = GSON.toJson(java.util.Map.of(
                    "status", "UPSTREAM_UNREACHABLE",
                    "detail", e.getMessage() == null ? "Upstream request failed" : e.getMessage()))
                    .getBytes(StandardCharsets.UTF_8);
            sendRaw(exchange, 200, "application/json", fallback);
            recordLog(method, path, 200, elapsedMs(start), "LOCAL_FALLBACK",
                    "Upstream offline; returned synthetic 200");
        }
    }

    private void recordLog(
            String method, String path, int status, long durationMs, String action, String note) {
        recentLogs.addFirst(new ChaosLogEntry(
                Instant.now().toString(), method, path, status, durationMs, action, note));
        while (recentLogs.size() > MAX_LOG_ENTRIES) {
            recentLogs.pollLast();
        }
    }

    private static void sendRaw(HttpExchange exchange, int status, String contentType, byte[] body)
            throws IOException {
        exchange.getResponseHeaders().set("Content-Type", contentType);
        exchange.getResponseHeaders().set("X-Aegis-Chaos-Proxy", "active");
        exchange.sendResponseHeaders(status, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }

    private static long elapsedMs(long startNano) {
        return Math.max(1L, (System.nanoTime() - startNano) / 1_000_000L);
    }

    private static int sanitizeFaultCode(int code) {
        return switch (code) {
            case 429, 500, 502, 503, 504 -> code;
            default -> 503;
        };
    }
}
