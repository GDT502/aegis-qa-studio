package automation.analyst;

import automation.analyst.AnalystModels.OutcomeSummary;
import automation.analyst.AnalystModels.TestRunSummary;
import automation.analyst.RunHistoryStore.RunHistoryEntry;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.MemoryUsage;
import java.lang.management.OperatingSystemMXBean;
import java.lang.management.ThreadMXBean;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

public final class PerformanceMonitorService {

    private static final int MAX_SAMPLES = 180;
    private static final int MAX_VUS = 20;
    private static final int MAX_REQUESTS = 60;
    private static final HttpClient HTTP_CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    private final WorkspaceScanner scanner;
    private final TestRunManager runManager;
    private final java.util.concurrent.atomic.AtomicBoolean started =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean probeActive =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final Deque<SystemSample> samples = new ArrayDeque<>();
    private final ScheduledExecutorService sampler;
    private volatile LoadProbeResult latestProbe;

    public PerformanceMonitorService(WorkspaceScanner scanner, TestRunManager runManager) {
        this.scanner = scanner;
        this.runManager = runManager;
        this.sampler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "perf-telemetry-sampler");
            t.setDaemon(true);
            return t;
        });
        recordSample();
    }

    public record SystemSample(
            String timestamp,
            long epochMs,
            double cpuPercent,
            long heapUsedMb,
            long heapMaxMb,
            double heapPercent,
            int liveThreads,
            int activeAnalysts,
            int queueRemaining,
            boolean runActive) {
    }

    public record SlowScenarioItem(
            String scenarioName,
            String featureName,
            String result,
            long durationMs) {
    }

    public record ScenarioPerfSummary(
            int totalMeasured,
            long avgMs,
            long p50Ms,
            long p95Ms,
            long p99Ms,
            long maxMs,
            double errorRatePercent,
            double scenariosPerMinute,
            double passSlaPercent,
            List<SlowScenarioItem> slowestScenarios) {
    }

    public record LoadProbeResult(
            String timestamp,
            String url,
            int virtualUsers,
            int totalRequests,
            int successCount,
            int errorCount,
            double requestsPerSecond,
            long minMs,
            long p50Ms,
            long p95Ms,
            long p99Ms,
            long maxMs,
            Map<String, Integer> statusCounts,
            List<Long> latenciesMs) {
    }

    public record RunTrendPoint(
            String timestamp,
            long durationSeconds,
            int totalScenarios,
            int failedScenarios,
            int analystsUsed,
            double secPerScenario) {
    }

    public record PerformanceSnapshot(
            SystemSample currentSystem,
            List<SystemSample> timeSeries,
            ScenarioPerfSummary scenarioMetrics,
            List<RunTrendPoint> runTrends,
            LoadProbeResult latestProbe) {
    }

    public void start() {
        if (started.compareAndSet(false, true)) {
            sampler.scheduleAtFixedRate(this::recordSample, 2, 2, TimeUnit.SECONDS);
        }
    }

    public void stop() {
        sampler.shutdownNow();
    }

    public PerformanceSnapshot snapshot(int maxPoints) {
        List<SystemSample> series;
        synchronized (samples) {
            List<SystemSample> all = new ArrayList<>(samples);
            if (maxPoints > 0 && all.size() > maxPoints) {
                series = all.subList(all.size() - maxPoints, all.size());
            } else {
                series = all;
            }
        }
        SystemSample latest = series.isEmpty() ? captureNow() : series.get(series.size() - 1);
        ScenarioPerfSummary scenarioMetrics = computeScenarioMetrics();
        List<RunTrendPoint> runTrends = computeRunTrends();
        return new PerformanceSnapshot(latest, series, scenarioMetrics, runTrends, latestProbe);
    }

    public LoadProbeResult runHttpLoadProbe(String rawUrl, int rawVus, int rawRequests) {
        String url = LivePageInspector.validateUrl(rawUrl);
        if (!probeActive.compareAndSet(false, true)) {
            throw new IllegalStateException("An HTTP load probe is already running.");
        }
        int vus = Math.max(1, Math.min(MAX_VUS, rawVus <= 0 ? 5 : rawVus));
        int totalRequests = Math.max(1, Math.min(MAX_REQUESTS, rawRequests <= 0 ? 20 : rawRequests));

        ExecutorService pool = Executors.newFixedThreadPool(vus, r -> {
            Thread t = new Thread(r, "aegis-load-probe");
            t.setDaemon(true);
            return t;
        });
        List<Long> latencies = Collections.synchronizedList(new ArrayList<>());
        Map<String, Integer> statusCounts = Collections.synchronizedMap(new LinkedHashMap<>());

        long suiteStart = System.nanoTime();
        try {
            List<CompletableFuture<Void>> futures = new ArrayList<>();
            for (int i = 0; i < totalRequests; i++) {
                futures.add(CompletableFuture.runAsync(() -> {
                    long reqStart = System.nanoTime();
                    try {
                        HttpRequest req = HttpRequest.newBuilder(URI.create(url))
                                .timeout(Duration.ofSeconds(10))
                                .GET()
                                .build();
                        HttpResponse<Void> res = HTTP_CLIENT.send(req, HttpResponse.BodyHandlers.discarding());
                        long ms = Math.max(1L, (System.nanoTime() - reqStart) / 1_000_000L);
                        latencies.add(ms);
                        String codeKey = "HTTP " + res.statusCode();
                        synchronized (statusCounts) {
                            statusCounts.put(codeKey, statusCounts.getOrDefault(codeKey, 0) + 1);
                        }
                    } catch (Exception e) {
                        long ms = Math.max(1L, (System.nanoTime() - reqStart) / 1_000_000L);
                        latencies.add(ms);
                        synchronized (statusCounts) {
                            statusCounts.put("ERR", statusCounts.getOrDefault("ERR", 0) + 1);
                        }
                    }
                }, pool));
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();
        } finally {
            pool.shutdownNow();
            probeActive.set(false);
        }

        double totalSec = Math.max(0.05, (System.nanoTime() - suiteStart) / 1_000_000_000.0);
        List<Long> ordered = new ArrayList<>(latencies);
        List<Long> sorted = new ArrayList<>(ordered);
        Collections.sort(sorted);

        int successCount = 0;
        int errorCount = 0;
        synchronized (statusCounts) {
            for (Map.Entry<String, Integer> e : statusCounts.entrySet()) {
                if (e.getKey().startsWith("HTTP 2") || e.getKey().startsWith("HTTP 3")) {
                    successCount += e.getValue();
                } else {
                    errorCount += e.getValue();
                }
            }
        }

        LoadProbeResult result = new LoadProbeResult(
                Instant.now().toString(),
                url,
                vus,
                totalRequests,
                successCount,
                errorCount,
                round2(totalRequests / totalSec),
                sorted.isEmpty() ? 0L : sorted.get(0),
                percentile(sorted, 50),
                percentile(sorted, 95),
                percentile(sorted, 99),
                sorted.isEmpty() ? 0L : sorted.get(sorted.size() - 1),
                new LinkedHashMap<>(statusCounts),
                ordered
        );
        this.latestProbe = result;
        return result;
    }

    synchronized void recordSample() {
        try {
            SystemSample sample = captureNow();
            synchronized (samples) {
                if (samples.size() >= MAX_SAMPLES) {
                    samples.removeFirst();
                }
                samples.addLast(sample);
            }
        } catch (RuntimeException ignored) {
            // Keep scheduled telemetry alive on transient OS metric errors
        }
    }

    private SystemSample captureNow() {
        MemoryMXBean mem = ManagementFactory.getMemoryMXBean();
        MemoryUsage heap = mem.getHeapMemoryUsage();
        long usedMb = Math.max(1L, heap.getUsed() / (1024L * 1024L));
        long maxMb = Math.max(usedMb, heap.getMax() > 0 ? heap.getMax() / (1024L * 1024L) : 512L);
        double heapPct = round2(((double) usedMb / maxMb) * 100.0);

        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        int liveThreads = threads.getThreadCount();
        double cpuPct = readCpuPercent();

        boolean runActive = false;
        int activeAnalysts = 0;
        int queueRem = 0;
        if (runManager != null) {
            TestRunManager.RunStatus status = runManager.status();
            runActive = status.running();
            activeAnalysts = status.activeAnalysts();
            queueRem = status.queueRemaining();
        }

        Instant now = Instant.now();
        return new SystemSample(
                now.toString(),
                now.toEpochMilli(),
                cpuPct,
                usedMb,
                maxMb,
                heapPct,
                liveThreads,
                activeAnalysts,
                queueRem,
                runActive
        );
    }

    private ScenarioPerfSummary computeScenarioMetrics() {
        TestRunSummary summary = scanner.scanTestOutcomes();
        List<OutcomeSummary> outcomes = summary.outcomes();
        if (outcomes == null || outcomes.isEmpty()) {
            return new ScenarioPerfSummary(0, 0, 0, 0, 0, 0, 0.0, 0.0, 100.0, List.of());
        }

        List<Long> durations = new ArrayList<>();
        long sumMs = 0L;
        int failures = 0;
        int passed = 0;
        List<SlowScenarioItem> slow = new ArrayList<>();

        for (OutcomeSummary o : outcomes) {
            long dur = Math.max(0L, o.durationMs());
            durations.add(dur);
            sumMs += dur;
            if ("SUCCESS".equalsIgnoreCase(o.result())) {
                passed++;
            } else if ("FAILURE".equalsIgnoreCase(o.result())
                    || "ERROR".equalsIgnoreCase(o.result())
                    || "COMPROMISED".equalsIgnoreCase(o.result())) {
                failures++;
            }
            slow.add(new SlowScenarioItem(o.name(), o.featureName(), o.result(), dur));
        }

        Collections.sort(durations);
        slow.sort(Comparator.comparingLong(SlowScenarioItem::durationMs).reversed());
        List<SlowScenarioItem> topSlow = slow.size() > 8 ? slow.subList(0, 8) : slow;

        long avgMs = sumMs / durations.size();
        double errorRate = round2(((double) failures / outcomes.size()) * 100.0);
        double passSla = round2(((double) passed / outcomes.size()) * 100.0);
        double totalMins = Math.max(0.05, sumMs / 60_000.0);
        double throughputPerMin = round2(outcomes.size() / totalMins);

        return new ScenarioPerfSummary(
                outcomes.size(),
                avgMs,
                percentile(durations, 50),
                percentile(durations, 95),
                percentile(durations, 99),
                durations.get(durations.size() - 1),
                errorRate,
                throughputPerMin,
                passSla,
                topSlow
        );
    }

    private List<RunTrendPoint> computeRunTrends() {
        if (runManager == null) {
            return List.of();
        }
        List<RunHistoryEntry> runs = runManager.historyStore().loadRuns();
        List<RunTrendPoint> points = new ArrayList<>();
        for (RunHistoryEntry r : runs) {
            double rate = r.totalScenarios() > 0
                    ? round2((double) r.durationSeconds() / r.totalScenarios())
                    : 0.0;
            points.add(new RunTrendPoint(
                    r.timestamp(),
                    r.durationSeconds(),
                    r.totalScenarios(),
                    r.failed(),
                    r.analystsUsed(),
                    rate
            ));
        }
        return points;
    }

    static long percentile(List<Long> sortedValues, int percentile) {
        if (sortedValues == null || sortedValues.isEmpty()) {
            return 0L;
        }
        int idx = (int) Math.ceil((percentile / 100.0) * sortedValues.size()) - 1;
        idx = Math.max(0, Math.min(sortedValues.size() - 1, idx));
        return sortedValues.get(idx);
    }

    private static double readCpuPercent() {
        OperatingSystemMXBean os = ManagementFactory.getOperatingSystemMXBean();
        if (os instanceof com.sun.management.OperatingSystemMXBean sunOs) {
            double load = sunOs.getCpuLoad();
            if (load >= 0.0) {
                return round2(Math.min(100.0, load * 100.0));
            }
            double proc = sunOs.getProcessCpuLoad();
            if (proc >= 0.0) {
                return round2(Math.min(100.0, proc * 100.0));
            }
        }
        double avg = os.getSystemLoadAverage();
        if (avg >= 0.0) {
            int cpus = Math.max(1, os.getAvailableProcessors());
            return round2(Math.min(100.0, (avg / cpus) * 100.0));
        }
        return 0.0;
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }
}
