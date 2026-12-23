/* Grafana Labs-Style Performance Observability Dashboard for Serenity Studio */
(function () {
    let pollTimer = null;
    let latestSnap = null;

    function $(id) {
        return document.getElementById(id);
    }

    function esc(v) {
        return String(v ?? "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;");
    }

    async function fetchPerf() {
        const points = $("gf-time-window") ? Number($("gf-time-window").value) || 90 : 90;
        try {
            const res = await fetch(`/api/performance?points=${points}`);
            if (!res.ok) {
                return;
            }
            latestSnap = await res.json();
            renderAll(latestSnap);
        } catch (ignored) {
            // Non-blocking poll
        }
    }

    function setCardState(cardId, level) {
        const c = $(cardId);
        if (!c) {
            return;
        }
        c.classList.remove("state-warn", "state-crit", "state-info");
        if (level) {
            c.classList.add(level);
        }
    }

    function renderSparkline(svgId, values, color) {
        const svg = $(svgId);
        if (!svg) {
            return;
        }
        const pts = (values && values.length >= 2) ? values : [0, 0];
        const max = Math.max(1, ...pts);
        const min = Math.min(0, ...pts);
        const span = Math.max(1, max - min);
        const w = 180;
        const h = 34;

        const coords = pts.map((v, i) => {
            const x = (i / Math.max(1, pts.length - 1)) * w;
            const y = h - 3 - ((v - min) / span) * (h - 6);
            return `${x.toFixed(1)},${y.toFixed(1)}`;
        });
        const linePath = "M " + coords.join(" L ");
        const areaPath = linePath + ` L ${w},${h} L 0,${h} Z`;
        svg.innerHTML = `
            <path d="${areaPath}" fill="${color}" fill-opacity="0.16" />
            <path d="${linePath}" fill="none" stroke="${color}" stroke-width="1.8" />
        `;
    }

    function renderSystemTimeSeries(series) {
        const box = $("gf-system-chart");
        if (!box) {
            return;
        }
        if (!series || series.length < 2) {
            box.innerHTML = `<div class="empty-state">Collecting live telemetry samples every 2 seconds...</div>`;
            return;
        }
        const w = 560;
        const h = 210;
        const padL = 36;
        const padR = 12;
        const padT = 12;
        const padB = 24;
        const plotW = w - padL - padR;
        const plotH = h - padT - padB;

        const gridLines = [0, 25, 50, 75, 100].map(pct => {
            const y = padT + plotH - (pct / 100) * plotH;
            return `<line x1="${padL}" y1="${y}" x2="${w - padR}" y2="${y}" stroke="#26334d" stroke-dasharray="3 3" />
                    <text x="4" y="${y + 4}" fill="#94a3b8" font-size="10">${pct}%</text>`;
        }).join("");

        const buildPath = (extractor) => {
            const pts = series.map((s, i) => {
                const x = padL + (i / Math.max(1, series.length - 1)) * plotW;
                const val = Math.max(0, Math.min(100, extractor(s)));
                const y = padT + plotH - (val / 100) * plotH;
                return `${x.toFixed(1)},${y.toFixed(1)}`;
            });
            return "M " + pts.join(" L ");
        };

        const cpuPath = buildPath(s => s.cpuPercent || 0);
        const heapPath = buildPath(s => s.heapPercent || 0);
        const analystPath = buildPath(s => Math.min(100, (s.activeAnalysts || 0) * 25));

        const cpuArea = cpuPath + ` L ${w - padR},${padT + plotH} L ${padL},${padT + plotH} Z`;
        const heapArea = heapPath + ` L ${w - padR},${padT + plotH} L ${padL},${padT + plotH} Z`;

        const firstTime = (series[0].timestamp || "").slice(11, 19);
        const midTime = (series[Math.floor(series.length / 2)].timestamp || "").slice(11, 19);
        const lastTime = (series[series.length - 1].timestamp || "").slice(11, 19);

        box.innerHTML = `
            <svg viewBox="0 0 ${w} ${h}" style="width:100%; height:215px; display:block;">
                ${gridLines}
                <path d="${heapArea}" fill="#5794f2" fill-opacity="0.14" />
                <path d="${cpuArea}" fill="#ff9830" fill-opacity="0.14" />
                <path d="${heapPath}" fill="none" stroke="#5794f2" stroke-width="2" />
                <path d="${cpuPath}" fill="none" stroke="#ff9830" stroke-width="2" />
                <path d="${analystPath}" fill="none" stroke="#73bf69" stroke-width="1.8" stroke-dasharray="4 3" />
                <text x="${padL}" y="${h - 5}" fill="#94a3b8" font-size="10">${esc(firstTime)}</text>
                <text x="${padL + plotW / 2 - 20}" y="${h - 5}" fill="#94a3b8" font-size="10">${esc(midTime)}</text>
                <text x="${w - padR - 46}" y="${h - 5}" fill="#94a3b8" font-size="10">${esc(lastTime)}</text>
            </svg>
        `;
    }

    function renderProbeChart(probe) {
        const box = $("gf-probe-chart");
        const meta = $("gf-probe-summary");
        if (!box || !meta) {
            return;
        }
        if (!probe || !probe.latenciesMs || !probe.latenciesMs.length) {
            box.innerHTML = `<div class="empty-state">Click <strong>Run HTTP Load Probe</strong> above to fire a live Grafana k6-style latency &amp; throughput test against your target app.</div>`;
            meta.innerHTML = "";
            return;
        }

        const vals = probe.latenciesMs;
        const slaMs = 500;
        const maxVal = Math.max(slaMs + 100, ...vals);
        const w = 560;
        const h = 190;
        const padL = 44;
        const padR = 12;
        const padT = 12;
        const padB = 22;
        const plotW = w - padL - padR;
        const plotH = h - padT - padB;

        const steps = [0, 0.25, 0.5, 0.75, 1];
        const grid = steps.map(f => {
            const val = Math.round(maxVal * f);
            const y = padT + plotH - f * plotH;
            return `<line x1="${padL}" y1="${y}" x2="${w - padR}" y2="${y}" stroke="#26334d" stroke-dasharray="3 3" />
                    <text x="4" y="${y + 4}" fill="#94a3b8" font-size="10">${val}ms</text>`;
        }).join("");

        const slaY = padT + plotH - (slaMs / maxVal) * plotH;
        const coords = vals.map((v, i) => {
            const x = padL + (i / Math.max(1, vals.length - 1)) * plotW;
            const y = padT + plotH - (v / maxVal) * plotH;
            return `${x.toFixed(1)},${y.toFixed(1)}`;
        });
        const line = "M " + coords.join(" L ");
        const area = line + ` L ${w - padR},${padT + plotH} L ${padL},${padT + plotH} Z`;

        box.innerHTML = `
            <svg viewBox="0 0 ${w} ${h}" style="width:100%; height:195px; display:block;">
                ${grid}
                <line x1="${padL}" y1="${slaY}" x2="${w - padR}" y2="${slaY}" stroke="#f2495c" stroke-width="1.5" stroke-dasharray="6 4" />
                <path d="${area}" fill="#73bf69" fill-opacity="0.16" />
                <path d="${line}" fill="none" stroke="#73bf69" stroke-width="2" />
                <text x="${padL}" y="${h - 4}" fill="#94a3b8" font-size="10">Req #1</text>
                <text x="${w - padR - 46}" y="${h - 4}" fill="#94a3b8" font-size="10">Req #${vals.length}</text>
            </svg>
        `;

        const statuses = Object.entries(probe.statusCounts || {})
            .map(([k, v]) => `<span class="pill ${k.startsWith("HTTP 2") ? "pill-green" : "pill-red"}">${esc(k)}: ${v}</span>`)
            .join("");

        meta.innerHTML = `
            <span class="pill pill-indigo">${probe.requestsPerSecond} req/s</span>
            <span class="pill pill-muted">p50: ${probe.p50Ms}ms</span>
            <span class="pill ${probe.p95Ms > 500 ? "pill-amber" : "pill-green"}">p95: ${probe.p95Ms}ms</span>
            <span class="pill pill-muted">p99: ${probe.p99Ms}ms</span>
            ${statuses}
        `;
    }

    function buildSemiGauge(label, percent, displayText, invertColor = false) {
        const clamped = Math.max(0, Math.min(100, percent || 0));
        let color = "#73bf69";
        if (invertColor) {
            color = clamped >= 95 ? "#73bf69" : (clamped >= 80 ? "#ff9830" : "#f2495c");
        } else {
            color = clamped >= 85 ? "#f2495c" : (clamped >= 65 ? "#ff9830" : "#73bf69");
        }
        const radius = 50;
        const arcLen = Math.PI * radius;
        const dash = (clamped / 100) * arcLen;
        return `
            <div class="gf-gauge-box">
                <svg viewBox="0 0 130 82" width="130" height="82">
                    <path d="M 15 68 A 50 50 0 0 1 115 68" fill="none" stroke="#26334d" stroke-width="11" stroke-linecap="round" />
                    <path d="M 15 68 A 50 50 0 0 1 115 68" fill="none" stroke="${color}" stroke-width="11" stroke-linecap="round"
                          stroke-dasharray="${dash.toFixed(1)} ${arcLen.toFixed(1)}" />
                    <text x="65" y="64" text-anchor="middle" fill="${color}" font-size="18" font-weight="800">${esc(displayText)}</text>
                </svg>
                <div class="gf-gauge-label">${esc(label)}</div>
            </div>
        `;
    }

    function renderSlowestBars(items) {
        const el = $("gf-slowest-bars");
        if (!el) {
            return;
        }
        if (!items || !items.length) {
            el.innerHTML = `<div class="empty-state">Run any Serenity suite to visualize scenario latency bottlenecks here.</div>`;
            return;
        }
        const maxMs = Math.max(500, ...items.map(i => i.durationMs || 0));
        el.innerHTML = items.map(item => {
            const pct = Math.max(4, Math.min(100, Math.round((item.durationMs / maxMs) * 100)));
            const grad = item.durationMs > 5000
                ? "linear-gradient(90deg, #ff9830, #f2495c)"
                : item.durationMs > 2000
                    ? "linear-gradient(90deg, #73bf69, #ff9830)"
                    : "linear-gradient(90deg, #37872d, #73bf69)";
            const valColor = item.durationMs > 5000 ? "#f2495c" : (item.durationMs > 2000 ? "#ff9830" : "#73bf69");
            return `
                <div class="gf-bar-row">
                    <div class="gf-bar-row-top">
                        <span class="gf-bar-name" title="${esc(item.scenarioName)}">${esc(item.scenarioName)}</span>
                        <strong style="color:${valColor};">${item.durationMs} ms</strong>
                    </div>
                    <div class="gf-bar-track">
                        <div class="gf-bar-fill" style="width:${pct}%; background:${grad};"></div>
                    </div>
                </div>
            `;
        }).join("");
    }

    function renderAll(snap) {
        if (!snap) {
            return;
        }
        const sys = snap.currentSystem || {};
        const sm = snap.scenarioMetrics || {};
        const series = snap.timeSeries || [];
        const probe = snap.latestProbe;

        if ($("gf-last-updated")) {
            $("gf-last-updated").textContent = "Updated " + (sys.timestamp || "").slice(11, 19) + " UTC";
        }

        // 1. Stat cards
        $("gf-val-p95").textContent = sm.totalMeasured ? `${sm.p95Ms} ms` : "--";
        $("gf-sub-p95").textContent = sm.totalMeasured
            ? `p50: ${sm.p50Ms}ms | max: ${sm.maxMs}ms (${sm.totalMeasured} tests)` : "No scenario timings yet";
        setCardState("gf-card-p95", sm.p95Ms > 6000 ? "state-crit" : (sm.p95Ms > 2500 ? "state-warn" : ""));
        renderSparkline("gf-spark-p95", (snap.runTrends || []).map(r => r.secPerScenario * 1000),
            sm.p95Ms > 6000 ? "#f2495c" : "#73bf69");

        $("gf-val-throughput").textContent = sm.scenariosPerMinute ? `${sm.scenariosPerMinute}/m` : "--";
        $("gf-sub-throughput").textContent = `Avg scenario: ${sm.avgMs || 0} ms`;
        setCardState("gf-card-throughput", "state-info");
        renderSparkline("gf-spark-throughput", (snap.runTrends || []).map(r => r.totalScenarios), "#5794f2");

        $("gf-val-error").textContent = `${sm.errorRatePercent ?? 0}%`;
        $("gf-sub-error").textContent = `Pass SLA: ${sm.passSlaPercent ?? 100}%`;
        setCardState("gf-card-error", sm.errorRatePercent > 5 ? "state-crit" : (sm.errorRatePercent > 0 ? "state-warn" : ""));
        renderSparkline("gf-spark-error", (snap.runTrends || []).map(r => r.failedScenarios),
            sm.errorRatePercent > 0 ? "#f2495c" : "#73bf69");

        $("gf-val-cpu").textContent = `${sys.cpuPercent ?? 0}%`;
        $("gf-sub-cpu").textContent = `Live JVM threads: ${sys.liveThreads ?? 0}`;
        setCardState("gf-card-cpu", sys.cpuPercent > 85 ? "state-crit" : (sys.cpuPercent > 65 ? "state-warn" : ""));
        renderSparkline("gf-spark-cpu", series.map(s => s.cpuPercent || 0), "#ff9830");

        $("gf-val-heap").textContent = `${sys.heapUsedMb ?? 0} MB`;
        $("gf-sub-heap").textContent = `of ${sys.heapMaxMb ?? 0} MB (${sys.heapPercent ?? 0}%)`;
        setCardState("gf-card-heap", sys.heapPercent > 85 ? "state-crit" : (sys.heapPercent > 65 ? "state-warn" : "state-info"));
        renderSparkline("gf-spark-heap", series.map(s => s.heapPercent || 0), "#5794f2");

        if (probe) {
            $("gf-val-probe").textContent = `${probe.p95Ms} ms`;
            $("gf-sub-probe").textContent = `${probe.requestsPerSecond} req/s (${probe.successCount}/${probe.totalRequests} OK)`;
            setCardState("gf-card-probe", probe.p95Ms > 1000 ? "state-crit" : (probe.p95Ms > 500 ? "state-warn" : ""));
            renderSparkline("gf-spark-probe", probe.latenciesMs || [], probe.p95Ms > 500 ? "#ff9830" : "#73bf69");
        } else {
            $("gf-val-probe").textContent = "--";
            $("gf-sub-probe").textContent = "Click Run HTTP Load Probe";
            setCardState("gf-card-probe", "state-info");
            renderSparkline("gf-spark-probe", [0, 0], "#5794f2");
        }

        // 2. Time-series & probe charts
        renderSystemTimeSeries(series);
        renderProbeChart(probe);

        // 3. Gauges & slowest scenarios bar gauge
        const gaugesEl = $("gf-gauges-row");
        if (gaugesEl) {
            gaugesEl.innerHTML = buildSemiGauge("CPU Utilization", sys.cpuPercent, `${Math.round(sys.cpuPercent || 0)}%`, false)
                + buildSemiGauge("JVM Heap Usage", sys.heapPercent, `${Math.round(sys.heapPercent || 0)}%`, false)
                + buildSemiGauge("Test Pass SLA", sm.passSlaPercent ?? 100, `${Math.round(sm.passSlaPercent ?? 100)}%`, true);
        }
        renderSlowestBars(sm.slowestScenarios || []);
    }

    async function runLoadProbe() {
        const btn = $("gf-run-probe-btn");
        if (!btn) {
            return;
        }
        btn.disabled = true;
        btn.textContent = "Probing...";
        try {
            const res = await fetch("/api/performance/probe", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    url: $("gf-probe-url").value.trim(),
                    virtualUsers: Number($("gf-probe-vus").value) || 5,
                    totalRequests: Number($("gf-probe-reqs").value) || 20
                })
            });
            const data = await res.json();
            if (!res.ok) {
                throw new Error(data.error || "Probe failed");
            }
            await fetchPerf();
        } catch (err) {
            if (typeof window.showToast === "function") {
                window.showToast("Load probe failed: " + err.message, true);
            }
        } finally {
            btn.disabled = false;
            btn.textContent = "Run HTTP Load Probe";
        }
    }

    function restartAutoRefresh() {
        if (pollTimer) {
            clearInterval(pollTimer);
            pollTimer = null;
        }
        const rate = $("gf-refresh-rate") ? Number($("gf-refresh-rate").value) : 2000;
        if (rate > 0) {
            pollTimer = setInterval(() => {
                const panel = $("tab-performance");
                if (panel && panel.classList.contains("active")) {
                    fetchPerf();
                }
            }, rate);
        }
    }

    window.SerenityPerfDashboard = {
        init() {
            if ($("gf-refresh-now")) {
                $("gf-refresh-now").addEventListener("click", fetchPerf);
            }
            if ($("gf-time-window")) {
                $("gf-time-window").addEventListener("change", fetchPerf);
            }
            if ($("gf-refresh-rate")) {
                $("gf-refresh-rate").addEventListener("change", restartAutoRefresh);
            }
            if ($("gf-run-probe-btn")) {
                $("gf-run-probe-btn").addEventListener("click", runLoadProbe);
            }
            restartAutoRefresh();
            fetchPerf();
        },
        refresh: fetchPerf,
        runProbe: runLoadProbe
    };
})();
