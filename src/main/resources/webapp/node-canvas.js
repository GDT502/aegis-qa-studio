/* Interactive Floating Node-Graph Canvas for Aegis QA Studio */
(function () {
    const POS_STORAGE_KEY = "studio-canvas-positions";

    function loadSavedPositions() {
        try {
            const raw = localStorage.getItem(POS_STORAGE_KEY);
            return raw ? JSON.parse(raw) : {};
        } catch (e) {
            return {};
        }
    }

    function savePositions() {
        try {
            localStorage.setItem(POS_STORAGE_KEY, JSON.stringify(state.positions));
        } catch (e) {
            // Ignore storage quota errors
        }
    }

    const state = {
        mode: "execution",
        zoom: 1,
        nodes: [],
        edges: [],
        positions: loadSavedPositions(),
        selectedNodeId: null,
        dragging: null,
        latestWorkspace: null,
        latestRun: null,
        latestInsights: null,
        knownClones: new Set(),
        searchQuery: "",
        impactFeatureTitles: null
    };

    function el(id) {
        return document.getElementById(id);
    }

    function esc(v) {
        return String(v ?? "")
            .replace(/&/g, "&amp;")
            .replace(/</g, "&lt;")
            .replace(/>/g, "&gt;")
            .replace(/"/g, "&quot;");
    }

    function buildExecutionGraph() {
        const ws = state.latestWorkspace;
        const run = state.latestRun;
        const ins = state.latestInsights;

        const isRunning = !!(run && run.running);
        const totalScenarios = ws
            ? ws.features.reduce((s, f) => s + f.scenarios.length, 0)
            : 0;
        const healingCount = ws ? (ws.healingEvents || []).length : 0;
        const historyCount = ins && ins.history && ins.history.runs ? ins.history.runs.length : 0;
        const a11yCount = ins && ins.quality && ins.quality.accessibilityReports
            ? ins.quality.accessibilityReports.length : 0;
        const a11yCrit = ins && ins.quality && ins.quality.accessibilityReports
            ? ins.quality.accessibilityReports.reduce((s, p) => s + (p.criticalCount || 0), 0) : 0;
        const visCount = ins && ins.quality && ins.quality.visualReports
            ? ins.quality.visualReports.length : 0;

        const lanes = (run && run.analystLanes && run.analystLanes.length)
            ? run.analystLanes
            : [
                {
                    analystId: "A1",
                    name: "Alex (Analyst 1 — Base)",
                    status: "Ready",
                    browserThreads: 2,
                    completedScenarios: 0,
                    currentTask: "Waiting for Run Suite...",
                    clonedAtRuntime: false,
                    clonedAt: ""
                },
                {
                    analystId: "A2-standby",
                    name: "Auto-Clone Slot (Standby)",
                    status: "Standby",
                    browserThreads: 0,
                    completedScenarios: 0,
                    currentTask: "Auto-clones mid-run when ETA exceeds SLA",
                    clonedAtRuntime: false,
                    clonedAt: ""
                }
            ];

        const nodes = [];
        const edges = [];

        // 1. Sprint Queue Node
        const queueRemaining = run ? (run.queueRemaining || 0) : 0;
        const queueTotal = run ? (run.queueTotal || 0) : 0;
        nodes.push({
            id: "queue",
            kind: "queue",
            badge: isRunning ? `${queueRemaining} left` : `${totalScenarios} scenarios`,
            badgeClass: isRunning ? "pill-amber" : "pill-indigo",
            title: "Sprint Scenario Queue",
            subtitle: "Work-Stealing Backlog",
            accent: "#6366f1",
            defaultX: 30,
            defaultY: 165,
            fields: [
                { k: "Features", v: ws ? ws.features.length : 0 },
                { k: "Queued Batches", v: queueTotal ? `${queueRemaining} / ${queueTotal}` : "Ready" },
                { k: "Progress", v: run ? `${run.progressPercent || 0}%` : "Idle" }
            ],
            payload: {
                totalFeatures: ws ? ws.features.length : 0,
                totalScenarios,
                queueRemaining,
                queueTotal,
                sprintStages: ws ? ws.sprintStages : []
            },
            action: { label: "Run Suite Now", type: "start-run" }
        });

        // 2. Elastic Orchestrator Node
        const etaText = isRunning && run.estimatedRemainingSeconds > 0
            ? `~${run.estimatedRemainingSeconds}s` : "--";
        const activeAnalysts = run ? (run.activeAnalysts || 1) : 1;
        const maxAnalysts = run ? (run.maxAnalysts || 3) : 3;
        const clonesSpawned = run ? (run.clonesSpawned || 0) : 0;
        nodes.push({
            id: "orchestrator",
            kind: "orchestrator",
            badge: isRunning ? (clonesSpawned > 0 ? `${clonesSpawned} Cloned!` : "Watching SLA") : "Idle",
            badgeClass: clonesSpawned > 0 ? "pill-amber" : (isRunning ? "pill-green" : "pill-muted"),
            title: "Elastic Orchestrator",
            subtitle: "Runtime Autoscaler Watchdog",
            accent: "#06b6d4",
            defaultX: 295,
            defaultY: 165,
            fields: [
                { k: "Active Analysts", v: `${activeAnalysts} / ${maxAnalysts}` },
                { k: "Est. ETA", v: etaText },
                { k: "Phase", v: run ? (run.phase || "Idle").slice(0, 26) : "Idle" }
            ],
            payload: {
                phase: run ? run.phase : "Idle",
                activeAnalysts,
                maxAnalysts,
                clonesSpawned,
                estimatedRemainingSeconds: run ? run.estimatedRemainingSeconds : 0,
                scalingTimeline: run ? run.scalingTimeline : []
            },
            action: run && run.canCloneNow
                ? { label: "+ Clone Analyst Now", type: "clone-now" }
                : { label: "Run Suite Now", type: "start-run" }
        });

        edges.push({
            from: "queue",
            to: "orchestrator",
            animated: isRunning,
            color: "#818cf8"
        });

        // 3. Dynamic Floating Analyst Nodes (Base + Runtime Clones — scales cleanly up to 12 lanes!)
        const laneSpacing = lanes.length <= 4 ? 148 : (lanes.length <= 8 ? 116 : 96);
        const startY = Math.max(16, 225 - ((lanes.length - 1) * laneSpacing) / 2);

        lanes.forEach((lane, idx) => {
            const nodeId = "analyst-" + lane.analystId;
            const isStandby = lane.status === "Standby";
            const isClone = !!lane.clonedAtRuntime;
            const isNewClone = isClone && !state.knownClones.has(nodeId);
            if (isClone) {
                state.knownClones.add(nodeId);
            }

            const badgeClass = lane.status === "Completed" ? "pill-green"
                : isClone ? "pill-amber"
                : isStandby ? "pill-muted" : "pill-indigo";

            const expectedTotal = run ? Math.max(1, run.expectedScenarios || 1) : 1;
            const sharePct = Math.min(100, Math.round((lane.completedScenarios / expectedTotal) * 100));

            nodes.push({
                id: nodeId,
                kind: isClone ? "clone" : (isStandby ? "standby" : "analyst"),
                spawnPop: isNewClone,
                standby: isStandby,
                progressPct: !isStandby && (isRunning || lane.completedScenarios > 0) ? sharePct : null,
                badge: lane.status,
                badgeClass,
                title: lane.name,
                subtitle: isClone ? "Full-Stack Runtime Clone" : (isStandby ? "Elastic Reserve" : "Full-Stack Generalist"),
                accent: isClone ? "#22d3ee" : (isStandby ? "#475569" : "#6366f1"),
                defaultX: 575,
                defaultY: Math.round(startY + idx * laneSpacing),
                fields: [
                    { k: "Threads", v: `${lane.browserThreads} Firefox` },
                    { k: "Completed", v: `${lane.completedScenarios} scenario(s)` },
                    { k: "Task", v: (lane.currentTask || "Ready").slice(0, 28) }
                ],
                payload: lane,
                action: isStandby && run && run.canCloneNow
                    ? { label: "Activate Clone Now", type: "clone-now" }
                    : null
            });

            edges.push({
                from: "orchestrator",
                to: nodeId,
                animated: isRunning && !isStandby && lane.status !== "Completed",
                dashed: isStandby,
                color: isClone ? "#22d3ee" : (isStandby ? "#475569" : "#818cf8")
            });

            if (!isStandby) {
                edges.push({
                    from: nodeId,
                    to: "healing",
                    animated: isRunning && lane.status !== "Completed",
                    color: "#f59e0b"
                });
                edges.push({
                    from: nodeId,
                    to: "quality",
                    animated: isRunning && lane.status !== "Completed",
                    color: "#10b981"
                });
                edges.push({
                    from: nodeId,
                    to: "reports",
                    animated: isRunning && lane.status !== "Completed",
                    color: "#a78bfa"
                });
            }
        });

        // 4. Right Column: Self-Healing, Quality Gates & Aegis Reports / Store
        nodes.push({
            id: "healing",
            kind: "service",
            badge: healingCount > 0 ? `${healingCount} healed` : "Active",
            badgeClass: healingCount > 0 ? "pill-amber" : "pill-green",
            title: "4-Tier Self-Healing",
            subtitle: ws && ws.geminiConfigured ? `Gemini Free Tier + DOM` : "Local DOM Heuristic",
            accent: "#f59e0b",
            defaultX: 870,
            defaultY: 36,
            fields: [
                { k: "AI Engine", v: ws && ws.geminiConfigured ? ws.geminiModel : "Local ($0)" },
                { k: "Healed Locators", v: healingCount },
                { k: "Auto-Patcher", v: "1-Click Diff Ready" }
            ],
            payload: {
                geminiConfigured: ws ? ws.geminiConfigured : false,
                events: ws ? ws.healingEvents : []
            },
            action: { label: "Open Self-Healing Tab", type: "open-tab", tab: "triage" }
        });

        nodes.push({
            id: "quality",
            kind: "service",
            badge: a11yCrit > 0 ? `${a11yCrit} critical` : "Healthy",
            badgeClass: a11yCrit > 0 ? "pill-red" : "pill-green",
            title: "WCAG & Visual Gates",
            subtitle: "Accessibility + Pixel Diff",
            accent: "#10b981",
            defaultX: 870,
            defaultY: 196,
            fields: [
                { k: "WCAG Audits", v: `${a11yCount} page(s)` },
                { k: "Visual Baselines", v: `${visCount} page(s)` },
                { k: "Critical a11y", v: a11yCrit }
            ],
            payload: ins ? ins.quality : {},
            action: { label: "Run @quality Gates", type: "run-tag", tag: "@quality" }
        });

        const latestRun = ws ? ws.latestRun : null;
        const passText = latestRun && latestRun.total > 0
            ? `${latestRun.passed} / ${latestRun.total} passed`
            : "Not run yet";
        nodes.push({
            id: "reports",
            kind: "database",
            badge: `${historyCount} runs`,
            badgeClass: latestRun && (latestRun.failed + latestRun.broken) > 0 ? "pill-red" : "pill-green",
            title: "Reports & History Store",
            subtitle: "Unified Reports + JSON Store",
            accent: "#a855f7",
            defaultX: 870,
            defaultY: 356,
            fields: [
                { k: "Latest Run", v: passText },
                { k: "Saved Runs", v: `${historyCount} in store` },
                { k: "Speed ROI", v: ins && ins.history && ins.history.speedBenchmark
                    ? `${ins.history.speedBenchmark.estimatedSpeedupPercent}%` : "--" }
            ],
            payload: {
                latestRun,
                historySummary: ins && ins.history ? ins.history.speedBenchmark : null,
                flakyScenarios: ins && ins.history ? ins.history.flakyScenarios : []
            },
            action: { label: "Open Interactive Report", type: "open-report" }
        });

        state.nodes = nodes;
        state.edges = edges;
    }

    function buildCoverageGraph() {
        const ws = state.latestWorkspace;
        if (!ws) {
            state.nodes = [];
            state.edges = [];
            return;
        }
        const nodes = [];
        const edges = [];

        // Column 1: Sprint Stages (like parent collections)
        const stages = ws.sprintStages || [];
        stages.forEach((st, idx) => {
            const stageId = "stage-" + st.key;
            const colorMap = {
                in_dev: "#f59e0b",
                ready_in_qa: "#6366f1",
                shipped: "#10b981",
                self_healing: "#06b6d4"
            };
            nodes.push({
                id: stageId,
                kind: "stage",
                badge: `${st.totalScenarios} scen.`,
                badgeClass: "pill-indigo",
                title: st.label,
                subtitle: st.tagName,
                accent: colorMap[st.key] || "#6366f1",
                defaultX: 28,
                defaultY: 28 + idx * 140,
                fields: [
                    { k: "Passed", v: st.latestPassed },
                    { k: "Failed", v: st.latestFailed },
                    { k: "Pending", v: st.latestPending }
                ],
                payload: st,
                action: { label: `Run ${st.tagName}`, type: "run-tag", tag: st.tagName }
            });
        });

        // Column 2: Feature File Nodes (Document Collections)
        const features = (ws.features || []).slice(0, 10);
        features.forEach((f, idx) => {
            const fId = "feat-" + idx;
            const colOffset = idx >= 5 ? 270 : 0;
            const row = idx % 5;
            const firstTag = (f.tags || [])[0] || "";
            nodes.push({
                id: fId,
                kind: "feature",
                badge: `${f.scenarios.length} scen.`,
                badgeClass: "pill-green",
                title: f.featureTitle.slice(0, 28),
                subtitle: f.relativePath,
                accent: "#10b981",
                defaultX: 320 + colOffset,
                defaultY: 24 + row * 124,
                fields: [
                    { k: "Capability", v: f.capability },
                    { k: "Tags", v: (f.tags || []).slice(0, 2).join(" ") || "none" }
                ],
                payload: f,
                action: firstTag ? { label: `Run ${firstTag}`, type: "run-tag", tag: firstTag } : null
            });

            // Link from matching stage(s)
            stages.forEach(st => {
                if ((st.featureTitles || []).includes(f.featureTitle)) {
                    edges.push({
                        from: "stage-" + st.key,
                        to: fId,
                        color: "#6366f1"
                    });
                }
            });
        });

        // Column 3: Step Definition Classes grouped by sourceFile
        const stepCounts = {};
        (ws.stepPatterns || []).forEach(p => {
            stepCounts[p.sourceFile] = (stepCounts[p.sourceFile] || 0) + 1;
        });
        const stepFiles = Object.entries(stepCounts).slice(0, 8);
        stepFiles.forEach(([fileName, count], idx) => {
            const sId = "steps-" + idx;
            nodes.push({
                id: sId,
                kind: "steps",
                badge: `${count} steps`,
                badgeClass: "pill-amber",
                title: fileName.replace(".java", ""),
                subtitle: "Cucumber Step Glue",
                accent: "#f59e0b",
                defaultX: 880,
                defaultY: 24 + idx * 96,
                fields: [
                    { k: "Annotations", v: `${count} reusable` }
                ],
                payload: {
                    fileName,
                    patterns: (ws.stepPatterns || []).filter(p => p.sourceFile === fileName)
                },
                action: { label: "View in Coverage Tab", type: "open-tab", tab: "coverage" }
            });

            // Connect matching feature -> step class by keyword overlap
            const stem = fileName.toLowerCase().replace("steps.java", "");
            features.forEach((f, fIdx) => {
                const hay = (f.relativePath + " " + f.featureTitle).toLowerCase();
                if ((stem.includes("auth") && hay.includes("auth"))
                        || (stem.includes("shop") && hay.includes("shop"))
                        || (stem.includes("heal") && hay.includes("heal"))
                        || (stem.includes("api") && hay.includes("api"))
                        || (stem.includes("quality") && hay.includes("quality"))
                        || (stem.includes("password") && hay.includes("password"))) {
                    edges.push({
                        from: "feat-" + fIdx,
                        to: sId,
                        color: "#f59e0b"
                    });
                }
            });
        });

        state.nodes = nodes;
        state.edges = edges;
    }

    function getNodePos(node) {
        const key = state.mode + ":" + node.id;
        if (!state.positions[key]) {
            state.positions[key] = { x: node.defaultX, y: node.defaultY };
        }
        return state.positions[key];
    }

    function render() {
        const stageEl = el("node-canvas-stage");
        const nodesLayer = el("node-canvas-nodes");
        if (!stageEl || !nodesLayer) {
            return;
        }

        if (state.mode === "execution") {
            buildExecutionGraph();
        } else {
            buildCoverageGraph();
        }

        stageEl.style.transform = `scale(${state.zoom})`;
        const zoomLabel = el("canvas-zoom-label");
        if (zoomLabel) {
            zoomLabel.textContent = Math.round(state.zoom * 100) + "%";
        }

        nodesLayer.innerHTML = "";
        const highlightedIds = computeHighlightedNodeIds();
        for (const node of state.nodes) {
            const pos = getNodePos(node);
            const isDimmed = highlightedIds !== null && !highlightedIds.has(node.id);
            const card = document.createElement("div");
            card.className = "flow-node"
                + (state.selectedNodeId === node.id ? " selected" : "")
                + (node.standby ? " standby" : "")
                + (isDimmed ? " dimmed" : "")
                + (node.spawnPop ? " spawn-pop" : "");
            card.dataset.nodeId = node.id;
            card.style.left = pos.x + "px";
            card.style.top = pos.y + "px";
            card.style.setProperty("--node-accent", node.accent || "#6366f1");

            const fieldsHtml = (node.fields || []).map(f =>
                `<div class="flow-node-row"><span>${esc(f.k)}</span><strong>${esc(f.v)}</strong></div>`
            ).join("");
            const progressBar = node.progressPct !== null && node.progressPct !== undefined
                ? `<div class="flow-mini-bar"><div class="flow-mini-fill" style="width:${node.progressPct}%;"></div></div>`
                : "";

            card.innerHTML = `
                <div class="flow-port port-in"></div>
                <div class="flow-port port-out"></div>
                <div class="flow-node-header">
                    <span class="flow-node-title">${esc(node.title)}</span>
                    <span class="pill ${node.badgeClass || "pill-muted"}">${esc(node.badge)}</span>
                </div>
                <div class="flow-node-sub">${esc(node.subtitle)}</div>
                <div class="flow-node-body">${fieldsHtml}${progressBar}</div>
            `;

            card.addEventListener("pointerdown", e => startDrag(e, node, card));
            card.addEventListener("click", () => {
                state.selectedNodeId = node.id;
                renderInspector(node, false);
                document.querySelectorAll(".flow-node").forEach(n =>
                    n.classList.toggle("selected", n.dataset.nodeId === node.id));
            });
            card.addEventListener("dblclick", () => {
                if (node.kind === "feature") {
                    state.selectedNodeId = node.id;
                    renderInspector(node, true);
                }
            });

            nodesLayer.appendChild(card);
        }

        drawEdges(highlightedIds);
        renderMiniMap();
        const selected = state.nodes.find(n => n.id === state.selectedNodeId);
        if (selected) {
            renderInspector(selected);
        }
    }

    function computeHighlightedNodeIds() {
        const q = (state.searchQuery || "").trim().toLowerCase();
        const hasImpact = state.impactFeatureTitles && state.impactFeatureTitles.size > 0;
        if (!q && !hasImpact) {
            return null;
        }
        const matched = new Set();
        for (const node of state.nodes) {
            if (hasImpact && node.kind === "feature" && node.payload
                    && state.impactFeatureTitles.has(node.payload.featureTitle)) {
                matched.add(node.id);
                continue;
            }
            if (q) {
                const hay = (node.title + " " + node.subtitle + " " + JSON.stringify(node.fields || [])).toLowerCase();
                if (hay.includes(q)) {
                    matched.add(node.id);
                }
            }
        }
        const connected = new Set(matched);
        for (const edge of state.edges) {
            if (matched.has(edge.from) || matched.has(edge.to)) {
                connected.add(edge.from);
                connected.add(edge.to);
            }
        }
        return connected;
    }

    function renderMiniMap() {
        const svg = el("canvas-minimap-svg");
        const vpBox = el("canvas-minimap-viewport");
        const vp = el("canvas-viewport");
        if (!svg || !vpBox || !vp) {
            return;
        }
        const scaleX = 164 / 1520;
        const scaleY = 104 / 880;
        svg.innerHTML = state.nodes.map(n => {
            const p = getNodePos(n);
            const x = Math.round(p.x * scaleX);
            const y = Math.round(p.y * scaleY);
            const w = Math.max(14, Math.round(232 * scaleX));
            const h = Math.max(8, Math.round(108 * scaleY));
            return `<rect x="${x}" y="${y}" width="${w}" height="${h}" rx="2" fill="${n.accent || "#6366f1"}" fill-opacity="0.75" />`;
        }).join("");
        updateMiniMapViewport();
    }

    function updateMiniMapViewport() {
        const vpBox = el("canvas-minimap-viewport");
        const vp = el("canvas-viewport");
        if (!vpBox || !vp) {
            return;
        }
        const scaleX = 164 / 1520;
        const scaleY = 104 / 880;
        const left = (vp.scrollLeft / state.zoom) * scaleX;
        const top = (vp.scrollTop / state.zoom) * scaleY;
        const width = Math.min(164, (vp.clientWidth / state.zoom) * scaleX);
        const height = Math.min(104, (vp.clientHeight / state.zoom) * scaleY);
        vpBox.style.left = Math.max(0, left) + "px";
        vpBox.style.top = Math.max(0, top) + "px";
        vpBox.style.width = Math.max(18, width) + "px";
        vpBox.style.height = Math.max(14, height) + "px";
    }

    function drawEdges(highlightedIds) {
        const svg = el("node-canvas-edges");
        const nodesLayer = el("node-canvas-nodes");
        if (!svg || !nodesLayer) {
            return;
        }
        const rects = {};
        nodesLayer.querySelectorAll(".flow-node").forEach(card => {
            const id = card.dataset.nodeId;
            const x = parseFloat(card.style.left) || 0;
            const y = parseFloat(card.style.top) || 0;
            rects[id] = { x, y, w: card.offsetWidth || 226, h: card.offsetHeight || 110 };
        });

        const paths = state.edges.map(edge => {
            const a = rects[edge.from];
            const b = rects[edge.to];
            if (!a || !b) {
                return "";
            }
            const x1 = a.x + a.w;
            const y1 = a.y + a.h / 2;
            const x2 = b.x;
            const y2 = b.y + b.h / 2;
            const dx = Math.max(55, Math.abs(x2 - x1) * 0.45);
            const d = `M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}`;
            const hasHighlight = highlightedIds instanceof Set;
            const dimEdge = hasHighlight && (!highlightedIds.has(edge.from) || !highlightedIds.has(edge.to));
            const cls = "flow-edge"
                + (edge.animated ? " animated" : "")
                + (edge.dashed ? " dashed" : "")
                + (dimEdge ? " dimmed" : "");
            return `<path class="${cls}" d="${d}" stroke="${edge.color || "#6366f1"}" />`;
        }).join("");

        svg.innerHTML = paths;
    }

    function startDrag(e, node, card) {
        if (e.button !== 0) {
            return;
        }
        const pos = getNodePos(node);
        state.dragging = {
            node,
            card,
            startClientX: e.clientX,
            startClientY: e.clientY,
            origX: pos.x,
            origY: pos.y
        };
        card.classList.add("dragging");
        window.addEventListener("pointermove", onDragMove);
        window.addEventListener("pointerup", onDragEnd);
    }

    function onDragMove(e) {
        if (!state.dragging) {
            return;
        }
        const d = state.dragging;
        const dx = (e.clientX - d.startClientX) / state.zoom;
        const dy = (e.clientY - d.startClientY) / state.zoom;
        const nx = Math.max(8, Math.round(d.origX + dx));
        const ny = Math.max(8, Math.round(d.origY + dy));
        state.positions[state.mode + ":" + d.node.id] = { x: nx, y: ny };
        d.card.style.left = nx + "px";
        d.card.style.top = ny + "px";
        drawEdges(computeHighlightedNodeIds());
        renderMiniMap();
    }

    function onDragEnd() {
        if (state.dragging) {
            state.dragging.card.classList.remove("dragging");
            state.dragging = null;
            savePositions();
        }
        window.removeEventListener("pointermove", onDragMove);
        window.removeEventListener("pointerup", onDragEnd);
    }

    function highlightJson(obj) {
        const raw = esc(JSON.stringify(obj, null, 2));
        return raw.replace(
            /(&quot;(?:\\.|[^&])*?&quot;)(\s*:)?|\b(true|false|null)\b|\b(-?\d+(?:\.\d+)?)\b/g,
            (match, str, colon, bool, num) => {
                if (str && colon) {
                    return `<span class="syn-key">${str}</span>${colon}`;
                }
                if (str) {
                    return `<span class="syn-str">${str}</span>`;
                }
                if (bool) {
                    return `<span class="syn-bool">${bool}</span>`;
                }
                if (num) {
                    return `<span class="syn-num">${num}</span>`;
                }
                return match;
            }
        );
    }

    function renderInspector(node, editFeatureMode = false) {
        const panel = el("canvas-inspector-body");
        if (!panel) {
            return;
        }
        const actionBtn = node.action
            ? `<button type="button" id="canvas-node-action-btn" class="btn btn-primary" style="width:100%; margin:8px 0;">${esc(node.action.label)}</button>`
            : "";
        const editBtn = node.kind === "feature"
            ? `<button type="button" id="canvas-edit-feature-btn" class="chip">${editFeatureMode ? "View JSON" : "Edit Feature Inline"}</button>`
            : "";

        if (editFeatureMode && node.kind === "feature" && node.payload) {
            const parts = (node.payload.relativePath || "").split("/");
            const filename = parts.pop() || "feature.feature";
            const capability = node.payload.capability || parts.join("/") || "shopping";
            panel.innerHTML = `
                <div style="display:flex; justify-content:space-between; align-items:center; gap:8px;">
                    <strong>Edit: ${esc(filename)}</strong>
                    ${editBtn}
                </div>
                <p class="subtitle" style="margin-bottom:8px;">${esc(node.payload.relativePath)}</p>
                <textarea id="canvas-inline-gherkin" class="code-editor canvas-inspector-json" spellcheck="false">${esc(node.payload.content || "")}</textarea>
                <button type="button" id="canvas-save-inline-feature" class="btn btn-success" style="width:100%; margin-top:8px;">Save Feature to Project</button>
            `;
            el("canvas-edit-feature-btn").addEventListener("click", () => renderInspector(node, false));
            el("canvas-save-inline-feature").addEventListener("click", async () => {
                const updatedContent = el("canvas-inline-gherkin").value;
                const res = await fetch("/api/features/save", {
                    method: "POST",
                    headers: { "Content-Type": "application/json" },
                    body: JSON.stringify({ capability, filename, content: updatedContent })
                });
                if (res.ok) {
                    node.payload.content = updatedContent;
                    el("canvas-save-inline-feature").textContent = "Saved!";
                    if (typeof window.loadWorkspace === "function") {
                        window.loadWorkspace();
                    }
                }
            });
            return;
        }

        panel.innerHTML = `
            <div style="display:flex; justify-content:space-between; align-items:center; gap:8px;">
                <strong>${esc(node.title)}</strong>
                <span class="pill ${node.badgeClass || "pill-muted"}">${esc(node.badge)}</span>
            </div>
            <p class="subtitle" style="margin-bottom:8px;">${esc(node.subtitle)}${node.kind === "feature" ? " (double-click node to edit)" : ""}</p>
            ${actionBtn}
            <div class="card-header" style="margin:6px 0;">
                <span class="feature-meta" style="margin:0;">Live Document JSON</span>
                <div class="header-controls">
                    ${editBtn}
                    <button type="button" id="canvas-copy-json-btn" class="chip">Copy JSON</button>
                </div>
            </div>
            <pre class="code-editor canvas-inspector-json">${highlightJson(node.payload)}</pre>
        `;
        const btn = el("canvas-node-action-btn");
        if (btn && node.action) {
            btn.addEventListener("click", () => executeNodeAction(node.action));
        }
        const editFeatureBtn = el("canvas-edit-feature-btn");
        if (editFeatureBtn) {
            editFeatureBtn.addEventListener("click", () => renderInspector(node, true));
        }
        const copyBtn = el("canvas-copy-json-btn");
        if (copyBtn) {
            copyBtn.addEventListener("click", async () => {
                await navigator.clipboard.writeText(JSON.stringify(node.payload, null, 2));
                copyBtn.textContent = "Copied!";
                setTimeout(() => { copyBtn.textContent = "Copy JSON"; }, 1200);
            });
        }
    }

    function executeNodeAction(action) {
        if (action.type === "start-run") {
            const form = el("run-form");
            if (form) {
                form.dispatchEvent(new Event("submit", { cancelable: true }));
            }
        } else if (action.type === "clone-now") {
            const btn = el("clone-analyst-btn");
            if (btn && !btn.disabled) {
                btn.click();
            }
        } else if (action.type === "run-tag") {
            const tagsInput = el("run-tags");
            if (tagsInput) {
                tagsInput.value = action.tag;
            }
            const form = el("run-form");
            if (form) {
                form.dispatchEvent(new Event("submit", { cancelable: true }));
            }
            state.mode = "execution";
            syncModeButtons();
            render();
        } else if (action.type === "open-tab") {
            const tabBtn = document.querySelector(`.tab[data-tab="${action.tab}"]`);
            if (tabBtn) {
                tabBtn.click();
            }
        } else if (action.type === "open-report") {
            window.open("/reports/index.html", "_blank");
        }
    }

    function syncModeButtons() {
        document.querySelectorAll(".canvas-mode-btn").forEach(b => {
            b.classList.toggle("active", b.dataset.mode === state.mode);
        });
    }

    function bindCanvasControls() {
        document.querySelectorAll(".canvas-mode-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                state.mode = btn.dataset.mode;
                state.selectedNodeId = null;
                syncModeButtons();
                render();
            });
        });
        const zoomIn = el("canvas-zoom-in");
        const zoomOut = el("canvas-zoom-out");
        const fitBtn = el("canvas-fit-btn");
        const resetBtn = el("canvas-reset-layout");
        const toggleInspectorBtn = el("canvas-toggle-inspector");
        const expandBtn = el("canvas-expand-btn");
        const quickRun = el("canvas-quick-run-btn");
        const quickClone = el("canvas-quick-clone-btn");
        const searchInput = el("canvas-search-input");
        if (searchInput) {
            searchInput.addEventListener("input", e => {
                state.searchQuery = e.target.value || "";
                render();
            });
        }
        const vpScroll = el("canvas-viewport");
        if (vpScroll) {
            vpScroll.addEventListener("scroll", updateMiniMapViewport);
        }
        const miniMap = el("canvas-minimap");
        if (miniMap && vpScroll) {
            miniMap.addEventListener("click", e => {
                const rect = miniMap.getBoundingClientRect();
                const rx = (e.clientX - rect.left) / 164;
                const ry = (e.clientY - rect.top) / 104;
                vpScroll.scrollTo({
                    left: Math.max(0, rx * 1520 * state.zoom - vpScroll.clientWidth / 2),
                    top: Math.max(0, ry * 880 * state.zoom - vpScroll.clientHeight / 2),
                    behavior: "smooth"
                });
            });
        }

        if (zoomIn) {
            zoomIn.addEventListener("click", () => {
                state.zoom = Math.min(1.5, Math.round((state.zoom + 0.1) * 10) / 10);
                render();
            });
        }
        if (zoomOut) {
            zoomOut.addEventListener("click", () => {
                state.zoom = Math.max(0.5, Math.round((state.zoom - 0.1) * 10) / 10);
                render();
            });
        }
        if (fitBtn) {
            fitBtn.addEventListener("click", fitToViewport);
        }
        if (resetBtn) {
            resetBtn.addEventListener("click", () => {
                Object.keys(state.positions).forEach(k => {
                    if (k.startsWith(state.mode + ":")) {
                        delete state.positions[k];
                    }
                });
                state.impactFeatureTitles = null;
                state.searchQuery = "";
                if (el("canvas-search-input")) {
                    el("canvas-search-input").value = "";
                }
                savePositions();
                state.zoom = 1;
                render();
            });
        }
        if (el("canvas-export-svg")) {
            el("canvas-export-svg").addEventListener("click", () => exportCanvas("svg"));
        }
        if (el("canvas-export-png")) {
            el("canvas-export-png").addEventListener("click", () => exportCanvas("png"));
        }
        if (toggleInspectorBtn) {
            toggleInspectorBtn.addEventListener("click", () => {
                const inspector = el("canvas-inspector");
                const splitter = el("canvas-v-splitter");
                const hidden = inspector.classList.toggle("hidden");
                if (splitter) {
                    splitter.classList.toggle("hidden", hidden);
                }
                toggleInspectorBtn.textContent = hidden ? "Show Inspector" : "Hide Inspector";
                requestAnimationFrame(() => drawEdges(computeHighlightedNodeIds()));
            });
        }
        if (expandBtn) {
            expandBtn.addEventListener("click", () => {
                const card = el("canvas-card");
                const isExpanded = card.classList.toggle("expanded");
                expandBtn.textContent = isExpanded ? "Exit Full View" : "Expand Full View";
                requestAnimationFrame(() => {
                    drawEdges();
                    if (isExpanded) {
                        fitToViewport();
                    }
                });
            });
        }
        if (quickRun) {
            quickRun.addEventListener("click", () => executeNodeAction({ type: "start-run" }));
        }
        if (quickClone) {
            quickClone.addEventListener("click", () => executeNodeAction({ type: "clone-now" }));
        }

        bindSplittersAndPan();
    }

    function fitToViewport() {
        const vp = el("canvas-viewport");
        if (!vp || !state.nodes.length) {
            return;
        }
        let maxX = 0;
        let maxY = 0;
        for (const n of state.nodes) {
            const p = getNodePos(n);
            maxX = Math.max(maxX, p.x + 250);
            maxY = Math.max(maxY, p.y + 150);
        }
        const scaleX = (vp.clientWidth - 24) / Math.max(1, maxX);
        const scaleY = (vp.clientHeight - 24) / Math.max(1, maxY);
        const fit = Math.max(0.55, Math.min(1.2, Math.floor(Math.min(scaleX, scaleY) * 20) / 20));
        state.zoom = fit;
        vp.scrollTo({ left: 0, top: 0, behavior: "smooth" });
        render();
    }

    function bindSplittersAndPan() {
        // 1. Vertical splitter between Canvas Viewport and Node Document Inspector
        const vSplit = el("canvas-v-splitter");
        const inspector = el("canvas-inspector");
        const workspace = el("canvas-workspace");
        if (vSplit && inspector && workspace) {
            vSplit.addEventListener("pointerdown", e => {
                e.preventDefault();
                vSplit.classList.add("active");
                const startX = e.clientX;
                const startWidth = inspector.offsetWidth;
                const onMove = ev => {
                    const delta = startX - ev.clientX;
                    const maxW = Math.max(360, workspace.clientWidth - 320);
                    const nextW = Math.max(220, Math.min(maxW, startWidth + delta));
                    inspector.style.width = nextW + "px";
                    const sizeLbl = el("canvas-inspector-size");
                    if (sizeLbl) {
                        sizeLbl.textContent = nextW + "px";
                    }
                    drawEdges();
                };
                const onUp = () => {
                    vSplit.classList.remove("active");
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
            });
        }

        // 2. Bottom horizontal resizer for total Canvas + Inspector height
        const hResize = el("canvas-h-resizer");
        const card = el("canvas-card");
        if (hResize && workspace) {
            hResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card && card.classList.contains("expanded")) {
                    return;
                }
                hResize.classList.add("active");
                const startY = e.clientY;
                const startH = workspace.offsetHeight;
                const onMove = ev => {
                    const nextH = Math.max(380, Math.min(1400, startH + (ev.clientY - startY)));
                    workspace.style.height = nextH + "px";
                    drawEdges();
                };
                const onUp = () => {
                    hResize.classList.remove("active");
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
            });
        }

        // 2b. Right-edge resizer for dragging the entire Canvas Card wider/narrower (breaks out up to 98vw!)
        const wResize = el("canvas-w-resizer");
        if (wResize && card) {
            wResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card.classList.contains("expanded")) {
                    return;
                }
                wResize.classList.add("active");
                const startX = e.clientX;
                const startW = card.offsetWidth;
                const onMove = ev => {
                    const maxW = Math.max(900, window.innerWidth - 24);
                    // Because card is horizontally centered, 1px drag right expands ~2px symmetrically
                    const nextW = Math.max(720, Math.min(maxW, startW + (ev.clientX - startX) * 2));
                    card.style.width = nextW + "px";
                    drawEdges();
                };
                const onUp = () => {
                    wResize.classList.remove("active");
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
            });
        }

        // 2c. Bottom-right corner resizer for dragging BOTH width & height at once
        const cornerResize = el("canvas-corner-resizer");
        if (cornerResize && card && workspace) {
            cornerResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card.classList.contains("expanded")) {
                    return;
                }
                cornerResize.classList.add("active");
                const startX = e.clientX;
                const startY = e.clientY;
                const startW = card.offsetWidth;
                const startH = workspace.offsetHeight;
                const onMove = ev => {
                    const maxW = Math.max(900, window.innerWidth - 24);
                    const nextW = Math.max(720, Math.min(maxW, startW + (ev.clientX - startX) * 2));
                    const nextH = Math.max(380, Math.min(1400, startH + (ev.clientY - startY)));
                    card.style.width = nextW + "px";
                    workspace.style.height = nextH + "px";
                    drawEdges();
                };
                const onUp = () => {
                    cornerResize.classList.remove("active");
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
            });
        }

        // 3. Drag-to-pan on empty canvas background
        const vp = el("canvas-viewport");
        if (vp) {
            vp.addEventListener("pointerdown", e => {
                if (e.target.closest(".flow-node") || e.button !== 0) {
                    return;
                }
                const startX = e.clientX;
                const startY = e.clientY;
                const origLeft = vp.scrollLeft;
                const origTop = vp.scrollTop;
                vp.style.cursor = "grabbing";
                const onMove = ev => {
                    vp.scrollLeft = origLeft - (ev.clientX - startX);
                    vp.scrollTop = origTop - (ev.clientY - startY);
                };
                const onUp = () => {
                    vp.style.cursor = "";
                    window.removeEventListener("pointermove", onMove);
                    window.removeEventListener("pointerup", onUp);
                };
                window.addEventListener("pointermove", onMove);
                window.addEventListener("pointerup", onUp);
            });
        }

        // Escape key exits full-screen expanded mode
        window.addEventListener("keydown", e => {
            if (e.key === "Escape") {
                const card = el("canvas-card");
                const expandBtn = el("canvas-expand-btn");
                if (card && card.classList.contains("expanded")) {
                    card.classList.remove("expanded");
                    if (expandBtn) {
                        expandBtn.textContent = "Expand Full View";
                    }
                    requestAnimationFrame(() => drawEdges(computeHighlightedNodeIds()));
                }
            }
        });
    }

    function buildExportSvgString() {
        const bg = document.documentElement.getAttribute("data-theme") === "light" ? "#f1f5f9" : "#060b16";
        const cardBg = document.documentElement.getAttribute("data-theme") === "light" ? "#ffffff" : "#151f33";
        const textCol = document.documentElement.getAttribute("data-theme") === "light" ? "#0f172a" : "#f1f5f9";
        const mutedCol = "#94a3b8";
        let maxX = 1180;
        let maxY = 580;
        const rects = {};
        state.nodes.forEach(n => {
            const p = getNodePos(n);
            rects[n.id] = { x: p.x, y: p.y, w: 232, h: 112 };
            maxX = Math.max(maxX, p.x + 280);
            maxY = Math.max(maxY, p.y + 160);
        });

        const edgeSvg = state.edges.map(e => {
            const a = rects[e.from];
            const b = rects[e.to];
            if (!a || !b) { return ""; }
            const x1 = a.x + a.w;
            const y1 = a.y + a.h / 2;
            const x2 = b.x;
            const y2 = b.y + b.h / 2;
            const dx = Math.max(55, Math.abs(x2 - x1) * 0.45);
            return `<path d="M ${x1} ${y1} C ${x1 + dx} ${y1}, ${x2 - dx} ${y2}, ${x2} ${y2}" fill="none" stroke="${e.color || "#6366f1"}" stroke-width="2.2" stroke-opacity="0.8"/>`;
        }).join("");

        const nodeSvg = state.nodes.map(n => {
            const r = rects[n.id];
            const rows = (n.fields || []).slice(0, 3).map((f, i) =>
                `<text x="${r.x + 12}" y="${r.y + 62 + i * 16}" fill="${mutedCol}" font-size="11" font-family="sans-serif">${esc(f.k)}: ${esc(f.v)}</text>`
            ).join("");
            return `<g>
                <rect x="${r.x}" y="${r.y}" width="${r.w}" height="${r.h}" rx="10" fill="${cardBg}" stroke="${n.accent || "#6366f1"}" stroke-width="2"/>
                <text x="${r.x + 12}" y="${r.y + 24}" fill="${textCol}" font-size="13" font-weight="700" font-family="sans-serif">${esc(n.title.slice(0, 26))}</text>
                <text x="${r.x + 12}" y="${r.y + 40}" fill="${mutedCol}" font-size="11" font-family="sans-serif">${esc(n.subtitle.slice(0, 32))}</text>
                ${rows}
            </g>`;
        }).join("");

        return `<svg xmlns="http://www.w3.org/2000/svg" width="${maxX}" height="${maxY}" viewBox="0 0 ${maxX} ${maxY}">
            <rect width="100%" height="100%" fill="${bg}"/>
            ${edgeSvg}
            ${nodeSvg}
        </svg>`;
    }

    function exportCanvas(format) {
        const svgStr = buildExportSvgString();
        const filename = `aegis-node-canvas-${state.mode}.${format}`;
        if (format === "svg") {
            const blob = new Blob([svgStr], { type: "image/svg+xml;charset=utf-8" });
            downloadBlob(blob, filename);
            return;
        }
        const img = new Image();
        const url = URL.createObjectURL(new Blob([svgStr], { type: "image/svg+xml;charset=utf-8" }));
        img.onload = () => {
            const c = document.createElement("canvas");
            c.width = img.width * 2;
            c.height = img.height * 2;
            const ctx = c.getContext("2d");
            ctx.scale(2, 2);
            ctx.drawImage(img, 0, 0);
            URL.revokeObjectURL(url);
            c.toBlob(blob => {
                if (blob) { downloadBlob(blob, filename); }
            }, "image/png");
        };
        img.src = url;
    }

    function downloadBlob(blob, filename) {
        const a = document.createElement("a");
        a.href = URL.createObjectURL(blob);
        a.download = filename;
        document.body.appendChild(a);
        a.click();
        a.remove();
    }

    window.AegisNodeCanvas = {
        init() {
            bindCanvasControls();
            syncModeButtons();
            render();
        },
        updateWorkspace(ws) {
            state.latestWorkspace = ws;
            render();
        },
        updateRun(run) {
            state.latestRun = run;
            const quickClone = el("canvas-quick-clone-btn");
            if (quickClone) {
                quickClone.disabled = !(run && run.canCloneNow);
            }
            const quickRun = el("canvas-quick-run-btn");
            if (quickRun) {
                quickRun.disabled = !!(run && run.running);
            }
            render();
        },
        updateInsights(ins) {
            state.latestInsights = ins;
            render();
        },
        highlightImpact(featureTitles) {
            state.mode = "coverage";
            state.impactFeatureTitles = new Set(featureTitles || []);
            syncModeButtons();
            render();
        },
        redraw() {
            render();
        }
    };
})();
