/* Floating Upstream & Downstream Synthetic Test Data Lineage Graph */
(function () {
    const state = {
        graph: null,
        positions: {},
        zoom: 1,
        selectedId: null,
        tierFilter: "ALL",
        floating: true,
        dragging: null
    };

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

    function highlightJson(obj) {
        return esc(JSON.stringify(obj, null, 2)).replace(
            /(&quot;(?:\\.|[^&])*?&quot;)(\s*:)?|\b(true|false|null)\b|\b(-?\d+(?:\.\d+)?)\b/g,
            (match, str, colon, bool, num) => {
                if (str && colon) { return `<span class="syn-key">${str}</span>${colon}`; }
                if (str) { return `<span class="syn-str">${str}</span>`; }
                if (bool) { return `<span class="syn-bool">${bool}</span>`; }
                if (num) { return `<span class="syn-num">${num}</span>`; }
                return match;
            }
        );
    }

    async function loadGraph() {
        try {
            const res = await fetch("/api/testdata/graph");
            if (!res.ok) { return; }
            state.graph = await res.json();
            computeDefaultPositions(true);
            render();
        } catch (ignored) {
            // Non-blocking
        }
    }

    async function generateFresh() {
        const btn = $("td-generate-btn");
        if (btn) {
            btn.disabled = true;
            btn.textContent = "Synthesizing...";
        }
        try {
            const res = await fetch("/api/testdata/generate", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({
                    domain: $("td-domain-select") ? $("td-domain-select").value : "ecommerce",
                    count: $("td-count-select") ? Number($("td-count-select").value) : 3,
                    includeFuzz: $("td-fuzz-checkbox") ? $("td-fuzz-checkbox").checked : true,
                    customPrompt: ""
                })
            });
            const data = await res.json();
            if (!res.ok) { throw new Error(data.error || "Generation failed"); }
            state.graph = data;
            state.selectedId = null;
            state.positions = {};
            computeDefaultPositions(true);
            render();
            if (typeof window.showToast === "function") {
                window.showToast(`Synthesized ${data.nodeCount} test data nodes (${data.datasetId})!`);
            }
        } catch (err) {
            if (typeof window.showToast === "function") {
                window.showToast("Failed to synthesize test data: " + err.message, true);
            }
        } finally {
            if (btn) {
                btn.disabled = false;
                btn.textContent = "Generate Fresh Test Data";
            }
        }
    }

    function computeDefaultPositions(force) {
        if (!state.graph || !state.graph.nodes) { return; }
        const up = state.graph.nodes.filter(n => n.tier === "UPSTREAM");
        const dataPrimary = state.graph.nodes.filter(n =>
            n.tier === "DATA" && !n.neoLabel.includes("Order") && !n.neoLabel.includes("Fuzz"));
        const dataSecondary = state.graph.nodes.filter(n =>
            n.tier === "DATA" && (n.neoLabel.includes("Order") || n.neoLabel.includes("Fuzz")));
        const down = state.graph.nodes.filter(n => n.tier === "DOWNSTREAM");

        const placeColumn = (list, x, startY, stepY, waveOffset) => {
            list.forEach((n, i) => {
                if (!force && state.positions[n.id]) { return; }
                const jitterX = (i % 2 === 1 ? waveOffset : 0);
                state.positions[n.id] = { x: x + jitterX, y: startY + i * stepY };
            });
        };

        placeColumn(up, 55, 95, 165, 22);
        placeColumn(dataPrimary, 360, 62, 136, 36);
        placeColumn(dataSecondary, 665, 80, 148, -28);
        placeColumn(down, 980, 72, 148, 24);
    }

    function computeLineage(focusId) {
        if (!focusId || !state.graph) {
            return { upstream: new Set(), downstream: new Set(), upEdges: new Set(), downEdges: new Set() };
        }
        const rels = state.graph.relationships || [];
        const upstream = new Set();
        const upEdges = new Set();
        const queueUp = [focusId];
        while (queueUp.length) {
            const cur = queueUp.shift();
            for (const r of rels) {
                if (r.to === cur && !upstream.has(r.from) && r.from !== focusId) {
                    upstream.add(r.from);
                    upEdges.add(r.id);
                    queueUp.push(r.from);
                } else if (r.to === cur && upstream.has(r.from)) {
                    upEdges.add(r.id);
                }
            }
        }

        const downstream = new Set();
        const downEdges = new Set();
        const queueDown = [focusId];
        while (queueDown.length) {
            const cur = queueDown.shift();
            for (const r of rels) {
                if (r.from === cur && !downstream.has(r.to) && r.to !== focusId) {
                    downstream.add(r.to);
                    downEdges.add(r.id);
                    queueDown.push(r.to);
                } else if (r.from === cur && downstream.has(r.to)) {
                    downEdges.add(r.id);
                }
            }
        }
        return { upstream, downstream, upEdges, downEdges };
    }

    function render() {
        const layer = $("td-nodes-layer");
        const stage = $("td-stage");
        if (!layer || !state.graph) { return; }

        if (stage) {
            stage.style.transform = `scale(${state.zoom})`;
        }
        if ($("td-zoom-label")) {
            $("td-zoom-label").textContent = Math.round(state.zoom * 100) + "%";
        }

        if ($("td-dataset-pill")) {
            $("td-dataset-pill").textContent = `${state.graph.datasetId} • ${state.graph.nodeCount} nodes • ${state.graph.relationshipCount} rels`;
        }
        if ($("nav-badge-testdata")) {
            $("nav-badge-testdata").textContent = `${state.graph.nodeCount}N`;
        }
        if ($("td-saved-fixtures")) {
            const saved = state.graph.savedFixtures || [];
            $("td-saved-fixtures").textContent = saved.length
                ? "Saved fixtures: " + saved.join(", ")
                : "No JSON fixtures saved to src/test/resources/testdata/ yet.";
        }

        const lineage = computeLineage(state.selectedId);
        const hasFocus = !!state.selectedId;

        if (!state.graph.nodes || !state.graph.nodes.length) {
            state.selectedId = null;
            layer.innerHTML = `
                <div class="empty-state" style="position:absolute; inset:0; display:flex; flex-direction:column; align-items:center; justify-content:center; gap:8px; padding:32px; text-align:center;">
                    <strong style="font-size:15px;">Test Data Graph is Empty (Ready for Fresh Workspace)</strong>
                    <span class="feature-meta" style="max-width:460px;">Choose a domain and record count above, then click <strong>Generate Fresh Test Data</strong> to synthesize new Upstream &rarr; Synthetic Data &rarr; Downstream lineage nodes.</span>
                </div>
            `;
            if ($("td-edges-svg")) { $("td-edges-svg").innerHTML = ""; }
            if ($("td-inspector-body")) {
                $("td-inspector-body").innerHTML = `<div class="empty-state">No data graph generated yet. Click <strong>Generate Fresh Test Data</strong> to begin.</div>`;
            }
            return;
        }

        layer.innerHTML = `
            <div class="neo-tier-banner" style="left:45px; color:#38bdf8;">&larr; Upstream Sources</div>
            <div class="neo-tier-banner" style="left:450px; color:#818cf8;">Synthetic Test Data Entities</div>
            <div class="neo-tier-banner" style="left:950px; color:#22c55e;">Downstream Consumers &rarr;</div>
        `;

        state.graph.nodes.forEach((node, idx) => {
            const pos = state.positions[node.id] || { x: 100, y: 100 };
            const isSelected = state.selectedId === node.id;
            const isUp = lineage.upstream.has(node.id);
            const isDown = lineage.downstream.has(node.id);
            const tierMuted = state.tierFilter !== "ALL" && node.tier !== state.tierFilter;
            const focusMuted = hasFocus && !isSelected && !isUp && !isDown;

            const el = document.createElement("div");
            el.className = "neo-node"
                + (state.floating ? " floating" : "")
                + (isSelected ? " selected" : "")
                + (isUp ? " is-upstream" : "")
                + (isDown ? " is-downstream" : "")
                + ((tierMuted || focusMuted) ? " dimmed" : "");
            el.dataset.id = node.id;
            el.style.left = pos.x + "px";
            el.style.top = pos.y + "px";
            el.style.animationDelay = ((idx % 5) * 0.45) + "s";
            el.style.setProperty("--neo-color", node.color || "#818cf8");

            el.innerHTML = `
                <span class="neo-label-tag">${esc(node.neoLabel)}</span>
                <span class="neo-title">${esc(node.label)}</span>
                <span class="neo-sub">${esc(node.subtitle)}</span>
            `;

            el.addEventListener("pointerdown", e => startDrag(e, node, el));
            el.addEventListener("click", () => {
                state.selectedId = node.id;
                render();
                renderInspector(node, computeLineage(node.id));
            });

            layer.appendChild(el);
        });

        drawEdges(lineage);
        if (state.selectedId) {
            const activeNode = state.graph.nodes.find(n => n.id === state.selectedId);
            if (activeNode) {
                renderInspector(activeNode, lineage);
            }
        }
    }

    function drawEdges(lineage) {
        const svg = $("td-edges-svg");
        if (!svg || !state.graph) { return; }

        const hasFocus = !!state.selectedId;
        const radius = 59;

        const defs = `<defs>
            <marker id="neo-arrow" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#94a3b8" />
            </marker>
            <marker id="neo-arrow-up" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#38bdf8" />
            </marker>
            <marker id="neo-arrow-down" viewBox="0 0 10 10" refX="9" refY="5" markerWidth="6" markerHeight="6" orient="auto-start-reverse">
                <path d="M 0 1 L 10 5 L 0 9 z" fill="#22c55e" />
            </marker>
        </defs>`;

        const content = (state.graph.relationships || []).map(r => {
            const pA = state.positions[r.from];
            const pB = state.positions[r.to];
            if (!pA || !pB) { return ""; }

            const cx1 = pA.x + radius;
            const cy1 = pA.y + radius;
            const cx2 = pB.x + radius;
            const cy2 = pB.y + radius;
            const angle = Math.atan2(cy2 - cy1, cx2 - cx1);
            const x1 = cx1 + Math.cos(angle) * radius;
            const y1 = cy1 + Math.sin(angle) * radius;
            const x2 = cx2 - Math.cos(angle) * (radius + 3);
            const y2 = cy2 - Math.sin(angle) * (radius + 3);

            const mx = (x1 + x2) / 2;
            const my = (y1 + y2) / 2 - 14;
            const d = `M ${x1.toFixed(1)} ${y1.toFixed(1)} Q ${mx.toFixed(1)} ${my.toFixed(1)} ${x2.toFixed(1)} ${y2.toFixed(1)}`;

            const isUp = lineage && lineage.upEdges.has(r.id);
            const isDown = lineage && lineage.downEdges.has(r.id);
            const dimmed = hasFocus && !isUp && !isDown;
            const marker = isUp ? "url(#neo-arrow-up)" : (isDown ? "url(#neo-arrow-down)" : "url(#neo-arrow)");
            const cls = "neo-edge-path" + (isUp ? " upstream" : "") + (isDown ? " downstream" : "") + (dimmed ? " dimmed" : "");
            const lblCls = "neo-edge-label" + (dimmed ? " dimmed" : "");

            return `<path class="${cls}" d="${d}" stroke="#64748b" marker-end="${marker}" />
                    <text class="${lblCls}" x="${mx.toFixed(1)}" y="${(my + 3).toFixed(1)}" text-anchor="middle">${esc(r.type)}</text>`;
        }).join("");

        svg.innerHTML = defs + content;
    }

    function renderInspector(node, lineage) {
        const body = $("td-inspector-body");
        if (!body || !state.graph) { return; }

        const nodeMap = {};
        state.graph.nodes.forEach(n => { nodeMap[n.id] = n; });

        const upChips = Array.from(lineage.upstream).map(id => {
            const n = nodeMap[id];
            return n ? `<button type="button" class="chip td-jump-node" data-id="${esc(id)}" style="border-color:#38bdf8;">&larr; ${esc(n.label)}</button>` : "";
        }).join("") || `<span class="feature-meta">Root upstream producer</span>`;

        const downChips = Array.from(lineage.downstream).map(id => {
            const n = nodeMap[id];
            return n ? `<button type="button" class="chip td-jump-node" data-id="${esc(id)}" style="border-color:#22c55e;">${esc(n.label)} &rarr;</button>` : "";
        }).join("") || `<span class="feature-meta">Terminal downstream artifact</span>`;

        const cypher = `MATCH (up)-[*0..3]->(n${node.neoLabel} {id: "${node.id}"})-[*0..3]->(down)\nRETURN up, n, down;`;

        body.innerHTML = `
            <div style="display:flex; justify-content:space-between; align-items:center; gap:8px; margin-bottom:4px;">
                <strong>${esc(node.label)}</strong>
                <span class="pill pill-indigo">${esc(node.neoLabel)} &bull; ${esc(node.tier)}</span>
            </div>
            <p class="subtitle" style="margin-bottom:8px;">${esc(node.subtitle)}</p>

            <div class="feature-meta" style="margin:2px 0;">&larr; Upstream Sources (${lineage.upstream.size})</div>
            <div class="lineage-chips">${upChips}</div>

            <div class="feature-meta" style="margin:2px 0;">Downstream Consumers (${lineage.downstream.size}) &rarr;</div>
            <div class="lineage-chips">${downChips}</div>

            <div class="feature-meta" style="margin:4px 0 2px;">Lineage Graph Query</div>
            <pre class="code-editor" style="font-size:11px; padding:7px 9px; margin-bottom:8px;">${esc(cypher)}</pre>

            <div class="feature-meta" style="margin:2px 0;">Node Properties</div>
            <pre class="code-editor canvas-inspector-json">${highlightJson(node.properties)}</pre>
        `;

        body.querySelectorAll(".td-jump-node").forEach(btn => {
            btn.addEventListener("click", () => {
                state.selectedId = btn.dataset.id;
                render();
            });
        });
    }

    function startDrag(e, node, el) {
        if (e.button !== 0) { return; }
        const pos = state.positions[node.id] || { x: 100, y: 100 };
        state.dragging = { node, el, startX: e.clientX, startY: e.clientY, origX: pos.x, origY: pos.y };
        el.classList.add("dragging");
        window.addEventListener("pointermove", onDragMove);
        window.addEventListener("pointerup", onDragEnd);
    }

    function onDragMove(e) {
        if (!state.dragging) { return; }
        const d = state.dragging;
        const nx = Math.max(12, Math.round(d.origX + (e.clientX - d.startX) / state.zoom));
        const ny = Math.max(40, Math.round(d.origY + (e.clientY - d.startY) / state.zoom));
        state.positions[d.node.id] = { x: nx, y: ny };
        d.el.style.left = nx + "px";
        d.el.style.top = ny + "px";
        drawEdges(computeLineage(state.selectedId));
    }

    function onDragEnd() {
        if (state.dragging) {
            state.dragging.el.classList.remove("dragging");
            state.dragging = null;
        }
        window.removeEventListener("pointermove", onDragMove);
        window.removeEventListener("pointerup", onDragEnd);
    }

    function exportSvg() {
        if (!state.graph) { return; }
        const radius = 59;
        const edgesSvg = (state.graph.relationships || []).map(r => {
            const pA = state.positions[r.from];
            const pB = state.positions[r.to];
            if (!pA || !pB) { return ""; }
            return `<line x1="${pA.x + radius}" y1="${pA.y + radius}" x2="${pB.x + radius}" y2="${pB.y + radius}" stroke="#64748b" stroke-width="2"/>`;
        }).join("");
        const nodesSvg = state.graph.nodes.map(n => {
            const p = state.positions[n.id] || { x: 100, y: 100 };
            return `<g><circle cx="${p.x + radius}" cy="${p.y + radius}" r="${radius}" fill="#151f33" stroke="${n.color}" stroke-width="3"/>
                <text x="${p.x + radius}" y="${p.y + radius - 6}" text-anchor="middle" fill="${n.color}" font-size="10" font-weight="700" font-family="sans-serif">${esc(n.neoLabel)}</text>
                <text x="${p.x + radius}" y="${p.y + radius + 12}" text-anchor="middle" fill="#f1f5f9" font-size="11" font-weight="700" font-family="sans-serif">${esc(n.label.slice(0, 16))}</text></g>`;
        }).join("");
        const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="1280" height="720"><rect width="100%" height="100%" fill="#060b16"/>${edgesSvg}${nodesSvg}</svg>`;
        const a = document.createElement("a");
        a.href = URL.createObjectURL(new Blob([svg], { type: "image/svg+xml" }));
        a.download = `testdata-lineage-${state.graph.domain}.svg`;
        document.body.appendChild(a);
        a.click();
        a.remove();
    }

    function bindEvents() {
        if ($("td-generate-btn")) {
            $("td-generate-btn").addEventListener("click", generateFresh);
        }
        if ($("td-clear-select-btn")) {
            $("td-clear-select-btn").addEventListener("click", () => {
                state.selectedId = null;
                render();
                $("td-inspector-body").innerHTML = `<p class="empty-state">Click any floating node to trace its full Upstream &amp; Downstream lineage.</p>`;
            });
        }
        document.querySelectorAll("#td-tier-filter .seg-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                document.querySelectorAll("#td-tier-filter .seg-btn").forEach(b => b.classList.remove("active"));
                btn.classList.add("active");
                state.tierFilter = btn.dataset.tier;
                render();
            });
        });
        if ($("td-float-toggle-btn")) {
            $("td-float-toggle-btn").addEventListener("click", () => {
                state.floating = !state.floating;
                $("td-float-toggle-btn").textContent = state.floating ? "Pause Float" : "Resume Float";
                render();
            });
        }
        if ($("td-zoom-in")) {
            $("td-zoom-in").addEventListener("click", () => {
                state.zoom = Math.min(1.5, Math.round((state.zoom + 0.1) * 10) / 10);
                render();
            });
        }
        if ($("td-zoom-out")) {
            $("td-zoom-out").addEventListener("click", () => {
                state.zoom = Math.max(0.5, Math.round((state.zoom - 0.1) * 10) / 10);
                render();
            });
        }
        if ($("td-fit-btn")) {
            $("td-fit-btn").addEventListener("click", fitToViewport);
        }
        if ($("td-reset-btn")) {
            $("td-reset-btn").addEventListener("click", () => {
                state.selectedId = null;
                state.tierFilter = "ALL";
                state.zoom = 1;
                state.positions = {};
                computeDefaultPositions(true);
                render();
            });
        }
        if ($("td-toggle-inspector")) {
            $("td-toggle-inspector").addEventListener("click", () => {
                const insp = $("td-inspector");
                const split = $("td-v-splitter");
                const hidden = insp.classList.toggle("hidden");
                if (split) { split.classList.toggle("hidden", hidden); }
                $("td-toggle-inspector").textContent = hidden ? "Show Inspector" : "Hide Inspector";
            });
        }
        if ($("td-export-svg-btn")) {
            $("td-export-svg-btn").addEventListener("click", exportSvg);
        }
        if ($("td-expand-btn")) {
            $("td-expand-btn").addEventListener("click", () => {
                const card = $("td-card");
                const expanded = card.classList.toggle("expanded");
                $("td-expand-btn").textContent = expanded ? "Exit Full View" : "Expand Full View";
                if (expanded) {
                    requestAnimationFrame(fitToViewport);
                }
            });
        }
        if ($("td-copy-gherkin-btn")) {
            $("td-copy-gherkin-btn").addEventListener("click", async () => {
                if (!state.graph) { return; }
                await navigator.clipboard.writeText(state.graph.gherkinExamples || "");
                if (typeof window.showToast === "function") {
                    window.showToast("Copied Gherkin Examples table to clipboard!");
                }
            });
        }
        if ($("td-save-and-run-btn")) {
            $("td-save-and-run-btn").addEventListener("click", async () => {
                if (!state.graph) { return; }
                const res = await fetch("/api/testdata/save-fixture", {
                    method: "POST",
                    headers: { "Content-Type": "application/json" },
                    body: JSON.stringify({
                        filename: state.graph.domain + "_fixture.json",
                        content: state.graph.jsonFixture
                    })
                });
                const data = await res.json();
                if (!res.ok) {
                    if (typeof window.showToast === "function") {
                        window.showToast(data.error || "Failed to save fixture", true);
                    }
                    return;
                }
                state.graph.savedFixtures = data.savedFixtures || [];
                render();
                const tag = state.graph.domain === "authentication" ? "@authentication"
                    : (state.graph.domain === "api" ? "@api"
                        : (state.graph.domain === "multi-domain" ? "" : "@shopping"));
                if (typeof window.triggerTagRun === "function") {
                    window.triggerTagRun(tag);
                    if (typeof window.showToast === "function") {
                        window.showToast(`Saved ${data.path} — running live ${tag} tests with your synthesized data!`);
                    }
                }
            });
        }
        if ($("td-save-fixture-btn")) {
            $("td-save-fixture-btn").addEventListener("click", async () => {
                if (!state.graph) { return; }
                const res = await fetch("/api/testdata/save-fixture", {
                    method: "POST",
                    headers: { "Content-Type": "application/json" },
                    body: JSON.stringify({
                        filename: state.graph.domain + "_fixture.json",
                        content: state.graph.jsonFixture
                    })
                });
                const data = await res.json();
                if (res.ok) {
                    state.graph.savedFixtures = data.savedFixtures || [];
                    render();
                    if (typeof window.showToast === "function") {
                        window.showToast("Saved JSON fixture to " + data.path);
                    }
                }
            });
        }

        // Resizable splitters, width/height/corner resizers & drag-to-pan (matching Live Node Canvas)
        const vSplit = $("td-v-splitter");
        const inspector = $("td-inspector");
        const workspace = $("td-workspace");
        const card = $("td-card");
        if (vSplit && inspector && workspace) {
            vSplit.addEventListener("pointerdown", e => {
                e.preventDefault();
                vSplit.classList.add("active");
                const startX = e.clientX;
                const startW = inspector.offsetWidth;
                const onMove = ev => {
                    const maxW = Math.max(360, workspace.clientWidth - 320);
                    const nextW = Math.max(220, Math.min(maxW, startW + (startX - ev.clientX)));
                    inspector.style.width = nextW + "px";
                    if ($("td-inspector-size")) {
                        $("td-inspector-size").textContent = nextW + "px";
                    }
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

        const hResize = $("td-h-resizer");
        if (hResize && workspace) {
            hResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card && card.classList.contains("expanded")) { return; }
                hResize.classList.add("active");
                const startY = e.clientY;
                const startH = workspace.offsetHeight;
                const onMove = ev => {
                    workspace.style.height = Math.max(380, Math.min(1400, startH + (ev.clientY - startY))) + "px";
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

        const wResize = $("td-w-resizer");
        if (wResize && card) {
            wResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card.classList.contains("expanded")) { return; }
                wResize.classList.add("active");
                const startX = e.clientX;
                const startW = card.offsetWidth;
                const onMove = ev => {
                    const maxW = Math.max(900, window.innerWidth - 24);
                    card.style.width = Math.max(720, Math.min(maxW, startW + (ev.clientX - startX))) + "px";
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

        const cornerResize = $("td-corner-resizer");
        if (cornerResize && card && workspace) {
            cornerResize.addEventListener("pointerdown", e => {
                e.preventDefault();
                if (card.classList.contains("expanded")) { return; }
                cornerResize.classList.add("active");
                const startX = e.clientX;
                const startY = e.clientY;
                const startW = card.offsetWidth;
                const startH = workspace.offsetHeight;
                const onMove = ev => {
                    const maxW = Math.max(900, window.innerWidth - 24);
                    card.style.width = Math.max(720, Math.min(maxW, startW + (ev.clientX - startX))) + "px";
                    workspace.style.height = Math.max(380, Math.min(1400, startH + (ev.clientY - startY))) + "px";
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

        const vp = $("td-viewport");
        if (vp) {
            vp.addEventListener("pointerdown", e => {
                if (e.target.closest(".neo-node") || e.button !== 0) { return; }
                const startX = e.clientX;
                const startY = e.clientY;
                const origL = vp.scrollLeft;
                const origT = vp.scrollTop;
                vp.style.cursor = "grabbing";
                const onMove = ev => {
                    vp.scrollLeft = origL - (ev.clientX - startX);
                    vp.scrollTop = origT - (ev.clientY - startY);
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

        window.addEventListener("keydown", e => {
            if (e.key === "Escape" && card && card.classList.contains("expanded")) {
                card.classList.remove("expanded");
                if ($("td-expand-btn")) { $("td-expand-btn").textContent = "Expand Full View"; }
            }
        });
    }

    function fitToViewport() {
        const vp = $("td-viewport");
        if (!vp || !state.graph || !state.graph.nodes.length) { return; }
        let maxX = 0;
        let maxY = 0;
        for (const n of state.graph.nodes) {
            const p = state.positions[n.id] || { x: 100, y: 100 };
            maxX = Math.max(maxX, p.x + 150);
            maxY = Math.max(maxY, p.y + 150);
        }
        const scaleX = (vp.clientWidth - 24) / Math.max(1, maxX);
        const scaleY = (vp.clientHeight - 24) / Math.max(1, maxY);
        state.zoom = Math.max(0.55, Math.min(1.2, Math.floor(Math.min(scaleX, scaleY) * 20) / 20));
        vp.scrollTo({ left: 0, top: 0, behavior: "smooth" });
        render();
    }

    window.AegisTestDataGraph = {
        init() {
            bindEvents();
            loadGraph();
        },
        refresh: loadGraph,
        generate: generateFresh
    };
})();
