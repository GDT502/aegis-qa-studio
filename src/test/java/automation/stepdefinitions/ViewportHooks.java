package automation.stepdefinitions;

import automation.analyst.FailureEvidenceStore;
import automation.analyst.FailureEvidenceStore.ConsoleEntry;
import automation.analyst.FailureEvidenceStore.NetworkFailure;
import automation.analyst.FailureEvidenceStore.ScenarioEvidence;
import automation.analyst.FilmstripService.FilmstripFrame;
import automation.analyst.FilmstripService.ScenarioFilmstrip;
import automation.browser.BrowserSession;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import io.cucumber.java.After;
import io.cucumber.java.AfterStep;
import io.cucumber.java.Before;
import io.cucumber.java.Scenario;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.OutputType;
import org.openqa.selenium.TakesScreenshot;
import org.openqa.selenium.WebDriver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public class ViewportHooks {

    private static final int MAX_FILMSTRIP_FRAMES = 12;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private static final String INSTALL_TELEMETRY_JS = """
            try {
              if (!window.__aegisEvidence) {
                const ev = { console: [], network: [] };
                const pushC = (lvl, msg, src) => {
                  if (ev.console.length >= 40) return;
                  ev.console.push({
                    level: lvl,
                    message: String(msg || '').slice(0, 500),
                    source: String(src || 'browser').slice(0, 120),
                    timestamp: new Date().toISOString()
                  });
                };
                const pushN = (m, u, st, txt, dur, rt, err) => {
                  if (ev.network.length >= 40) return;
                  ev.network.push({
                    method: String(m || 'GET').toUpperCase(),
                    url: String(u || '').slice(0, 400),
                    status: Number(st || 0),
                    statusText: String(txt || '').slice(0, 120),
                    durationMs: Math.max(0, Math.round(Number(dur || 0))),
                    resourceType: String(rt || 'fetch'),
                    errorText: String(err || '').slice(0, 240)
                  });
                };
                const origErr = console.error;
                console.error = function() {
                  try { pushC('ERROR', Array.from(arguments).map(String).join(' '), 'console.error'); } catch (e) {}
                  return origErr.apply(console, arguments);
                };
                const origWarn = console.warn;
                console.warn = function() {
                  try { pushC('WARN', Array.from(arguments).map(String).join(' '), 'console.warn'); } catch (e) {}
                  return origWarn.apply(console, arguments);
                };
                window.addEventListener('error', (e) => {
                  pushC('PAGEERROR', (e && e.message) ? e.message : 'Uncaught script error',
                    (e && e.filename) ? e.filename : 'window.onerror');
                });
                window.addEventListener('unhandledrejection', (e) => {
                  pushC('UNHANDLED_REJECTION', (e && e.reason) ? String(e.reason) : 'Unhandled promise rejection',
                    'promise');
                });
                if (typeof window.fetch === 'function') {
                  const origFetch = window.fetch.bind(window);
                  window.fetch = function(input, init) {
                    const t0 = performance.now();
                    const url = (typeof input === 'string') ? input : (input && input.url ? input.url : '');
                    const method = (init && init.method) ? init.method
                      : (input && input.method ? input.method : 'GET');
                    return origFetch(input, init).then((resp) => {
                      if (resp && resp.status >= 400) {
                        pushN(method, url, resp.status, resp.statusText, performance.now() - t0, 'fetch', '');
                      }
                      return resp;
                    }, (err) => {
                      pushN(method, url, 0, 'NetworkError', performance.now() - t0, 'fetch', String(err || ''));
                      throw err;
                    });
                  };
                }
                if (window.XMLHttpRequest) {
                  const origOpen = XMLHttpRequest.prototype.open;
                  const origSend = XMLHttpRequest.prototype.send;
                  XMLHttpRequest.prototype.open = function(m, u) {
                    this.__aegisM = m; this.__aegisU = u;
                    return origOpen.apply(this, arguments);
                  };
                  XMLHttpRequest.prototype.send = function() {
                    const t0 = performance.now();
                    this.addEventListener('loadend', () => {
                      if (this.status >= 400 || this.status === 0) {
                        pushN(this.__aegisM || 'GET', this.__aegisU || '', this.status,
                          this.statusText || '', performance.now() - t0, 'xhr',
                          this.status === 0 ? 'XHR aborted or network error' : '');
                      }
                    });
                    return origSend.apply(this, arguments);
                  };
                }
                window.__aegisEvidence = ev;
              }
            } catch (e) {}
            """;

    private static final String HARVEST_TELEMETRY_JS = """
            try {
              const ev = window.__aegisEvidence || { console: [], network: [] };
              const net = Array.isArray(ev.network) ? ev.network.slice() : [];
              try {
                const seen = new Set(net.map(n => (n.url || '') + ':' + (n.status || 0)));
                (performance.getEntriesByType('resource') || []).forEach(r => {
                  if (r && r.responseStatus >= 400 && net.length < 40) {
                    const k = (r.name || '') + ':' + r.responseStatus;
                    if (!seen.has(k)) {
                      seen.add(k);
                      net.push({
                        method: 'GET',
                        url: String(r.name || '').slice(0, 400),
                        status: Number(r.responseStatus),
                        statusText: 'HTTP ' + r.responseStatus,
                        durationMs: Math.max(0, Math.round(Number(r.duration || 0))),
                        resourceType: String(r.initiatorType || 'resource'),
                        errorText: ''
                      });
                    }
                  }
                });
              } catch (e) {}
              const errNodes = Array.from(document.querySelectorAll(
                "[data-test='error'], [role='alert'], .error, .alert-danger, .error-message-container"))
                .map(el => (el.innerText || el.textContent || '').trim())
                .filter(Boolean);
              const snippet = errNodes.length
                ? errNodes.join(' | ').slice(0, 1200)
                : ((document.body && document.body.innerText) ? document.body.innerText.trim().slice(0, 600) : '');
              return {
                url: String(window.location ? window.location.href : ''),
                title: String(document.title || ''),
                console: Array.isArray(ev.console) ? ev.console : [],
                network: net,
                domSnippet: snippet
              };
            } catch (e) {
              return { url: '', title: '', console: [], network: [], domSnippet: '' };
            }
            """;

    private boolean resizedForScenario;
    private String scenarioSlug = "java-scenario";
    private long scenarioStartMs;
    private final List<FilmstripFrame> filmstripFrames = new ArrayList<>();

    @Before
    public void initScenarioTelemetry(Scenario scenario) {
        this.resizedForScenario = false;
        this.filmstripFrames.clear();
        this.scenarioStartMs = System.currentTimeMillis();
        String name = scenario == null || scenario.getName() == null ? "scenario" : scenario.getName();
        this.scenarioSlug = "java-" + FailureEvidenceStore.toSlug(name);
    }

    @AfterStep
    public void ensureConfiguredViewport(Scenario scenario) {
        if (!BrowserSession.isOpen()) {
            return;
        }
        WebDriver driver = BrowserSession.currentDriver();
        if (driver == null) {
            return;
        }
        if (driver instanceof JavascriptExecutor js) {
            try {
                js.executeScript(INSTALL_TELEMETRY_JS);
            } catch (RuntimeException ignored) {
                // Non-fatal telemetry injection
            }
        }
        if (!resizedForScenario) {
            String viewport = System.getProperty("test.viewport", "desktop").trim().toLowerCase(Locale.ROOT);
            if (!"desktop".equals(viewport) && !viewport.isBlank()) {
                BrowserSession.applyViewport(driver);
            }
            resizedForScenario = true;
        }
        captureFilmstripFrame(driver, scenario != null && scenario.isFailed());
    }

    @After(order = 20000)
    public void captureFailureEvidence(Scenario scenario) {
        if (scenario == null || !scenario.isFailed() || !BrowserSession.isOpen()) {
            return;
        }
        WebDriver driver = BrowserSession.currentDriver();
        if (driver == null) {
            return;
        }
        try {
            Path projectRoot = Path.of("").toAbsolutePath().normalize();
            FailureEvidenceStore store = new FailureEvidenceStore(projectRoot);
            String slug = "java-" + FailureEvidenceStore.toSlug(scenario.getName());
            String screenshotUrl = "";

            if (driver instanceof TakesScreenshot ts) {
                try {
                    Files.createDirectories(store.evidenceDir());
                    byte[] png = ts.getScreenshotAs(OutputType.BYTES);
                    Path imgPath = store.evidenceDir().resolve(slug + ".png");
                    Files.write(imgPath, png);
                    screenshotUrl = "/reports/evidence/" + slug + ".png";
                } catch (IOException | RuntimeException ignored) {
                    // Best-effort screenshot capture
                }
            }

            String pageUrl = safeCurrentUrl(driver);
            String pageTitle = safeTitle(driver);
            List<ConsoleEntry> consoleEntries = new ArrayList<>();
            List<NetworkFailure> networkFailures = new ArrayList<>();
            String domSnippet = "";

            if (driver instanceof JavascriptExecutor js) {
                try {
                    Object raw = js.executeScript(HARVEST_TELEMETRY_JS);
                    if (raw instanceof Map<?, ?> map) {
                        if (pageUrl.isBlank()) {
                            pageUrl = strVal(map.get("url"));
                        }
                        if (pageTitle.isBlank()) {
                            pageTitle = strVal(map.get("title"));
                        }
                        domSnippet = strVal(map.get("domSnippet"));
                        extractConsoleEntries(map.get("console"), consoleEntries);
                        extractNetworkFailures(map.get("network"), networkFailures);
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort telemetry harvest
                }
            }

            String featureName = extractFeatureName(scenario);
            ScenarioEvidence evidence = new ScenarioEvidence(
                    slug,
                    scenario.getName(),
                    featureName,
                    "Java \u2022 BDD",
                    Instant.now().toString(),
                    pageUrl,
                    pageTitle,
                    screenshotUrl,
                    consoleEntries,
                    networkFailures,
                    domSnippet,
                    FailureEvidenceStore.buildSummary(consoleEntries, networkFailures)
            );
            store.save(evidence);
        } catch (IOException | RuntimeException ignored) {
            // Never break scenario teardown due to evidence capture
        }
    }

    @After(order = 19000)
    public void saveScenarioFilmstrip(Scenario scenario) {
        if (scenario == null || filmstripFrames.isEmpty()) {
            return;
        }
        try {
            Path filmstripDir = Path.of("").toAbsolutePath().normalize()
                    .resolve("target/site/aegis-reports/filmstrip");
            Files.createDirectories(filmstripDir);
            long durationMs = Math.max(1L, System.currentTimeMillis() - scenarioStartMs);
            String result = scenario.isFailed() ? "FAILURE" : "SUCCESS";
            ScenarioFilmstrip strip = new ScenarioFilmstrip(
                    scenarioSlug,
                    scenario.getName(),
                    extractFeatureName(scenario),
                    result,
                    durationMs,
                    List.copyOf(filmstripFrames)
            );
            Path target = filmstripDir.resolve(scenarioSlug + ".json");
            Path tmp = filmstripDir.resolve(scenarioSlug + ".json.tmp");
            Files.writeString(tmp, GSON.toJson(strip) + System.lineSeparator(), StandardCharsets.UTF_8);
            Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | RuntimeException ignored) {
            // Never fail scenario teardown due to filmstrip persistence
        }
    }

    private void captureFilmstripFrame(WebDriver driver, boolean failedStep) {
        if (!(driver instanceof TakesScreenshot ts) || filmstripFrames.size() >= MAX_FILMSTRIP_FRAMES) {
            return;
        }
        try {
            Path filmstripDir = Path.of("").toAbsolutePath().normalize()
                    .resolve("target/site/aegis-reports/filmstrip");
            Files.createDirectories(filmstripDir);
            int idx = filmstripFrames.size() + 1;
            String fname = String.format("%s_%02d.png", scenarioSlug, idx);
            byte[] png = ts.getScreenshotAs(OutputType.BYTES);
            Files.write(filmstripDir.resolve(fname), png);
            String pageLabel = shortPageLabel(driver);
            String desc = failedStep
                    ? "Step " + idx + " — Failure Snapshot (" + pageLabel + ")"
                    : "Step " + idx + " — " + pageLabel;
            filmstripFrames.add(new FilmstripFrame(
                    idx,
                    desc,
                    failedStep ? "FAILURE" : "SUCCESS",
                    "/reports/filmstrip/" + fname
            ));
        } catch (IOException | RuntimeException ignored) {
            // Non-fatal filmstrip frame capture
        }
    }

    private static String shortPageLabel(WebDriver driver) {
        String title = safeTitle(driver).trim();
        String url = safeCurrentUrl(driver).trim();
        if (!title.isBlank()) {
            return title.length() > 48 ? title.substring(0, 48) + "..." : title;
        }
        if (!url.isBlank()) {
            return url.length() > 56 ? url.substring(0, 56) + "..." : url;
        }
        return "Browser Step";
    }

    private static void extractConsoleEntries(Object rawList, List<ConsoleEntry> sink) {
        if (!(rawList instanceof List<?> items)) {
            return;
        }
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                String msg = strVal(m.get("message"));
                if (!msg.isBlank()) {
                    sink.add(new ConsoleEntry(
                            strValOrDefault(m.get("level"), "ERROR"),
                            msg,
                            strValOrDefault(m.get("source"), "browser"),
                            strVal(m.get("timestamp"))
                    ));
                }
            }
        }
    }

    private static void extractNetworkFailures(Object rawList, List<NetworkFailure> sink) {
        if (!(rawList instanceof List<?> items)) {
            return;
        }
        for (Object item : items) {
            if (item instanceof Map<?, ?> m) {
                String url = strVal(m.get("url"));
                if (!url.isBlank()) {
                    sink.add(new NetworkFailure(
                            strValOrDefault(m.get("method"), "GET"),
                            url,
                            intVal(m.get("status")),
                            strVal(m.get("statusText")),
                            longVal(m.get("durationMs")),
                            strValOrDefault(m.get("resourceType"), "fetch"),
                            strVal(m.get("errorText"))
                    ));
                }
            }
        }
    }

    private static String extractFeatureName(Scenario scenario) {
        if (scenario == null || scenario.getUri() == null) {
            return "";
        }
        String uri = scenario.getUri().toString();
        int slash = uri.lastIndexOf('/');
        String file = slash >= 0 ? uri.substring(slash + 1) : uri;
        return file.replace(".feature", "").replace('_', ' ');
    }

    private static String safeCurrentUrl(WebDriver driver) {
        try {
            String u = driver.getCurrentUrl();
            return u == null ? "" : u;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String safeTitle(WebDriver driver) {
        try {
            String t = driver.getTitle();
            return t == null ? "" : t;
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private static String strVal(Object o) {
        return o == null ? "" : String.valueOf(o);
    }

    private static String strValOrDefault(Object o, String fallback) {
        String v = strVal(o).trim();
        return v.isEmpty() ? fallback : v;
    }

    private static int intVal(Object o) {
        if (o instanceof Number n) {
            return n.intValue();
        }
        try {
            return o == null ? 0 : Integer.parseInt(String.valueOf(o));
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    private static long longVal(Object o) {
        if (o instanceof Number n) {
            return n.longValue();
        }
        try {
            return o == null ? 0L : Long.parseLong(String.valueOf(o));
        } catch (NumberFormatException ignored) {
            return 0L;
        }
    }
}
