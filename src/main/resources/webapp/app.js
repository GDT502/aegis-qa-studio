const SAMPLE_STORIES = {
    promo: {
        storyId: "STORY-104",
        stage: "in-dev",
        capability: "shopping",
        devContext: "",
        story: `As a logged-in SauceDemo shopper
I want to view customer reviews and star ratings on a product detail page
So that I can see feedback from other shoppers before buying.

Acceptance Criteria:
1. Display Average Star Rating
- Given I am viewing a product detail page
- When the page finishes loading
- Then I should see the average star rating and total review count.

2. Submit a New Product Review
- Given I am viewing a product detail page
- When I enter a rating and review comment and click Submit Review
- Then my review appears in the reviews list.`
    },
    handoff: {
        storyId: "STORY-104",
        stage: "ready-for-qa",
        capability: "shopping",
        devContext: `// PR #42 Dev Handoff — Product Detail Actions
<button data-test="add-to-cart" id="add-to-cart">Add to cart</button>
<button data-test="remove" id="remove">Remove</button>
<button data-test="back-to-products" id="back-to-products">Back to products</button>`,
        story: `As a logged-in SauceDemo shopper
I want to add and remove items from the product detail page and navigate back to products
So that my shopping cart stays synchronized.

Acceptance Criteria:
1. Add item from product detail page
- Given Sarah is viewing a product detail page
- When Sarah clicks the add-to-cart button
- Then Sarah should see the remove button visible

2. Return back to products catalog
- Given Sarah is viewing a product detail page
- When Sarah clicks the back-to-products button
- Then Sarah should see the product catalog`
    },
    auth: {
        storyId: "STORY-201",
        stage: "in-dev",
        capability: "authentication",
        devContext: "",
        story: `As a store security administrator
I want unauthorized or logged-out shoppers to be blocked from accessing inventory or cart pages directly
So that storefront sessions remain secure.

Acceptance Criteria:
- Standard users can sign in and access the product catalog
- Locked-out users receive an explicit locked-out error and cannot sign in
- Empty username or empty password shows specific field-required errors
- After logging out, the user is returned to the login page`
    }
};

let workspaceData = null;
let latestRunStatus = null;
let latestBacklogItems = [];
let latestImpactResult = null;
let latestInsightsData = null;
let envState = null;
let latestSelfTestReport = null;
let selfTestEventSource = null;
let recorderPollTimer = null;
let ciPackCache = null;
let activeCiArtifactId = "github_actions";
let pendingAutoPromoteHealingAfterRun = false;
let pendingAutoPromoteFeaturePath = "";
let webhookConfigCache = null;
let notificationBundleCache = null;
let activeWebhookPreviewTab = "github";
let rtmCache = null;
let rtmScopeFilter = "ALL";
let lastJavaStepsBackup = "";
let cloudGridCache = null;
let cloudBlueprintsCache = null;
let activeBlueprintId = "aws-ecs";
let polyglotStatusCache = null;
let selectedPolyEngine = "playwright-ts";
let polyPollTimer = null;
let expCountdownTimer = null;
let expRemainingSecs = 900;
let wallboardTimer = null;
let repStatusFilter = "ALL";
let filmstripScenarios = [];
let activeFilmstrip = null;
let filmstripFrameIdx = 0;
let filmstripTimer = null;
let runPollTimer = null;
let runEventSource = null;
let wasRunning = false;
let lastRefreshedRunFinishedAt = "";

async function maybeRefreshAfterRunComplete(status) {
    if (!status || status.running) {
        return;
    }
    const finishKey = status.finishedAt || `${status.startedAt || ""}:${status.exitCode ?? ""}`;
    if (finishKey && finishKey !== lastRefreshedRunFinishedAt) {
        lastRefreshedRunFinishedAt = finishKey;
        await refreshAllReportingViews();
    }
}

const SAMPLE_BACKLOG = `STORY-301: As a shopper I want to filter products by price under $20
Acceptance Criteria:
1. Apply under-$20 price filter on catalog page
- Given Sarah is logged in as a standard user
- When she selects the Under $20 filter
- Then only items priced under $20 are displayed
---
STORY-302: As a shopper I want a promo code field at checkout
Acceptance Criteria:
1. Apply valid 10% discount code
- Given Sarah is on checkout overview
- When she enters promo code SAVE10
- Then the order total decreases by 10%
---
STORY-303: As a security lead I want session timeout after inactivity
Acceptance Criteria:
1. Expired session redirects to login page
- Given a shopper session has expired
- When they open the cart page
- Then they are redirected to the login screen with a timeout message`;

function $(id) {
    return document.getElementById(id);
}

let toastTimer = null;

function showToast(message, isError = false) {
    const toast = $("toast");
    toast.textContent = message;
    toast.classList.toggle("error", isError);
    toast.classList.remove("hidden");
    if (toastTimer) {
        clearTimeout(toastTimer);
    }
    toastTimer = setTimeout(() => {
        toast.classList.add("hidden");
        toastTimer = null;
    }, 3500);
}
window.showToast = showToast;

function safeAssetUrl(raw) {
    if (!raw || typeof raw !== "string") {
        return "";
    }
    const trimmed = raw.trim();
    return (trimmed.startsWith("/") || trimmed.startsWith("http://") || trimmed.startsWith("https://"))
        ? trimmed : "";
}

function renderList(elId, items, emptyText = "None") {
    const ul = $(elId);
    ul.innerHTML = "";
    const list = items && items.length ? items : [emptyText];
    for (const item of list) {
        const li = document.createElement("li");
        li.textContent = item;
        ul.appendChild(li);
    }
}

async function fetchJson(url, options = {}) {
    const res = await fetch(url, {
        headers: { "Content-Type": "application/json" },
        ...options
    });
    const raw = await res.text();
    let data = {};
    if (raw) {
        try {
            data = JSON.parse(raw);
        } catch {
            if (!res.ok) {
                throw new Error(`Request failed (${res.status})`);
            }
            throw new Error("Server returned invalid JSON.");
        }
    }
    if (!res.ok) {
        throw new Error((data && data.error) || `Request failed (${res.status})`);
    }
    return data;
}

let lockedTestPaths = new Set();
let detectedHardwareCapacity = null;

async function loadHardwareCapacity() {
    try {
        detectedHardwareCapacity = await fetchJson("/api/runs/capacity");
        applyHardwareCapacityToUi();
    } catch {
        // Keep static defaults
    }
}

function applyHardwareCapacityToUi() {
    const hw = detectedHardwareCapacity;
    if (!hw) { return; }
    const isRemote = $("run-browser") && $("run-browser").value === "remote";
    const cap = isRemote ? (hw.maxCloudAnalysts || 12) : (hw.maxLocalAnalysts || 4);
    const rec = isRemote ? Math.min(cap, 8) : (hw.recommendedLocalMax || Math.min(cap, 3));

    const pill = $("hw-capacity-pill");
    if (pill) {
        pill.textContent = isRemote
            ? `Cloud Grid -> up to ${cap} Analysts (${hw.cpuCores}c local)`
            : `${hw.cpuCores} cores • ${hw.totalRamGb} GB RAM -> up to ${cap} local (${rec} rec)`;
        pill.title = hw.summary || "";
    }

    // Build clean step options up to detected hardware cap
    const choices = [1, 2, 3, 4, 6, 8, 10, 12].filter(n => n <= cap);
    if (!choices.includes(cap)) { choices.push(cap); }
    choices.sort((a, b) => a - b);

    const pillsWrap = $("run-analyst-mode-pills");
    const modeSelect = $("run-analyst-mode");
    const prevMode = modeSelect ? modeSelect.value : "runtime-auto";
    if (pillsWrap && modeSelect) {
        const pillChoices = choices.filter(n => [1, 2, 4, 6, 8, 12].includes(n) || n === cap).slice(0, 6);
        pillsWrap.innerHTML = `<button type="button" class="seg-btn" data-val="runtime-auto">Auto-Clone</button>`
            + pillChoices.map(n => {
                const lbl = n === 1 ? "1 Fixed" : (n === cap ? `${n} Max` : `${n} Parallel`);
                return `<button type="button" class="seg-btn" data-val="${n}">${lbl}</button>`;
            }).join("");
        modeSelect.innerHTML = `<option value="runtime-auto">Auto-Clone</option>`
            + choices.map(n => `<option value="${n}">${n === 1 ? "1 Fixed" : `${n} Parallel`}</option>`).join("");
        const validPrev = prevMode === "runtime-auto" || choices.includes(Number(prevMode));
        modeSelect.value = validPrev ? prevMode : "runtime-auto";
        pillsWrap.querySelectorAll(".seg-btn").forEach(b => {
            b.classList.toggle("active", b.dataset.val === modeSelect.value);
            b.addEventListener("click", () => {
                modeSelect.value = b.dataset.val;
                pillsWrap.querySelectorAll(".seg-btn").forEach(x => x.classList.toggle("active", x === b));
            });
        });
    }

    const capChoices = choices.filter(n => n >= 2);
    for (const selId of ["run-max-analysts", "ap-modal-max-clones"]) {
        const sel = $(selId);
        if (!sel) { continue; }
        const hadCustom = sel.dataset.hwInit === "1";
        const prev = Number(sel.value);
        sel.innerHTML = capChoices.map(n => {
            const note = n === rec ? " (Recommended)" : (n === cap ? " (Host Max)" : "");
            return `<option value="${n}">Up to ${n} Analysts${note}</option>`;
        }).join("");
        const target = hadCustom && capChoices.includes(prev) ? prev : rec;
        sel.value = String(target);
        sel.dataset.hwInit = "1";
    }

    const apMode = $("ap-modal-analyst-mode");
    if (apMode) {
        const prev = apMode.value || "runtime-auto";
        apMode.innerHTML = `<option value="runtime-auto">Auto-Clone (Starts 1, clones mid-run up to cap)</option>`
            + capChoices.map(n => `<option value="${n}">${n} Analysts Immediately (${n === cap ? "Host Max" : "Parallel Clones"})</option>`).join("")
            + `<option value="1">1 Analyst Fixed (No Cloning)</option>`;
        apMode.value = (prev === "runtime-auto" || prev === "1" || capChoices.includes(Number(prev)))
            ? prev : "runtime-auto";
    }
}

async function loadCustomTestLocks() {
    try {
        const res = await fetchJson("/api/custom-tests/locks");
        lockedTestPaths = new Set(res.lockedPaths || []);
        const pill = $("coverage-locked-pill");
        if (pill) {
            const count = lockedTestPaths.size;
            pill.textContent = `${count} Locked`;
            pill.classList.toggle("hidden", count === 0);
        }
    } catch {
        // Non-blocking
    }
}

async function toggleCustomTestLock(rawRelPath) {
    const fullPath = rawRelPath.startsWith("src/") ? rawRelPath : `src/test/resources/features/${rawRelPath}`;
    const currentlyLocked = lockedTestPaths.has(fullPath);
    try {
        const res = await fetchJson("/api/custom-tests/lock", {
            method: "POST",
            body: JSON.stringify({
                path: fullPath,
                locked: !currentlyLocked,
                reason: "Locked from Coverage Explorer"
            })
        });
        lockedTestPaths = new Set(res.lockedPaths || []);
        const pill = $("coverage-locked-pill");
        if (pill) {
            pill.textContent = `${lockedTestPaths.size} Locked`;
            pill.classList.toggle("hidden", lockedTestPaths.size === 0);
        }
        if (workspaceData) {
            renderCoverageExplorer(workspaceData);
        }
        showToast(res.locked
            ? `Locked ${res.relativePath} — protected from Flush & Autopilot`
            : `Unlocked ${res.relativePath}`);
    } catch (err) {
        showToast("Lock toggle failed: " + err.message, true);
    }
}

async function refreshEditorAddonButton() {
    const btn = $("launch-editor-addon-btn");
    if (!btn) { return; }
    try {
        const st = await fetchJson("/api/editor-addon/status");
        btn.textContent = st.running ? "Open Test Code Editor ↗" : "Launch Test Code Editor";
        btn.classList.toggle("btn-success", Boolean(st.running));
        btn.classList.toggle("btn-secondary", !st.running);
    } catch {
        // Keep default label
    }
}

async function launchOrOpenEditorAddon(featureRelPath = "") {
    const btn = $("launch-editor-addon-btn");
    const orig = btn ? btn.textContent : "";
    if (btn) { btn.disabled = true; btn.textContent = "Opening Editor..."; }
    try {
        const res = await fetchJson("/api/editor-addon/start", { method: "POST", body: "{}" });
        const baseUrl = res.url || "http://localhost:8081";
        let targetUrl = baseUrl;
        if (featureRelPath) {
            const fullPath = featureRelPath.startsWith("src/")
                ? featureRelPath : `src/test/resources/features/${featureRelPath}`;
            targetUrl = `${baseUrl}/?file=${encodeURIComponent(fullPath)}`;
        }
        const edWin = window.open(targetUrl, "aegis_code_editor");
        if (edWin) { edWin.focus(); }
        showToast("Opened Aegis Test Code Editor");
    } catch (err) {
        showToast("Test Code Editor error: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = orig; }
        refreshEditorAddonButton();
    }
}

async function loadWorkspace() {
    try {
        workspaceData = await fetchJson("/api/workspace");
        await loadCustomTestLocks();
        await loadHardwareCapacity();
        updateHeaderAndMetrics(workspaceData);
        renderCoverageExplorer(workspaceData);
        refreshEditorAddonButton();
        renderTagSelectors(workspaceData.availableTags || []);
        renderSprintStageBoard(workspaceData.sprintStages || [], latestRunStatus);
        renderHealingTable(workspaceData.healingEvents || []);
        renderHealingStageScenarios(workspaceData);
        if (window.AegisNodeCanvas) {
            window.AegisNodeCanvas.updateWorkspace(workspaceData);
        }
        await loadSprintCycleState();
        await loadConductorBriefing();
        await loadInsights();
        await loadFilmstrips();
        await loadSchedules();
        await loadEnvironments();
        await loadCloudGrids();
        await loadPolyglotStatus();
        renderReportingHub();
    } catch (err) {
        showToast("Failed to load workspace: " + err.message, true);
    }
}
window.loadWorkspace = loadWorkspace;

function updateHeaderAndMetrics(data) {
    const aiPill = $("ai-status-pill");
    if (data.geminiConfigured) {
        aiPill.textContent = "Gemini AI";
        aiPill.title = `Gemini Free Tier Active (${data.geminiModel})`;
        aiPill.className = "pill pill-green";
    } else {
        aiPill.textContent = "Local ($0)";
        aiPill.title = "Running in $0 Local Mode — export GEMINI_API_KEY to enable Gemini Free Tier AI";
        aiPill.className = "pill pill-amber";
    }

    const totalScenarios = data.features.reduce((sum, f) => sum + f.scenarios.length, 0);
    $("metric-features").textContent = data.features.length;
    $("metric-scenarios").textContent = totalScenarios;
    $("metric-steps").textContent = data.stepPatterns.length;
    if ($("nav-badge-features")) {
        $("nav-badge-features").textContent = data.features.length;
    }

    const run = data.latestRun;
    const repBadge = $("nav-badge-report");
    if (run.total > 0) {
        const pendingSuffix = run.pending > 0 ? ` (${run.pending}p)` : "";
        $("metric-run").textContent = `${run.passed}/${run.total}${pendingSuffix}`;
        const pct = Math.round((run.passed / run.total) * 100);
        if (repBadge) {
            repBadge.textContent = (run.failed + run.broken) > 0
                ? `${run.failed + run.broken} fail` : `${pct}%`;
            repBadge.className = "nav-badge "
                + ((run.failed + run.broken) > 0 ? "nav-badge-red" : "nav-badge-cyan");
        }
    } else {
        $("metric-run").textContent = "Idle";
        if (repBadge) {
            repBadge.textContent = "--";
            repBadge.className = "nav-badge";
        }
    }
    const allHeals = data.healingEvents || [];
    const pendingHeals = allHeals.filter(e => !e.patched).length;
    const fixedHeals = allHeals.length - pendingHeals;
    $("metric-healing").textContent = pendingHeals;
    const healBadge = $("nav-badge-healing");
    if (healBadge) {
        healBadge.textContent = `${pendingHeals} loc`;
        healBadge.title = `${pendingHeals} broken locator(s) pending fix (one scenario can contain multiple broken locators)`;
        healBadge.classList.toggle("hidden", pendingHeals === 0);
    }
    const healCountPill = $("healing-locator-count-badge");
    if (healCountPill) {
        if (allHeals.length === 0) {
            healCountPill.textContent = "0 broken locators";
            healCountPill.className = "pill pill-green";
        } else if (pendingHeals === 0) {
            healCountPill.textContent = `All ${fixedHeals} locator(s) fixed — re-run to verify`;
            healCountPill.className = "pill pill-green";
        } else {
            healCountPill.textContent = fixedHeals > 0
                ? `${pendingHeals} broken locator(s) • ${fixedHeals} fixed`
                : `${pendingHeals} broken locator(s) to fix`;
            healCountPill.className = "pill pill-amber";
        }
    }

    $("link-interactive-report").classList.toggle("hidden", !run.interactiveReportAvailable);
    $("link-summary-report").classList.toggle("hidden", !run.singlePageReportAvailable);
}

function detectFeatureStageKey(tags) {
    const lower = (tags || []).map(t => String(t).toLowerCase());
    if (lower.some(t => t === "@pending" || t === "@wip" || t.includes("in_dev"))) { return "in_dev"; }
    if (lower.some(t => t.includes("shipped_regression"))) { return "shipped"; }
    if (lower.some(t => t.includes("in_sprint_regression"))) { return "in_sprint_regression"; }
    if (lower.some(t => t === "@self-healing" || t.includes("self_healing"))) { return "self_healing"; }
    if (lower.some(t => t.includes("ready_in_qa") || t === "@automated" || t.startsWith("@story:"))) {
        return "ready_in_qa";
    }
    return "shipped";
}

async function moveFeatureToStage(relPath, targetStage) {
    try {
        const res = await fetchJson("/api/stages/move", {
            method: "POST",
            body: JSON.stringify({ path: relPath, targetStage })
        });
        showToast(res.message || "Updated stage");
        await loadWorkspace();
    } catch (err) {
        showToast("Stage update failed: " + err.message, true);
    }
}

async function promotePassedQaStage(fromStage = "") {
    try {
        const res = await fetchJson("/api/stages/promote-passed", {
            method: "POST",
            body: JSON.stringify(fromStage ? { fromStage } : {})
        });
        showToast(res.message);
        if (res.promotedCount > 0) {
            selectedBpfStageKey = "shipped";
            await loadWorkspace();
        }
    } catch (err) {
        showToast("Promote failed: " + err.message, true);
    }
}

async function promoteAllFromStage(fromStage, targetStage) {
    try {
        const res = await fetchJson("/api/stages/move", {
            method: "POST",
            body: JSON.stringify({ fromStage, targetStage })
        });
        showToast(res.message);
        if (res.promotedCount > 0) {
            selectedBpfStageKey = targetStage;
            await loadWorkspace();
        }
    } catch (err) {
        showToast("Promote failed: " + err.message, true);
    }
}

function renderCoverageExplorer(data) {
    const featuresEl = $("features-list");
    featuresEl.innerHTML = "";
    for (const feature of data.features) {
        const fullPath = feature.relativePath.startsWith("src/")
            ? feature.relativePath : `src/test/resources/features/${feature.relativePath}`;
        const isLocked = lockedTestPaths.has(fullPath);
        const curStage = detectFeatureStageKey(feature.tags);
        const card = document.createElement("div");
        card.className = "feature-item";
        const tagsHtml = feature.tags.map(t => `<span class="pill pill-indigo">${escapeHtml(t)}</span>`).join(" ");
        const lockBadge = isLocked ? `<span class="pill pill-green">Locked Custom</span>` : "";
        const scenariosHtml = feature.scenarios.map(s => `<li>${escapeHtml(s)}</li>`).join("");
        card.innerHTML = `
            <div style="display:flex; justify-content:space-between; align-items:flex-start; gap:8px; flex-wrap:wrap;">
                <h4 style="margin:0;">${escapeHtml(feature.featureTitle)} ${lockBadge}</h4>
                <div style="display:flex; gap:6px; flex-shrink:0; align-items:center; flex-wrap:wrap;">
                    <select class="compact-input cov-stage-select" title="Move feature across Release Lifecycle Stages" style="font-size:11.5px; padding:4px 8px;">
                        <option value="in_dev" ${curStage === "in_dev" ? "selected" : ""}>1. In Dev (Waiting)</option>
                        <option value="ready_in_qa" ${curStage === "ready_in_qa" ? "selected" : ""}>2. Current Cycle</option>
                        <option value="in_sprint_regression" ${curStage === "in_sprint_regression" ? "selected" : ""}>3. In-Sprint Regression</option>
                        <option value="self_healing" ${curStage === "self_healing" ? "selected" : ""}>4. Self-Healing</option>
                        <option value="shipped" ${curStage === "shipped" ? "selected" : ""}>5. Production Shipped</option>
                    </select>
                    <button type="button" class="btn btn-secondary btn-sm cov-lock-btn" data-path="${escapeHtml(fullPath)}">
                        ${isLocked ? "Unlock" : "Lock"}
                    </button>
                    <button type="button" class="btn btn-secondary btn-sm cov-edit-btn" data-path="${escapeHtml(fullPath)}" title="Edit in Aegis Test Code Editor">
                        Edit Code
                    </button>
                </div>
            </div>
            <div class="feature-meta">${escapeHtml(feature.relativePath)} &bull; ${feature.scenarios.length} scenario(s)</div>
            <div>${tagsHtml}</div>
            <ul>${scenariosHtml}</ul>
        `;
        card.querySelector(".cov-stage-select").addEventListener("change", e => {
            moveFeatureToStage(fullPath, e.target.value);
        });
        card.querySelector(".cov-lock-btn").addEventListener("click", () => toggleCustomTestLock(fullPath));
        card.querySelector(".cov-edit-btn").addEventListener("click", () => launchOrOpenEditorAddon(fullPath));
        featuresEl.appendChild(card);
    }

    renderStepList(data.stepPatterns, $("step-search").value);
}

function renderStepList(patterns, filterText = "") {
    const stepsEl = $("steps-list");
    stepsEl.innerHTML = "";
    const query = filterText.trim().toLowerCase();
    const filtered = patterns.filter(p =>
        !query || p.expression.toLowerCase().includes(query) || p.keyword.toLowerCase().includes(query)
    );
    for (const step of filtered) {
        const row = document.createElement("div");
        row.className = "step-item";
        const badgeClass = step.keyword === "Given" ? "pill-indigo"
            : step.keyword === "When" ? "pill-amber" : "pill-green";
        row.innerHTML = `
            <span class="step-code"><span class="pill ${badgeClass}">@${escapeHtml(step.keyword)}</span> ${escapeHtml(step.expression)}</span>
            <span class="feature-meta">${escapeHtml(step.sourceFile)}</span>
        `;
        stepsEl.appendChild(row);
    }
}

let selectedBpfStageKey = "";
let cachedSprintStages = [];

function shortStageLabel(stage, idx) {
    switch (stage.key) {
        case "in_dev": return "In Dev";
        case "ready_in_qa": return "Current Cycle";
        case "in_sprint_regression": return "In-Sprint Reg.";
        case "self_healing": return "Self-Healing";
        case "shipped": return "Shipped";
        default: return stage.label || `Stage ${idx + 1}`;
    }
}

function renderSprintStageBoard(stages, runStatus) {
    const board = $("sprint-stage-board");
    if (!board) {
        return;
    }
    cachedSprintStages = stages || [];
    board.innerHTML = "";
    const isRunning = runStatus && runStatus.running;
    const included = (runStatus && runStatus.includedStages) || [];
    const activeTag = ($("run-tags") ? $("run-tags").value : "").trim();

    const clearBtn = $("bpf-clear-filter-btn");
    const filterPill = $("bpf-active-filter-pill");
    const matchedFilterStage = cachedSprintStages.find(s => s.tagName === activeTag);
    if (clearBtn && filterPill) {
        const hasFilter = Boolean(matchedFilterStage);
        clearBtn.classList.toggle("hidden", !hasFilter);
        filterPill.classList.toggle("hidden", !hasFilter);
        if (hasFilter) {
            filterPill.textContent = "Filtered: " + shortStageLabel(matchedFilterStage, 0);
        }
        clearBtn.onclick = () => {
            if ($("run-tags")) { $("run-tags").value = ""; }
            selectedBpfStageKey = "";
            renderSprintStageBoard(cachedSprintStages, latestRunStatus);
            showToast("Cleared stage filter — all default stages active");
        };
    }

    cachedSprintStages.forEach((stage, idx) => {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.setAttribute("role", "listitem");
        const inScope = isRunning && included.includes(stage.key);
        const hasItems = (stage.totalScenarios || 0) > 0;
        const hasFails = (stage.latestFailed || 0) > 0;
        const allPassed = hasItems && !hasFails && (stage.latestPassed || 0) > 0;
        const isSelected = selectedBpfStageKey === stage.key || activeTag === stage.tagName;

        let cls = "bpf-chevron";
        if (inScope) { cls += " bpf-running"; }
        else if (hasFails) { cls += " bpf-failed"; }
        else if (allPassed) { cls += " bpf-passed"; }
        else if (hasItems) { cls += " bpf-has-items"; }
        else { cls += " bpf-empty"; }
        if (isSelected) { cls += " bpf-selected"; }
        btn.className = cls;

        const iconText = hasFails ? "!" : (allPassed ? "✓" : String(idx + 1));
        const label = shortStageLabel(stage, idx);
        const testWord = stage.totalScenarios === 1 ? "test" : "tests";
        btn.title = `${label} — ${stage.totalScenarios} ${testWord}. Click to inspect or filter.`;
        btn.innerHTML = `
            <span class="bpf-step-main">
                <span class="bpf-dot">${iconText}</span>
                <span class="bpf-stage-name">${escapeHtml(label)}</span>
            </span>
            <span class="bpf-stage-meta">
                <span class="bpf-count">${stage.totalScenarios} ${testWord}</span>
                ${hasFails ? `<span class="bpf-fail-tag">${stage.latestFailed} fail</span>` : ""}
            </span>
        `;
        btn.addEventListener("click", () => {
            selectedBpfStageKey = (selectedBpfStageKey === stage.key) ? "" : stage.key;
            renderSprintStageBoard(cachedSprintStages, latestRunStatus);
        });
        board.appendChild(btn);
    });

    renderBpfStageFlyout(runStatus);
}

function renderBpfStageFlyout(runStatus) {
    const flyout = $("bpf-stage-flyout");
    if (!flyout) { return; }
    const stage = cachedSprintStages.find(s => s.key === selectedBpfStageKey);
    if (!stage) {
        flyout.classList.add("hidden");
        flyout.innerHTML = "";
        return;
    }
    flyout.classList.remove("hidden");
    const isRunning = runStatus && runStatus.running;
    const isExcluded = !isRunning && stage.key === "in_dev" && $("run-include-pending") && !$("run-include-pending").checked;
    const statusPill = isExcluded
        ? `<span class="pill pill-muted">Optional Backlog (not in default run)</span>`
        : `<span class="pill pill-green">Included in Default Run</span>`;
    const titles = stage.featureTitles || [];
    const shown = titles.slice(0, 6);
    const chipsHtml = shown.length
        ? shown.map(t => `<span class="bpf-feature-chip">${escapeHtml(t)}</span>`).join("")
            + (titles.length > 6 ? `<span class="bpf-feature-chip">+${titles.length - 6} more</span>` : "")
        : `<span class="feature-meta">No test scenarios in this stage yet.</span>`;

    let promoteBtnHtml = "";
    if (stage.key === "in_dev" && stage.totalScenarios > 0) {
        promoteBtnHtml = `<button type="button" class="btn btn-success btn-sm" id="bpf-promote-next-btn">Pull into Current Cycle &rarr;</button>`;
    } else if (stage.key === "in_sprint_regression" && stage.totalScenarios > 0) {
        promoteBtnHtml = `<button type="button" class="btn btn-success btn-sm" id="bpf-promote-next-btn">Ship to Production Regression &rarr;</button>`;
    } else if ((stage.key === "ready_in_qa" || stage.key === "self_healing") && stage.totalScenarios > 0) {
        const promoCount = Number(stage.promotableCount || 0);
        const needsRerun = Boolean(stage.rerunRequired);
        const canPromote = promoCount > 0;
        const promoLabel = canPromote
            ? `Promote ${promoCount} Passed to In-Sprint Reg. &rarr;`
            : (needsRerun
                ? (stage.key === "self_healing" ? "Fix &amp; Verify in Self-Healing" : "Re-run Stage to Verify Fix")
                : "Promote Passed to Regression &rarr;");
        const promoTitle = canPromote
            ? "Promote verified green scenarios into In-Sprint Regression"
            : (needsRerun
                ? "Apply locator fixes in the Self-Healing tab and verify inline before promoting"
                : "Run this stage and confirm scenarios pass before promoting");
        promoteBtnHtml = `<button type="button" class="btn ${canPromote ? "btn-success" : "btn-secondary"} btn-sm" id="bpf-promote-next-btn" ${canPromote ? "" : "disabled"} title="${escapeHtml(promoTitle)}">${promoLabel}</button>`;
    }

    flyout.innerHTML = `
        <div class="bpf-flyout-top">
            <div>
                <strong>${escapeHtml(shortStageLabel(stage, 0))}</strong>
                ${statusPill}
                <div class="feature-meta" style="margin-top:2px;">${escapeHtml(stage.description)}</div>
            </div>
            <div style="display:flex; gap:6px; flex-wrap:wrap;">
                ${promoteBtnHtml}
                <button type="button" class="btn btn-secondary btn-sm" id="bpf-filter-stage-btn">Filter Runner</button>
                <button type="button" class="btn btn-primary btn-sm" id="bpf-run-stage-btn" ${stage.totalScenarios === 0 ? "disabled" : ""}>Run This Stage</button>
                <button type="button" class="btn btn-secondary btn-sm" id="bpf-close-flyout-btn">&times;</button>
            </div>
        </div>
        <div class="bpf-flyout-features">${chipsHtml}</div>
    `;
    if ($("bpf-promote-next-btn")) {
        $("bpf-promote-next-btn").addEventListener("click", () => {
            if (stage.key === "in_dev") {
                promoteAllFromStage("in_dev", "ready_in_qa");
            } else if (stage.key === "in_sprint_regression") {
                handleCloseSprintAndShip();
            } else {
                promotePassedQaStage(stage.key);
            }
        });
    }
    $("bpf-filter-stage-btn").addEventListener("click", () => {
        $("run-tags").value = stage.tagName;
        if (stage.key === "in_dev" && $("run-include-pending")) {
            $("run-include-pending").checked = true;
        }
        renderSprintStageBoard(cachedSprintStages, latestRunStatus);
        showToast("Runner filtered to " + shortStageLabel(stage, 0));
    });
    $("bpf-run-stage-btn").addEventListener("click", () => {
        $("run-tags").value = stage.tagName;
        if ($("run-include-pending")) {
            $("run-include-pending").checked = stage.key === "in_dev";
        }
        selectedBpfStageKey = "";
        renderSprintStageBoard(cachedSprintStages, latestRunStatus);
        showToast("Starting " + shortStageLabel(stage, 0) + " (" + stage.tagName + ")...");
        if ($("run-form")) {
            $("run-form").dispatchEvent(new Event("submit", { cancelable: true, bubbles: true }));
        } else if ($("start-run-btn")) {
            $("start-run-btn").click();
        }
    });
    $("bpf-close-flyout-btn").addEventListener("click", () => {
        selectedBpfStageKey = "";
        renderSprintStageBoard(cachedSprintStages, latestRunStatus);
    });
}

function formatDuration(seconds) {
    const mins = String(Math.floor((seconds || 0) / 60)).padStart(2, "0");
    const secs = String((seconds || 0) % 60).padStart(2, "0");
    return `${mins}:${secs}`;
}

function renderTagSelectors(tags) {
    const chipsEl = $("runner-tag-chips");
    chipsEl.innerHTML = "";
    for (const tag of tags.slice(0, 10)) {
        const btn = document.createElement("button");
        btn.type = "button";
        btn.className = "chip";
        btn.textContent = tag;
        btn.addEventListener("click", () => {
            $("run-tags").value = tag;
        });
        chipsEl.appendChild(btn);
    }

    const triageSelect = $("triage-tag-filter");
    const previousValue = triageSelect.value;
    triageSelect.innerHTML = `<option value="">Scope: Full Suite</option>`;
    for (const tag of tags) {
        const opt = document.createElement("option");
        opt.value = tag;
        opt.textContent = `Sprint / Tag: ${tag}`;
        triageSelect.appendChild(opt);
    }
    triageSelect.value = previousValue;
}

let inlineVerifyPollTimer = null;
let latestInlineVerifyStatus = null;

function renderHealingTable(events) {
    const container = $("healing-table-container");
    const previewPanel = $("patch-preview-panel");
    const verifyAllBtn = $("healing-verify-all-btn");
    const isVerifying = Boolean(latestInlineVerifyStatus && latestInlineVerifyStatus.running);
    if (verifyAllBtn) {
        const hasPatched = (events || []).some(e => e.patched);
        verifyAllBtn.disabled = isVerifying || (!hasPatched && !(workspaceData && (workspaceData.features || []).some(f => detectFeatureStageKey(f.tags) === "self_healing")));
    }
    if (!events.length) {
        if (previewPanel) {
            previewPanel.classList.add("hidden");
            previewPanel.innerHTML = "";
        }
        container.innerHTML = `<div class="empty-state">All clear &mdash; no drifted UI locators detected in the latest run. Real backend, API, auth, or JavaScript failures live in <strong>Failure Triage</strong> and are intentionally never auto-healed.</div>`;
        return;
    }

    const activeVerify = latestInlineVerifyStatus;
    const rows = events.map((e, idx) => {
        const badgeClass = e.strategy === "GEMINI_AI" ? "pill-indigo"
            : e.strategy === "FALLBACK_LOCATOR" ? "pill-green" : "pill-amber";
        const rowKey = `${e.targetName || ""}::${e.failedLocator || ""}`;
        const isThisRowVerifying = activeVerify && activeVerify.running && activeVerify.targetKey === rowKey;
        const isThisRowFinished = activeVerify && !activeVerify.running && activeVerify.targetKey === rowKey && activeVerify.outcome;

        let inlineFeedbackHtml = "";
        if (isThisRowVerifying) {
            const pct = Math.max(5, Math.min(100, activeVerify.progressPercent || 15));
            inlineFeedbackHtml = `
                <div class="inline-row-progress">
                    <div class="feature-meta" style="margin:0;">${escapeHtml(activeVerify.phase || "Verifying...")} (${pct}%)</div>
                    <div class="inline-verify-track"><div class="inline-verify-fill" style="width:${pct}%;"></div></div>
                </div>`;
        } else if (isThisRowFinished) {
            const cls = activeVerify.outcome === "PASSED_CLEAN" ? "pill-green"
                : (activeVerify.outcome === "PASSED_NEEDS_MORE_FIXES" ? "pill-amber" : "pill-red");
            inlineFeedbackHtml = `
                <div class="inline-row-outcome">
                    <span class="pill ${cls}">${escapeHtml(activeVerify.message || activeVerify.outcome)}</span>
                </div>`;
        }

        const actionCell = e.patched
            ? `<div style="display:flex; gap:6px; align-items:center; flex-wrap:wrap;">
                   <span class="pill pill-green" title="${escapeHtml((e.patchedFile || "Patched") + (e.patchedLine ? ":" + e.patchedLine : ""))}">&#10003; Fixed</span>
                   <button type="button" class="btn btn-primary btn-sm inline-verify-only-btn" data-heal-idx="${idx}" ${activeVerify && activeVerify.running ? "disabled" : ""}>Verify Now</button>
               </div>${inlineFeedbackHtml}`
            : `<div style="display:flex; gap:6px; align-items:center; flex-wrap:wrap;">
                   <button type="button" class="btn btn-success btn-sm inline-fix-verify-btn" data-heal-idx="${idx}" ${activeVerify && activeVerify.running ? "disabled" : ""}>Fix &amp; Verify</button>
                   <button type="button" class="chip preview-fix-btn" data-heal-idx="${idx}">Preview Patch</button>
               </div>${inlineFeedbackHtml}`;
        return `
            <tr class="${e.patched ? "healing-row-fixed" : ""}">
                <td><strong>${escapeHtml(e.targetName)}</strong></td>
                <td><code>${escapeHtml(e.failedLocator)}</code></td>
                <td><code>${escapeHtml(e.healedLocator)}</code></td>
                <td><span class="pill ${badgeClass}">${escapeHtml(e.strategy)}</span></td>
                <td>${Math.round(e.confidence * 100)}%</td>
                <td>${actionCell}</td>
            </tr>
        `;
    }).join("");

    container.innerHTML = `
        <table class="data-table">
            <thead>
                <tr>
                    <th>Target</th>
                    <th>Broken Locator</th>
                    <th>Healed Locator</th>
                    <th>Strategy</th>
                    <th>Confidence</th>
                    <th>Inline Fix &amp; Verify</th>
                </tr>
            </thead>
            <tbody>${rows}</tbody>
        </table>
    `;

    container.querySelectorAll(".preview-fix-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const evt = events[Number(btn.dataset.healIdx)];
            if (evt) {
                handlePreviewLocatorFix(evt);
            }
        });
    });
    container.querySelectorAll(".inline-fix-verify-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const evt = events[Number(btn.dataset.healIdx)];
            if (evt) {
                startInlineFixAndVerify(evt);
            }
        });
    });
    container.querySelectorAll(".inline-verify-only-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const evt = events[Number(btn.dataset.healIdx)];
            if (evt) {
                startInlineFixAndVerify(evt, true);
            }
        });
    });
}

function renderHealingStageScenarios(data) {
    const wrap = $("healing-stage-scenarios");
    if (!wrap || !data) { return; }
    const healingFeatures = (data.features || []).filter(f => detectFeatureStageKey(f.tags) === "self_healing");
    if (!healingFeatures.length) {
        wrap.innerHTML = `<div class="empty-state">No scenarios currently sitting in the Self-Healing stage. Fixed and verified tests automatically graduate to <strong>In-Sprint Regression</strong>.</div>`;
        return;
    }
    const isVerifying = Boolean(latestInlineVerifyStatus && latestInlineVerifyStatus.running);
    wrap.innerHTML = healingFeatures.map(f => `
        <div class="reg-feat-row">
            <div>
                <strong>${escapeHtml(f.featureTitle || f.title || f.relativePath)}</strong>
                <div class="feature-meta" style="margin:2px 0 0;"><code>${escapeHtml(f.relativePath)}</code> &bull; ${(f.scenarios || []).length} scenario(s)</div>
            </div>
            <div class="header-controls">
                <span class="pill pill-amber">Self-Healing Stage</span>
                <button type="button" class="btn btn-primary btn-sm verify-stage-feature-btn" data-feat-path="${escapeHtml(f.relativePath)}" ${isVerifying ? "disabled" : ""}>Verify Inline</button>
            </div>
        </div>
    `).join("");
    wrap.querySelectorAll(".verify-stage-feature-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            startInlineVerifyFeature(btn.dataset.featPath);
        });
    });
}

async function startInlineFixAndVerify(evt, alreadyPatched = false) {
    try {
        const browser = ($("run-browser") && $("run-browser").value) || "firefox";
        const targetKey = `${evt.targetName || ""}::${evt.failedLocator || ""}`;
        const featureOnlyPath = (evt.patchedFile && evt.patchedFile.toLowerCase().endsWith(".feature"))
            ? evt.patchedFile : "";
        const res = await fetchJson("/api/healing/fix-and-verify", {
            method: "POST",
            body: JSON.stringify({
                targetName: evt.targetName,
                failedLocator: alreadyPatched ? "" : evt.failedLocator,
                healedLocator: alreadyPatched ? "" : evt.healedLocator,
                featurePath: featureOnlyPath,
                targetKey,
                browser,
                targetStage: "in_sprint_regression"
            })
        });
        if ($("patch-preview-panel")) { $("patch-preview-panel").classList.add("hidden"); }
        latestInlineVerifyStatus = (res && (res.verify || res.verifyStatus)) || null;
        renderInlineVerifyBanner(latestInlineVerifyStatus);
        renderHealingTable((workspaceData && workspaceData.healingEvents) || []);
        startInlineVerifyPolling();
        showToast((res && res.patch && res.patch.message) || "Patch applied — verifying scenario inline right here!");
    } catch (err) {
        showToast("Inline Fix & Verify failed: " + err.message, true);
    }
}

async function startInlineVerifyFeature(featurePath) {
    try {
        const browser = ($("run-browser") && $("run-browser").value) || "firefox";
        const res = await fetchJson("/api/healing/verify-all", {
            method: "POST",
            body: JSON.stringify({
                featurePath,
                browser,
                targetStage: "in_sprint_regression"
            })
        });
        latestInlineVerifyStatus = res;
        renderInlineVerifyBanner(latestInlineVerifyStatus);
        startInlineVerifyPolling();
        showToast("Verifying " + featurePath + " inline...");
    } catch (err) {
        showToast("Could not start verification: " + err.message, true);
    }
}

async function startInlineVerifyAll() {
    try {
        const browser = ($("run-browser") && $("run-browser").value) || "firefox";
        const res = await fetchJson("/api/healing/verify-all", {
            method: "POST",
            body: JSON.stringify({
                browser,
                targetStage: "in_sprint_regression"
            })
        });
        latestInlineVerifyStatus = res;
        renderInlineVerifyBanner(latestInlineVerifyStatus);
        renderHealingTable((workspaceData && workspaceData.healingEvents) || []);
        startInlineVerifyPolling();
        showToast("Verifying all fixed Self-Healing scenarios right here...");
    } catch (err) {
        showToast("Verify All failed: " + err.message, true);
    }
}

function startInlineVerifyPolling() {
    if (inlineVerifyPollTimer) { clearInterval(inlineVerifyPollTimer); }
    let consecutiveErrors = 0;
    inlineVerifyPollTimer = setInterval(async () => {
        try {
            const st = await fetchJson("/api/healing/verify-status");
            consecutiveErrors = 0;
            latestInlineVerifyStatus = st;
            renderInlineVerifyBanner(st);
            renderHealingTable((workspaceData && workspaceData.healingEvents) || []);
            if (!st.running) {
                clearInterval(inlineVerifyPollTimer);
                inlineVerifyPollTimer = null;
                const isPromoted = st.outcome === "PASSED_CLEAN" || st.outcome === "PASSED_PROMOTED";
                if (isPromoted) {
                    showToast(st.message || "Verified clean and promoted to In-Sprint Regression!");
                } else if (st.outcome === "PASSED_NEEDS_MORE_FIXES") {
                    showToast(st.message || "Passed, but another drifted locator was found — review below.");
                } else if (st.outcome === "FAILED") {
                    showToast(st.message || "Verification failed — check Failure Triage.", true);
                }
                await loadWorkspace();
            }
        } catch {
            consecutiveErrors++;
            if (consecutiveErrors >= 15) {
                clearInterval(inlineVerifyPollTimer);
                inlineVerifyPollTimer = null;
            }
        }
    }, 1000);
}

function renderInlineVerifyBanner(st) {
    const banner = $("healing-verify-banner");
    if (!banner || !st || (!st.running && (!st.outcome || st.outcome === "IDLE"))) {
        if (banner) { banner.classList.add("hidden"); }
        return;
    }
    const isPromoted = st.outcome === "PASSED_CLEAN" || st.outcome === "PASSED_PROMOTED";
    banner.classList.remove("hidden");
    banner.className = "inline-verify-banner"
        + (!st.running && isPromoted ? " outcome-pass"
            : (!st.running && st.outcome === "PASSED_NEEDS_MORE_FIXES" ? " outcome-warn"
                : (!st.running && st.outcome === "FAILED" ? " outcome-fail" : "")));
    const pct = Math.max(0, Math.min(100, st.progressPercent || 0));
    if ($("healing-verify-title")) {
        $("healing-verify-title").textContent = st.running
            ? (st.phase || "Verifying healed scenario...")
            : (isPromoted ? "Verified Clean & Auto-Promoted!"
                : (st.outcome === "PASSED_NEEDS_MORE_FIXES" ? "Passed — Another Drifted Locator Needs Fixing"
                    : "Verification Failed"));
    }
    if ($("healing-verify-detail")) {
        $("healing-verify-detail").textContent = st.message || st.phase || "";
    }
    if ($("healing-verify-pct")) {
        $("healing-verify-pct").textContent = st.running ? `${pct}%` : (isPromoted ? "PROMOTED" : st.outcome);
        $("healing-verify-pct").className = "pill " + (st.running ? "pill-indigo"
            : (isPromoted ? "pill-green"
                : (st.outcome === "PASSED_NEEDS_MORE_FIXES" ? "pill-amber" : "pill-red")));
    }
    if ($("healing-verify-fill")) {
        $("healing-verify-fill").style.width = `${pct}%`;
        $("healing-verify-fill").className = "inline-verify-fill"
            + (!st.running && isPromoted ? " done-pass"
                : (!st.running && st.outcome === "PASSED_NEEDS_MORE_FIXES" ? " done-warn"
                    : (!st.running && st.outcome === "FAILED" ? " done-fail" : "")));
    }
    if ($("healing-verify-dismiss-btn")) {
        $("healing-verify-dismiss-btn").classList.toggle("hidden", !!st.running);
    }
}

async function handlePreviewLocatorFix(evt) {
    const panel = $("patch-preview-panel");
    try {
        const preview = await fetchJson("/api/healing/preview-fix", {
            method: "POST",
            body: JSON.stringify({
                targetName: evt.targetName,
                failedLocator: evt.failedLocator,
                healedLocator: evt.healedLocator
            })
        });
        panel.classList.remove("hidden");
        if (!preview.found) {
            panel.innerHTML = `<p class="status-text">${escapeHtml(preview.note)}</p>`;
            return;
        }
        panel.innerHTML = `
            <div class="card-header" style="margin-bottom: 6px;">
                <strong>Patch Preview: ${escapeHtml(preview.relativePath)}:${preview.lineNumber}</strong>
                <div class="header-controls">
                    <button type="button" id="copy-commit-msg-btn" class="chip">Copy Commit Message</button>
                    <button type="button" id="apply-locator-fix-btn" class="btn btn-secondary btn-sm">Apply Fix Only</button>
                    <button type="button" id="apply-and-rerun-fix-btn" class="btn btn-success btn-sm">Fix &amp; Verify Here</button>
                </div>
            </div>
            <p class="subtitle">${escapeHtml(preview.note)}</p>
            <div class="diff-block">
                <div class="diff-line diff-del">- ${escapeHtml(preview.beforeLine)}</div>
                <div class="diff-line diff-add">+ ${escapeHtml(preview.afterLine)}</div>
            </div>
            <div class="feature-meta">Suggested commit: <code>${escapeHtml(preview.commitMessage)}</code></div>
        `;
        $("copy-commit-msg-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText(preview.commitMessage);
            showToast("Copied Git commit message!");
        });
        $("apply-locator-fix-btn").addEventListener("click", async () => {
            try {
                const res = await fetchJson("/api/healing/apply-fix", {
                    method: "POST",
                    body: JSON.stringify({
                        targetName: evt.targetName,
                        failedLocator: evt.failedLocator,
                        healedLocator: evt.healedLocator
                    })
                });
                showToast(res.message);
                panel.classList.add("hidden");
                await loadWorkspace();
            } catch (err) {
                showToast("Could not apply patch: " + err.message, true);
            }
        });
        $("apply-and-rerun-fix-btn").addEventListener("click", async () => {
            await startInlineFixAndVerify(evt, false);
        });
    } catch (err) {
        showToast("Preview failed: " + err.message, true);
    }
}

async function handleScanLiveUrl() {
    const url = $("story-url").value.trim();
    if (!url) {
        showToast("Enter a Target App URL first.", true);
        return;
    }
    const btn = $("scan-live-url-btn");
    btn.disabled = true;
    btn.textContent = "Scanning live DOM...";
    try {
        const res = await fetchJson("/api/inspect-url", {
            method: "POST",
            body: JSON.stringify({
                url,
                loginAsStandardUser: $("inspect-login-checkbox").checked
            })
        });
        $("story-dev-context").value = res.devContextSnippet || "";
        $("story-stage").value = "ready-for-qa";
        showToast(res.message + " — switched to Stage 2 (Ready in QA)!");
    } catch (err) {
        showToast("Live scan failed: " + err.message, true);
    } finally {
        btn.disabled = false;
        btn.textContent = "Scan Live QA Page";
    }
}

async function handleAnalyzeStory(event) {
    event.preventDefault();
    const story = $("story-input").value.trim();
    if (!story) {
        showToast("Please paste a user story or click a sample first.", true);
        return;
    }

    const scalingMode = $("analyst-team-mode").value || "auto";
    const simulateSurge = $("story-simulate-surge").checked;
    const analystCount = scalingMode === "2" ? 2 : (scalingMode === "1" ? 1 : 0);
    const btn = $("analyze-btn");
    btn.disabled = true;
    $("analyze-status").textContent = scalingMode === "2" || simulateSurge
        ? "Spinning up 2 full-stack Test Analysts to divide & analyze in parallel..."
        : (scalingMode === "auto"
            ? "Evaluating workload complexity & dispatching Elastic Test Analyst(s)..."
            : "Analyst 1 (Alex) is reviewing requirements & existing coverage...");

    try {
        const result = await fetchJson("/api/analyze-story", {
            method: "POST",
            body: JSON.stringify({
                story,
                capability: $("story-capability").value.trim(),
                targetUrl: $("story-url").value.trim(),
                storyId: $("story-id").value.trim(),
                stage: $("story-stage").value,
                devContext: $("story-dev-context").value.trim(),
                analystCount,
                analystOneRole: $("analyst-one-role").value,
                analystTwoRole: $("analyst-two-role").value,
                scalingMode,
                simulateSurge
            })
        });

        await renderStoryAnalysisResult(result);
        $("analyze-status").textContent = "Analysis complete.";
    } catch (err) {
        $("analyze-status").textContent = "";
        showToast("Analysis failed: " + err.message, true);
    } finally {
        btn.disabled = false;
    }
}

function engineToCodegenFramework(engine) {
    return engine === "java-bdd" ? "java-screenplay" : (engine || "playwright-ts");
}

function codegenFrameworkToEngine(fw) {
    return fw === "java-screenplay" ? "java-bdd" : (fw || "playwright-ts");
}

async function renderStoryAnalysisResult(result) {
    $("analysis-empty").classList.add("hidden");
    $("analysis-output").classList.remove("hidden");
    $("gherkin-card").classList.remove("hidden");

    $("analysis-engine-badge").textContent = result.engine;
    const usedGemini = result.engine.includes("Gemini");
    $("analysis-engine-badge").className = usedGemini ? "pill pill-green" : "pill pill-amber";

    const fallbackBanner = $("analysis-fallback-banner");
    if (!usedGemini) {
        fallbackBanner.textContent = "Used Local Analyzer — " + result.engine
            + ". Ensure GEMINI_API_KEY is exported in the terminal running ./start-analyst-app.sh.";
        fallbackBanner.classList.remove("hidden");
    } else {
        fallbackBanner.classList.add("hidden");
    }

    renderScalingBanner("story-scaling-banner", result.scalingDecision);
    renderTeamContributions(result.teamContributions || [], result.scalingDecision);

    $("analyst-summary").textContent = result.analystSummary;
    renderList("list-existing", result.existingCoverage);
    renderList("list-gaps", result.coverageGaps);
    renderList("list-risks", result.riskAreas);
    renderList("list-questions", result.clarifyingQuestions);
    renderList("list-dev-contract", result.devTestabilityContract,
        "No new data-test or API contract hooks required.");

    $("save-capability").value = result.recommendedCapability;
    $("save-filename").value = result.recommendedFilename;
    $("gherkin-editor").value = result.featureContent;

    renderList("list-reused-steps", result.reusedSteps, "No existing steps matched");
    renderList("list-new-steps", result.newStepsNeeded, "100% Runnable Now — all steps already exist!");

    lastJavaStepsBackup = result.stepDefinitionJava || "";
    const selectedEngine = $("autopilot-engine-select") ? $("autopilot-engine-select").value : "playwright-ts";
    const targetFw = engineToCodegenFramework(selectedEngine);

    if (targetFw === "java-screenplay") {
        if (result.stepDefinitionJava && result.stepDefinitionJava.trim()) {
            $("steps-gen-card").classList.remove("hidden");
            $("save-step-class").value = result.recommendedStepClassName || "GeneratedStorySteps";
            $("steps-editor").value = result.stepDefinitionJava;
            if ($("wb-target-framework")) { $("wb-target-framework").value = "java-screenplay"; }
            if ($("wb-file-ext")) { $("wb-file-ext").textContent = ".java"; }
            if ($("save-steps-btn")) {
                $("save-steps-btn").classList.remove("hidden");
                $("save-steps-btn").textContent = "Save Step Definitions";
            }
            if ($("wb-codegen-meta")) {
                $("wb-codegen-meta").innerHTML = "Run command: <code>mvn clean verify -Denvironment=firefox</code>";
            }
        } else {
            $("steps-gen-card").classList.add("hidden");
            $("steps-editor").value = "";
        }
    } else {
        $("steps-gen-card").classList.remove("hidden");
        if ($("wb-target-framework")) { $("wb-target-framework").value = targetFw; }
        await convertWorkbenchFramework(targetFw, true);
    }
}

async function handleAutopilotRun(overrideOpts = null) {
    const story = $("story-input").value.trim();
    const targetUrl = $("story-url").value.trim() || "https://www.saucedemo.com";
    const engine = (overrideOpts && overrideOpts.engine)
        || ($("autopilot-engine-select") ? $("autopilot-engine-select").value : "playwright-ts");
    const analystMode = (overrideOpts && overrideOpts.analystMode)
        || ($("run-analyst-mode") ? $("run-analyst-mode").value : "runtime-auto");
    const maxAnalysts = (overrideOpts && overrideOpts.maxAnalysts) || 3;
    if (!story) {
        showToast("Paste acceptance criteria or pick a sample story first.", true);
        return;
    }
    const btn = $("autopilot-run-btn");
    btn.disabled = true;
    btn.textContent = "Autopilot running...";
    $("analyze-status").textContent = `Autopilot analyzing ACs for ${targetUrl}, saving tests, and launching ${engine}...`;
    try {
        const res = await fetchJson("/api/autopilot", {
            method: "POST",
            body: JSON.stringify({
                targetUrl,
                story,
                capability: $("story-capability").value.trim() || "autopilot",
                storyId: $("story-id").value.trim(),
                engine,
                devContext: $("story-dev-context").value.trim(),
                scanLivePage: false,
                autoRun: true,
                analystMode,
                maxAnalysts
            })
        });
        if (res.analysis) {
            await renderStoryAnalysisResult(res.analysis);
        }
        showToast(`Autopilot saved ${res.featurePath} and launched ${res.engine} (${res.tagFilter})!`);
        if ($("run-engine-select")) {
            $("run-engine-select").value = res.engine;
            document.querySelectorAll("#run-engine-bar .seg-btn").forEach(b => {
                b.classList.toggle("active", b.dataset.val === res.engine);
            });
            syncUnifiedEngineSelector();
        }
        if ($("run-tags")) {
            $("run-tags").value = res.tagFilter || "";
        }
        switchTab("runner");
        switchRunnerView("java");
        if (res.runStatus) {
            wasRunning = !!res.runStatus.running;
            renderRunStatus(res.runStatus);
            if (res.runStatus.running) {
                startPollingRun();
            }
        }
        await loadWorkspace();
        if (window.AegisTestDataGraph) {
            window.AegisTestDataGraph.refresh();
        }
    } catch (err) {
        showToast("Autopilot failed: " + err.message, true);
    } finally {
        btn.disabled = false;
        btn.textContent = "Autopilot: Generate & Run";
        $("analyze-status").textContent = "";
    }
}

function renderScalingBanner(elId, decision) {
    const banner = $(elId);
    if (!banner) {
        return;
    }
    if (!decision) {
        banner.classList.add("hidden");
        banner.innerHTML = "";
        return;
    }
    banner.classList.remove("hidden", "auto-scaled", "solo");
    let badgeText = "1 Analyst Active";
    let badgeClass = "pill-muted";
    if (decision.autoScaled) {
        banner.classList.add("auto-scaled");
        badgeText = "AUTO-SCALED -> 2 ANALYSTS";
        badgeClass = "pill-indigo";
    } else if (decision.analystsActive >= 2) {
        badgeText = "2 ANALYSTS (MANUAL)";
        badgeClass = "pill-green";
    } else {
        banner.classList.add("solo");
        badgeText = "1 ANALYST (SOLO)";
        badgeClass = "pill-muted";
    }
    banner.innerHTML = `
        <span><strong>Elastic Scaling:</strong> ${escapeHtml(decision.reason)}</span>
        <span class="pill ${badgeClass}">${badgeText} &bull; Load ${decision.workloadScore}/100</span>
    `;
}

function renderTeamContributions(contributions, decision) {
    const panel = $("team-division-panel");
    if (!contributions || !contributions.length) {
        panel.classList.add("hidden");
        panel.innerHTML = "";
        return;
    }
    panel.classList.remove("hidden");
    panel.innerHTML = "";

    for (const c of contributions) {
        const card = document.createElement("div");
        card.className = `analyst-card ${c.analystId === "A2" ? "analyst-a2" : "analyst-a1"}`;
        const scenariosHtml = (c.scenarios || [])
            .map(s => `<li>${escapeHtml(s)}</li>`)
            .join("");
        const timeText = c.durationMs >= 1000
            ? `${(c.durationMs / 1000).toFixed(1)}s`
            : `${c.durationMs}ms`;
        const jumpInTag = c.analystId === "A2" && decision && decision.autoScaled
            ? `<span class="pill pill-amber">Auto-Spun Up</span> `
            : "";
        card.innerHTML = `
            <div class="analyst-card-header">
                <div>
                    <span class="analyst-avatar">${escapeHtml(c.analystId)}</span>
                    <strong>${escapeHtml(c.analystName)}</strong>
                </div>
                <div>${jumpInTag}<span class="pill pill-muted">${c.scenariosAuthored} scenario(s) &bull; ${timeText}</span></div>
            </div>
            <div class="feature-meta">${escapeHtml(c.specialty)}</div>
            <p class="analyst-scope"><strong>Assigned:</strong> ${escapeHtml(c.assignedScope)}</p>
            <ul class="analyst-scenarios">${scenariosHtml || "<li>Review findings only</li>"}</ul>
        `;
        panel.appendChild(card);
    }

    if (contributions.length === 1) {
        const standby = document.createElement("div");
        standby.className = "analyst-card analyst-standby";
        standby.innerHTML = `
            <div class="analyst-card-header">
                <div>
                    <span class="analyst-avatar" style="background: #475569;">A2</span>
                    <strong>Sam (Analyst 2)</strong>
                </div>
                <span class="pill pill-muted">Standby</span>
            </div>
            <div class="feature-meta">Full-Stack Test Analyst (Ready to jump in)</div>
            <p class="analyst-scope">Workload was manageable by Analyst 1. Tick <em>Simulate Workload Surge</em> or paste a larger multi-AC story to watch Sam auto-spin up in parallel.</p>
        `;
        panel.appendChild(standby);
    }
}

async function handleSaveFeature() {
    const capability = $("save-capability").value.trim();
    const filename = $("save-filename").value.trim();
    const content = $("gherkin-editor").value;

    try {
        const res = await fetchJson("/api/features/save", {
            method: "POST",
            body: JSON.stringify({ capability, filename, content })
        });
        showToast("Saved feature to " + res.path);
        await loadWorkspace();
        if (window.AegisTestDataGraph) {
            window.AegisTestDataGraph.refresh();
        }
    } catch (err) {
        showToast("Could not save feature: " + err.message, true);
    }
}

async function handleSaveSteps() {
    const fw = $("wb-target-framework") ? $("wb-target-framework").value : "java-screenplay";
    const className = $("save-step-class").value.trim();
    const content = $("steps-editor").value;

    if (fw !== "java-screenplay") {
        try {
            const res = await fetchJson("/api/polyglot/save", {
                method: "POST",
                body: JSON.stringify({ framework: fw, filename: className || "generated_journey", content })
            });
            showToast("Saved " + fw + " spec to " + res.path);
            await loadPolyglotStatus();
        } catch (err) {
            showToast("Could not save spec: " + err.message, true);
        }
        return;
    }

    try {
        const res = await fetchJson("/api/steps/save", {
            method: "POST",
            body: JSON.stringify({ className, content })
        });
        showToast("Saved step definitions to " + res.path);
        await loadWorkspace();
    } catch (err) {
        showToast("Could not save step definitions: " + err.message, true);
    }
}

async function handleStartRun(event) {
    if (event && typeof event.preventDefault === "function") {
        event.preventDefault();
    }
    const engine = $("run-engine-select") ? $("run-engine-select").value : "java-bdd";
    const specFile = $("run-poly-spec-select") ? $("run-poly-spec-select").value : "";
    try {
        const status = await fetchJson("/api/runs/start", {
            method: "POST",
            body: JSON.stringify({
                browser: $("run-browser").value,
                tags: $("run-tags").value.trim(),
                healingStrategy: $("run-healing").value,
                headless: $("run-headless").checked,
                includePending: $("run-include-pending").checked,
                strictFeatures: $("run-strict-features").checked,
                analystMode: $("run-analyst-mode").value,
                simulateSurge: $("run-simulate-surge").checked,
                autoCloneAfterSeconds: Number($("run-sla-seconds").value) || 12,
                maxAnalysts: Number($("run-max-analysts").value) || 3,
                viewport: $("run-viewport") ? $("run-viewport").value : "desktop",
                webhookUrl: $("run-webhook-url") ? $("run-webhook-url").value.trim() : "",
                engine,
                specFile,
                retryShippedFlakes: $("run-retry-shipped") ? $("run-retry-shipped").checked : true
            })
        });
        renderRunStatus(status);
        if (window.AegisTestDataGraph) {
            window.AegisTestDataGraph.refresh();
        }
        if (status.running) {
            startPollingRun();
        }
    } catch (err) {
        showToast(err.message, true);
    }
}

function syncUnifiedEngineSelector() {
    const engine = $("run-engine-select") ? $("run-engine-select").value : "java-bdd";
    const isJava = engine === "java-bdd";
    if ($("run-poly-spec-row")) {
        $("run-poly-spec-row").classList.toggle("hidden", isJava);
    }
    const readyPill = $("run-engine-ready-pill");
    if (isJava) {
        if (readyPill) {
            readyPill.textContent = "Java BDD Ready";
            readyPill.className = "pill pill-green";
        }
        return;
    }
    const engines = (polyglotStatusCache && polyglotStatusCache.engines) || [];
    const info = engines.find(e => e.id === engine);
    if (readyPill && info) {
        readyPill.textContent = info.runtimeReady
            ? `${info.label} Ready (${(info.specFiles || []).length} specs)`
            : `Install ${info.language} Runtime`;
        readyPill.className = "pill " + (info.runtimeReady ? "pill-green" : "pill-amber");
    }
    const specSel = $("run-poly-spec-select");
    if (specSel && info) {
        const prev = specSel.value;
        specSel.innerHTML = [`<option value="">Auto-Synthesize ALL Active .feature Scenarios (Autonomous Test Analyst)</option>`]
            .concat((info.specFiles || []).map(f =>
                `<option value="${escapeHtml(f)}" ${f === prev ? "selected" : ""}>Custom Spec: ${escapeHtml(f)}</option>`))
            .join("");
    }
}

async function handleCloneAnalystNow() {
    try {
        const status = await fetchJson("/api/runs/clone", { method: "POST" });
        renderRunStatus(status);
        showToast("Cloned a new full-stack Test Analyst into the live queue!");
    } catch (err) {
        showToast(err.message, true);
    }
}

async function handleStopRun() {
    try {
        const status = await fetchJson("/api/runs/stop", { method: "POST" });
        renderRunStatus(status);
    } catch (err) {
        showToast(err.message, true);
    }
}

let runPollFailures = 0;

async function maybeAutoPromoteVerifiedHealing(status) {
    if (!pendingAutoPromoteHealingAfterRun) {
        return;
    }
    const targetPath = pendingAutoPromoteFeaturePath || "";
    pendingAutoPromoteHealingAfterRun = false;
    pendingAutoPromoteFeaturePath = "";
    if (!status || status.exitCode !== 0) {
        return;
    }
    try {
        const res = await fetchJson("/api/stages/promote-passed", {
            method: "POST",
            body: JSON.stringify({ fromStage: "self_healing", path: targetPath })
        });
        if (res.promotedCount > 0) {
            selectedBpfStageKey = "self_healing";
            await loadWorkspace();
            const healStage = (cachedSprintStages || []).find(s => s.key === "self_healing");
            const extraPromo = healStage ? Number(healStage.promotableCount || 0) : 0;
            const extraNote = extraPromo > 0
                ? ` (${extraPromo} other fixed test(s) ready to promote in Stage 3!)`
                : "";
            showToast(`Auto-promoted ${res.promotedCount} verified fix to 4. Shipped Regression!${extraNote}`);
        } else if (res.message) {
            showToast(res.message);
        }
    } catch {
        // Non-blocking
    }
}

function startPollingRun() {
    if (runPollTimer) {
        return;
    }
    runPollFailures = 0;
    runPollTimer = setInterval(async () => {
        try {
            const status = await fetchJson("/api/runs/status");
            runPollFailures = 0;
            const finishedNow = wasRunning && !status.running;
            wasRunning = !!status.running;
            try {
                renderRunStatus(status);
            } catch (renderErr) {
                // Keep polling even if a sub-widget throws while rendering
            }
            if (!status.running) {
                clearInterval(runPollTimer);
                runPollTimer = null;
                if (finishedNow) {
                    lastRefreshedRunFinishedAt = status.finishedAt
                        || `${status.startedAt || ""}:${status.exitCode ?? ""}`;
                    await refreshAllReportingViews();
                    await maybeAutoPromoteVerifiedHealing(status);
                } else {
                    await maybeRefreshAfterRunComplete(status);
                }
            }
        } catch (err) {
            runPollFailures++;
            if (runPollFailures >= 20) {
                clearInterval(runPollTimer);
                runPollTimer = null;
            }
        }
    }, 900);
}

function renderRunStatus(status) {
    latestRunStatus = status;
    $("start-run-btn").disabled = status.running;
    $("stop-run-btn").disabled = !status.running;
    $("clone-analyst-btn").disabled = !status.canCloneNow;
    $("run-command-preview").textContent = status.command || "";

    const pill = $("run-status-pill");
    const bar = $("run-progress-bar");
    const pct = Math.max(0, Math.min(100, status.progressPercent || 0));
    bar.style.width = `${pct}%`;
    bar.className = "progress-fill";

    if (status.running) {
        pill.textContent = "Running...";
        pill.className = "pill pill-amber";
        bar.classList.add("running");
    } else if (status.exitCode === 0) {
        pill.textContent = "Passed (exit 0)";
        pill.className = "pill pill-green";
        bar.classList.add("success");
    } else if (status.exitCode !== null && status.exitCode !== undefined) {
        pill.textContent = `Failed (exit ${status.exitCode})`;
        pill.className = "pill pill-red";
        bar.classList.add("failed");
    } else {
        pill.textContent = "Idle";
        pill.className = "pill pill-muted";
    }

    $("run-phase-label").textContent = status.phase || "Idle — ready to execute";
    $("run-current-scenario").textContent = status.currentScenario
        ? `Current scenario: ${status.currentScenario}` : "";
    $("run-percent-label").textContent = `${pct}%`;
    $("run-elapsed-label").textContent = formatDuration(status.elapsedSeconds || 0);

    const expected = status.expectedScenarios || 0;
    const completed = status.completedScenarios || 0;
    $("counter-completed").textContent = `Scenarios: ${completed} / ${expected}`;
    $("counter-passed").textContent = `Passed: ${status.passedScenarios || 0}`;
    $("counter-failed").textContent = `Failed: ${status.failedScenarios || 0}`;
    $("counter-pending").textContent = `Pending / Skipped: ${status.pendingScenarios || 0}`;
    $("counter-queue").textContent = `Queue: ${status.queueRemaining || 0} / ${status.queueTotal || 0} batches`;
    $("counter-eta").textContent = status.running && status.estimatedRemainingSeconds > 0
        ? `Est. ETA: ~${status.estimatedRemainingSeconds}s`
        : "Est. ETA: --";
    $("counter-analysts").textContent = `Analysts: ${status.activeAnalysts || 0} / ${status.maxAnalysts || 3}`;

    updateLiveRunDock(status, pct);
    renderScalingBanner("runner-scaling-banner", status.scalingDecision);
    renderScalingTimeline(status.scalingTimeline || []);
    renderAnalystLanes(status.analystLanes || []);
    if (window.AegisNodeCanvas) {
        window.AegisNodeCanvas.updateRun(status);
    }

    if (workspaceData) {
        renderSprintStageBoard(workspaceData.sprintStages || [], status);
    }

    if (status.logs && status.logs.length) {
        const pre = $("run-console");
        pre.textContent = status.logs.join("\n");
        pre.scrollTop = pre.scrollHeight;
    }
}

async function handleGenerateTriage() {
    const btn = $("generate-triage-btn");
    btn.disabled = true;
    btn.textContent = "Generating QA Sign-Off...";
    try {
        const tagFilter = $("triage-tag-filter").value;
        const report = await fetchJson("/api/triage", {
            method: "POST",
            body: JSON.stringify({ tagFilter })
        });
        $("triage-card").classList.remove("hidden");
        $("triage-scope-badge").textContent = report.scopeLabel || "Full Suite";
        $("triage-engine-badge").textContent = report.engine;
        $("triage-engine-badge").className = report.engine.startsWith("Gemini")
            ? "pill pill-green" : "pill pill-amber";

        const verdictEl = $("triage-verdict-badge");
        verdictEl.textContent = report.verdict;
        verdictEl.className = report.verdict === "GO" ? "pill pill-green"
            : report.verdict === "NO-GO" ? "pill pill-red" : "pill pill-amber";

        $("triage-summary").textContent = report.executiveSummary;
        renderList("triage-findings", report.keyFindings);
        renderList("triage-defects", report.defectDrafts, "No failing scenarios—zero product bugs to log.");
        renderList("triage-unbuilt", report.unbuiltFeatures, "All executed scenarios are implemented.");
        renderList("triage-maintenance", report.locatorMaintenanceActions, "No stale locators detected.");
        renderList("triage-next-steps", report.nextSteps);
    } catch (err) {
        showToast("Triage failed: " + err.message, true);
    } finally {
        btn.disabled = false;
        btn.textContent = "Generate QA Triage & Release Sign-Off";
    }
}

function renderScalingTimeline(events) {
    const el = $("runner-scaling-timeline");
    if (!el) {
        return;
    }
    if (!events || !events.length) {
        el.classList.add("hidden");
        el.innerHTML = "";
        return;
    }
    el.classList.remove("hidden");
    el.innerHTML = events.map(evt => {
        const isClone = evt.toLowerCase().includes("clon");
        return `<div class="scaling-timeline-item ${isClone ? "clone-event" : ""}">`
            + `<span>${isClone ? "⚡" : "•"}</span><span>${escapeHtml(evt)}</span></div>`;
    }).join("");
}

function renderAnalystLanes(lanes) {
    const container = $("runner-analyst-lanes");
    if (!container) {
        return;
    }
    container.innerHTML = "";
    for (const lane of lanes) {
        const isStandby = lane.status === "Standby";
        const isSpunUp = lane.clonedAtRuntime || lane.status.includes("Cloned") || lane.status.includes("Auto-Spun Up");
        const badgeClass = lane.status === "Completed" ? "pill-green"
            : isSpunUp ? "pill-amber"
            : isStandby ? "pill-muted" : "pill-indigo";

        const card = document.createElement("div");
        card.className = `lane-card ${lane.analystId !== "A1" ? "lane-a2" : "lane-a1"}`
            + (isStandby ? " lane-standby" : "")
            + (isSpunUp && lane.status !== "Completed" ? " lane-spun-up" : "");
        card.innerHTML = `
            <div class="lane-header">
                <strong>${escapeHtml(lane.name)}</strong>
                <span class="pill ${badgeClass}">${escapeHtml(lane.status)}</span>
            </div>
            <div class="lane-meta">
                <span>Browser workers: <strong>${lane.browserThreads}</strong></span>
                <span>Completed: <strong>${lane.completedScenarios}</strong></span>
            </div>
            <div class="lane-task">${escapeHtml(lane.currentTask || "Ready")}</div>
        `;
        container.appendChild(card);
    }
}

async function handleRerunFailed() {
    try {
        const status = await fetchJson("/api/runs/rerun-failed", {
            method: "POST",
            body: JSON.stringify({
                browser: $("run-browser").value,
                tags: "",
                healingStrategy: $("run-healing").value,
                headless: $("run-headless").checked,
                includePending: false,
                strictFeatures: $("run-strict-features").checked,
                analystMode: $("run-analyst-mode").value,
                simulateSurge: $("run-simulate-surge").checked,
                autoCloneAfterSeconds: Number($("run-sla-seconds").value) || 12,
                maxAnalysts: Number($("run-max-analysts").value) || 3
            })
        });
        document.querySelector('.tab[data-tab="runner"]').click();
        wasRunning = !!status.running;
        renderRunStatus(status);
        startPollingRun();
        showToast("Re-running failed scenarios only!");
    } catch (err) {
        showToast(err.message, true);
    }
}

let activeFlakyFilter = "issues";

async function loadInsights() {
    try {
        const data = await fetchJson("/api/insights");
        latestInsightsData = data;
        renderFailureDebugger(data.failures || [], data.evidence || []);
        renderHistoryInsights(data.history || {});
        renderQualityGates(data.quality || {});
        if (window.AegisNodeCanvas) {
            window.AegisNodeCanvas.updateInsights(data);
        }
        renderReportingHub();
    } catch (err) {
        // Non-blocking
    }
}

async function toggleScenarioQuarantine(scenarioName, currentlyQuarantined) {
    let reason = "";
    if (!currentlyQuarantined) {
        reason = window.prompt(
            `Quarantine "${scenarioName}" for 7 days (auto-expires so flakes are never forgotten)?\n`
            + `Tip: Include a Ticket ID & @owner (e.g. "JIRA-712 @alex — Investigating flake") for closed-loop tracking:`,
            "Investigating intermittent failure"
        );
        if (reason === null) {
            return;
        }
    }
    try {
        const res = await fetchJson("/api/triage/quarantine", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                scenarioName,
                quarantined: !currentlyQuarantined,
                reason,
                expiryDays: 7
            })
        });
        renderFailureDebugger(res.failures || [], (latestInsightsData && latestInsightsData.evidence) || []);
        renderHistoryInsights(res.history || {});
        loadSprintCycleState();
        loadConductorBriefing();
        const tagMeta = [res.ticketId, res.owner].filter(Boolean).join(" · ");
        showToast(!currentlyQuarantined
            ? `Quarantined "${scenarioName}"${tagMeta ? ` [${tagMeta}]` : ""} (7-day time-box — auto-expires if unfixed).`
            : `Released "${scenarioName}" from quarantine.`);
    } catch (err) {
        showToast(err.message, true);
    }
}

async function handleRerunScenarios(scenarioNames, toastLabel) {
    try {
        const status = await fetchJson("/api/runs/rerun-scenarios", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({
                scenarioNames: Array.isArray(scenarioNames) ? scenarioNames : [],
                browser: $("run-browser") ? $("run-browser").value : "firefox",
                viewport: $("run-viewport") ? $("run-viewport").value : "desktop"
            })
        });
        switchTab("runner");
        wasRunning = !!status.running;
        renderRunStatus(status);
        startPollingRun();
        showToast(toastLabel || "Re-running targeted scenarios!");
    } catch (err) {
        showToast(err.message, true);
    }
}

function stabilityPillHtml(status, quarantined, expired, daysRemaining) {
    const parts = [];
    if (status === "FLAKY") {
        parts.push(`<span class="pill pill-amber">FLAKY</span>`);
    } else if (status === "CHRONIC_FAIL") {
        parts.push(`<span class="pill pill-red">CHRONIC FAIL</span>`);
    } else if (status === "RECOVERED") {
        parts.push(`<span class="pill pill-green">RECOVERED</span>`);
    } else if (status === "NEW_FAILURE") {
        parts.push(`<span class="pill pill-indigo">NEW FAILURE</span>`);
    }
    if (quarantined) {
        if (expired) {
            parts.push(`<span class="pill pill-red" title="7-day quarantine expired — now blocking releases as NO-GO">QUARANTINE EXPIRED</span>`);
        } else {
            const d = Number(daysRemaining || 7);
            parts.push(`<span class="pill pill-indigo" title="Time-boxed quarantine — shows CONDITIONAL GO and auto-expires in ${d}d">QUARANTINED &bull; ${d}d left</span>`);
        }
    }
    return parts.join(" ");
}

function isAutoHealableFailure(f) {
    const cat = String((f && f.rootCauseCategory) || "").toLowerCase();
    return cat.includes("locator") || cat.includes("ui drift");
}

async function dismissFailureItem(scenarioName) {
    try {
        const res = await fetchJson("/api/triage/dismiss", {
            method: "POST",
            headers: { "Content-Type": "application/json" },
            body: JSON.stringify({ scenarioName })
        });
        renderFailureDebugger(res.failures || [], res.evidence || []);
        if (res.remainingFailures === 0) {
            showToast("All active failures cleared!");
        } else {
            showToast(`Marked "${scenarioName}" resolved — ${res.remainingFailures} failure(s) remaining.`);
        }
        await loadWorkspace();
    } catch (err) {
        showToast(err.message, true);
    }
}

const conductorDiagCache = new Map();

function renderConductorDiagHtml(diag) {
    return `
        <div style="display:flex; justify-content:space-between; align-items:center; gap:8px; flex-wrap:wrap; margin-bottom:6px;">
            <strong>The Conductor Root-Cause Analysis</strong>
            <span class="pill pill-indigo">${escapeHtml(diag.category)} &bull; ${escapeHtml(diag.severity)}</span>
        </div>
        <div style="margin-bottom:5px;"><strong>Root Cause:</strong> ${escapeHtml(diag.rootCause)}</div>
        <div style="margin-bottom:5px;"><strong>Developer Fix:</strong> ${escapeHtml(diag.developerFix)}</div>
        <div><strong>Suggested Hardened Step:</strong> <code>${escapeHtml(diag.suggestedStep)}</code></div>
    `;
}

function renderFailureDebugger(failures, evidenceList) {
    const el = $("failure-debugger-container");
    const failCount = Array.isArray(failures) ? failures.length : 0;
    const failNavBadge = $("nav-badge-failures");
    if (failNavBadge) {
        failNavBadge.textContent = String(failCount);
        failNavBadge.classList.toggle("hidden", failCount === 0);
    }
    if ($("evidence-count-badge")) {
        const evCount = Array.isArray(evidenceList) ? evidenceList.length : 0;
        if (failCount === 0) {
            $("evidence-count-badge").textContent = "All clear (0 active failures)";
            $("evidence-count-badge").className = "pill pill-green";
        } else {
            $("evidence-count-badge").textContent = `${failCount} active failure${failCount === 1 ? "" : "s"} \u2022 ${evCount} evidence`;
            $("evidence-count-badge").className = "pill pill-red";
        }
    }
    if (!el) {
        return;
    }
    if (!failures.length) {
        el.innerHTML = `<div class="empty-state" style="border-color:rgba(16,185,129,0.4);"><strong>All clear — 0 active failures!</strong> Every failure has been fixed and verified (or dismissed). When a new failure occurs, its console errors, failed network calls, screenshot, and bug ticket appear here.</div>`;
        return;
    }
    el.innerHTML = "";
    const appDefects = failures.filter(f => !isAutoHealableFailure(f)).length;
    const locatorDrifts = failures.length - appDefects;
    if (appDefects > 0) {
        const banner = document.createElement("div");
        banner.className = "triage-scope-banner";
        banner.innerHTML = `
            <div><strong>Why didn&rsquo;t Self-Healing repair ${appDefects === 1 ? "this failure" : `these ${appDefects} failures`}?</strong></div>
            <div>Self-Healing only repairs drifted UI selectors${locatorDrifts > 0 ? ` (${locatorDrifts} locator drift detected below)` : ""}.
            <strong>${appDefects}</strong> failure${appDefects === 1 ? " is a" : "s are"} real application, API, auth, or JavaScript defect${appDefects === 1 ? "" : "s"} &mdash;
            Aegis intentionally keeps ${appDefects === 1 ? "it" : "them"} red and attaches console &amp; network evidence so engineers can fix the app instead of masking a real bug.</div>
        `;
        el.appendChild(banner);
    }
    failures.forEach((f, idx) => {
        const card = document.createElement("div");
        card.className = "failure-card" + (f.quarantined ? " quarantined" : "");
        const healable = isAutoHealableFailure(f);
        const healBadge = healable
            ? `<span class="pill pill-green">Auto-Healable (UI Locator)</span>`
            : `<span class="pill pill-muted">Not Auto-Healable &bull; App / Network Defect</span>`;
        const safeShot = safeAssetUrl(f.screenshotUrl);
        const thumb = safeShot
            ? `<a href="${escapeHtml(safeShot)}" target="_blank" rel="noopener noreferrer"><img class="failure-thumb" src="${escapeHtml(safeShot)}" alt="Failure screenshot"></a>`
            : "";
        const netList = Array.isArray(f.networkFailures) ? f.networkFailures : [];
        const conList = Array.isArray(f.consoleErrors) ? f.consoleErrors : [];
        const hasEvidence = netList.length > 0 || conList.length > 0 || Boolean(f.pageUrl) || Boolean(f.domSnippet);

        let evidenceHtml = "";
        if (hasEvidence) {
            const netTable = netList.length
                ? `<div class="evidence-section-title">Failed Network Requests (${netList.length})</div>
                   <table class="evidence-table"><thead><tr><th>Status</th><th>Method</th><th>URL</th><th>Time</th></tr></thead><tbody>`
                    + netList.slice(0, 10).map(n => {
                        const badgeCls = (n.status >= 500 || n.status === 0) ? "pill-red" : "pill-amber";
                        const stTxt = n.status > 0 ? String(n.status) : "ERR";
                        return `<tr><td><span class="pill ${badgeCls}">${escapeHtml(stTxt)}</span></td><td><code>${escapeHtml(n.method || "GET")}</code></td><td style="word-break:break-all;"><code>${escapeHtml(n.url || "")}</code></td><td>${Number(n.durationMs || 0)}ms</td></tr>`;
                    }).join("") + `</tbody></table>`
                : "";
            const conHtml = conList.length
                ? `<div class="evidence-section-title">Browser Console &amp; JS Errors (${conList.length})</div>
                   <ul class="evidence-console-list">`
                    + conList.slice(0, 10).map(c => `<li>[${escapeHtml(c.level || "ERROR")}] ${escapeHtml(c.message || "")}</li>`).join("")
                    + `</ul>`
                : "";
            const domHtml = f.domSnippet
                ? `<div class="evidence-section-title">Captured Page / Error Banner</div>
                   <pre class="code-editor" style="margin:4px 0; max-height:76px; overflow:auto;">${escapeHtml(f.domSnippet)}</pre>`
                : "";
            const autoOpen = (netList.length > 0 || conList.length > 0) ? " open" : "";
            evidenceHtml = `
                <details class="evidence-details"${autoOpen}>
                    <summary>
                        <span>&#128269; Failure Evidence Telemetry</span>
                        ${netList.length ? `<span class="pill pill-red">${netList.length} Network Failure${netList.length === 1 ? "" : "s"}</span>` : ""}
                        ${conList.length ? `<span class="pill pill-amber">${conList.length} Console Error${conList.length === 1 ? "" : "s"}</span>` : ""}
                        ${f.evidenceSummary ? `<span class="subtitle">${escapeHtml(f.evidenceSummary)}</span>` : ""}
                    </summary>
                    ${f.pageUrl ? `<div class="evidence-url-bar"><strong>Page URL:</strong> <code>${escapeHtml(f.pageUrl)}</code></div>` : ""}
                    ${netTable}
                    ${conHtml}
                    ${domHtml}
                </details>`;
        }

        card.innerHTML = `
            <div class="failure-card-grid">
                <div>
                    <div style="display:flex; gap:8px; align-items:center; flex-wrap:wrap; margin-bottom:6px;">
                        <strong>${escapeHtml(f.scenarioName)}</strong>
                        <span class="pill pill-red">${escapeHtml(f.rootCauseCategory)}</span>
                        ${healBadge}
                        <span class="pill pill-amber">Severity: ${escapeHtml(f.severity)}</span>
                        ${stabilityPillHtml(f.stabilityStatus, f.quarantined)}
                    </div>
                    <p class="subtitle">${escapeHtml(f.explanation)}</p>
                    <p style="font-size:12px; margin:6px 0;"><strong>Fix:</strong> ${escapeHtml(f.recommendedFix)}</p>
                    <pre class="code-editor" style="margin:6px 0; max-height:90px; overflow:auto;">${escapeHtml(f.errorMessage)}</pre>
                    ${evidenceHtml}
                    <div class="failure-actions">
                        <button type="button" class="btn btn-primary btn-sm ask-conductor-diag-btn" data-idx="${idx}">Ask Conductor Root-Cause</button>
                        <button type="button" class="chip copy-ticket-btn" data-idx="${idx}">Copy Jira / GitHub Bug Ticket</button>
                        <button type="button" class="chip rerun-one-failure-btn" data-name="${escapeHtml(f.scenarioName)}">Re-run Scenario</button>
                        <button type="button" class="chip quarantine-failure-btn" data-name="${escapeHtml(f.scenarioName)}" data-q="${f.quarantined ? "1" : "0"}">${f.quarantined ? "Release Quarantine" : "Quarantine Flake"}</button>
                        <button type="button" class="chip dismiss-failure-btn" data-name="${escapeHtml(f.scenarioName)}">Mark Resolved</button>
                    </div>
                    <div class="conductor-diag-box ${conductorDiagCache.has(f.scenarioName) ? "" : "hidden"}" id="conductor-diag-box-${idx}" style="margin-top:8px; padding:10px 12px; border-radius:8px; background:var(--surface-2); border:1px solid rgba(99,102,241,0.45); font-size:12.5px;">${conductorDiagCache.has(f.scenarioName) ? renderConductorDiagHtml(conductorDiagCache.get(f.scenarioName)) : ""}</div>
                </div>
                ${thumb}
            </div>
        `;
        el.appendChild(card);
    });
    el.querySelectorAll(".ask-conductor-diag-btn").forEach(btn => {
        btn.addEventListener("click", async () => {
            const idx = Number(btn.dataset.idx);
            const f = failures[idx];
            if (!f) { return; }
            btn.disabled = true;
            btn.textContent = "Analyzing...";
            try {
                const netStrings = (f.networkFailures || []).map(n => `${n.status || "ERR"} ${n.method || "GET"} ${n.url || ""}`);
                const conStrings = (f.consoleErrors || []).map(c => c.message || "");
                const diag = await fetchJson("/api/conductor/diagnose", {
                    method: "POST",
                    body: JSON.stringify({
                        scenarioName: f.scenarioName,
                        errorMessage: f.errorMessage || "",
                        networkFailures: netStrings,
                        consoleErrors: conStrings
                    })
                });
                conductorDiagCache.set(f.scenarioName, diag);
                const liveBox = $("conductor-diag-box-" + idx);
                if (liveBox) {
                    liveBox.classList.remove("hidden");
                    liveBox.innerHTML = renderConductorDiagHtml(diag);
                }
            } catch (err) {
                showToast("Conductor diagnosis failed: " + err.message, true);
            } finally {
                btn.disabled = false;
                btn.textContent = "Ask Conductor Root-Cause";
            }
        });
    });
    el.querySelectorAll(".copy-ticket-btn").forEach(btn => {
        btn.addEventListener("click", async () => {
            const ticket = failures[Number(btn.dataset.idx)].jiraMarkdownTicket;
            await navigator.clipboard.writeText(ticket);
            showToast("Copied Bug Ticket (with Console & Network evidence) to clipboard!");
        });
    });
    el.querySelectorAll(".rerun-one-failure-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            handleRerunScenarios([btn.dataset.name], `Re-running "${btn.dataset.name}"...`);
        });
    });
    el.querySelectorAll(".quarantine-failure-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            toggleScenarioQuarantine(btn.dataset.name, btn.dataset.q === "1");
        });
    });
    el.querySelectorAll(".dismiss-failure-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            dismissFailureItem(btn.dataset.name);
        });
    });
}

function renderHistoryInsights(history) {
    const runs = history.runs || [];
    if ($("nav-badge-runs")) {
        $("nav-badge-runs").textContent = runs.length;
    }
    const benchmark = history.speedBenchmark;
    if ($("speed-benchmark-summary")) {
        $("speed-benchmark-summary").textContent = benchmark ? benchmark.summary : "No runs recorded yet.";
    }

    const score = typeof history.suiteStabilityScore === "number" ? history.suiteStabilityScore : 100;
    const stabPill = $("suite-stability-pill");
    if (stabPill) {
        stabPill.textContent = `Stability: ${score}%`;
        stabPill.className = "pill " + (score >= 90 ? "pill-green" : score >= 70 ? "pill-amber" : "pill-red");
    }

    const chart = $("history-chart");
    const tableEl = $("history-table-container");
    if (chart && tableEl) {
        if (!runs.length) {
            chart.innerHTML = `<span class="status-text">Run a test suite to populate pass-rate &amp; speed trends.</span>`;
            tableEl.innerHTML = "";
        } else {
            const recent = runs.slice(-12);
            const maxDur = Math.max(1, ...recent.map(r => r.durationSeconds || 1));
            chart.innerHTML = recent.map(r => {
                const h = Math.max(12, Math.round(((r.durationSeconds || 1) / maxDur) * 75));
                const cls = r.failed > 0 ? "history-bar has-fail" : "history-bar";
                return `<div class="history-bar-col" title="${r.passed}/${r.totalScenarios} passed | ${r.durationSeconds}s | ${r.analystsUsed} analyst(s)">
                    <span class="history-bar-label">${r.durationSeconds}s</span>
                    <div class="${cls}" style="height:${h}px;"></div>
                    <span class="history-bar-label">${r.analystsUsed}A</span>
                </div>`;
            }).join("");

            const rows = recent.slice().reverse().slice(0, 6).map(r => `
                <tr>
                    <td>${escapeHtml((r.timestamp || "").replace("T", " ").slice(0, 19))}</td>
                    <td>${r.passed} / ${r.totalScenarios}</td>
                    <td>${r.durationSeconds}s</td>
                    <td>${r.analystsUsed} (${r.clonesSpawned} clone)</td>
                    <td>${r.healingCount}</td>
                </tr>
            `).join("");
            tableEl.innerHTML = `<table class="data-table"><thead><tr><th>Time (UTC)</th><th>Pass</th><th>Duration</th><th>Analysts</th><th>Heals</th></tr></thead><tbody>${rows}</tbody></table>`;
        }
    }

    const flakyEl = $("flaky-radar-container");
    if (flakyEl) {
        const stability = Array.isArray(history.scenarioStability) ? history.scenarioStability : [];
        const flakyCount = Number(history.flakyCount || 0);
        const chronicCount = Number(history.chronicFailureCount || 0);
        const quarCount = Number(history.quarantinedCount || 0);

        if (!stability.length) {
            flakyEl.innerHTML = `<div class="empty-state">No run history recorded yet — run a suite to unlock flip-rate stability scoring, 8-run sparklines, and quarantine triage.</div>`;
            return;
        }

        const filtered = stability.filter(s => {
            if (activeFlakyFilter === "flaky") {
                return s.classification === "FLAKY" || s.classification === "RECOVERED";
            }
            if (activeFlakyFilter === "chronic") {
                return s.classification === "CHRONIC_FAIL" || s.classification === "NEW_FAILURE";
            }
            if (activeFlakyFilter === "quarantined") {
                return Boolean(s.quarantined);
            }
            if (activeFlakyFilter === "all") {
                return true;
            }
            return s.classification !== "STABLE" || Boolean(s.quarantined);
        });

        const expQuarCount = Number(history.expiredQuarantineCount || 0);
        const summaryHtml = `
            <div class="flaky-summary-strip">
                <span class="flaky-stat-chip"><strong>${stability.length}</strong> tracked</span>
                <span class="flaky-stat-chip"><span class="pill pill-amber">${flakyCount}</span> flaky</span>
                <span class="flaky-stat-chip"><span class="pill pill-red">${chronicCount}</span> chronic fail</span>
                <span class="flaky-stat-chip"><span class="pill pill-indigo">${quarCount}</span> quarantined (7d)</span>
                ${expQuarCount > 0 ? `<span class="flaky-stat-chip"><span class="pill pill-red">${expQuarCount}</span> expired (blocking)</span>` : ""}
            </div>
            <div class="flaky-filter-bar">
                <button type="button" class="flaky-filter-btn ${activeFlakyFilter === "issues" ? "active" : ""}" data-filter="issues">Active Issues</button>
                <button type="button" class="flaky-filter-btn ${activeFlakyFilter === "flaky" ? "active" : ""}" data-filter="flaky">Flaky (${flakyCount})</button>
                <button type="button" class="flaky-filter-btn ${activeFlakyFilter === "chronic" ? "active" : ""}" data-filter="chronic">Failing (${chronicCount})</button>
                <button type="button" class="flaky-filter-btn ${activeFlakyFilter === "quarantined" ? "active" : ""}" data-filter="quarantined">Quarantined (${quarCount})</button>
                <button type="button" class="flaky-filter-btn ${activeFlakyFilter === "all" ? "active" : ""}" data-filter="all">All (${stability.length})</button>
            </div>
        `;

        let listHtml = "";
        if (!filtered.length) {
            listHtml = `<div class="empty-state">No scenarios in this filter — rock-solid stability! Switch to <strong>All (${stability.length})</strong> to inspect every tracked scenario's sparkline.</div>`;
        } else {
            listHtml = filtered.slice(0, 20).map(s => {
                const rowCls = s.quarantined ? "is-quarantined"
                    : (s.classification === "FLAKY" ? "is-flaky"
                        : (s.classification === "CHRONIC_FAIL" || s.classification === "NEW_FAILURE" ? "is-chronic" : ""));
                const dots = (s.recentTrend || []).map(st => {
                    const ok = st === "SUCCESS";
                    return `<span class="trend-dot ${ok ? "pass" : "fail"}" title="${ok ? "Pass" : "Fail"}"></span>`;
                }).join("");
                const qNote = s.quarantined && s.quarantineReason
                    ? `<div class="feature-meta" style="margin-top:3px;">Quarantine note: ${escapeHtml(s.quarantineReason)}</div>` : "";
                return `
                    <div class="flaky-row ${rowCls}">
                        <div class="flaky-row-main">
                            <div style="display:flex; align-items:center; gap:6px; flex-wrap:wrap;">
                                <strong>${escapeHtml(s.scenarioName)}</strong>
                                ${stabilityPillHtml(s.classification, s.quarantined, s.quarantineExpired, s.quarantineDaysRemaining)}
                            </div>
                            <div class="flaky-row-meta">
                                <span class="trend-dots" title="Recent runs (oldest → newest)">${dots || "—"}</span>
                                <span>${s.passRatePercent}% pass (${s.passes}P / ${s.failures}F)</span>
                                ${s.flipCount > 0 ? `<span>${s.flipCount} flip${s.flipCount === 1 ? "" : "s"} &bull; flake score ${s.flakinessScore}/100</span>` : ""}
                            </div>
                            ${qNote}
                        </div>
                        <div class="flaky-row-actions">
                            <button type="button" class="chip flaky-rerun-one-btn" data-name="${escapeHtml(s.scenarioName)}">Re-run</button>
                            <button type="button" class="chip flaky-quarantine-btn" data-name="${escapeHtml(s.scenarioName)}" data-q="${s.quarantined ? "1" : "0"}">${s.quarantined ? "Release" : "Quarantine"}</button>
                        </div>
                    </div>
                `;
            }).join("");
        }

        flakyEl.innerHTML = summaryHtml + listHtml;
        flakyEl.querySelectorAll(".flaky-filter-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                activeFlakyFilter = btn.dataset.filter;
                renderHistoryInsights(history);
            });
        });
        flakyEl.querySelectorAll(".flaky-quarantine-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                toggleScenarioQuarantine(btn.dataset.name, btn.dataset.q === "1");
            });
        });
        flakyEl.querySelectorAll(".flaky-rerun-one-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                handleRerunScenarios([btn.dataset.name], `Re-running "${btn.dataset.name}"...`);
            });
        });
    }
}

function renderQualityGates(quality) {
    const a11yEl = $("a11y-reports-container");
    const visEl = $("visual-reports-container");
    if (a11yEl) {
        const list = quality.accessibilityReports || [];
        if (!list.length) {
            a11yEl.innerHTML = `<p class="subtitle">Not run yet. Click <strong>Run @quality Gates Now</strong> to run live WCAG 2.1 DOM audits.</p>`;
        } else {
            a11yEl.innerHTML = list.map(p => `
                <div class="visual-card">
                    <div style="display:flex; justify-content:space-between; align-items:center;">
                        <strong>${escapeHtml(p.pageName)}</strong>
                        <span class="pill ${p.criticalCount === 0 ? "pill-green" : "pill-red"}">
                            ${p.criticalCount} critical / ${p.warningCount} warning(s)
                        </span>
                    </div>
                    <div class="feature-meta">${escapeHtml(p.pageUrl)}</div>
                    ${(p.violations || []).length
                        ? `<ul>${p.violations.map(v => `<li>[${escapeHtml(v.severity)}] ${escapeHtml(v.message)} (${v.count})</li>`).join("")}</ul>`
                        : `<div class="subtitle">Zero WCAG issues detected.</div>`}
                </div>
            `).join("");
        }
    }
    if (visEl) {
        const list = quality.visualReports || [];
        if (!list.length) {
            visEl.innerHTML = `<p class="subtitle">Not run yet. First run establishes visual baselines; subsequent runs compute pixel diff %.</p>`;
        } else {
            visEl.innerHTML = list.map(v => `
                <div class="visual-card">
                    <div style="display:flex; justify-content:space-between; align-items:center; gap:8px;">
                        <strong>${escapeHtml(v.pageKey)}</strong>
                        <span class="pill ${v.status === "VISUAL_DRIFT" ? "pill-red" : "pill-green"}">
                            ${escapeHtml(v.status)} (${v.diffPercent}%)
                        </span>
                    </div>
                    <div class="subtitle">${escapeHtml(v.message)}</div>
                    ${v.diffImageUrl ? `<img class="visual-diff-img" src="${escapeHtml(v.diffImageUrl)}?t=${Date.now()}" alt="Visual diff">` : ""}
                    <div style="margin-top:8px;">
                        <button type="button" class="chip accept-baseline-btn" data-key="${escapeHtml(v.pageKey)}">Accept Latest as New Baseline</button>
                    </div>
                </div>
            `).join("");
            visEl.querySelectorAll(".accept-baseline-btn").forEach(btn => {
                btn.addEventListener("click", async () => {
                    try {
                        const res = await fetchJson("/api/quality/accept-baseline", {
                            method: "POST",
                            body: JSON.stringify({ pageKey: btn.dataset.key })
                        });
                        showToast(res.message);
                    } catch (err) {
                        showToast(err.message, true);
                    }
                });
            });
        }
    }
}

async function handleRunQualityGates() {
    $("run-tags").value = "@quality";
    document.querySelector('.tab[data-tab="runner"]').click();
    $("run-form").dispatchEvent(new Event("submit", { cancelable: true }));
}

async function handleAnalyzeBacklog() {
    const text = $("backlog-input").value.trim();
    if (!text) {
        showToast("Paste backlog stories separated by '---' or click Load Sample.", true);
        return;
    }
    const btn = $("analyze-backlog-btn");
    btn.disabled = true;
    $("backlog-status").textContent = "Alex & Sam are analyzing backlog stories in parallel...";
    try {
        const res = await fetchJson("/api/backlog/import", {
            method: "POST",
            body: JSON.stringify({
                backlogText: text,
                capability: $("backlog-capability").value.trim(),
                stage: $("backlog-stage").value
            })
        });
        latestBacklogItems = res.items || [];
        $("backlog-status").textContent = res.summary;
        $("save-all-backlog-btn").classList.toggle("hidden", !latestBacklogItems.length);

        const rows = latestBacklogItems.map(item => `
            <tr>
                <td><span class="pill pill-indigo">${escapeHtml(item.storyId)}</span></td>
                <td>${escapeHtml(item.assignedAnalyst)}</td>
                <td>${escapeHtml(item.title)}</td>
                <td><code>${escapeHtml(item.capability)}/${escapeHtml(item.filename)}</code></td>
                <td>${item.scenariosGenerated}</td>
                <td>${item.coverageGaps} gaps / ${item.riskAreas} risks</td>
            </tr>
        `).join("");
        $("backlog-results-container").innerHTML = `
            <table>
                <thead><tr><th>Story</th><th>Analyst</th><th>Summary</th><th>Target Feature</th><th>Scenarios</th><th>Findings</th></tr></thead>
                <tbody>${rows}</tbody>
            </table>
        `;
    } catch (err) {
        $("backlog-status").textContent = "";
        showToast("Backlog import failed: " + err.message, true);
    } finally {
        btn.disabled = false;
    }
}

async function handleSaveAllBacklog() {
    if (!latestBacklogItems.length) {
        return;
    }
    let savedCount = 0;
    for (const item of latestBacklogItems) {
        await fetchJson("/api/features/save", {
            method: "POST",
            body: JSON.stringify({
                capability: item.capability,
                filename: item.filename,
                content: item.featureContent
            })
        });
        savedCount++;
    }
    showToast(`Saved ${savedCount} feature file(s) from sprint backlog!`);
    await loadWorkspace();
}

async function handleCopyExport(format) {
    try {
        const res = await fetchJson("/api/export/summary");
        const text = format === "slack" ? res.slackText : res.markdownReport;
        await navigator.clipboard.writeText(text);
        showToast(format === "slack"
            ? "Copied Slack / Teams Release Update to clipboard!"
            : "Copied Markdown QA Sign-Off Report to clipboard!");
    } catch (err) {
        showToast("Export failed: " + err.message, true);
    }
}

function updateLiveRunDock(status, pct) {
    const dock = $("live-run-dock");
    const runDot = $("nav-dot-running");
    const analystBadge = $("nav-badge-analysts");
    if (runDot) {
        runDot.classList.toggle("hidden", !status.running);
    }
    if (analystBadge) {
        analystBadge.textContent = `${Math.max(1, status.activeAnalysts || 1)}A`;
    }
    if (!dock) {
        return;
    }
    const shouldShow = status.running || (status.exitCode !== null && status.exitCode !== undefined);
    if (!shouldShow) {
        dock.classList.add("hidden");
        return;
    }
    dock.classList.remove("hidden");
    $("dock-dot").classList.toggle("hidden", !status.running);
    $("dock-phase").textContent = status.phase || "Running...";
    $("dock-scenario").textContent = status.currentScenario || "";
    const bar = $("dock-progress-bar");
    bar.style.width = `${pct}%`;
    bar.className = "progress-fill " + (status.running ? "running" : (status.exitCode === 0 ? "success" : "failed"));
    $("dock-percent").textContent = `${pct}%`;
    $("dock-counts").textContent = `${status.passedScenarios || 0} / ${status.expectedScenarios || 0} passed`;
    $("dock-counts").className = status.failedScenarios > 0 ? "pill pill-red" : "pill pill-green";
    $("dock-analysts").textContent = `${Math.max(1, status.activeAnalysts || 1)} Analyst${status.activeAnalysts > 1 ? "s" : ""}`;
    $("dock-eta").textContent = status.running && status.estimatedRemainingSeconds > 0
        ? `ETA ~${status.estimatedRemainingSeconds}s`
        : (status.running ? "Finishing..." : formatDuration(status.elapsedSeconds || 0));
    $("dock-clone-btn").disabled = !status.canCloneNow;
    $("dock-stop-btn").classList.toggle("hidden", !status.running);
    $("dock-dismiss-btn").classList.toggle("hidden", status.running);
}

function highlightGherkin(text) {
    return escapeHtml(text || "").split("\n").map(line => {
        if (/^\s*#/.test(line)) {
            return `<span class="syn-cmt">${line}</span>`;
        }
        if (/^\s*@/.test(line)) {
            return line.replace(/(@[\w:-]+)/g, `<span class="syn-tag">$1</span>`);
        }
        let out = line.replace(
            /^(\s*)(Feature:|Background:|Scenario Outline:|Scenario:|Examples:|Given|When|Then|And|But)/,
            `$1<span class="syn-kw">$2</span>`
        );
        out = out.replace(/(&quot;[^&]*?&quot;)/g, `<span class="syn-str">$1</span>`);
        return out;
    }).join("\n");
}

function highlightJava(text) {
    const tokenRe = /(&quot;(?:\\.|[^&]|&(?!quot;))*?&quot;)|(@[A-Za-z]+)|\b(package|import|public|private|static|final|class|void|return|new|boolean|int|long|double|String|if|else)\b/g;
    return escapeHtml(text || "").split("\n").map(line => {
        if (/^\s*\/\//.test(line)) {
            return `<span class="syn-cmt">${line}</span>`;
        }
        return line.replace(tokenRe, (match, str, tag, kw) => {
            if (str) { return `<span class="syn-str">${str}</span>`; }
            if (tag) { return `<span class="syn-tag">${tag}</span>`; }
            if (kw) { return `<span class="syn-kw">${kw}</span>`; }
            return match;
        });
    }).join("\n");
}

function initThemeAndSidebar() {
    const savedTheme = localStorage.getItem("studio-theme") || "dark";
    applyTheme(savedTheme);

    const themeBtn = $("theme-toggle-btn");
    if (themeBtn) {
        themeBtn.addEventListener("click", () => {
            const current = document.documentElement.getAttribute("data-theme") || "dark";
            applyTheme(current === "dark" ? "light" : "dark");
        });
    }

    const collapseBtn = $("sidebar-collapse-btn");
    const sidebar = $("studio-sidebar");
    const resizer = $("sidebar-resizer");

    const applySidebarWidth = (px) => {
        if (!sidebar) { return; }
        const clamped = Math.max(200, Math.min(380, Math.round(px)));
        sidebar.style.width = clamped + "px";
        sidebar.style.flexBasis = clamped + "px";
        localStorage.setItem("studio-sidebar-width", String(clamped));
    };

    const savedWidth = Number(localStorage.getItem("studio-sidebar-width") || "0");
    if (sidebar && savedWidth >= 200 && savedWidth <= 380) {
        applySidebarWidth(savedWidth);
    }

    if (collapseBtn && sidebar) {
        collapseBtn.addEventListener("click", () => {
            const collapsed = sidebar.classList.toggle("collapsed");
            collapseBtn.innerHTML = collapsed ? "&#187;" : "&#171;";
            if (window.AegisNodeCanvas) {
                setTimeout(() => window.AegisNodeCanvas.redraw(), 220);
            }
        });
    }

    if (resizer && sidebar) {
        resizer.addEventListener("mousedown", e => {
            e.preventDefault();
            resizer.classList.add("dragging");
            document.body.classList.add("resizing-sidebar");
            const onMove = ev => {
                if (ev.clientX < 115) {
                    if (!sidebar.classList.contains("collapsed")) {
                        sidebar.classList.add("collapsed");
                        if (collapseBtn) { collapseBtn.innerHTML = "&#187;"; }
                    }
                    return;
                }
                if (sidebar.classList.contains("collapsed")) {
                    sidebar.classList.remove("collapsed");
                    if (collapseBtn) { collapseBtn.innerHTML = "&#171;"; }
                }
                applySidebarWidth(ev.clientX);
            };
            const onUp = () => {
                resizer.classList.remove("dragging");
                document.body.classList.remove("resizing-sidebar");
                window.removeEventListener("mousemove", onMove);
                window.removeEventListener("mouseup", onUp);
                if (window.AegisNodeCanvas) {
                    setTimeout(() => window.AegisNodeCanvas.redraw(), 80);
                }
            };
            window.addEventListener("mousemove", onMove);
            window.addEventListener("mouseup", onUp);
        });
        resizer.addEventListener("dblclick", () => {
            sidebar.classList.remove("collapsed");
            if (collapseBtn) { collapseBtn.innerHTML = "&#171;"; }
            applySidebarWidth(248);
        });
    }

    document.querySelectorAll(".segmented[data-sync-select]").forEach(group => {
        const selectId = group.dataset.syncSelect;
        const selectEl = $(selectId);
        if (!selectEl) {
            return;
        }
        group.querySelectorAll(".seg-btn").forEach(btn => {
            btn.addEventListener("click", () => {
                group.querySelectorAll(".seg-btn").forEach(b => b.classList.remove("active"));
                btn.classList.add("active");
                selectEl.value = btn.dataset.val;
                selectEl.dispatchEvent(new Event("change"));
            });
        });
    });
}

function applyTheme(theme) {
    document.documentElement.setAttribute("data-theme", theme);
    localStorage.setItem("studio-theme", theme);
    const lbl = $("theme-toggle-label");
    const icon = $("theme-toggle-icon");
    if (lbl) {
        lbl.textContent = theme === "dark" ? "Light" : "Dark";
    }
    if (icon) {
        icon.innerHTML = theme === "dark" ? "&#9788;" : "&#9790;";
    }
}

function initCommandPalette() {
    const backdrop = $("cmd-palette-backdrop");
    const input = $("cmd-palette-input");
    const listEl = $("cmd-palette-list");
    if (!backdrop || !input || !listEl) {
        return;
    }

    const commands = [
        { label: "Autopilot: URL + ACs -> Generate, Save & Run", sub: "Autopilot", run: () => {
            switchTab("workbench");
            handleAutopilotRun();
        } },
        { label: "Import Stories from Excel (.xlsx) or CSV", sub: "Import", run: () => {
            switchTab("workbench");
            openStoryImportDrawer("excel");
        } },
        { label: "Open App Test Mode (Full 5-Engine E2E Suite)", sub: "E2E", run: () => openTestModeModal() },
        { label: "Open Aegis Test Code Editor", sub: "Editor", run: () => launchOrOpenEditorAddon() },
        { label: "About Aegis QA Studio (Version, Runtime & Diagnostics)", sub: "About", run: () => openAboutModal("info") },
        { label: "View Aegis Product Roadmap & Releases", sub: "Roadmap", run: () => openAboutModal("roadmap") },
        { label: "Connect & Fetch Jira Tickets", sub: "Jira", run: () => {
            switchTab("workbench");
            openStoryImportDrawer("jira");
        } },
        { label: "Go to Requirements & Test Design Studio", sub: "Tab 1", run: () => switchTab("workbench") },
        { label: "Go to Coverage Explorer", sub: "Tab 2", run: () => switchTab("coverage") },
        { label: "Go to Execution Studio (Runner & Hybrid View)", sub: "Execute", run: () => { switchTab("runner"); setExecutionLayout("hybrid"); } },
        { label: "Go to Polyglot Engine Runner (Playwright TS / Cypress / Pytest / Karate)", sub: "Runner", run: () => {
            switchTab("runner");
            switchRunnerView("polyglot");
        } },
        { label: "Go to Execution Studio (Full Live Node Canvas)", sub: "Canvas", run: () => switchTab("canvas") },
        { label: "Go to Test Data Graph (Upstream & Downstream Lineage)", sub: "Data", run: () => switchTab("testdata") },
        { label: "Generate Fresh Synthetic Test Data Graph", sub: "Data", run: () => {
            switchTab("testdata");
            if (window.AegisTestDataGraph) { window.AegisTestDataGraph.generate(); }
        } },
        { label: "Go to Failure Triage & Self-Healing", sub: "Tab 5", run: () => switchTab("triage") },
        { label: "Go to Insights, Quality Gates & Backlog", sub: "Tab 6", run: () => switchTab("insights") },
        { label: "Go to Performance & Load Monitor", sub: "Observe", run: () => switchTab("performance") },
        { label: "Go to Reporting Hub (Dashboard, RTM & Reports)", sub: "Observe", run: () => switchTab("reporting") },
        { label: "Open Single-Page Executive Summary in Hub", sub: "Report", run: () => {
            switchTab("reporting");
            switchReportingView("exec-summary");
        } },
        { label: "Run HTTP Performance Load Probe", sub: "Perf", run: () => {
            switchTab("performance");
            if (window.AegisPerfDashboard) { window.AegisPerfDashboard.runProbe(); }
        } },
        { label: "Run Full Acceptance Suite", sub: "Runner", run: () => triggerTagRun("") },
        { label: "Run @smoke Scenarios", sub: "Runner", run: () => triggerTagRun("@smoke") },
        { label: "Run Self-Healing Suite", sub: "Runner", run: () => triggerTagRun("(@self_healing or @self-healing or @stage:Self_Healing_Demo) and not @stage:Shipped_Regression") },
        { label: "Run @quality (WCAG + Visual) Gates", sub: "Quality", run: () => triggerTagRun("@quality") },
        { label: "Re-run Failed Scenarios Only", sub: "Runner", run: () => handleRerunFailed() },
        { label: "+ Clone Test Analyst Now (Mid-Run)", sub: "Autoscale", run: () => handleCloneAnalystNow() },
        { label: "Expand Live Node Canvas Full View", sub: "Canvas", run: () => {
            switchTab("canvas");
            const btn = $("canvas-expand-btn");
            if (btn) { btn.click(); }
        } },
        { label: "Reset Workspace (Flush Features / Clean-Slate / Restore)", sub: "Reset", run: () => openResetWorkspaceModal() },
        { label: "Toggle Dark / Light Theme", sub: "Appearance", run: () => {
            const cur = document.documentElement.getAttribute("data-theme") || "dark";
            applyTheme(cur === "dark" ? "light" : "dark");
        } },
        { label: "Open Universal Report Importer (JUnit XML / Playwright / Cucumber)", sub: "Reports", run: () => {
            switchTab("reporting");
            switchReportingView("importer");
        } },
        { label: "Open CI/CD, PR Gates & Multi-Cloud Blueprints (GitHub, AWS, GCP, Azure)", sub: "Comms", run: () => switchTab("cicd") },
        { label: "Open Executive Go / No-Go Release Wallboard (TV Mode)", sub: "Wallboard", run: () => openWallboard() },
        { label: "Open Requirements Traceability Matrix (RTM) & Audit Export", sub: "RTM", run: () => {
            switchTab("reporting");
            switchReportingView("rtm");
        } },
        { label: "Run Test Quality & Mutation Readiness Audit", sub: "Quality", run: () => {
            switchTab("labs");
            switchLabsView("quality");
        } },
        { label: "Open API Contract Drift Tester", sub: "Contracts", run: () => {
            switchTab("labs");
            switchLabsView("contract");
        } },
        { label: "Open Exploratory Testing Charter Notebook", sub: "Exploratory", run: () => {
            switchTab("labs");
            switchLabsView("exploratory");
        } },
        { label: "Go to Dashboard Home (Self-Test, Presets, Reset & Playground)", sub: "Home", run: () => showStartupSelfTestDashboard() },
        { label: "Open QA Training Playground (Practice App, Bug Drills & Missions)", sub: "Training", run: () => switchTab("playground") },
        { label: "Go to Security & Quality Tools (Recorder, Chaos Proxy, OWASP)", sub: "Observe", run: () => switchTab("labs") },
        { label: "Start Guided Stakeholder Demo Tour (11 Stops)", sub: "Demo", run: () => {
            if (window.AegisDemoTour) { window.AegisDemoTour.start(); }
        } },
        { label: "Run OWASP Security Audit Scan", sub: "Security", run: () => {
            switchTab("labs");
            switchLabsView("security");
            runSecurityAuditScan();
        } },
        { label: "Run Aegis Studio Self-Test Analyst (Full Health Audit)", sub: "Self-Test", run: () => openSelfTestModal(true) },
        { label: "Ask AI QA Copilot (Open Chat Drawer)", sub: "AI", run: () => toggleCopilotDrawer(true) },
        { label: "Copy GitHub PR Quality Gate Summary", sub: "Comms", run: () => handleCopyPrSummary() },
        { label: "Open Comms — Webhooks & Alerts (Slack / Teams / Discord)", sub: "Comms", run: () => switchTab("comms") },
        { label: "Copy Slack / Teams Release Summary", sub: "Export", run: () => handleCopyExport("slack") },
        { label: "Copy Markdown QA Sign-Off Report", sub: "Export", run: () => handleCopyExport("markdown") },
        { label: "Open Full Interactive Test Report", sub: "Report", run: () => window.open("/reports/index.html?t=" + Date.now(), "_blank") }
    ];

    let activeIdx = 0;
    let filtered = commands;

    function renderCmdList() {
        const q = input.value.trim().toLowerCase();
        filtered = commands.filter(c => !q || c.label.toLowerCase().includes(q) || c.sub.toLowerCase().includes(q));
        activeIdx = Math.min(activeIdx, Math.max(0, filtered.length - 1));
        listEl.innerHTML = filtered.map((c, idx) => `
            <div class="cmd-item ${idx === activeIdx ? "selected" : ""}" data-cmd-idx="${idx}">
                <span>${escapeHtml(c.label)}</span>
                <span class="cmd-item-sub">${escapeHtml(c.sub)}</span>
            </div>
        `).join("") || `<div class="empty-state" style="padding:12px;">No matching commands</div>`;
        listEl.querySelectorAll(".cmd-item").forEach(row => {
            row.addEventListener("click", () => {
                const cmd = filtered[Number(row.dataset.cmdIdx)];
                closePalette();
                if (cmd) { cmd.run(); }
            });
        });
    }

    function openPalette() {
        backdrop.classList.remove("hidden");
        input.value = "";
        activeIdx = 0;
        renderCmdList();
        input.focus();
    }

    function closePalette() {
        backdrop.classList.add("hidden");
    }

    input.addEventListener("input", () => { activeIdx = 0; renderCmdList(); });
    input.addEventListener("keydown", e => {
        if (e.key === "ArrowDown") {
            e.preventDefault();
            activeIdx = Math.min(filtered.length - 1, activeIdx + 1);
            renderCmdList();
        } else if (e.key === "ArrowUp") {
            e.preventDefault();
            activeIdx = Math.max(0, activeIdx - 1);
            renderCmdList();
        } else if (e.key === "Enter" && filtered[activeIdx]) {
            e.preventDefault();
            const cmd = filtered[activeIdx];
            closePalette();
            cmd.run();
        } else if (e.key === "Escape") {
            closePalette();
        }
    });

    backdrop.addEventListener("click", e => {
        if (e.target === backdrop) { closePalette(); }
    });
    window.addEventListener("keydown", e => {
        if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
            e.preventDefault();
            if (backdrop.classList.contains("hidden")) { openPalette(); } else { closePalette(); }
        }
    });

    const triggers = [$("cmd-palette-trigger"), $("header-cmd-btn")];
    triggers.forEach(t => { if (t) { t.addEventListener("click", openPalette); } });
}

let activeExecLayout = "hybrid";

function setExecutionLayout(mode, persist = true) {
    const valid = ["runner", "hybrid", "canvas"].includes(mode) ? mode : "hybrid";
    activeExecLayout = valid;
    const container = $("runner-view-java");
    if (container) {
        container.dataset.execLayout = valid;
    }
    document.querySelectorAll(".exec-layout-btn").forEach(btn => {
        btn.classList.toggle("active", btn.dataset.execLayout === valid);
    });
    if (persist) {
        try {
            localStorage.setItem("aegis_exec_layout", valid);
        } catch (ignored) {
            // Ignore storage restrictions
        }
    }
    if ((valid === "hybrid" || valid === "canvas") && window.AegisNodeCanvas) {
        setTimeout(() => window.AegisNodeCanvas.redraw(), 60);
    }
}

function initExecutionLayout() {
    let saved = null;
    try {
        saved = localStorage.getItem("aegis_exec_layout");
    } catch (ignored) {
        saved = null;
    }
    const fallback = window.innerWidth >= 1240 ? "hybrid" : "runner";
    setExecutionLayout(saved || fallback, false);
    document.querySelectorAll(".exec-layout-btn").forEach(btn => {
        btn.addEventListener("click", () => setExecutionLayout(btn.dataset.execLayout, true));
    });
}

function switchCommsView(view) {
    const target = view === "cicd" ? "cicd" : "webhooks";
    document.querySelectorAll(".comms-subtab-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.commsView === target);
    });
    if ($("comms-view-webhooks")) { $("comms-view-webhooks").classList.toggle("hidden", target !== "webhooks"); }
    if ($("comms-view-cicd")) { $("comms-view-cicd").classList.toggle("hidden", target !== "cicd"); }
    if (target === "cicd") {
        loadCiPackState();
        loadCloudBlueprints();
    } else {
        loadTeamWebhookStudio();
        loadSchedules();
    }
}

function switchTab(tabKey) {
    const cleanKey = String(tabKey || "").replace(/^tab-/, "");
    if (cleanKey === "canvas") {
        const runnerBtn = document.querySelector(`.tab[data-tab="runner"]`);
        if (runnerBtn) {
            runnerBtn.click();
        }
        switchRunnerView("java");
        setExecutionLayout("canvas", true);
        return;
    }
    if (cleanKey === "cicd") {
        const commsBtn = document.querySelector(`.tab[data-tab="comms"]`);
        if (commsBtn) {
            commsBtn.click();
        }
        switchCommsView("cicd");
        return;
    }
    const btn = document.querySelector(`.tab[data-tab="${cleanKey}"]`);
    if (btn) {
        btn.click();
    }
}

function triggerTagRun(tag) {
    $("run-tags").value = tag;
    switchTab("runner");
    $("run-form").dispatchEvent(new Event("submit", { cancelable: true }));
}
window.triggerTagRun = triggerTagRun;

let sseReconnectTimer = null;

function connectRunSseStream() {
    if (typeof EventSource === "undefined") {
        return;
    }
    try {
        if (sseReconnectTimer) {
            clearTimeout(sseReconnectTimer);
            sseReconnectTimer = null;
        }
        if (runEventSource) {
            runEventSource.close();
        }
        runEventSource = new EventSource("/api/runs/stream");
        runEventSource.onmessage = async evt => {
            try {
                const status = JSON.parse(evt.data);
                const finishedNow = wasRunning && !status.running;
                wasRunning = !!status.running;
                if (status.running) {
                    startPollingRun();
                }
                renderRunStatus(status);
                if (finishedNow) {
                    lastRefreshedRunFinishedAt = status.finishedAt
                        || `${status.startedAt || ""}:${status.exitCode ?? ""}`;
                    await refreshAllReportingViews();
                    await maybeAutoPromoteVerifiedHealing(status);
                } else if (!status.running) {
                    await maybeRefreshAfterRunComplete(status);
                }
            } catch (ignored) {
                // Ignore non-JSON heartbeat
            }
        };
        runEventSource.onerror = () => {
            if (runEventSource) {
                runEventSource.close();
                runEventSource = null;
            }
            if (wasRunning) {
                startPollingRun();
            }
            if (!sseReconnectTimer) {
                sseReconnectTimer = setTimeout(() => {
                    sseReconnectTimer = null;
                    connectRunSseStream();
                }, 4000);
            }
        };
    } catch (ignored) {
        runEventSource = null;
    }
}

async function handleGenerateEdgeData() {
    const story = $("story-input").value.trim();
    try {
        const ds = await fetchJson("/api/generate-test-data", {
            method: "POST",
            body: JSON.stringify({ story, profile: "auto" })
        });
        const editor = $("gherkin-editor");
        editor.value = (editor.value.trim() + "\n\n" + ds.gherkinOutlineSnippet.trim() + "\n");
        const view = $("gherkin-highlight-view");
        if (view && !view.classList.contains("hidden")) {
            view.innerHTML = highlightGherkin(editor.value);
        }
        showToast(ds.summary);
    } catch (err) {
        showToast("Edge data generation failed: " + err.message, true);
    }
}

async function handleAnalyzeImpact() {
    const rawDiff = $("impact-diff-input") ? $("impact-diff-input").value.trim() : "";
    try {
        const res = await fetchJson("/api/impact/analyze", {
            method: "POST",
            body: JSON.stringify({ rawDiff })
        });
        latestImpactResult = res;
        const container = $("impact-results-container");
        const hasHits = res.impactedFeatures && res.impactedFeatures.length > 0;
        $("impact-run-btn").classList.toggle("hidden", !hasHits);
        $("impact-canvas-btn").classList.toggle("hidden", !hasHits);

        if (!hasHits) {
            container.innerHTML = `<p class="summary-box">${escapeHtml(res.summary)}</p>`;
            return;
        }
        const rows = res.impactedFeatures.map(f => `
            <tr>
                <td><strong>${escapeHtml(f.featureTitle)}</strong><div class="feature-meta">${escapeHtml(f.relativePath)}</div></td>
                <td>${f.scenarioCount}</td>
                <td><span class="pill pill-indigo">${f.score}%</span></td>
                <td>${escapeHtml(f.reason)}</td>
            </tr>
        `).join("");
        container.innerHTML = `
            <p class="summary-box">${escapeHtml(res.summary)} Recommended tags: <code>${escapeHtml(res.recommendedTagExpression)}</code></p>
            <table><thead><tr><th>Impacted Feature</th><th>Scenarios</th><th>Confidence</th><th>Reason</th></tr></thead><tbody>${rows}</tbody></table>
        `;
    } catch (err) {
        showToast("Impact analysis failed: " + err.message, true);
    }
}

async function loadFilmstrips() {
    try {
        const data = await fetchJson("/api/filmstrip");
        filmstripScenarios = data.scenarios || [];
        const select = $("filmstrip-scenario-select");
        if (!select) {
            return;
        }
        select.innerHTML = `<option value="">Select a scenario (${filmstripScenarios.length} available)...</option>`;
        filmstripScenarios.forEach((s, idx) => {
            const opt = document.createElement("option");
            opt.value = String(idx);
            opt.textContent = `${s.scenarioName} (${s.frames.length} frames — ${s.result})`;
            select.appendChild(opt);
        });
        if (filmstripScenarios.length > 0) {
            select.value = "0";
            selectFilmstrip(0);
        } else {
            $("filmstrip-empty").classList.remove("hidden");
            $("filmstrip-player").classList.add("hidden");
        }
    } catch (ignored) {
        // Non-blocking
    }
}

function selectFilmstrip(idx) {
    stopFilmstripPlayback();
    activeFilmstrip = filmstripScenarios[idx] || null;
    if (!activeFilmstrip || !activeFilmstrip.frames.length) {
        $("filmstrip-empty").classList.remove("hidden");
        $("filmstrip-player").classList.add("hidden");
        return;
    }
    $("filmstrip-empty").classList.add("hidden");
    $("filmstrip-player").classList.remove("hidden");
    filmstripFrameIdx = 0;
    const slider = $("filmstrip-slider");
    slider.min = "0";
    slider.max = String(activeFilmstrip.frames.length - 1);
    renderFilmstripFrame();
}

function renderFilmstripFrame() {
    if (!activeFilmstrip) {
        return;
    }
    const frame = activeFilmstrip.frames[filmstripFrameIdx];
    if (!frame) {
        return;
    }
    $("filmstrip-img").src = frame.imageUrl + (frame.imageUrl.includes("?") ? "&t=" : "?t=") + Date.now();
    $("filmstrip-slider").value = String(filmstripFrameIdx);
    $("filmstrip-counter").textContent = `${filmstripFrameIdx + 1} / ${activeFilmstrip.frames.length}`;
    const resPill = $("filmstrip-step-result");
    resPill.textContent = frame.stepResult || "STEP";
    resPill.className = frame.stepResult === "SUCCESS" ? "pill pill-green"
        : (frame.stepResult === "FAILURE" || frame.stepResult === "ERROR" ? "pill pill-red" : "pill pill-amber");
    $("filmstrip-caption").textContent = `Step ${frame.index}: ${frame.stepDescription}`;
}

function stopFilmstripPlayback() {
    if (filmstripTimer) {
        clearInterval(filmstripTimer);
        filmstripTimer = null;
    }
    if ($("filmstrip-play-btn")) {
        $("filmstrip-play-btn").textContent = "Play";
    }
}

async function loadSchedules() {
    try {
        const data = await fetchJson("/api/schedules");
        renderSchedules(data.schedules || []);
    } catch (ignored) {
        // Non-blocking
    }
}

function renderSchedules(schedules) {
    const el = $("schedules-list-container");
    if (!el) {
        return;
    }
    if (!schedules.length) {
        el.innerHTML = `<div class="empty-state">No recurring schedules configured yet. Add one above to run @smoke or @quality automatically.</div>`;
        return;
    }
    const rows = schedules.map(s => `
        <tr>
            <td><strong>${escapeHtml(s.name)}</strong><div class="feature-meta">${escapeHtml(s.tags)} &bull; ${escapeHtml(s.viewport)}</div></td>
            <td>Every ${s.intervalMinutes}m</td>
            <td><span class="pill ${s.enabled ? "pill-green" : "pill-muted"}">${s.enabled ? "Active" : "Paused"}</span></td>
            <td>
                <button type="button" class="chip sched-toggle-btn" data-id="${escapeHtml(s.id)}">${s.enabled ? "Pause" : "Resume"}</button>
                <button type="button" class="chip sched-del-btn" data-id="${escapeHtml(s.id)}">Delete</button>
            </td>
        </tr>
    `).join("");
    el.innerHTML = `<table><thead><tr><th>Schedule</th><th>Cadence</th><th>Status</th><th>Actions</th></tr></thead><tbody>${rows}</tbody></table>`;
    el.querySelectorAll(".sched-toggle-btn").forEach(b => {
        b.addEventListener("click", async () => {
            const res = await fetchJson("/api/schedules", {
                method: "POST",
                body: JSON.stringify({ action: "toggle", id: b.dataset.id })
            });
            renderSchedules(res.schedules || []);
        });
    });
    el.querySelectorAll(".sched-del-btn").forEach(b => {
        b.addEventListener("click", async () => {
            const res = await fetchJson("/api/schedules", {
                method: "POST",
                body: JSON.stringify({ action: "delete", id: b.dataset.id })
            });
            renderSchedules(res.schedules || []);
        });
    });
}

function renderReportingHub() {
    if (!workspaceData) {
        return;
    }
    const run = workspaceData.latestRun || { total: 0, passed: 0, failed: 0, broken: 0, pending: 0, outcomes: [] };
    const total = run.total || 0;
    const passed = run.passed || 0;
    const failed = (run.failed || 0) + (run.broken || 0);
    const pending = run.pending || 0;
    const healCount = (workspaceData.healingEvents || []).length;

    const ctxPill = $("rep-run-context-pill");
    if (ctxPill) {
        if (total === 0) {
            ctxPill.textContent = "No run yet";
            ctxPill.className = "pill pill-muted";
        } else {
            const eng = run.engine || "Java • BDD";
            const host = run.targetUrl
                ? run.targetUrl.replace(/^https?:\/\//, "").replace(/\/.*$/, "") : "";
            const timePart = run.executedAt && run.executedAt.includes("T")
                ? run.executedAt.split("T")[1].slice(0, 8) + " UTC" : "";
            ctxPill.textContent = [eng, host, timePart].filter(Boolean).join(" • ");
            ctxPill.className = "pill pill-indigo";
        }
    }

    const verdictPill = $("rep-verdict-pill");
    if (verdictPill) {
        if (total === 0) {
            verdictPill.textContent = "Verdict: NOT RUN";
            verdictPill.className = "pill pill-muted";
        } else if (failed > 0) {
            verdictPill.textContent = "Verdict: NO-GO";
            verdictPill.className = "pill pill-red";
        } else if (healCount > 0 || pending > 0) {
            verdictPill.textContent = "Verdict: CONDITIONAL GO";
            verdictPill.className = "pill pill-amber";
        } else {
            verdictPill.textContent = "Verdict: GO";
            verdictPill.className = "pill pill-green";
        }
    }

    if ($("rep-total-badge")) {
        $("rep-total-badge").textContent = `${total} scenario(s)`;
    }

    // 1. SVG Donut Chart
    const donutEl = $("rep-donut-container");
    if (donutEl) {
        const passPct = total > 0 ? Math.round((passed / total) * 100) : 0;
        const r = 46;
        const circ = 2 * Math.PI * r;
        const passLen = total > 0 ? (passed / total) * circ : 0;
        const failLen = total > 0 ? (failed / total) * circ : 0;
        const pendLen = total > 0 ? (pending / total) * circ : 0;

        donutEl.innerHTML = `
            <svg viewBox="0 0 124 124" width="126" height="126">
                <circle cx="62" cy="62" r="${r}" fill="none" stroke="var(--border)" stroke-width="14" />
                <circle cx="62" cy="62" r="${r}" fill="none" stroke="#10b981" stroke-width="14"
                        stroke-dasharray="${passLen.toFixed(1)} ${circ.toFixed(1)}"
                        transform="rotate(-90 62 62)" />
                <circle cx="62" cy="62" r="${r}" fill="none" stroke="#ef4444" stroke-width="14"
                        stroke-dasharray="${failLen.toFixed(1)} ${circ.toFixed(1)}"
                        stroke-dashoffset="${(-passLen).toFixed(1)}"
                        transform="rotate(-90 62 62)" />
                <circle cx="62" cy="62" r="${r}" fill="none" stroke="#f59e0b" stroke-width="14"
                        stroke-dasharray="${pendLen.toFixed(1)} ${circ.toFixed(1)}"
                        stroke-dashoffset="${(-(passLen + failLen)).toFixed(1)}"
                        transform="rotate(-90 62 62)" />
                <text x="62" y="60" text-anchor="middle" fill="var(--text)" font-size="22" font-weight="800">${passPct}%</text>
                <text x="62" y="76" text-anchor="middle" fill="var(--muted)" font-size="10">PASS RATE</text>
            </svg>
            <div class="rep-donut-legend">
                <div class="rep-leg-row"><span class="rep-leg-swatch" style="background:#10b981"></span>Passed: <strong>${passed}</strong></div>
                <div class="rep-leg-row"><span class="rep-leg-swatch" style="background:#ef4444"></span>Failed / Broken: <strong>${failed}</strong></div>
                <div class="rep-leg-row"><span class="rep-leg-swatch" style="background:#f59e0b"></span>Pending / Skipped: <strong>${pending}</strong></div>
            </div>
        `;
    }

    // 2. Sprint Stage Bars (filled by % passed per stage, not relative bucket size!)
    const stageBars = $("rep-stage-bars");
    if (stageBars) {
        const stages = workspaceData.sprintStages || [];
        const colors = { in_dev: "#f59e0b", ready_in_qa: "#6366f1", shipped: "#10b981", self_healing: "#06b6d4" };
        stageBars.innerHTML = stages.map(s => {
            const totalScen = s.totalScenarios || 0;
            const passCount = s.latestPassed || 0;
            const failCount = s.latestFailed || 0;
            const passPct = totalScen > 0 ? Math.min(100, Math.round((passCount / totalScen) * 100)) : 0;
            const barColor = failCount > 0 ? "#ef4444" : (colors[s.key] || "#6366f1");
            const summaryText = s.key === "in_dev" && passCount === 0 && failCount === 0
                ? `${totalScen} in backlog (excluded by default)`
                : `${passCount} / ${totalScen} passed (${passPct}%)${failCount ? ` • ${failCount} failed` : ""}`;
            return `
                <div class="rep-stage-row">
                    <div class="rep-stage-row-top">
                        <span><strong>${escapeHtml(s.label)}</strong></span>
                        <span>${summaryText}</span>
                    </div>
                    <div class="gf-bar-track">
                        <div class="gf-bar-fill" style="width:${passPct}%; background:${barColor};"></div>
                    </div>
                </div>
            `;
        }).join("");
    }

    // 3. Quality & Resilience KPIs
    const kpiEl = $("rep-quality-kpis");
    if (kpiEl) {
        const q = latestInsightsData ? latestInsightsData.quality : null;
        const hist = latestInsightsData ? latestInsightsData.history : null;
        const a11yCrit = q && q.accessibilityReports
            ? q.accessibilityReports.reduce((s, p) => s + (p.criticalCount || 0), 0) : 0;
        const visDrifts = q && q.visualReports
            ? q.visualReports.filter(v => v.status === "VISUAL_DRIFT").length : 0;
        const runsSaved = hist && hist.runs ? hist.runs.length : 0;
        const speedup = hist && hist.speedBenchmark ? `${hist.speedBenchmark.estimatedSpeedupPercent}%` : "--";
        kpiEl.innerHTML = `
            <div class="rep-kpi-tile"><span>Self-Healing Alerts</span><strong style="color:${healCount ? "#f59e0b" : "#10b981"}">${healCount}</strong></div>
            <div class="rep-kpi-tile"><span>WCAG Critical</span><strong style="color:${a11yCrit ? "#ef4444" : "#10b981"}">${a11yCrit}</strong></div>
            <div class="rep-kpi-tile"><span>Visual Drift</span><strong style="color:${visDrifts ? "#ef4444" : "#10b981"}">${visDrifts}</strong></div>
            <div class="rep-kpi-tile"><span>Clone Speed ROI</span><strong style="color:#6366f1">${speedup} (${runsSaved} runs)</strong></div>
        `;
    }

    // 4. Filterable & Searchable Scenario Outcomes Table
    renderReportingOutcomesTable(run.outcomes || []);
}

function renderReportingOutcomesTable(outcomes) {
    const container = $("rep-outcomes-table");
    if (!container) {
        return;
    }
    const q = ($("rep-search-input") ? $("rep-search-input").value : "").trim().toLowerCase();
    const filtered = outcomes.filter(o => {
        const res = (o.result || "").toUpperCase();
        if (repStatusFilter === "SUCCESS" && res !== "SUCCESS") {
            return false;
        }
        if (repStatusFilter === "FAILED" && res !== "FAILURE" && res !== "ERROR" && res !== "COMPROMISED") {
            return false;
        }
        if (repStatusFilter === "PENDING" && (res === "SUCCESS" || res === "FAILURE" || res === "ERROR")) {
            return false;
        }
        if (q) {
            const hay = `${o.name} ${o.featureName} ${(o.tags || []).join(" ")}`.toLowerCase();
            return hay.includes(q);
        }
        return true;
    });

    if (!filtered.length) {
        container.innerHTML = `<div class="empty-state">No scenarios match the current filter. Run a suite in Test Runner to populate live report rows.</div>`;
        return;
    }

    const rows = filtered.map(o => {
        const res = (o.result || "PENDING").toUpperCase();
        const badge = res === "SUCCESS" ? "pill-green"
            : (res === "FAILURE" || res === "ERROR" || res === "COMPROMISED") ? "pill-red" : "pill-amber";
        const tagsHtml = (o.tags || []).slice(0, 3)
            .map(t => `<span class="pill pill-muted" style="font-size:10px;">${escapeHtml(t)}</span>`).join(" ");
        const errSnippet = o.errorMessage
            ? `<div class="feature-meta" style="color:var(--danger); margin-top:3px;">${escapeHtml(o.errorMessage.slice(0, 120))}</div>` : "";
        return `
            <tr>
                <td><strong>${escapeHtml(o.name)}</strong>${errSnippet}</td>
                <td>${escapeHtml(o.featureName)}</td>
                <td>${tagsHtml}</td>
                <td>${o.durationMs || 0} ms</td>
                <td><span class="pill ${badge}">${escapeHtml(res)}</span></td>
            </tr>
        `;
    }).join("");

    container.innerHTML = `
        <table>
            <thead>
                <tr><th>Scenario</th><th>Feature</th><th>Tags</th><th>Duration</th><th>Status</th></tr>
            </thead>
            <tbody>${rows}</tbody>
        </table>
    `;
}

async function refreshAllReportingViews() {
    await loadWorkspace();
    refreshReportIframes();
    await loadRtmMatrix();
    if ($("wallboard-backdrop") && !$("wallboard-backdrop").classList.contains("hidden")) {
        await refreshWallboard();
    }
}

function refreshReportIframes() {
    const ts = Date.now();
    const full = $("full-report-iframe");
    if (full) {
        full.src = "/reports/index.html?t=" + ts;
        full.dataset.loaded = "1";
    }
    const summary = $("summary-report-iframe");
    if (summary) {
        summary.src = "/reports/executive-summary.html?t=" + ts;
        summary.dataset.loaded = "1";
    }
    document.querySelectorAll('a[href^="/reports/"]').forEach(a => {
        const base = a.getAttribute("href").split("?")[0];
        a.setAttribute("href", base + "?t=" + ts);
    });
}

function switchReportingView(viewKey) {
    document.querySelectorAll(".rep-subtab-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.repView === viewKey);
    });
    document.querySelectorAll(".rep-subview").forEach(v => {
        v.classList.toggle("hidden", v.id !== "rep-view-" + viewKey);
    });
    if (viewKey === "inhouse") {
        loadWorkspace();
    } else if (viewKey === "rtm") {
        loadRtmMatrix();
    } else if (viewKey === "filmstrip") {
        loadFilmstrips();
    } else if (viewKey === "importer") {
        runUniversalImport("scan-local");
    } else if (viewKey === "full-report") {
        const frame = $("full-report-iframe");
        if (frame) {
            frame.src = "/reports/index.html?t=" + Date.now();
            frame.dataset.loaded = "1";
        }
    } else if (viewKey === "exec-summary") {
        const frame = $("summary-report-iframe");
        if (frame) {
            frame.src = "/reports/executive-summary.html?t=" + Date.now();
            frame.dataset.loaded = "1";
        }
    }
}

async function loadEnvironments() {
    try {
        envState = await fetchJson("/api/environments");
        renderEnvironmentSelector(envState);
    } catch (ignored) {
        // Non-blocking
    }
}

function renderEnvironmentSelector(state) {
    const select = $("env-profile-select");
    if (!select || !state || !state.profiles) {
        return;
    }
    select.innerHTML = state.profiles.map(p =>
        `<option value="${escapeHtml(p.id)}">${escapeHtml(p.name)}</option>`
    ).join("");
    select.value = state.activeId;
    const active = state.profiles.find(p => p.id === state.activeId) || state.profiles[0];
    if (active) {
        if ($("story-url")) { $("story-url").value = active.baseUrl; }
        if ($("gf-probe-url")) { $("gf-probe-url").value = active.baseUrl; }
    }
}

function toggleCopilotDrawer(forceOpen) {
    const drawer = $("copilot-drawer");
    if (!drawer) {
        return;
    }
    const open = forceOpen === undefined ? drawer.classList.toggle("hidden") === false : forceOpen;
    drawer.classList.toggle("hidden", !open);
    if (open && $("copilot-input")) {
        $("copilot-input").focus();
    }
}

async function sendCopilotQuestion(questionText) {
    const q = (questionText || "").trim();
    if (!q) {
        return;
    }
    const feed = $("copilot-messages");
    const userBubble = document.createElement("div");
    userBubble.className = "copilot-msg user";
    userBubble.textContent = q;
    feed.appendChild(userBubble);

    const pendingBubble = document.createElement("div");
    pendingBubble.className = "copilot-msg bot";
    pendingBubble.textContent = "Analyzing live workspace telemetry...";
    feed.appendChild(pendingBubble);
    feed.scrollTop = feed.scrollHeight;

    try {
        const res = await fetchJson("/api/copilot/chat", {
            method: "POST",
            body: JSON.stringify({ question: q })
        });
        pendingBubble.innerHTML = `<span class="copilot-engine-tag">${escapeHtml(res.engine)}</span>`
            + escapeHtml(res.answer);
    } catch (err) {
        pendingBubble.textContent = "Copilot error: " + err.message;
    }
    feed.scrollTop = feed.scrollHeight;
}

function openSelfTestModal(autoRun = true, mode = "full") {
    const backdrop = $("self-test-backdrop");
    if (!backdrop) {
        return;
    }
    backdrop.classList.remove("hidden");
    if (autoRun) {
        runStudioSelfTest(mode);
    }
}

function closeSelfTestModal() {
    if (selfTestEventSource) {
        selfTestEventSource.close();
        selfTestEventSource = null;
    }
    if ($("self-test-backdrop")) {
        $("self-test-backdrop").classList.add("hidden");
    }
}

function appendSelfTestLog(line) {
    const logEl = $("st-live-log");
    if (!logEl) {
        return;
    }
    const now = new Date().toLocaleTimeString([], { hour12: false });
    logEl.textContent += (logEl.textContent ? "\n" : "") + `[${now}] ${line}`;
    logEl.scrollTop = logEl.scrollHeight;
}

function updateSelfTestProgress(completed, total, labelText, running) {
    const pct = total > 0 ? Math.round((completed / total) * 100) : 0;
    if ($("st-progress-label")) {
        $("st-progress-label").textContent = labelText;
    }
    if ($("st-progress-pct")) {
        $("st-progress-pct").textContent = `${pct}% (${completed}/${total})`;
    }
    const bar = $("st-progress-fill");
    if (bar) {
        bar.style.width = pct + "%";
        bar.classList.toggle("running", !!running);
    }
}

function renderSelfTestMeta(passed, warnings, failed, remaining, durationMs, runAt) {
    const metaBar = $("st-meta-bar");
    if (!metaBar) {
        return;
    }
    metaBar.innerHTML = `
        <span class="pill pill-green">${passed} Passed</span>
        <span class="pill pill-amber">${warnings} Warning(s)</span>
        <span class="pill ${failed > 0 ? "pill-red" : "pill-muted"}">${failed} Failed</span>
        ${remaining > 0 ? `<span class="pill pill-indigo">${remaining} Remaining</span>` : ""}
        ${durationMs !== null ? `<span>Duration: <strong>${durationMs} ms</strong></span>` : ""}
        ${runAt ? `<span>Audited: <strong>${escapeHtml(runAt)}</strong></span>` : ""}
    `;
}

function renderQueuedSelfTestPlan(plan) {
    const container = $("st-results-container");
    if (!container) {
        return;
    }
    const suites = new Map();
    for (const item of plan) {
        if (!suites.has(item.suite)) {
            suites.set(item.suite, []);
        }
        suites.get(item.suite).push(item);
    }
    let html = "";
    for (const [suiteName, items] of suites.entries()) {
        const suiteKey = suiteName.replace(/[^a-zA-Z0-9]/g, "_");
        const rowsHtml = items.map(item => `
            <div id="st-row-${item.index}" class="st-check-row st-row-queued" data-suite="${escapeHtml(suiteKey)}">
                <span id="st-badge-${item.index}" class="pill pill-muted">QUEUED</span>
                <div>
                    <div class="st-check-name">${escapeHtml(item.name)}</div>
                    <div id="st-detail-${item.index}" class="st-check-detail">Waiting in audit queue...</div>
                </div>
                <span id="st-ms-${item.index}" class="st-check-ms">--</span>
            </div>
        `).join("");
        html += `
            <div class="st-suite-group">
                <div class="st-suite-title">
                    <span>${escapeHtml(suiteName)}</span>
                    <span id="st-suite-count-${suiteKey}">0/${items.length}</span>
                </div>
                ${rowsHtml}
            </div>
        `;
    }
    container.innerHTML = html;
}

function runStudioSelfTest(mode = "full") {
    const isFull = mode === "full";
    if (selfTestEventSource) {
        selfTestEventSource.close();
        selfTestEventSource = null;
    }
    const btn = $("st-rerun-btn");
    const liteBtn = $("st-lite-btn");
    const verdict = $("st-verdict-pill");
    const logEl = $("st-live-log");
    if ($("st-modal-title")) {
        $("st-modal-title").textContent = isFull
            ? "Aegis QA Studio — Full Self-Test & Hardening Audit"
            : "Aegis QA Studio — Self-Test Lite";
    }
    if ($("st-modal-subtitle")) {
        $("st-modal-subtitle").textContent = isFull
            ? "Full codebase audit: UI wiring, JS/bash syntax, SSRF/XXE/CSRF security, concurrency, Docker/CI, Checkstyle, Cucumber dry-run & Maven unit tests"
            : "Fast startup diagnostic check across UI assets, BDD glue, autoscaling, data lineage, HTTP APIs & reports";
    }
    if (btn) {
        btn.disabled = true;
        btn.textContent = isFull ? "Running Full Audit..." : "Running Lite...";
    }
    if (liteBtn) {
        liteBtn.disabled = true;
    }
    if (verdict) {
        verdict.textContent = isFull ? "DEEP AUDIT RUNNING..." : "RUNNING LITE...";
        verdict.className = "pill pill-indigo";
    }
    if (logEl) {
        logEl.textContent = "";
    }
    appendSelfTestLog(isFull
        ? "Starting Full Self-Test & Codebase Hardening Audit live stream..."
        : "Starting Self-Test Lite live stream...");
    updateSelfTestProgress(0, 1, "Connecting to Self-Test Analyst stream...", true);

    let totalChecks = 0;
    let completed = 0;
    let passed = 0;
    let warnings = 0;
    let failed = 0;
    const suiteProgress = new Map();
    const suiteTotals = new Map();
    let streamFinished = false;

    const queryMode = isFull ? "full" : "lite";
    const es = new EventSource(`/api/self-test/stream?mode=${queryMode}&t=${Date.now()}`);
    selfTestEventSource = es;

    es.onmessage = evt => {
        let data;
        try {
            data = JSON.parse(evt.data);
        } catch {
            return;
        }

        if (data.type === "init" && Array.isArray(data.plan)) {
            totalChecks = data.plan.length;
            suiteTotals.clear();
            suiteProgress.clear();
            for (const p of data.plan) {
                const key = p.suite.replace(/[^a-zA-Z0-9]/g, "_");
                suiteTotals.set(key, (suiteTotals.get(key) || 0) + 1);
                suiteProgress.set(key, { passed: 0, failed: 0, done: 0 });
            }
            renderQueuedSelfTestPlan(data.plan);
            renderSelfTestMeta(0, 0, 0, totalChecks, null, null);
            updateSelfTestProgress(0, totalChecks, `Queued ${totalChecks} live checks across ${suiteTotals.size} suites...`, true);
            appendSelfTestLog(`Audit plan ready: ${totalChecks} checks across ${suiteTotals.size} suites.`);
        } else if (data.type === "check_start") {
            const row = $("st-row-" + data.index);
            const badge = $("st-badge-" + data.index);
            const detail = $("st-detail-" + data.index);
            if (row) {
                row.classList.remove("st-row-queued");
                row.classList.add("st-row-running");
                row.scrollIntoView({ block: "nearest", behavior: "smooth" });
            }
            if (badge) {
                badge.textContent = "RUNNING";
                badge.className = "pill pill-indigo";
            }
            if (detail) {
                detail.textContent = "Executing live check now...";
            }
            updateSelfTestProgress(
                completed,
                totalChecks,
                `[${data.index + 1}/${totalChecks}] Running: ${data.suite} — ${data.name}`,
                true
            );
            appendSelfTestLog(`▶ [${data.index + 1}/${totalChecks}] ${data.name}`);
        } else if (data.type === "check_done" && data.check) {
            const c = data.check;
            completed++;
            if (c.status === "PASS") { passed++; }
            else if (c.status === "WARN") { warnings++; }
            else { failed++; }

            const row = $("st-row-" + data.index);
            const badge = $("st-badge-" + data.index);
            const detail = $("st-detail-" + data.index);
            const msEl = $("st-ms-" + data.index);
            if (row) {
                row.classList.remove("st-row-running", "st-row-queued");
            }
            if (badge) {
                badge.textContent = c.status;
                badge.className = "pill " + (c.status === "PASS"
                    ? "pill-green" : (c.status === "WARN" ? "pill-amber" : "pill-red"));
            }
            if (detail) {
                detail.textContent = c.detail;
            }
            if (msEl) {
                msEl.textContent = `${c.durationMs} ms`;
            }

            const key = c.suite.replace(/[^a-zA-Z0-9]/g, "_");
            const st = suiteProgress.get(key) || { passed: 0, failed: 0, done: 0 };
            st.done++;
            if (c.status === "PASS") { st.passed++; }
            if (c.status === "FAIL") { st.failed++; }
            suiteProgress.set(key, st);
            const countEl = $("st-suite-count-" + key);
            if (countEl) {
                const sTot = suiteTotals.get(key) || st.done;
                countEl.textContent = `${st.passed}/${sTot} passed${st.failed > 0 ? ` • ${st.failed} failed` : ""}`;
            }

            renderSelfTestMeta(passed, warnings, failed, Math.max(0, totalChecks - completed), null, null);
            updateSelfTestProgress(completed, totalChecks, `Completed: ${c.name} (${c.status})`, completed < totalChecks);
            const icon = c.status === "PASS" ? "✔" : (c.status === "WARN" ? "▲" : "✖");
            appendSelfTestLog(`${icon} ${c.status} (${c.durationMs} ms) — ${c.detail}`);
        } else if (data.type === "complete" && data.report) {
            streamFinished = true;
            es.close();
            selfTestEventSource = null;
            const report = data.report;
            latestSelfTestReport = report;
            finalizeSelfTestUi(report);
        }
    };

    es.onerror = async () => {
        es.close();
        selfTestEventSource = null;
        if (streamFinished) {
            return;
        }
        appendSelfTestLog("SSE stream interrupted — falling back to direct /api/self-test/run...");
        try {
            const report = await fetchJson(`/api/self-test/run?mode=${queryMode}`, { method: "POST" });
            latestSelfTestReport = report;
            renderSelfTestReport(report);
            finalizeSelfTestUi(report);
        } catch (err) {
            if (verdict) {
                verdict.textContent = "ERROR";
                verdict.className = "pill pill-red";
            }
            if (btn) {
                btn.disabled = false;
                btn.textContent = "Run Full Audit";
            }
            if (liteBtn) {
                liteBtn.disabled = false;
            }
            showToast("Self-Test failed: " + err.message, true);
        }
    };
}

function finalizeSelfTestUi(report) {
    const btn = $("st-rerun-btn");
    const liteBtn = $("st-lite-btn");
    const verdict = $("st-verdict-pill");
    const sideBadge = $("sidebar-selftest-badge");

    if (btn) {
        btn.disabled = false;
        btn.textContent = "Run Full Audit";
    }
    if (liteBtn) {
        liteBtn.disabled = false;
    }
    if (verdict) {
        verdict.textContent = report.overallVerdict;
        verdict.className = "pill " + (report.failed > 0
            ? "pill-red" : (report.warnings > 0 ? "pill-amber" : "pill-green"));
    }
    if (sideBadge) {
        sideBadge.textContent = report.failed > 0
            ? `${report.failed} FAIL` : `${report.passed}/${report.totalChecks}`;
        sideBadge.className = "nav-badge " + (report.failed > 0 ? "nav-badge-red" : "nav-badge-cyan");
    }
    renderSelfTestMeta(report.passed, report.warnings, report.failed, 0, report.totalDurationMs, report.runAt);
    updateSelfTestProgress(report.totalChecks, report.totalChecks, report.summary, false);
    appendSelfTestLog(`=== ${report.overallVerdict}: ${report.summary} ===`);
}

function renderSelfTestReport(report) {
    const container = $("st-results-container");
    if (!container) {
        return;
    }

    const suites = new Map();
    for (const check of (report.checks || [])) {
        if (!suites.has(check.suite)) {
            suites.set(check.suite, []);
        }
        suites.get(check.suite).push(check);
    }

    let html = "";
    for (const [suiteName, items] of suites.entries()) {
        const sPass = items.filter(i => i.status === "PASS").length;
        const sFail = items.filter(i => i.status === "FAIL").length;
        const rowsHtml = items.map(item => {
            const pillClass = item.status === "PASS"
                ? "pill-green" : (item.status === "WARN" ? "pill-amber" : "pill-red");
            return `
                <div class="st-check-row">
                    <span class="pill ${pillClass}">${escapeHtml(item.status)}</span>
                    <div>
                        <div class="st-check-name">${escapeHtml(item.name)}</div>
                        <div class="st-check-detail">${escapeHtml(item.detail)}</div>
                    </div>
                    <span class="st-check-ms">${item.durationMs} ms</span>
                </div>
            `;
        }).join("");
        html += `
            <div class="st-suite-group">
                <div class="st-suite-title">
                    <span>${escapeHtml(suiteName)}</span>
                    <span>${sPass}/${items.length} passed${sFail > 0 ? ` • ${sFail} failed` : ""}</span>
                </div>
                ${rowsHtml}
            </div>
        `;
    }
    container.innerHTML = html;
}

async function copySelfTestReport() {
    if (!latestSelfTestReport) {
        showToast("Run Self-Test first before copying", true);
        return;
    }
    const r = latestSelfTestReport;
    const lines = [
        `# Aegis QA Studio Self-Test Analyst Report`,
        `**Verdict:** ${r.overallVerdict} (${r.passed} passed, ${r.warnings} warning(s), ${r.failed} failed in ${r.totalDurationMs} ms)`,
        `**Timestamp:** ${r.runAt}`,
        ""
    ];
    for (const c of (r.checks || [])) {
        lines.push(`- [${c.status}] **${c.suite} — ${c.name}** (${c.durationMs} ms): ${c.detail}`);
    }
    await navigator.clipboard.writeText(lines.join("\n"));
    showToast("Copied Self-Test Health Report to clipboard");
}

/* === QA LABS: RECORDER, CHAOS PROXY, OWASP SECURITY & CI PACK === */
function switchLabsView(viewKey) {
    document.querySelectorAll(".labs-subtab-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.labsView === viewKey);
    });
    document.querySelectorAll(".labs-subview").forEach(panel => {
        panel.classList.toggle("hidden", panel.id !== "labs-view-" + viewKey);
    });
    if (viewKey === "recorder") { loadRecorderState(); }
    if (viewKey === "chaos") { loadChaosState(); }
    if (viewKey === "security") { loadSecurityState(); }
    if (viewKey === "quality") { loadTestQualityAudit(); }
    if (viewKey === "exploratory") { loadExploratorySession(); }
    if (viewKey === "cipack") { loadCiPackState(); loadTeamWebhookStudio(); loadSchedules(); loadCloudBlueprints(); }
}

function loadLabsTab() {
    loadRecorderState();
    loadChaosState();
    loadSecurityState();
    loadTestQualityAudit();
    loadExploratorySession();
    loadCiPackState();
    loadTeamWebhookStudio();
    loadCloudBlueprints();
}

async function loadRecorderState() {
    try {
        const snap = await fetchJson("/api/recorder");
        renderRecorderSnapshot(snap);
    } catch {
        // Ignore transient poll errors.
    }
}

function renderRecorderSnapshot(snap) {
    if (!snap) { return; }
    const pill = $("rec-state-pill");
    if (pill) {
        pill.textContent = snap.recording ? `RECORDING (${snap.actionCount})` : `Idle (${snap.actionCount} steps)`;
        pill.className = "pill " + (snap.recording ? "pill-red" : "pill-muted");
    }
    if ($("rec-start-btn")) { $("rec-start-btn").disabled = !!snap.recording; }
    if ($("rec-stop-btn")) { $("rec-stop-btn").disabled = !snap.recording; }
    if ($("rec-status-msg")) { $("rec-status-msg").textContent = snap.statusMessage; }
    if ($("rec-gherkin-output")) { $("rec-gherkin-output").value = snap.generatedFeature || ""; }
    const recFw = $("rec-target-framework") ? $("rec-target-framework").value : "java-screenplay";
    if (recFw === "java-screenplay") {
        if ($("rec-java-output")) { $("rec-java-output").value = snap.generatedScreenplayJava || ""; }
    } else {
        convertRecorderCode(recFw);
    }

    const listEl = $("rec-actions-list");
    if (listEl) {
        if (!snap.actions || !snap.actions.length) {
            listEl.innerHTML = `<div class="empty-state">No browser actions recorded yet. Launch Firefox Recorder or click Capture Sample Flow.</div>`;
        } else {
            listEl.innerHTML = snap.actions.map(a => `
                <div class="rec-action-row">
                    <strong>#${a.stepNumber}</strong>
                    <span class="pill pill-indigo">${escapeHtml(a.action)}</span>
                    <div>
                        <div><strong>${escapeHtml(a.label || a.selector)}</strong>${a.value ? ` = <code>${escapeHtml(a.value)}</code>` : ""}</div>
                        <div class="feature-meta" style="margin:0;">${escapeHtml(a.selector || a.url)}</div>
                    </div>
                    <span class="feature-meta" style="margin:0;">${escapeHtml(a.tag)}</span>
                </div>
            `).join("");
        }
    }

    if (snap.recording && !recorderPollTimer) {
        recorderPollTimer = setInterval(loadRecorderState, 900);
    } else if (!snap.recording && recorderPollTimer) {
        clearInterval(recorderPollTimer);
        recorderPollTimer = null;
    }
}

async function sendRecorderCommand(action) {
    try {
        const url = $("rec-url-input") ? $("rec-url-input").value.trim() : "";
        const snap = await fetchJson("/api/recorder", {
            method: "POST",
            body: JSON.stringify({ action, url })
        });
        renderRecorderSnapshot(snap);
        showToast(snap.statusMessage);
    } catch (err) {
        showToast("Recorder error: " + err.message, true);
    }
}

async function loadChaosState() {
    try {
        const snap = await fetchJson("/api/chaos");
        renderChaosSnapshot(snap);
    } catch {
        // Ignore transient errors.
    }
}

function renderChaosSnapshot(snap) {
    if (!snap) { return; }
    const pill = $("chaos-state-pill");
    if (pill) {
        pill.textContent = snap.running ? "PROXY ACTIVE" : "Stopped";
        pill.className = "pill " + (snap.running ? "pill-amber" : "pill-muted");
    }
    const cfg = snap.config || {};
    if ($("chaos-enabled-checkbox")) { $("chaos-enabled-checkbox").checked = !!snap.running; }
    if ($("chaos-offline-checkbox")) { $("chaos-offline-checkbox").checked = !!cfg.offlineMode; }
    if ($("chaos-latency-range")) {
        $("chaos-latency-range").value = cfg.latencyMs || 0;
        $("chaos-latency-val").textContent = (cfg.latencyMs || 0) + " ms";
    }
    if ($("chaos-error-range")) {
        $("chaos-error-range").value = cfg.errorRatePercent || 0;
        $("chaos-error-val").textContent = (cfg.errorRatePercent || 0) + "%";
    }
    if ($("chaos-status-select") && cfg.faultStatusCode) {
        $("chaos-status-select").value = String(cfg.faultStatusCode);
    }
    if ($("chaos-proxy-url-box")) {
        $("chaos-proxy-url-box").innerHTML = snap.running
            ? `Live Chaos Proxy listening at <code>${escapeHtml(snap.proxyUrl)}</code> &rarr; <strong>${escapeHtml(cfg.upstreamBaseUrl)}</strong>`
            : "Proxy stopped. Check Proxy Active + Apply Chaos Rules, or run a Live Chaos Probe.";
    }
    if ($("chaos-telemetry-summary")) {
        $("chaos-telemetry-summary").textContent = `${snap.totalRequests} req(s)`;
    }
    if ($("chaos-kpi-grid")) {
        $("chaos-kpi-grid").innerHTML = `
            <div class="chaos-kpi"><strong>${snap.totalRequests}</strong><span>Intercepted</span></div>
            <div class="chaos-kpi"><strong style="color:#f59e0b;">${snap.injectedFaults}</strong><span>Faults Injected</span></div>
            <div class="chaos-kpi"><strong style="color:#22c55e;">${snap.passedThrough}</strong><span>Passed Through</span></div>
            <div class="chaos-kpi"><strong>${snap.avgAddedLatencyMs}ms</strong><span>Avg Delay</span></div>
        `;
    }
    const logEl = $("chaos-log-list");
    if (logEl) {
        const logs = snap.recentLogs || [];
        logEl.innerHTML = logs.length ? logs.map(l => {
            const bad = l.statusCode >= 400;
            return `
                <div class="rec-action-row">
                    <span class="pill ${bad ? "pill-red" : "pill-green"}">${l.statusCode}</span>
                    <span class="pill ${bad ? "pill-amber" : "pill-muted"}">${escapeHtml(l.action)}</span>
                    <div><strong>${escapeHtml(l.method)} ${escapeHtml(l.path)}</strong> — ${escapeHtml(l.note)}</div>
                    <span class="feature-meta" style="margin:0;">${l.durationMs} ms</span>
                </div>
            `;
        }).join("") : `<div class="empty-state">No chaos traffic yet. Configure rules and click Run Live Chaos Probe.</div>`;
    }
}

async function applyChaosConfig() {
    try {
        const snap = await fetchJson("/api/chaos", {
            method: "POST",
            body: JSON.stringify({
                action: "configure",
                enabled: $("chaos-enabled-checkbox").checked,
                upstreamBaseUrl: $("chaos-upstream-input").value.trim(),
                urlPattern: $("chaos-pattern-input").value.trim() || "*",
                latencyMs: Number($("chaos-latency-range").value) || 0,
                errorRatePercent: Number($("chaos-error-range").value) || 0,
                faultStatusCode: Number($("chaos-status-select").value) || 503,
                offlineMode: $("chaos-offline-checkbox").checked
            })
        });
        renderChaosSnapshot(snap);
        showToast(snap.running ? "Chaos Proxy active at " + snap.proxyUrl : "Chaos Proxy rules updated");
    } catch (err) {
        showToast("Chaos error: " + err.message, true);
    }
}

async function runChaosProbe() {
    const btn = $("chaos-probe-btn");
    if (btn) { btn.disabled = true; btn.textContent = "Probing..."; }
    try {
        const res = await fetchJson("/api/chaos/probe", {
            method: "POST",
            body: JSON.stringify({ count: 6 })
        });
        showToast(res.summary);
        await loadChaosState();
    } catch (err) {
        showToast("Chaos probe failed: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = "Run Live Chaos Probe (6x)"; }
    }
}

async function loadSecurityState() {
    try {
        const report = await fetchJson("/api/security/audit");
        renderSecurityReport(report);
    } catch {
        // Ignore.
    }
}

async function runSecurityAuditScan() {
    const btn = $("sec-scan-btn");
    if (btn) { btn.disabled = true; btn.textContent = "Scanning OWASP..."; }
    try {
        const url = $("sec-url-input") ? $("sec-url-input").value.trim() : "";
        const report = await fetchJson("/api/security/audit", {
            method: "POST",
            body: JSON.stringify({ url })
        });
        renderSecurityReport(report);
        showToast(report.summary);
    } catch (err) {
        showToast("Security audit failed: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = "Run OWASP Security Scan"; }
    }
}

function renderSecurityReport(report) {
    if (!report) { return; }
    const badge = $("sec-grade-badge");
    if (badge) {
        badge.textContent = report.grade || "--";
        badge.className = "labs-grade-badge " + (report.score >= 80
            ? "grade-good" : (report.score >= 55 ? "grade-mid" : (report.findings && report.findings.length ? "grade-bad" : "")));
    }
    if ($("sec-summary-text")) { $("sec-summary-text").textContent = report.summary || ""; }
    if ($("sec-counters")) {
        $("sec-counters").innerHTML = report.findings && report.findings.length ? `
            <span class="pill pill-indigo">Score: ${report.score}/100</span>
            <span class="pill pill-green">${report.passed} Passed</span>
            <span class="pill pill-amber">${report.warnings} Warning(s)</span>
            <span class="pill ${report.failed > 0 ? "pill-red" : "pill-muted"}">${report.failed} Failed</span>
            <span class="pill pill-muted">HTTP ${report.httpStatus} (${report.latencyMs} ms)</span>
        ` : "";
    }
    const tableEl = $("sec-findings-table");
    if (!tableEl) { return; }
    if (!report.findings || !report.findings.length) {
        tableEl.innerHTML = `<div class="empty-state">No scan results yet. Click Run OWASP Security Scan above.</div>`;
        return;
    }
    const rows = report.findings.map(f => {
        const cls = f.status === "PASS" ? "pill-green" : (f.status === "WARN" ? "pill-amber" : "pill-red");
        return `
            <tr>
                <td><span class="pill ${cls}">${escapeHtml(f.status)}</span></td>
                <td><strong>${escapeHtml(f.check)}</strong><div class="feature-meta" style="margin:0;">${escapeHtml(f.category)} • ${escapeHtml(f.severity)}</div></td>
                <td>${escapeHtml(f.detail)}</td>
                <td><code>${escapeHtml(f.remediation)}</code></td>
            </tr>
        `;
    }).join("");
    tableEl.innerHTML = `
        <table class="data-table">
            <thead><tr><th>Status</th><th>OWASP Check</th><th>Observation</th><th>Remediation</th></tr></thead>
            <tbody>${rows}</tbody>
        </table>
    `;
}

async function loadCiPackState() {
    try {
        ciPackCache = await fetchJson("/api/ci-pack");
        renderCiPack(ciPackCache);
    } catch {
        // Ignore.
    }
}

function renderCiPack(pack) {
    if (!pack) { return; }
    const badge = $("ci-pack-badge");
    if (badge) {
        badge.textContent = pack.ready
            ? `${pack.presentCount}/${pack.totalCount} CI Artifacts Ready`
            : `${pack.presentCount}/${pack.totalCount} Present`;
        badge.className = "pill " + (pack.ready ? "pill-green" : "pill-amber");
    }
    const grid = $("ci-artifacts-grid");
    if (!grid) { return; }
    const artifacts = pack.artifacts || [];
    grid.innerHTML = artifacts.map(a => `
        <div class="ci-artifact-card ${a.id === activeCiArtifactId ? "active" : ""}" data-ci-id="${escapeHtml(a.id)}">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:6px;">
                <strong>${escapeHtml(a.title)}</strong>
                <span class="pill ${a.present ? "pill-green" : "pill-red"}">${a.present ? a.lineCount + " lines" : "Missing"}</span>
            </div>
            <div class="feature-meta" style="margin:0 0 4px;"><code>${escapeHtml(a.relativePath)}</code></div>
            <div class="feature-meta" style="margin:0;">${escapeHtml(a.description)}</div>
        </div>
    `).join("");

    grid.querySelectorAll(".ci-artifact-card").forEach(card => {
        card.addEventListener("click", () => {
            activeCiArtifactId = card.dataset.ciId;
            renderCiPack(pack);
        });
    });

    const selected = artifacts.find(a => a.id === activeCiArtifactId) || artifacts[0];
    if (selected) {
        if ($("ci-preview-title")) { $("ci-preview-title").textContent = `${selected.title} (${selected.relativePath})`; }
        if ($("ci-preview-editor")) { $("ci-preview-editor").value = selected.content || ""; }
    }
}

function detectWebhookPlatformLabel(url, platformOverride) {
    const p = (platformOverride && platformOverride !== "auto") ? platformOverride : "";
    const low = (p || url || "").toLowerCase();
    if (low === "slack" || low.includes("hooks.slack.com") || low.includes("slack.com/api")) {
        return { id: "slack", label: "Slack Block Kit", pill: "pill-green" };
    }
    if (low === "teams" || low.includes("webhook.office.com") || low.includes("logic.azure.com")
            || low.includes("powerplatform.com") || low.includes("office365.com")) {
        return { id: "teams", label: "MS Teams Adaptive Card", pill: "pill-indigo" };
    }
    if (low === "discord" || low.includes("discord.com/api/webhooks") || low.includes("discordapp.com/api/webhooks")) {
        return { id: "discord", label: "Discord Embed", pill: "pill-indigo" };
    }
    if (!url || !url.trim()) {
        return { id: "auto", label: "Auto-Detect", pill: "pill-muted" };
    }
    return { id: "generic", label: "Generic JSON", pill: "pill-amber" };
}

function updateRunWebhookPill() {
    const pill = $("run-webhook-platform-pill");
    const input = $("run-webhook-url");
    if (!pill) { return; }
    const typed = input ? input.value.trim() : "";
    if (typed) {
        const info = detectWebhookPlatformLabel(typed, "auto");
        pill.textContent = info.label;
        pill.className = "pill " + info.pill;
        return;
    }
    if (webhookConfigCache && webhookConfigCache.configured && webhookConfigCache.config.notifyOnRunComplete) {
        const info = detectWebhookPlatformLabel(
            webhookConfigCache.config.webhookUrl, webhookConfigCache.config.platform);
        pill.textContent = "Auto: " + info.label;
        pill.className = "pill pill-green";
    } else {
        pill.textContent = "Not Set";
        pill.className = "pill pill-muted";
    }
}

async function loadTeamWebhookStudio() {
    try {
        const [cfg, bundle] = await Promise.all([
            fetchJson("/api/webhooks/config"),
            fetchJson("/api/ci-pack/pr-summary")
        ]);
        webhookConfigCache = cfg;
        notificationBundleCache = bundle;
        renderTeamWebhookConfig(cfg);
        renderNotificationPreview(bundle);
        updateRunWebhookPill();
    } catch {
        // Ignore offline/initial load errors
    }
}

function renderTeamWebhookConfig(snap) {
    if (!snap || !snap.config) { return; }
    const cfg = snap.config;
    if ($("wh-url-input") && document.activeElement !== $("wh-url-input")) {
        if (cfg.webhookUrl || !$("wh-url-input").value.trim()) {
            $("wh-url-input").value = cfg.webhookUrl || "";
        }
    }
    if ($("wh-platform-select")) { $("wh-platform-select").value = cfg.platform || "auto"; }
    if ($("wh-opt-autorun")) { $("wh-opt-autorun").checked = Boolean(cfg.notifyOnRunComplete); }
    if ($("wh-opt-failonly")) { $("wh-opt-failonly").checked = Boolean(cfg.notifyOnFailureOnly); }
    if ($("wh-opt-evidence")) { $("wh-opt-evidence").checked = Boolean(cfg.includeFailureEvidence); }
    if ($("wh-opt-flaky")) { $("wh-opt-flaky").checked = Boolean(cfg.includeFlakyRadar); }

    const effectiveUrl = cfg.webhookUrl || ($("wh-url-input") ? $("wh-url-input").value.trim() : "");
    const info = detectWebhookPlatformLabel(effectiveUrl, cfg.platform);
    if ($("wh-detected-pill")) {
        $("wh-detected-pill").textContent = info.label;
        $("wh-detected-pill").className = "pill " + info.pill;
    }
    if ($("wh-status-pill")) {
        $("wh-status-pill").textContent = snap.configured
            ? (cfg.notifyOnRunComplete ? "Auto-Notify Active" : "Saved (Manual)")
            : "Not Configured";
        $("wh-status-pill").className = "pill " + (snap.configured ? "pill-green" : "pill-muted");
    }

    const deliveries = snap.recentDeliveries || [];
    if ($("wh-deliveries-count")) {
        $("wh-deliveries-count").textContent = `${deliveries.length} delivery attempt(s)`;
    }
    const wrap = $("wh-deliveries-wrap");
    if (!wrap) { return; }
    if (deliveries.length === 0) {
        wrap.innerHTML = `<div class="feature-meta">No webhook deliveries sent yet. Configure a URL above or send a test alert.</div>`;
        return;
    }
    const rows = deliveries.slice(0, 8).map(d => `
        <tr>
            <td><span class="pill ${d.delivered ? "pill-green" : "pill-red"}">${d.delivered ? "HTTP " + d.statusCode : (d.statusCode ? "HTTP " + d.statusCode : "ERR")}</span></td>
            <td><strong>${escapeHtml(d.platform || "generic")}</strong></td>
            <td><code>${escapeHtml(d.targetMasked || "")}</code></td>
            <td>${escapeHtml(d.verdict || "--")}</td>
            <td>${escapeHtml(String(d.latencyMs || 0))}ms</td>
            <td>${escapeHtml(d.message || "")}</td>
        </tr>
    `).join("");
    wrap.innerHTML = `
        <table class="wh-deliveries-table">
            <thead><tr><th>Status</th><th>Format</th><th>Endpoint</th><th>Verdict</th><th>Latency</th><th>Detail</th></tr></thead>
            <tbody>${rows}</tbody>
        </table>
    `;
}

function renderNotificationPreview(bundle) {
    if (!bundle) { return; }
    const pill = $("ci-pr-verdict-pill");
    if (pill) {
        pill.textContent = "Verdict: " + (bundle.verdict || "--");
        pill.className = "pill " + (bundle.verdict === "GO"
            ? "pill-green"
            : bundle.verdict === "NO-GO"
                ? "pill-red"
                : bundle.verdict === "CONDITIONAL GO" ? "pill-amber" : "pill-muted");
    }
    const editor = $("wh-preview-editor");
    if (!editor) { return; }
    if (activeWebhookPreviewTab === "slack") {
        editor.value = bundle.slackPayloadJson || "";
    } else if (activeWebhookPreviewTab === "teams") {
        editor.value = bundle.teamsPayloadJson || "";
    } else if (activeWebhookPreviewTab === "discord") {
        editor.value = bundle.discordPayloadJson || "";
    } else {
        editor.value = bundle.githubPrMarkdown || "";
    }
}

async function handleSaveTeamWebhook() {
    try {
        const payload = {
            webhookUrl: $("wh-url-input") ? $("wh-url-input").value.trim() : "",
            platform: $("wh-platform-select") ? $("wh-platform-select").value : "auto",
            notifyOnRunComplete: $("wh-opt-autorun") ? $("wh-opt-autorun").checked : true,
            notifyOnFailureOnly: $("wh-opt-failonly") ? $("wh-opt-failonly").checked : false,
            includeFailureEvidence: $("wh-opt-evidence") ? $("wh-opt-evidence").checked : true,
            includeFlakyRadar: $("wh-opt-flaky") ? $("wh-opt-flaky").checked : true
        };
        webhookConfigCache = await fetchJson("/api/webhooks/config", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        renderTeamWebhookConfig(webhookConfigCache);
        updateRunWebhookPill();
        notificationBundleCache = await fetchJson("/api/webhooks/preview", {
            method: "POST",
            body: JSON.stringify({ webhookUrl: payload.webhookUrl, platform: payload.platform })
        });
        renderNotificationPreview(notificationBundleCache);
        showToast("Saved Team Webhook configuration!");
    } catch (err) {
        showToast("Webhook save failed: " + err.message, true);
    }
}

async function handleSendRichWebhook(explicitUrl, explicitPlatform) {
    try {
        const url = explicitUrl !== undefined
            ? explicitUrl
            : ($("wh-url-input") ? $("wh-url-input").value.trim() : "");
        const platform = explicitPlatform !== undefined
            ? explicitPlatform
            : ($("wh-platform-select") ? $("wh-platform-select").value : "auto");
        const res = await fetchJson("/api/webhooks/send", {
            method: "POST",
            body: JSON.stringify({ webhookUrl: url, platform })
        });
        if (res.config) {
            webhookConfigCache = res.config;
            renderTeamWebhookConfig(res.config);
        }
        const del = res.delivery || {};
        showToast(del.message || "Webhook dispatched!", !del.delivered);
    } catch (err) {
        showToast("Webhook dispatch failed: " + err.message, true);
    }
}

async function handleCopyPrSummary() {
    try {
        const bundle = await fetchJson("/api/ci-pack/pr-summary");
        notificationBundleCache = bundle;
        await navigator.clipboard.writeText(bundle.githubPrMarkdown || "");
        showToast("Copied GitHub PR Quality Gate Markdown to clipboard!");
    } catch (err) {
        showToast("PR Summary copy failed: " + err.message, true);
    }
}

async function handleSyncGitHubWorkflow() {
    try {
        const res = await fetchJson("/api/ci-pack/sync-workflow", {
            method: "POST",
            body: JSON.stringify({
                defaultBranch: $("ci-wf-branch") ? $("ci-wf-branch").value.trim() : "main",
                defaultTagFilter: $("ci-wf-tags") ? $("ci-wf-tags").value.trim() : "not @pending and not @wip",
                postPrComment: $("ci-wf-pr-comment") ? $("ci-wf-pr-comment").checked : true,
                dispatchWebhookSecret: $("ci-wf-webhook") ? $("ci-wf-webhook").checked : true,
                uploadReportsArtifact: true
            })
        });
        activeCiArtifactId = "github_actions";
        if (res.pack) {
            ciPackCache = res.pack;
            renderCiPack(ciPackCache);
        }
        showToast(res.message || "Saved .github/workflows/qa-pipeline.yml!");
    } catch (err) {
        showToast("Workflow sync failed: " + err.message, true);
    }
}

/* === UNIVERSAL ARCHITECTURE: MULTI-FRAMEWORK CODEGEN, CLOUD GRIDS, IMPORTER & CLOUD BLUEPRINTS === */
async function convertWorkbenchFramework(framework, silent = false) {
    if ($("autopilot-engine-select")) {
        $("autopilot-engine-select").value = codegenFrameworkToEngine(framework);
    }
    if (framework === "java-screenplay") {
        if ($("steps-editor")) {
            $("steps-editor").value = lastJavaStepsBackup
                || "// All steps already exist in Java BDD step definitions.";
        }
        if ($("wb-file-ext")) { $("wb-file-ext").textContent = ".java"; }
        if ($("save-steps-btn")) {
            $("save-steps-btn").classList.remove("hidden");
            $("save-steps-btn").textContent = "Save Step Definitions";
        }
        if ($("wb-codegen-meta")) {
            $("wb-codegen-meta").innerHTML = "Run command: <code>mvn clean verify -Denvironment=firefox</code>";
        }
        if ($("java-highlight-view") && !$("java-highlight-view").classList.contains("hidden")) {
            $("java-highlight-view").innerHTML = highlightJava($("steps-editor").value);
        }
        return;
    }
    try {
        const res = await fetchJson("/api/codegen/convert", {
            method: "POST",
            body: JSON.stringify({
                framework,
                sourceMode: "gherkin",
                gherkin: $("gherkin-editor") ? $("gherkin-editor").value : "",
                targetUrl: $("story-url") ? $("story-url").value : "",
                devContext: $("story-dev-context") ? $("story-dev-context").value : ""
            })
        });
        if ($("steps-editor")) { $("steps-editor").value = res.code; }
        const extMatch = (res.filename || "").match(/(\.spec\.ts|\.cy\.js|\.feature|\.py|\.java)$/);
        const ext = extMatch ? extMatch[1] : "";
        const stem = ext ? res.filename.slice(0, -ext.length) : res.filename;
        if ($("save-step-class") && stem) { $("save-step-class").value = stem; }
        if ($("wb-file-ext")) { $("wb-file-ext").textContent = ext || res.filename; }
        if ($("save-steps-btn")) {
            $("save-steps-btn").classList.remove("hidden");
            $("save-steps-btn").textContent = "Save " + (ext || "Spec") + " Spec";
        }
        if ($("wb-codegen-meta")) {
            $("wb-codegen-meta").innerHTML = `Target: <strong>${escapeHtml(res.frameworkLabel)}</strong> &bull; `
                + `File: <code>${escapeHtml(res.filename)}</code> &bull; Run: <code>${escapeHtml(res.runCommand)}</code>`;
        }
        if ($("java-highlight-view") && !$("java-highlight-view").classList.contains("hidden")) {
            $("java-highlight-view").innerHTML = highlightJava(res.code || "");
        }
        if (!silent) {
            showToast("Generated " + res.frameworkLabel + " code");
        }
    } catch (err) {
        showToast("Codegen error: " + err.message, true);
    }
}

async function convertRecorderCode(framework) {
    try {
        const res = await fetchJson("/api/codegen/convert", {
            method: "POST",
            body: JSON.stringify({
                framework,
                sourceMode: "recorder",
                targetUrl: $("rec-url-input") ? $("rec-url-input").value : ""
            })
        });
        if ($("rec-java-output")) { $("rec-java-output").value = res.code; }
    } catch {
        // Ignore transient conversion errors.
    }
}

async function loadCloudGrids() {
    try {
        cloudGridCache = await fetchJson("/api/cloud-grids");
        renderCloudGrids(cloudGridCache);
    } catch {
        // Ignore.
    }
}

function renderCloudGrids(snap) {
    if (!snap) { return; }
    const provSel = $("grid-provider-select");
    const matSel = $("grid-matrix-select");
    if (provSel) {
        provSel.innerHTML = (snap.providers || []).map(p =>
            `<option value="${escapeHtml(p.id)}" ${p.id === snap.activeProviderId ? "selected" : ""}>${escapeHtml(p.name)}</option>`
        ).join("");
    }
    if (matSel) {
        matSel.innerHTML = (snap.matrices || []).map(m =>
            `<option value="${escapeHtml(m.id)}" ${m.id === snap.activeMatrixId ? "selected" : ""}>${escapeHtml(m.label)}</option>`
        ).join("");
    }
    if ($("grid-hub-input") && snap.customRemoteHubUrl) {
        $("grid-hub-input").value = snap.customRemoteHubUrl;
    }
    const activeProv = (snap.providers || []).find(p => p.id === snap.activeProviderId);
    const credPill = $("grid-cred-pill");
    if (credPill && activeProv) {
        credPill.textContent = activeProv.credentialsConfigured ? "Ready" : "Env Vars Needed";
        credPill.className = "pill " + (activeProv.credentialsConfigured ? "pill-green" : "pill-amber");
        credPill.title = activeProv.statusNote;
    }
    if ($("grid-flags-box")) {
        const note = activeProv ? activeProv.statusNote : "";
        $("grid-flags-box").innerHTML = `<strong>${escapeHtml(note)}</strong><br>CLI Flags: <code>${escapeHtml(snap.resolvedCliFlags)}</code>`;
    }
}

const SAMPLE_PLAYWRIGHT_JUNIT = `<?xml version="1.0" encoding="UTF-8"?>
<testsuite name="Playwright E2E Suite" tests="4" failures="1" time="4.82">
  <testcase classname="checkout.spec.ts" name="standard user completes backpack purchase" time="1.45"/>
  <testcase classname="auth.spec.ts" name="locked user receives explicit error banner" time="0.82"/>
  <testcase classname="catalog.spec.ts" name="sorts inventory by price low to high" time="1.15"/>
  <testcase classname="promo.spec.ts" name="applies expired promo code shows validation error" time="1.40">
    <failure message="Expected locator '[data-test=promo-error]' to be visible"/>
  </testcase>
</testsuite>`;

const SAMPLE_CUCUMBER_JSON = JSON.stringify([
    {
        name: "Shopping Cart Checkout (Cypress/Cucumber)",
        elements: [
            {
                name: "Add item and verify cart badge",
                steps: [{ result: { status: "passed", duration: 420000000 } }]
            },
            {
                name: "Reject empty postal code at checkout",
                steps: [{ result: { status: "passed", duration: 310000000 } }]
            },
            {
                name: "Apply VIP coupon code",
                steps: [{ result: { status: "skipped", duration: 0 } }]
            }
        ]
    }
], null, 2);

async function runUniversalImport(mode, sourceLabel) {
    try {
        const body = mode === "scan-local"
            ? { mode: "scan-local" }
            : { mode: "raw", rawContent: $("imp-raw-input").value, sourceLabel: sourceLabel || "Pasted Report" };
        const res = await fetchJson("/api/reports/universal", {
            method: "POST",
            body: JSON.stringify(body)
        });
        renderUniversalImport(res);
        showToast(res.summary);
    } catch (err) {
        showToast("Import failed: " + err.message, true);
    }
}

function renderUniversalImport(res) {
    if (!res) { return; }
    if ($("imp-format-pill")) {
        $("imp-format-pill").textContent = res.detectedFormat || "Imported";
        $("imp-format-pill").className = "pill pill-indigo";
    }
    if ($("imp-summary-box")) { $("imp-summary-box").textContent = res.summary || ""; }
    if ($("imp-kpi-row")) {
        $("imp-kpi-row").innerHTML = `
            <div class="chaos-kpi"><strong>${res.total}</strong><span>Total Cases</span></div>
            <div class="chaos-kpi"><strong style="color:#22c55e;">${res.passed} (${res.passRatePercent}%)</strong><span>Passed</span></div>
            <div class="chaos-kpi"><strong style="color:#ef4444;">${res.failed}</strong><span>Failed</span></div>
            <div class="chaos-kpi"><strong style="color:#f59e0b;">${res.skipped}</strong><span>Skipped</span></div>
        `;
    }
    const wrap = $("imp-table-wrap");
    if (!wrap) { return; }
    const cases = res.cases || [];
    if (!cases.length) {
        wrap.innerHTML = `<div class="empty-state">No test cases found in report.</div>`;
        return;
    }
    const rows = cases.map(c => {
        const cls = c.status === "PASSED" ? "pill-green" : (c.status === "FAILED" ? "pill-red" : "pill-amber");
        return `
            <tr>
                <td><span class="pill ${cls}">${escapeHtml(c.status)}</span></td>
                <td><code>${escapeHtml(c.suite)}</code></td>
                <td><strong>${escapeHtml(c.name)}</strong>${c.failureMessage ? `<div class="feature-meta" style="color:#f87171;margin:2px 0 0;">${escapeHtml(c.failureMessage)}</div>` : ""}</td>
                <td>${c.durationSeconds}s</td>
            </tr>
        `;
    }).join("");
    wrap.innerHTML = `<table class="data-table">
        <thead><tr><th>Status</th><th>Suite / File</th><th>Test Case</th><th>Duration</th></tr></thead>
        <tbody>${rows}</tbody></table>`;
}

async function loadCloudBlueprints() {
    try {
        cloudBlueprintsCache = await fetchJson("/api/cloud-blueprints");
        renderCloudBlueprints(cloudBlueprintsCache);
    } catch {
        // Ignore.
    }
}

function renderCloudBlueprints(pack) {
    if (!pack) { return; }
    if ($("bp-count-pill")) {
        $("bp-count-pill").textContent = `${pack.totalBlueprints} Blueprints (${pack.savedCount} in Repo)`;
    }
    const grid = $("bp-cards-grid");
    if (!grid) { return; }
    const list = pack.blueprints || [];
    grid.innerHTML = list.map(b => `
        <div class="ci-artifact-card ${b.id === activeBlueprintId ? "active" : ""}" data-bp-id="${escapeHtml(b.id)}">
            <div style="display:flex; justify-content:space-between; align-items:center; margin-bottom:6px;">
                <strong>${escapeHtml(b.title)}</strong>
                <span class="pill ${b.savedInRepo ? "pill-green" : "pill-indigo"}">${b.savedInRepo ? "In Repo" : escapeHtml(b.category)}</span>
            </div>
            <div class="feature-meta" style="margin:0 0 4px;"><code>${escapeHtml(b.targetPath)}</code></div>
            <div class="feature-meta" style="margin:0;">${escapeHtml(b.description)}</div>
        </div>
    `).join("");

    grid.querySelectorAll(".ci-artifact-card").forEach(card => {
        card.addEventListener("click", () => {
            activeBlueprintId = card.dataset.bpId;
            renderCloudBlueprints(pack);
        });
    });

    const sel = list.find(b => b.id === activeBlueprintId) || list[0];
    if (sel) {
        if ($("bp-preview-title")) { $("bp-preview-title").textContent = `${sel.title} — ${sel.targetPath}`; }
        if ($("bp-preview-editor")) { $("bp-preview-editor").value = sel.content || ""; }
    }
}

/* === POLYGLOT MULTI-FRAMEWORK ENGINE RUNNER === */
function switchRunnerView(viewKey) {
    document.querySelectorAll(".runner-subtab-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.runnerView === viewKey);
    });
    document.querySelectorAll(".runner-subview").forEach(panel => {
        panel.classList.toggle("hidden", panel.id !== "runner-view-" + viewKey);
    });
    const layoutBar = $("exec-layout-bar");
    if (layoutBar) {
        layoutBar.classList.toggle("hidden", viewKey !== "java");
    }
    if (viewKey === "polyglot") {
        loadPolyglotStatus();
    } else if ((activeExecLayout === "hybrid" || activeExecLayout === "canvas") && window.AegisNodeCanvas) {
        setTimeout(() => window.AegisNodeCanvas.redraw(), 60);
    }
}

async function loadPolyglotStatus() {
    try {
        polyglotStatusCache = await fetchJson("/api/polyglot/status");
        renderPolyglotRunner(polyglotStatusCache);
    } catch {
        // Ignore transient polling errors.
    }
}

function renderPolyglotRunner(status) {
    if (!status) { return; }
    const pill = $("poly-status-pill");
    if (pill) {
        pill.textContent = status.running
            ? `${status.action}: ${status.engineId}...`
            : (status.exitCode === 0 ? "Ready" : `Exit ${status.exitCode}`);
        pill.className = "pill " + (status.running
            ? "pill-indigo" : (status.exitCode === 0 ? "pill-green" : "pill-amber"));
    }
    const prereqEl = $("poly-prereq-strip");
    if (prereqEl && Array.isArray(status.prerequisites)) {
        prereqEl.innerHTML = status.prerequisites.map(p => `
            <span class="kpi-chip" title="${escapeHtml(p.installed ? p.version : "Install: " + p.installHint)}">
                ${escapeHtml(p.tool)} <strong style="color:${p.installed ? "#22c55e" : "#f59e0b"};">${p.installed ? "✓" : "Missing"}</strong>
            </span>
        `).join("");
    }
    const allReady = (status.engines || []).length > 0 && (status.engines || []).every(e => e.runtimeReady);
    if ($("poly-install-all-btn")) {
        $("poly-install-all-btn").disabled = !!status.running;
        $("poly-install-all-btn").textContent = status.running && status.engineId === "all"
            ? "Installing All Engines..."
            : (allReady ? "Re-verify All Engines" : "Setup All Engines (1-Click)");
    }
    const grid = $("poly-engines-grid");
    const engines = status.engines || [];
    if (grid) {
        grid.innerHTML = engines.map(e => `
            <div class="ci-artifact-card ${e.id === selectedPolyEngine ? "active" : ""}" data-poly-eng="${escapeHtml(e.id)}" style="text-align:left;">
                <div style="display:flex; justify-content:space-between; align-items:center; gap:6px; margin-bottom:4px;">
                    <strong style="font-size:12.5px;">${escapeHtml(e.label)}</strong>
                    <span class="pill ${e.runtimeReady ? "pill-green" : "pill-amber"}">${e.runtimeReady ? "READY" : "INSTALL"}</span>
                </div>
                <div class="feature-meta" style="margin:0;"><code>${escapeHtml(e.specDir)}/</code> &bull; ${(e.specFiles || []).length} spec(s)</div>
            </div>
        `).join("");
        grid.querySelectorAll("[data-poly-eng]").forEach(card => {
            card.addEventListener("click", () => {
                selectedPolyEngine = card.dataset.polyEng;
                renderPolyglotRunner(polyglotStatusCache);
            });
        });
    }

    const active = engines.find(e => e.id === selectedPolyEngine) || engines[0];
    if (active) {
        const sel = $("poly-spec-select");
        if (sel) {
            const prev = sel.value;
            const opts = [`<option value="">All Specs in ${escapeHtml(active.specDir)}/</option>`]
                .concat((active.specFiles || []).map(f =>
                    `<option value="${escapeHtml(f)}" ${f === prev ? "selected" : ""}>${escapeHtml(f)}</option>`));
            sel.innerHTML = opts.join("");
        }
        if ($("poly-install-btn")) {
            $("poly-install-btn").classList.toggle("hidden", active.runtimeReady);
            $("poly-install-btn").disabled = !!status.running;
            $("poly-install-btn").textContent = `Install ${active.language} Runtime`;
        }
        if ($("poly-run-btn")) {
            $("poly-run-btn").disabled = !!status.running;
            $("poly-run-btn").textContent = `Run ${active.label}`;
        }
        if ($("poly-stop-btn")) { $("poly-stop-btn").disabled = !status.running; }
        if ($("poly-summary-box")) {
            const rpt = status.latestReport;
            $("poly-summary-box").innerHTML = status.running
                ? `<strong>${escapeHtml(status.statusMessage)}</strong>`
                : (rpt && status.engineId === active.id
                    ? `<strong>${escapeHtml(rpt.summary)}</strong>`
                    : `${escapeHtml(active.statusDetail)}<br>CLI: <code>${escapeHtml(active.installCommand)}</code>`);
        }
    }

    const con = $("poly-console");
    if (con && status.logs && status.logs.length) {
        con.textContent = status.logs.join("\n");
        con.scrollTop = con.scrollHeight;
    }

    if (status.running && !polyPollTimer) {
        polyPollTimer = setInterval(loadPolyglotStatus, 1000);
    } else if (!status.running && polyPollTimer) {
        clearInterval(polyPollTimer);
        polyPollTimer = null;
    }
    syncUnifiedEngineSelector();
}

async function triggerPolyglotAction(endpoint) {
    try {
        const specFile = $("poly-spec-select") ? $("poly-spec-select").value : "";
        const status = await fetchJson(endpoint, {
            method: "POST",
            body: JSON.stringify({ framework: selectedPolyEngine, specFile })
        });
        polyglotStatusCache = status;
        renderPolyglotRunner(status);
        showToast(status.statusMessage);
    } catch (err) {
        showToast("Polyglot error: " + err.message, true);
    }
}

/* === REQUIREMENTS TRACEABILITY MATRIX (RTM) === */
let rtmTimeframeFilter = "today";

async function loadRtmMatrix() {
    try {
        rtmCache = await fetchJson(`/api/rtm?timeframe=${encodeURIComponent(rtmTimeframeFilter)}`);
        renderRtmMatrix(rtmCache);
    } catch (err) {
        showToast("Failed to load RTM: " + err.message, true);
    }
}

function renderRtmMatrix(rtm) {
    if (!rtm) { return; }
    const tfKey = rtm.timeframe || rtmTimeframeFilter || "today";
    if ($("rtm-export-csv-link")) {
        $("rtm-export-csv-link").href = `/api/rtm/export?format=csv&timeframe=${encodeURIComponent(tfKey)}`;
    }
    if ($("rtm-export-html-link")) {
        $("rtm-export-html-link").href = `/api/rtm/export?format=html&timeframe=${encodeURIComponent(tfKey)}`;
    }
    const tfBar = $("rtm-timeframe-bar");
    if (tfBar && Array.isArray(rtm.timeframeBreakdown) && rtm.timeframeBreakdown.length) {
        tfBar.innerHTML = rtm.timeframeBreakdown.map(b => {
            const activeCls = b.key === tfKey ? " active" : "";
            const stat = b.runCount > 0
                ? `${b.runCount} run${b.runCount === 1 ? "" : "s"} &bull; ${b.passRatePercent}% pass`
                : "No runs";
            return `<button type="button" class="rtm-tf-card${activeCls}" data-rtm-tf="${escapeHtml(b.key)}">
                <strong>${escapeHtml(b.label)}</strong>
                <span>${stat}</span>
            </button>`;
        }).join("");
        tfBar.querySelectorAll(".rtm-tf-card").forEach(btn => {
            btn.addEventListener("click", () => {
                rtmTimeframeFilter = btn.dataset.rtmTf || "all";
                loadRtmMatrix();
            });
        });
    }
    if ($("rtm-kpi-row")) {
        const tfLabel = rtm.timeframeLabel || "All Time";
        $("rtm-kpi-row").innerHTML = `
            <div class="chaos-kpi"><strong>${rtm.totalRequirements}</strong><span>Total Requirements (${escapeHtml(tfLabel)})</span></div>
            <div class="chaos-kpi"><strong style="color:#22c55e;">${rtm.verifiedPassed}</strong><span>Verified Passed &bull; ${rtm.runsInPeriod || 0} run(s)</span></div>
            <div class="chaos-kpi"><strong style="color:${rtm.failedOrBroken ? "#ef4444" : "#22c55e"};">${rtm.failedOrBroken}</strong><span>Failed (Action Req)</span></div>
            <div class="chaos-kpi"><strong style="color:#38bdf8;">${rtm.coveragePercent}%</strong><span>Period Coverage</span></div>
        `;
    }
    const wrap = $("rtm-table-wrap");
    if (!wrap) { return; }
    const q = ($("rtm-search-input") ? $("rtm-search-input").value : "").trim().toLowerCase();
    const rows = (rtm.rows || []).filter(r => {
        if (rtmScopeFilter === "EXECUTED" && r.latestResult !== "PASSED" && r.latestResult !== "FAILED") {
            return false;
        }
        if (rtmScopeFilter === "PASSED" && r.latestResult !== "PASSED") {
            return false;
        }
        if (rtmScopeFilter === "FAILED" && r.latestResult !== "FAILED") {
            return false;
        }
        if (rtmScopeFilter === "NOT_RUN" && r.latestResult !== "NOT_RUN" && r.latestResult !== "PENDING") {
            return false;
        }
        return !q
            || r.requirementId.toLowerCase().includes(q)
            || r.featureTitle.toLowerCase().includes(q)
            || r.scenarioTitle.toLowerCase().includes(q)
            || r.sprintStage.toLowerCase().includes(q)
            || r.latestResult.toLowerCase().includes(q);
    });
    if (!rows.length) {
        wrap.innerHTML = `<div class="empty-state">No matching requirements found for ${escapeHtml(rtm.timeframeLabel || "this timeframe")}.</div>`;
        return;
    }
    const body = rows.map(r => {
        const cls = r.latestResult === "PASSED" ? "pill-green"
            : (r.latestResult === "FAILED" ? "pill-red"
                : (r.latestResult === "PENDING" ? "pill-amber" : "pill-muted"));
        const periodInfo = r.runsInPeriod > 0
            ? `${r.passRatePercent}% (${r.passesInPeriod}/${r.runsInPeriod})`
            : "—";
        const lastRun = r.lastExecutedAt
            ? escapeHtml(r.lastExecutedAt.replace("T", " ").slice(0, 19))
            : "—";
        return `
            <tr>
                <td><code>${escapeHtml(r.requirementId)}</code></td>
                <td><strong>${escapeHtml(r.featureTitle)}</strong><div class="feature-meta" style="margin:0;">${escapeHtml(r.capability)}</div></td>
                <td>${escapeHtml(r.scenarioTitle)}</td>
                <td>${escapeHtml(r.sprintStage)}</td>
                <td><span class="pill ${cls}">${escapeHtml(r.latestResult)}</span></td>
                <td>${escapeHtml(periodInfo)}</td>
                <td style="white-space:nowrap; font-size:11.5px; color:var(--muted);">${lastRun}</td>
                <td><span class="pill pill-indigo">${escapeHtml(r.complianceStatus)}</span></td>
            </tr>
        `;
    }).join("");
    wrap.innerHTML = `
        <table class="data-table">
            <thead><tr><th>Req ID</th><th>Feature</th><th>Scenario</th><th>Sprint Stage</th><th>Result</th><th>Period Pass Rate</th><th>Last Run (UTC)</th><th>Compliance</th></tr></thead>
            <tbody>${body}</tbody>
        </table>
    `;
}

/* === TEST QUALITY & MUTATION READINESS AUDITOR === */
async function loadTestQualityAudit() {
    try {
        const report = await fetchJson("/api/quality-audit");
        renderTestQualityAudit(report);
    } catch {
        // Ignore transient errors.
    }
}

function renderTestQualityAudit(report) {
    if (!report) { return; }
    const badge = $("tqa-grade-badge");
    if (badge) {
        badge.textContent = report.grade || "--";
        badge.className = "labs-grade-badge " + (report.overallScore >= 80
            ? "grade-good" : (report.overallScore >= 60 ? "grade-mid" : "grade-bad"));
    }
    if ($("tqa-summary-text")) { $("tqa-summary-text").textContent = report.summary || ""; }
    if ($("tqa-counters")) {
        $("tqa-counters").innerHTML = `
            <span class="pill pill-indigo">Score: ${report.overallScore}/100</span>
            <span class="pill pill-green">${report.totalAssertionsFound} Assertions</span>
            <span class="pill pill-muted">${report.featuresAnalyzed} Features • ${report.stepFilesAnalyzed} Step Files</span>
            <span class="pill ${report.highIssues > 0 ? "pill-red" : "pill-green"}">${report.highIssues} High</span>
            <span class="pill ${report.mediumIssues > 0 ? "pill-amber" : "pill-muted"}">${report.mediumIssues} Medium</span>
        `;
    }
    const fWrap = $("tqa-features-table");
    if (fWrap) {
        const rows = (report.featureScores || []).map(f => {
            const cls = f.strengthScore >= 85 ? "pill-green" : (f.strengthScore >= 65 ? "pill-amber" : "pill-red");
            return `
                <tr>
                    <td><code>${escapeHtml(f.featureFile.replace("src/test/resources/features/", ""))}</code></td>
                    <td>${f.scenarioCount}</td>
                    <td>${f.assertionSteps}</td>
                    <td>${f.hasNegativeCoverage ? "Yes" : "Happy-only"}</td>
                    <td><span class="pill ${cls}">${f.strengthScore}%</span></td>
                </tr>
            `;
        }).join("");
        fWrap.innerHTML = `<table class="data-table">
            <thead><tr><th>Feature</th><th>Scen.</th><th>Thens</th><th>Negatives</th><th>Strength</th></tr></thead>
            <tbody>${rows}</tbody></table>`;
    }
    const iWrap = $("tqa-issues-list");
    if (iWrap) {
        const issues = report.issues || [];
        iWrap.innerHTML = issues.length ? issues.map(i => {
            const cls = i.severity === "HIGH" ? "pill-red" : (i.severity === "MEDIUM" ? "pill-amber" : "pill-indigo");
            return `
                <div class="rec-action-row" style="grid-template-columns:72px 1fr;">
                    <span class="pill ${cls}">${escapeHtml(i.severity)}</span>
                    <div>
                        <div><strong>${escapeHtml(i.category)}</strong> — ${escapeHtml(i.message)}</div>
                        <div class="feature-meta" style="margin:2px 0 0;">${escapeHtml(i.file)} &bull; Fix: ${escapeHtml(i.suggestion)}</div>
                    </div>
                </div>
            `;
        }).join("") : `<div class="empty-state">Zero hardening issues found — strong assertion coverage across the suite!</div>`;
    }
}

/* === API CONTRACT DRIFT TESTER === */
const CONTRACT_PRESETS = {
    studio: {
        url: "__SELF_WORKSPACE__",
        status: 200,
        contentType: "application/json",
        schema: JSON.stringify({
            features: "array",
            stepPatterns: "array",
            sprintStages: "array",
            "latestRun.total": "number"
        }, null, 2),
        sample: ""
    },
    valid: {
        url: "https://api.saucedemo.example/v1/orders/ORD-104",
        status: 200,
        contentType: "application/json",
        schema: JSON.stringify({
            orderId: "string",
            status: "string",
            total: "number",
            "customer.postalCode": "string",
            items: "array"
        }, null, 2),
        sample: JSON.stringify({
            orderId: "ORD-104",
            status: "CONFIRMED",
            total: 32.39,
            customer: { firstName: "Sarah", postalCode: "90210" },
            items: [{ sku: "backpack", qty: 1 }]
        }, null, 2)
    },
    drift: {
        url: "https://api.saucedemo.example/v1/orders/ORD-104",
        status: 200,
        contentType: "application/json",
        schema: JSON.stringify({
            orderId: "string",
            status: "string",
            total: "number",
            "customer.postalCode": "string",
            items: "array"
        }, null, 2),
        sample: JSON.stringify({
            orderId: 104,
            status: "CONFIRMED",
            total: "$32.39",
            customer: { firstName: "Sarah" }
        }, null, 2)
    }
};

async function runApiContractValidation() {
    const btn = $("ct-validate-btn");
    if (btn) { btn.disabled = true; btn.textContent = "Validating..."; }
    try {
        const schemaObj = JSON.parse($("ct-schema-input").value || "{}");
        const res = await fetchJson("/api/contracts/validate", {
            method: "POST",
            body: JSON.stringify({
                endpointUrl: $("ct-url-input").value.trim(),
                expectedStatus: Number($("ct-status-input").value) || 200,
                expectedContentType: $("ct-contenttype-input").value.trim(),
                requiredFields: schemaObj,
                sampleJsonOverride: $("ct-sample-input").value.trim()
            })
        });
        const pill = $("ct-verdict-pill");
        if (pill) {
            pill.textContent = res.verdict;
            pill.className = "pill " + (res.driftChecks === 0 ? "pill-green" : "pill-red");
        }
        if ($("ct-summary-box")) { $("ct-summary-box").textContent = res.summary; }
        const wrap = $("ct-results-table");
        if (wrap) {
            const rows = (res.checks || []).map(c => `
                <tr>
                    <td><span class="pill ${c.status === "MATCH" ? "pill-green" : "pill-red"}">${escapeHtml(c.status)}</span></td>
                    <td><code>${escapeHtml(c.field)}</code></td>
                    <td>${escapeHtml(c.expected)}</td>
                    <td>${escapeHtml(c.actual)}</td>
                    <td>${escapeHtml(c.detail)}</td>
                </tr>
            `).join("");
            wrap.innerHTML = `<table class="data-table">
                <thead><tr><th>Status</th><th>Field / Header</th><th>Expected</th><th>Actual</th><th>Detail</th></tr></thead>
                <tbody>${rows}</tbody></table>`;
        }
    } catch (err) {
        showToast("Contract check error: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = "Validate API Contract"; }
    }
}

/* === EXPLORATORY TESTING CHARTER & NOTEBOOK === */
async function loadExploratorySession() {
    try {
        const session = await fetchJson("/api/exploratory");
        renderExploratorySession(session);
    } catch {
        // Ignore.
    }
}

function renderExploratorySession(session) {
    if (!session) { return; }
    if ($("exp-title-input") && !$("exp-title-input").value) { $("exp-title-input").value = session.title || ""; }
    if ($("exp-mission-input") && !$("exp-mission-input").value) { $("exp-mission-input").value = session.mission || ""; }
    if ($("exp-tester-input") && session.testerName) { $("exp-tester-input").value = session.testerName; }
    const listEl = $("exp-notes-list");
    if (!listEl) { return; }
    const notes = session.notes || [];
    if (!notes.length) {
        listEl.innerHTML = `<div class="empty-state">No exploratory notes yet. Log a BUG, RISK, UX, or QUESTION observation above!</div>`;
        return;
    }
    listEl.innerHTML = notes.map(n => {
        const cls = n.category === "BUG" ? "pill-red"
            : (n.category === "RISK" ? "pill-amber" : "pill-indigo");
        return `
            <div class="rec-action-row" style="grid-template-columns:80px 1fr auto;">
                <span class="pill ${cls}">${escapeHtml(n.category)}</span>
                <div>
                    <div><strong>${escapeHtml(n.area)}</strong> — ${escapeHtml(n.note)}</div>
                    <div class="feature-meta" style="margin:0;">${escapeHtml(n.timestamp)}</div>
                </div>
                <button type="button" class="chip exp-del-note" data-note-id="${escapeHtml(n.id)}">&times;</button>
            </div>
        `;
    }).join("");
    listEl.querySelectorAll(".exp-del-note").forEach(btn => {
        btn.addEventListener("click", async () => {
            const updated = await fetchJson("/api/exploratory", {
                method: "POST",
                body: JSON.stringify({ action: "delete", noteId: btn.dataset.noteId })
            });
            renderExploratorySession(updated);
        });
    });
}

function toggleExploratoryTimer() {
    const btn = $("exp-timer-toggle-btn");
    if (expCountdownTimer) {
        clearInterval(expCountdownTimer);
        expCountdownTimer = null;
        if (btn) { btn.textContent = "Resume Timer"; }
        return;
    }
    if (btn) { btn.textContent = "Pause Timer"; }
    expCountdownTimer = setInterval(() => {
        if (expRemainingSecs > 0) {
            expRemainingSecs--;
            if ($("exp-timer-pill")) {
                $("exp-timer-pill").textContent = formatDuration(expRemainingSecs);
            }
        } else {
            clearInterval(expCountdownTimer);
            expCountdownTimer = null;
            showToast("Exploratory charter timebox complete! Convert your notes to Gherkin & tickets.");
        }
    }, 1000);
}

/* === EXECUTIVE GO / NO-GO RELEASE WALLBOARD === */
function openWallboard() {
    const backdrop = $("wallboard-backdrop");
    if (!backdrop) { return; }
    backdrop.classList.remove("hidden");
    refreshWallboard();
    if (wallboardTimer) { clearInterval(wallboardTimer); }
    wallboardTimer = setInterval(() => {
        if ($("wb-autorefresh-cb") && $("wb-autorefresh-cb").checked) {
            refreshWallboard();
        }
    }, 10000);
}

function closeWallboard() {
    if (wallboardTimer) {
        clearInterval(wallboardTimer);
        wallboardTimer = null;
    }
    if ($("wallboard-backdrop")) {
        $("wallboard-backdrop").classList.add("hidden");
    }
    if (document.fullscreenElement) {
        document.exitFullscreen().catch(() => {});
    }
}

async function refreshWallboard() {
    try {
        const wb = await fetchJson("/api/wallboard");
        const hero = $("wb-hero-banner");
        if (hero) {
            hero.className = "wb-hero " + (wb.decision === "GO FOR RELEASE"
                ? "wb-go" : (wb.decision === "CONDITIONAL GO" ? "wb-cond" : "wb-nogo"));
        }
        if ($("wb-decision-text")) { $("wb-decision-text").textContent = wb.decision; }
        if ($("wb-headline-text")) { $("wb-headline-text").textContent = wb.headline; }
        if ($("wb-score-val")) { $("wb-score-val").textContent = wb.readinessScore; }
        if ($("wb-env-subtitle")) {
            $("wb-env-subtitle").textContent = `Environment: ${wb.environmentName} (${wb.environmentUrl})`;
        }
        if ($("wb-footer-meta")) {
            $("wb-footer-meta").textContent = `Last updated: ${wb.updatedAt}`;
        }
        const grid = $("wb-signals-grid");
        if (grid) {
            grid.innerHTML = (wb.signals || []).map(s => {
                const sigCls = s.status === "GREEN" ? "wb-sig-green"
                    : (s.status === "AMBER" ? "wb-sig-amber" : "wb-sig-red");
                const pillCls = s.status === "GREEN" ? "pill-green"
                    : (s.status === "AMBER" ? "pill-amber" : "pill-red");
                return `
                    <div class="wb-card ${sigCls}">
                        <div class="wb-card-top">
                            <strong>${escapeHtml(s.title)}</strong>
                            <span class="pill ${pillCls}">${escapeHtml(s.status)}</span>
                        </div>
                        <div class="wb-card-val">${escapeHtml(s.value)}</div>
                        <div class="feature-meta" style="margin:0;">${escapeHtml(s.detail)}</div>
                    </div>
                `;
            }).join("");
        }
    } catch (err) {
        showToast("Wallboard refresh error: " + err.message, true);
    }
}

function escapeHtml(value) {
    return String(value ?? "")
        .replace(/&/g, "&amp;")
        .replace(/</g, "&lt;")
        .replace(/>/g, "&gt;")
        .replace(/"/g, "&quot;")
        .replace(/'/g, "&#39;");
}

async function loadJiraEnvStatus() {
    try {
        const st = await fetchJson("/api/import/jira/status");
        if (st.envConfigured) {
            if ($("jira-base-url") && !$("jira-base-url").value) { $("jira-base-url").value = st.envBaseUrl || ""; }
            if ($("jira-email") && !$("jira-email").value) { $("jira-email").value = st.envEmail || ""; }
            if ($("jira-env-hint")) {
                $("jira-env-hint").textContent = `Environment Jira credentials detected (${st.envBaseUrl}). Token is read securely from JIRA_API_TOKEN.`;
            }
        }
    } catch {
        // Non-blocking
    }
}

function openStoryImportDrawer(tabKey) {
    const drawer = $("story-import-drawer");
    if (drawer) { drawer.open = true; }
    switchStoryImportTab(tabKey || "excel");
}

function switchStoryImportTab(tabKey) {
    document.querySelectorAll("#story-import-source-tabs .seg-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.importTab === tabKey);
    });
    if ($("import-pane-excel")) { $("import-pane-excel").classList.toggle("hidden", tabKey !== "excel"); }
    if ($("import-pane-jira")) { $("import-pane-jira").classList.toggle("hidden", tabKey !== "jira"); }
}

async function handleExcelUploadValidate() {
    const input = $("excel-file-input");
    const file = input && input.files && input.files[0];
    if (!file) {
        showToast("Choose an Excel (.xlsx) or CSV file first (or download the sample template).", true);
        return;
    }
    const btn = $("excel-upload-validate-btn");
    btn.disabled = true;
    btn.textContent = "Validating upload...";
    try {
        const b64 = await new Promise((resolve, reject) => {
            const reader = new FileReader();
            reader.onload = () => resolve(String(reader.result || ""));
            reader.onerror = () => reject(new Error("Could not read file from browser."));
            reader.readAsDataURL(file);
        });
        const report = await fetchJson("/api/import/spreadsheet", {
            method: "POST",
            body: JSON.stringify({ filename: file.name, contentBase64: b64 })
        });
        renderImportValidationReport(report);
        showToast(`Upload validated: ${report.validCount} valid, ${report.warningCount} warning(s), ${report.invalidCount} invalid.`);
    } catch (err) {
        showToast("Upload validation error: " + err.message, true);
    } finally {
        btn.disabled = false;
        btn.textContent = "Validate & Preview Upload";
    }
}

async function handleJiraAction(action, demoMode = false) {
    const payload = {
        action,
        baseUrl: $("jira-base-url") ? $("jira-base-url").value.trim() : "",
        email: $("jira-email") ? $("jira-email").value.trim() : "",
        apiToken: $("jira-api-token") ? $("jira-api-token").value.trim() : "",
        mode: $("jira-query-mode") ? $("jira-query-mode").value : "key",
        query: $("jira-query-input") ? $("jira-query-input").value.trim() : "",
        demoMode
    };
    const btn = demoMode ? $("jira-demo-btn") : (action === "test" ? $("jira-test-conn-btn") : $("jira-fetch-btn"));
    const orig = btn ? btn.textContent : "";
    if (btn) { btn.disabled = true; btn.textContent = action === "test" ? "Testing..." : "Fetching..."; }
    try {
        const report = await fetchJson("/api/import/jira", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        renderImportValidationReport(report);
        if (report.overallStatus === "FAILED") {
            showToast("Jira check flagged errors — see validation checklist below.", true);
        } else if (action === "test") {
            showToast("Jira connection & credentials verified!");
        } else {
            showToast(`Fetched & validated ${report.totalRows} Jira ticket(s)!`);
        }
    } catch (err) {
        showToast("Jira request failed: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = orig; }
    }
}

let lastImportStories = [];

function setImportDrawerPill(label, variant) {
    const pill = $("import-drawer-pill");
    if (!pill) { return; }
    const variantCls = variant ? (" import-cta-" + variant) : "";
    pill.className = "import-cta-btn" + variantCls;
    const labelEl = $("import-drawer-pill-label");
    if (labelEl) {
        labelEl.textContent = label;
    } else {
        pill.textContent = label;
    }
}

function renderImportValidationReport(report) {
    const box = $("story-import-validation");
    if (!box || !report) { return; }
    box.classList.remove("hidden");

    const badge = $("import-overall-badge");
    const statusMap = {
        PASSED: { cls: "pill-green", cta: "green", txt: "VALIDATED — READY" },
        PARTIAL: { cls: "pill-amber", cta: "amber", txt: "VALIDATED WITH WARNINGS" },
        FAILED: { cls: "pill-red", cta: "red", txt: "VALIDATION FAILED" }
    };
    const st = statusMap[report.overallStatus] || { cls: "pill-muted", cta: "", txt: report.overallStatus };
    if (badge) { badge.className = "pill " + st.cls; badge.textContent = st.txt; }
    setImportDrawerPill(
        report.totalRows ? `${report.validCount}/${report.totalRows} Ready` : st.txt,
        st.cta
    );
    if ($("import-meta-text")) {
        const bytesInfo = report.fileSizeBytes ? ` • ${report.fileSizeBytes} bytes` : "";
        const shaInfo = report.checksumShort ? ` • SHA-256 ${report.checksumShort}` : "";
        $("import-meta-text").textContent = `${report.sourceLabel}${bytesInfo}${shaInfo}`;
    }

    const checksEl = $("import-checks-list");
    if (checksEl) {
        checksEl.innerHTML = (report.checks || []).map(c => {
            const pCls = c.status === "PASS" ? "pill-green" : (c.status === "WARN" ? "pill-amber" : "pill-red");
            return `<div class="rec-action-row" style="grid-template-columns:72px 220px 1fr;">
                <span class="pill ${pCls}">${escapeHtml(c.status)}</span>
                <strong>${escapeHtml(c.name)}</strong>
                <span>${escapeHtml(c.detail)}</span>
            </div>`;
        }).join("");
    }

    const wrap = $("import-stories-table-wrap");
    if (!wrap) { return; }
    const stories = report.stories || [];
    lastImportStories = stories;
    const loadAllBtn = $("import-load-all-btn");
    const autoAllBtn = $("import-autopilot-all-btn");
    if (!stories.length) {
        wrap.innerHTML = "";
        if (loadAllBtn) { loadAllBtn.classList.add("hidden"); }
        if (autoAllBtn) { autoAllBtn.classList.add("hidden"); }
        return;
    }
    const rowsHtml = stories.map((s, idx) => {
        const pillCls = s.validationStatus === "VALID" ? "pill-green"
            : (s.validationStatus === "WARNING" ? "pill-amber" : "pill-red");
        const issuesHtml = (s.issues || []).length
            ? `<div class="feature-meta" style="margin:3px 0 0; color:${s.validationStatus === "INVALID" ? "var(--danger)" : "#f59e0b"};">${s.issues.map(escapeHtml).join(" • ")}</div>`
            : `<div class="feature-meta" style="margin:3px 0 0; color:#22c55e;">All required fields &amp; ACs verified</div>`;
        const isInvalid = s.validationStatus === "INVALID";
        const disabledAttr = isInvalid ? "disabled" : "";
        const checkedAttr = s.validationStatus === "VALID" ? "checked" : "";
        return `<tr>
            <td style="text-align:center;"><input type="checkbox" class="import-row-check" data-idx="${idx}" ${checkedAttr} ${disabledAttr}></td>
            <td><code>${escapeHtml(s.storyId)}</code><div class="feature-meta" style="margin:0;">Row ${s.rowNumber}</div></td>
            <td><strong>${escapeHtml(s.title)}</strong>${issuesHtml}</td>
            <td><code>${escapeHtml(s.targetUrl || "(active URL)")}</code><div class="feature-meta" style="margin:0;">${escapeHtml(s.sourceStatus || s.stage)}</div></td>
            <td><span class="pill ${pillCls}">${escapeHtml(s.validationStatus)}</span></td>
            <td style="white-space:nowrap;">
                <button type="button" class="btn btn-secondary btn-sm import-load-btn" data-idx="${idx}" ${disabledAttr}>Load</button>
                <button type="button" class="btn btn-success btn-sm import-autopilot-btn" data-idx="${idx}" ${disabledAttr}>Autopilot</button>
            </td>
        </tr>`;
    }).join("");
    wrap.innerHTML = `<table class="data-table">
        <thead><tr>
            <th style="width:36px;text-align:center;"><input type="checkbox" id="import-select-all" checked title="Select all valid rows"></th>
            <th>Story ID</th><th>Summary &amp; Validation Notes</th><th>Target / Status</th><th>Check</th><th>Action</th>
        </tr></thead>
        <tbody>${rowsHtml}</tbody>
    </table>`;

    const updateBatchButtons = () => {
        const selected = getSelectedImportStories();
        const n = selected.length;
        if (loadAllBtn) {
            loadAllBtn.classList.remove("hidden");
            loadAllBtn.disabled = n === 0;
            loadAllBtn.textContent = `Load Selected into Workbench (${n})`;
        }
        if (autoAllBtn) {
            autoAllBtn.classList.remove("hidden");
            autoAllBtn.disabled = n === 0;
            autoAllBtn.textContent = `Autopilot Selected (${n})`;
        }
    };

    const selectAll = $("import-select-all");
    if (selectAll) {
        selectAll.addEventListener("change", () => {
            wrap.querySelectorAll(".import-row-check:not(:disabled)").forEach(cb => {
                cb.checked = selectAll.checked;
            });
            updateBatchButtons();
        });
    }
    wrap.querySelectorAll(".import-row-check").forEach(cb => cb.addEventListener("change", updateBatchButtons));
    updateBatchButtons();

    const applyStoryToForm = (s) => {
        if ($("story-id")) { $("story-id").value = s.storyId || ""; }
        if ($("story-url") && s.targetUrl) { $("story-url").value = s.targetUrl; }
        if ($("story-capability") && s.capability) { $("story-capability").value = s.capability; }
        if ($("story-stage") && s.stage) { $("story-stage").value = s.stage; }
        if ($("story-input")) { $("story-input").value = s.acceptanceCriteria || ""; }
        showToast(`Loaded ${s.storyId} into Story-to-Gherkin Workbench!`);
    };

    wrap.querySelectorAll(".import-load-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const s = stories[Number(btn.dataset.idx)];
            if (s) {
                applyStoryToForm(s);
                $("story-form").scrollIntoView({ behavior: "smooth", block: "start" });
            }
        });
    });
    wrap.querySelectorAll(".import-autopilot-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const s = stories[Number(btn.dataset.idx)];
            if (s) {
                openAutopilotConfigModal({
                    subtitle: `Ready to Autopilot ${s.storyId}: "${s.title}"`,
                    onConfirm: (opts) => {
                        applyStoryToForm(s);
                        if ($("autopilot-engine-select")) { $("autopilot-engine-select").value = opts.engine; }
                        handleAutopilotRun(opts);
                    }
                });
            }
        });
    });
}

let pendingAutopilotConfirm = null;
let selectedModalEngine = "playwright-ts";

function openAutopilotConfigModal({ subtitle, defaultEngine, onConfirm }) {
    const backdrop = $("autopilot-modal-backdrop");
    if (!backdrop) {
        if (onConfirm) {
            onConfirm({
                engine: defaultEngine
                    || ($("autopilot-engine-select") ? $("autopilot-engine-select").value : "playwright-ts"),
                analystMode: "runtime-auto",
                maxAnalysts: 3
            });
        }
        return;
    }
    pendingAutopilotConfirm = onConfirm;
    selectedModalEngine = defaultEngine
        || ($("autopilot-engine-select") ? $("autopilot-engine-select").value : "playwright-ts");
    if ($("ap-modal-subtitle") && subtitle) {
        $("ap-modal-subtitle").textContent = subtitle;
    }
    document.querySelectorAll("#ap-modal-engine-pills .seg-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.apEngine === selectedModalEngine);
    });
    backdrop.classList.remove("hidden");
}

function closeAutopilotConfigModal() {
    if ($("autopilot-modal-backdrop")) {
        $("autopilot-modal-backdrop").classList.add("hidden");
    }
    pendingAutopilotConfirm = null;
}

function getSelectedImportStories() {
    const selected = [];
    document.querySelectorAll(".import-row-check:checked").forEach(cb => {
        const s = lastImportStories[Number(cb.dataset.idx)];
        if (s && s.validationStatus !== "INVALID") {
            selected.push(s);
        }
    });
    return selected;
}

function handleLoadAllSelectedIntoWorkbench() {
    const selected = getSelectedImportStories();
    if (!selected.length) {
        showToast("Select at least one valid story row first.", true);
        return;
    }
    const first = selected[0];
    const ids = selected.length <= 4
        ? selected.map(s => s.storyId).join(",")
        : `${selected[0].storyId}_to_${selected[selected.length - 1].storyId}`;
    const combined = selected.map((s, i) => {
        const cleanSteps = (s.acceptanceCriteria || "")
            .split(/\r?\n/)
            .map(l => l.trim())
            .filter(l => l.startsWith("*") || /^(Given|When|Then|And|But)\b/i.test(l));
        const body = cleanSteps.length ? cleanSteps.join("\n") : s.acceptanceCriteria;
        return `${i + 1}. [${s.storyId}] ${s.title}\n${body}`;
    }).join("\n\n");

    if ($("story-id")) { $("story-id").value = ids; }
    if ($("story-url") && first.targetUrl) { $("story-url").value = first.targetUrl; }
    if ($("story-capability")) { $("story-capability").value = first.capability || "batch_import"; }
    if ($("story-stage")) { $("story-stage").value = "ready-for-qa"; }
    if ($("story-input")) { $("story-input").value = combined; }
    showToast(`Loaded all ${selected.length} validated stories into Workbench!`);
    $("story-form").scrollIntoView({ behavior: "smooth", block: "start" });
}

function handleAutopilotAllSelected() {
    const selected = getSelectedImportStories();
    if (!selected.length) {
        showToast("Select at least one valid story row to Autopilot.", true);
        return;
    }
    openAutopilotConfigModal({
        subtitle: `Launching ${selected.length} validated stories — choose your engine & how many Elastic Test Analysts to spin up.`,
        onConfirm: (opts) => executeAutopilotBatch(selected, opts)
    });
}

async function executeAutopilotBatch(selected, opts) {
    const engine = opts.engine || "playwright-ts";
    const analystMode = opts.analystMode || "runtime-auto";
    const maxAnalysts = Number(opts.maxAnalysts) || 3;
    if ($("autopilot-engine-select")) { $("autopilot-engine-select").value = engine; }
    const btn = $("import-autopilot-all-btn");
    const origText = btn ? btn.textContent : "";
    if (btn) { btn.disabled = true; btn.textContent = `Launching ${selected.length} stories...`; }
    try {
        const res = await fetchJson("/api/autopilot/batch", {
            method: "POST",
            body: JSON.stringify({
                engine,
                analystMode,
                maxAnalysts,
                autoRun: true,
                stories: selected.map(s => ({
                    storyId: s.storyId,
                    title: s.title,
                    targetUrl: s.targetUrl,
                    capability: s.capability,
                    stage: s.stage,
                    acceptanceCriteria: s.acceptanceCriteria
                }))
            })
        });
        showToast(`Batch Autopilot saved ${res.savedCount} feature(s) and launched ${res.engine} (${res.batchTag})!`);
        if ($("run-engine-select")) {
            $("run-engine-select").value = res.engine;
            document.querySelectorAll("#run-engine-bar .seg-btn").forEach(b => {
                b.classList.toggle("active", b.dataset.val === res.engine);
            });
            syncUnifiedEngineSelector();
        }
        if ($("run-analyst-mode")) {
            $("run-analyst-mode").value = analystMode;
            document.querySelectorAll('[data-sync-select="run-analyst-mode"] .seg-btn').forEach(b => {
                b.classList.toggle("active", b.dataset.val === analystMode);
            });
        }
        if ($("run-tags")) { $("run-tags").value = res.batchTag || ""; }
        switchTab("runner");
        switchRunnerView("java");
        if (res.runStatus) {
            wasRunning = !!res.runStatus.running;
            renderRunStatus(res.runStatus);
            if (res.runStatus.running) {
                startPollingRun();
            }
        }
        await loadWorkspace();
        if (window.AegisTestDataGraph) {
            window.AegisTestDataGraph.refresh();
        }
    } catch (err) {
        showToast("Batch Autopilot failed: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = origText; }
    }
}

function bindEvents() {
    if ($("nav-home-dashboard")) {
        $("nav-home-dashboard").addEventListener("click", () => showStartupSelfTestDashboard());
    }
    document.querySelectorAll(".tab").forEach(tab => {
        tab.addEventListener("click", () => {
            const layout = document.querySelector(".studio-layout");
            if (layout) { layout.classList.remove("selftest-focus-mode"); }
            if ($("nav-home-dashboard")) { $("nav-home-dashboard").classList.remove("active"); }
            document.querySelectorAll(".tab").forEach(t => t.classList.remove("active"));
            document.querySelectorAll(".tab-panel").forEach(p => p.classList.remove("active"));
            tab.classList.add("active");
            $("tab-" + tab.dataset.tab).classList.add("active");
            if ($("active-view-title") && tab.dataset.title) {
                $("active-view-title").textContent = tab.dataset.title;
            }
            if ((tab.dataset.tab === "canvas" || tab.dataset.tab === "runner") && window.AegisNodeCanvas) {
                setTimeout(() => window.AegisNodeCanvas.redraw(), 60);
            }
            if (tab.dataset.tab === "performance" && window.AegisPerfDashboard) {
                window.AegisPerfDashboard.refresh();
            }
            if (tab.dataset.tab === "testdata" && window.AegisTestDataGraph) {
                window.AegisTestDataGraph.refresh();
            }
            if (tab.dataset.tab === "reporting") {
                refreshAllReportingViews();
            }
            if (tab.dataset.tab === "regression") {
                loadSprintCycleState();
            }
            if (tab.dataset.tab === "healing" || tab.dataset.tab === "triage" || tab.dataset.tab === "insights") {
                loadWorkspace();
            }
            if (tab.dataset.tab === "labs") {
                loadLabsTab();
            }
            if (tab.dataset.tab === "comms") {
                const activeComms = document.querySelector(".comms-subtab-btn.active");
                switchCommsView(activeComms ? activeComms.dataset.commsView : "webhooks");
            }
            if (tab.dataset.tab === "playground") {
                loadPlaygroundState();
            }
        });
    });

    if ($("dock-clone-btn")) { $("dock-clone-btn").addEventListener("click", handleCloneAnalystNow); }
    if ($("dock-stop-btn")) { $("dock-stop-btn").addEventListener("click", handleStopRun); }
    if ($("dock-canvas-btn")) { $("dock-canvas-btn").addEventListener("click", () => switchTab("canvas")); }
    if ($("dock-dismiss-btn")) {
        $("dock-dismiss-btn").addEventListener("click", () => $("live-run-dock").classList.add("hidden"));
    }

    const gherkinToggle = $("toggle-gherkin-highlight");
    if (gherkinToggle) {
        gherkinToggle.addEventListener("click", () => {
            const editor = $("gherkin-editor");
            const view = $("gherkin-highlight-view");
            const showingHighlight = view.classList.toggle("hidden") === false;
            editor.classList.toggle("hidden", showingHighlight);
            if (showingHighlight) {
                view.innerHTML = highlightGherkin(editor.value);
                gherkinToggle.textContent = "Edit Raw Gherkin";
            } else {
                gherkinToggle.textContent = "Syntax Highlighted View";
            }
        });
    }

    const javaToggle = $("toggle-java-highlight");
    if (javaToggle) {
        javaToggle.addEventListener("click", () => {
            const editor = $("steps-editor");
            const view = $("java-highlight-view");
            const showingHighlight = view.classList.toggle("hidden") === false;
            editor.classList.toggle("hidden", showingHighlight);
            if (showingHighlight) {
                view.innerHTML = highlightJava(editor.value);
                javaToggle.textContent = "Edit Raw Java";
            } else {
                javaToggle.textContent = "Syntax Highlighted View";
            }
        });
    }

    document.querySelectorAll(".chip[data-sample]").forEach(chip => {
        chip.addEventListener("click", () => {
            const sample = SAMPLE_STORIES[chip.dataset.sample];
            $("story-id").value = sample.storyId || "";
            $("story-stage").value = sample.stage || "in-dev";
            $("story-capability").value = sample.capability;
            $("story-dev-context").value = sample.devContext || "";
            $("story-input").value = sample.story;
        });
    });

    $("copy-contract-btn").addEventListener("click", async () => {
        const items = Array.from($("list-dev-contract").querySelectorAll("li"))
            .map(li => "- " + li.textContent)
            .join("\n");
        await navigator.clipboard.writeText("QA Testability Contract (data-test / API Hooks):\n" + items);
        showToast("Copied Dev Testability Contract to clipboard");
    });

    $("refresh-workspace-btn").addEventListener("click", loadWorkspace);
    $("analyst-team-mode").addEventListener("change", () => {
        const isSingle = $("analyst-team-mode").value === "1";
        $("analyst-roles-row").classList.toggle("hidden", isSingle);
    });
    $("story-form").addEventListener("submit", handleAnalyzeStory);
    if ($("autopilot-run-btn")) {
        $("autopilot-run-btn").addEventListener("click", handleAutopilotRun);
    }
    document.querySelectorAll("#story-import-source-tabs .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => switchStoryImportTab(btn.dataset.importTab));
    });
    if ($("excel-upload-validate-btn")) {
        $("excel-upload-validate-btn").addEventListener("click", handleExcelUploadValidate);
    }
    if ($("excel-file-input")) {
        $("excel-file-input").addEventListener("change", () => {
            if ($("excel-file-input").files && $("excel-file-input").files.length) {
                handleExcelUploadValidate();
            }
        });
    }
    if ($("jira-test-conn-btn")) {
        $("jira-test-conn-btn").addEventListener("click", () => handleJiraAction("test", false));
    }
    if ($("jira-fetch-btn")) {
        $("jira-fetch-btn").addEventListener("click", () => handleJiraAction("fetch", false));
    }
    if ($("jira-demo-btn")) {
        $("jira-demo-btn").addEventListener("click", () => handleJiraAction("fetch", true));
    }
    if ($("import-load-all-btn")) {
        $("import-load-all-btn").addEventListener("click", handleLoadAllSelectedIntoWorkbench);
    }
    if ($("import-autopilot-all-btn")) {
        $("import-autopilot-all-btn").addEventListener("click", handleAutopilotAllSelected);
    }
    document.querySelectorAll("#ap-modal-engine-pills .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            document.querySelectorAll("#ap-modal-engine-pills .seg-btn").forEach(b => b.classList.remove("active"));
            btn.classList.add("active");
            selectedModalEngine = btn.dataset.apEngine || "playwright-ts";
        });
    });
    if ($("ap-modal-close-btn")) { $("ap-modal-close-btn").addEventListener("click", closeAutopilotConfigModal); }
    if ($("ap-modal-cancel-btn")) { $("ap-modal-cancel-btn").addEventListener("click", closeAutopilotConfigModal); }
    if ($("autopilot-modal-backdrop")) {
        $("autopilot-modal-backdrop").addEventListener("click", e => {
            if (e.target === $("autopilot-modal-backdrop")) { closeAutopilotConfigModal(); }
        });
    }
    if ($("ap-modal-launch-btn")) {
        $("ap-modal-launch-btn").addEventListener("click", () => {
            const cb = pendingAutopilotConfirm;
            const opts = {
                engine: selectedModalEngine,
                analystMode: $("ap-modal-analyst-mode") ? $("ap-modal-analyst-mode").value : "runtime-auto",
                maxAnalysts: Number($("ap-modal-max-clones") ? $("ap-modal-max-clones").value : 3) || 3
            };
            closeAutopilotConfigModal();
            if (cb) { cb(opts); }
        });
    }
    if ($("import-clear-btn")) {
        $("import-clear-btn").addEventListener("click", () => {
            if ($("story-import-validation")) { $("story-import-validation").classList.add("hidden"); }
            if ($("excel-file-input")) { $("excel-file-input").value = ""; }
            setImportDrawerPill("Click to Import", "");
        });
    }
    $("save-gherkin-btn").addEventListener("click", handleSaveFeature);
    $("save-steps-btn").addEventListener("click", handleSaveSteps);
    $("copy-gherkin-btn").addEventListener("click", async () => {
        await navigator.clipboard.writeText($("gherkin-editor").value);
        showToast("Copied Gherkin to clipboard");
    });
    $("copy-steps-btn").addEventListener("click", async () => {
        await navigator.clipboard.writeText($("steps-editor").value);
        showToast("Copied Java step definitions to clipboard");
    });

    $("step-search").addEventListener("input", e => {
        if (workspaceData) {
            renderStepList(workspaceData.stepPatterns, e.target.value);
        }
    });

    $("run-form").addEventListener("submit", handleStartRun);
    $("rerun-failed-btn").addEventListener("click", handleRerunFailed);
    $("clone-analyst-btn").addEventListener("click", handleCloneAnalystNow);
    $("stop-run-btn").addEventListener("click", handleStopRun);
    $("scan-live-url-btn").addEventListener("click", handleScanLiveUrl);
    if ($("copy-pr-summary-btn")) {
        $("copy-pr-summary-btn").addEventListener("click", handleCopyPrSummary);
    }
    if ($("rep-send-webhook-btn")) {
        $("rep-send-webhook-btn").addEventListener("click", async () => {
            if (!webhookConfigCache) {
                try { webhookConfigCache = await fetchJson("/api/webhooks/config"); } catch { /* ignore */ }
            }
            if (webhookConfigCache && webhookConfigCache.configured) {
                await handleSendRichWebhook("", "");
            } else {
                switchTab("comms");
                showToast("Configure your Slack / Teams / Discord webhook URL first.");
            }
        });
    }
    $("copy-slack-summary-btn").addEventListener("click", () => handleCopyExport("slack"));
    $("copy-md-summary-btn").addEventListener("click", () => handleCopyExport("markdown"));
    $("refresh-debugger-btn").addEventListener("click", loadInsights);
    $("refresh-insights-btn").addEventListener("click", loadInsights);
    $("insights-rerun-failed-btn").addEventListener("click", handleRerunFailed);
    if ($("insights-rerun-flaky-btn")) {
        $("insights-rerun-flaky-btn").addEventListener("click", () => {
            handleRerunScenarios([], "Re-running flaky scenarios only!");
        });
    }
    $("run-quality-gates-btn").addEventListener("click", handleRunQualityGates);
    $("load-sample-backlog-btn").addEventListener("click", () => {
        $("backlog-input").value = SAMPLE_BACKLOG;
    });
    $("analyze-backlog-btn").addEventListener("click", handleAnalyzeBacklog);
    $("save-all-backlog-btn").addEventListener("click", handleSaveAllBacklog);
    if ($("generate-edge-data-btn")) {
        $("generate-edge-data-btn").addEventListener("click", handleGenerateEdgeData);
    }
    if ($("impact-sample-btn")) {
        $("impact-sample-btn").addEventListener("click", () => {
            $("impact-diff-input").value = "src/test/java/automation/ui/CheckoutPage.java\nsrc/test/java/automation/stepdefinitions/ShoppingSteps.java";
        });
    }
    if ($("impact-analyze-btn")) {
        $("impact-analyze-btn").addEventListener("click", handleAnalyzeImpact);
    }
    if ($("impact-run-btn")) {
        $("impact-run-btn").addEventListener("click", () => {
            if (latestImpactResult) {
                triggerTagRun(latestImpactResult.recommendedTagExpression);
            }
        });
    }
    if ($("impact-canvas-btn")) {
        $("impact-canvas-btn").addEventListener("click", () => {
            if (latestImpactResult && window.AegisNodeCanvas) {
                switchTab("canvas");
                window.AegisNodeCanvas.highlightImpact(
                    latestImpactResult.impactedFeatures.map(f => f.featureTitle)
                );
            }
        });
    }
    if ($("filmstrip-refresh-btn")) {
        $("filmstrip-refresh-btn").addEventListener("click", loadFilmstrips);
    }
    if ($("filmstrip-scenario-select")) {
        $("filmstrip-scenario-select").addEventListener("change", e => {
            if (e.target.value !== "") {
                selectFilmstrip(Number(e.target.value));
            }
        });
    }
    if ($("filmstrip-prev-btn")) {
        $("filmstrip-prev-btn").addEventListener("click", () => {
            stopFilmstripPlayback();
            if (activeFilmstrip && filmstripFrameIdx > 0) {
                filmstripFrameIdx--;
                renderFilmstripFrame();
            }
        });
    }
    if ($("filmstrip-next-btn")) {
        $("filmstrip-next-btn").addEventListener("click", () => {
            stopFilmstripPlayback();
            if (activeFilmstrip && filmstripFrameIdx < activeFilmstrip.frames.length - 1) {
                filmstripFrameIdx++;
                renderFilmstripFrame();
            }
        });
    }
    if ($("filmstrip-slider")) {
        $("filmstrip-slider").addEventListener("input", e => {
            stopFilmstripPlayback();
            filmstripFrameIdx = Number(e.target.value);
            renderFilmstripFrame();
        });
    }
    if ($("filmstrip-play-btn")) {
        $("filmstrip-play-btn").addEventListener("click", () => {
            if (!activeFilmstrip) { return; }
            if (filmstripTimer) {
                stopFilmstripPlayback();
                return;
            }
            $("filmstrip-play-btn").textContent = "Pause";
            filmstripTimer = setInterval(() => {
                filmstripFrameIdx = (filmstripFrameIdx + 1) % activeFilmstrip.frames.length;
                renderFilmstripFrame();
            }, 950);
        });
    }
    if ($("sched-add-btn")) {
        $("sched-add-btn").addEventListener("click", async () => {
            try {
                const res = await fetchJson("/api/schedules", {
                    method: "POST",
                    body: JSON.stringify({
                        action: "add",
                        name: $("sched-name").value.trim() || "Recurring Smoke Check",
                        tags: $("sched-tags").value.trim(),
                        viewport: $("sched-viewport").value,
                        intervalMinutes: Number($("sched-interval").value) || 15,
                        webhookUrl: $("sched-webhook").value.trim()
                    })
                });
                renderSchedules(res.schedules || []);
                $("sched-name").value = "";
                showToast("Schedule added!");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("sched-test-webhook-btn")) {
        $("sched-test-webhook-btn").addEventListener("click", async () => {
            try {
                const res = await fetchJson("/api/schedules/test-webhook", {
                    method: "POST",
                    body: JSON.stringify({ webhookUrl: $("sched-webhook").value.trim() })
                });
                showToast(res.message);
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    $("run-include-pending").addEventListener("change", () => {
        if (workspaceData) {
            renderSprintStageBoard(workspaceData.sprintStages || [], latestRunStatus);
        }
    });
    if ($("toggle-summary-preview-btn")) {
        $("toggle-summary-preview-btn").addEventListener("click", () => {
            switchTab("reporting");
            switchReportingView("exec-summary");
        });
    }
    if ($("runner-open-reporting-btn")) {
        $("runner-open-reporting-btn").addEventListener("click", () => switchTab("reporting"));
    }
    if ($("triage-open-reporting-btn")) {
        $("triage-open-reporting-btn").addEventListener("click", () => {
            switchTab("reporting");
            switchReportingView("signoff");
        });
    }
    document.querySelectorAll(".rep-subtab-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            switchReportingView(btn.dataset.repView);
            if (btn.dataset.repView === "rtm") {
                loadRtmMatrix();
            }
            if (btn.dataset.repView === "importer") {
                runUniversalImport("scan-local");
            }
        });
    });
    document.querySelectorAll("#rep-status-filter .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            document.querySelectorAll("#rep-status-filter .seg-btn").forEach(b => b.classList.remove("active"));
            btn.classList.add("active");
            repStatusFilter = btn.dataset.filter;
            renderReportingHub();
        });
    });
    if ($("rep-search-input")) {
        $("rep-search-input").addEventListener("input", () => renderReportingHub());
    }
    if ($("rep-reload-full-btn")) {
        $("rep-reload-full-btn").addEventListener("click", () => {
            $("full-report-iframe").src = "/reports/index.html?t=" + Date.now();
        });
    }
    if ($("refresh-report-iframe-btn")) {
        $("refresh-report-iframe-btn").addEventListener("click", () => {
            $("summary-report-iframe").src = "/reports/executive-summary.html?t=" + Date.now();
        });
    }
    if ($("rep-print-btn")) {
        $("rep-print-btn").addEventListener("click", () => {
            const fullView = $("rep-view-full-report");
            const sumView = $("rep-view-exec-summary");
            if (fullView && !fullView.classList.contains("hidden") && $("full-report-iframe")?.contentWindow) {
                const win = $("full-report-iframe").contentWindow;
                if (typeof win.printFullReport === "function") { win.printFullReport(); } else { win.print(); }
                return;
            }
            if (sumView && !sumView.classList.contains("hidden") && $("summary-report-iframe")?.contentWindow) {
                $("summary-report-iframe").contentWindow.print();
                return;
            }
            window.print();
        });
    }
    if ($("env-profile-select")) {
        $("env-profile-select").addEventListener("change", async e => {
            try {
                envState = await fetchJson("/api/environments", {
                    method: "POST",
                    body: JSON.stringify({ action: "select", id: e.target.value })
                });
                renderEnvironmentSelector(envState);
                const active = envState.profiles.find(p => p.id === envState.activeId);
                showToast("Switched environment to " + (active ? active.name : e.target.value));
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("env-manage-btn")) {
        $("env-manage-btn").addEventListener("click", () => {
            const active = envState && envState.profiles
                ? envState.profiles.find(p => p.id === envState.activeId) : null;
            if (active) {
                $("env-name-input").value = active.name;
                $("env-url-input").value = active.baseUrl;
                $("env-tags-input").value = active.defaultTags || "";
                $("env-notes-input").value = active.notes || "";
            }
            $("env-modal-backdrop").classList.remove("hidden");
        });
    }
    if ($("env-modal-close")) {
        $("env-modal-close").addEventListener("click", () => $("env-modal-backdrop").classList.add("hidden"));
    }
    if ($("env-save-btn")) {
        $("env-save-btn").addEventListener("click", async () => {
            try {
                envState = await fetchJson("/api/environments", {
                    method: "POST",
                    body: JSON.stringify({
                        action: "save",
                        id: "",
                        name: $("env-name-input").value.trim(),
                        baseUrl: $("env-url-input").value.trim(),
                        defaultTags: $("env-tags-input").value.trim(),
                        notes: $("env-notes-input").value.trim()
                    })
                });
                renderEnvironmentSelector(envState);
                $("env-modal-backdrop").classList.add("hidden");
                showToast("Saved & activated environment profile!");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("env-delete-btn")) {
        $("env-delete-btn").addEventListener("click", async () => {
            try {
                const id = $("env-profile-select").value;
                envState = await fetchJson("/api/environments", {
                    method: "POST",
                    body: JSON.stringify({ action: "delete", id })
                });
                renderEnvironmentSelector(envState);
                $("env-modal-backdrop").classList.add("hidden");
                showToast("Deleted environment profile.");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("copilot-toggle-btn")) {
        $("copilot-toggle-btn").addEventListener("click", () => toggleCopilotDrawer());
    }
    if ($("copilot-close-btn")) {
        $("copilot-close-btn").addEventListener("click", () => toggleCopilotDrawer(false));
    }
    if ($("copilot-form")) {
        $("copilot-form").addEventListener("submit", e => {
            e.preventDefault();
            const q = $("copilot-input").value;
            $("copilot-input").value = "";
            sendCopilotQuestion(q);
        });
    }
    document.querySelectorAll(".copilot-quick").forEach(btn => {
        btn.addEventListener("click", () => sendCopilotQuestion(btn.dataset.q));
    });
    if ($("self-test-trigger-btn")) {
        $("self-test-trigger-btn").addEventListener("click", () => openSelfTestModal(true, "full"));
    }
    if ($("st-rerun-btn")) {
        $("st-rerun-btn").addEventListener("click", () => runStudioSelfTest("full"));
    }
    if ($("st-lite-btn")) {
        $("st-lite-btn").addEventListener("click", () => runStudioSelfTest("lite"));
    }
    if ($("std-full-audit-btn")) {
        $("std-full-audit-btn").addEventListener("click", () => openSelfTestModal(true, "full"));
    }
    if ($("about-trigger-btn")) {
        $("about-trigger-btn").addEventListener("click", () => openAboutModal("info"));
    }
    document.querySelectorAll("#about-subtab-bar .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => switchAboutTab(btn.dataset.aboutTab));
    });
    document.querySelectorAll("#about-roadmap-filter .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            aboutRoadmapFilter = btn.dataset.rmFilter || "ALL";
            document.querySelectorAll("#about-roadmap-filter .seg-btn").forEach(x => {
                x.classList.toggle("active", x === btn);
            });
            renderAboutRoadmap((latestAboutSnapshot && latestAboutSnapshot.roadmap) || []);
        });
    });
    if ($("about-close-btn")) {
        $("about-close-btn").addEventListener("click", closeAboutModal);
    }
    if ($("about-modal-backdrop")) {
        $("about-modal-backdrop").addEventListener("click", e => {
            if (e.target === $("about-modal-backdrop")) {
                closeAboutModal();
            }
        });
    }
    if ($("about-copy-diag-btn")) {
        $("about-copy-diag-btn").addEventListener("click", copyAboutDiagnostics);
    }
    if ($("about-run-selftest-btn")) {
        $("about-run-selftest-btn").addEventListener("click", () => {
            closeAboutModal();
            openSelfTestModal(true, "full");
        });
    }
    if ($("st-browser-run-btn")) {
        $("st-browser-run-btn").addEventListener("click", () => {
            closeSelfTestModal();
            runLiveBrowserSelfTest();
        });
    }
    if ($("st-copy-btn")) {
        $("st-copy-btn").addEventListener("click", copySelfTestReport);
    }
    if ($("st-close-btn")) {
        $("st-close-btn").addEventListener("click", closeSelfTestModal);
    }
    if ($("self-test-backdrop")) {
        $("self-test-backdrop").addEventListener("click", e => {
            if (e.target === $("self-test-backdrop")) {
                closeSelfTestModal();
            }
        });
    }
    document.addEventListener("keydown", e => {
        if (e.key === "Escape") {
            closeSelfTestModal();
            closeAboutModal();
            closeWallboard();
            closeConductorDrawer();
            closeTestModeModal();
        }
    });
    if ($("wallboard-open-btn")) { $("wallboard-open-btn").addEventListener("click", openWallboard); }
    if ($("wb-close-btn")) { $("wb-close-btn").addEventListener("click", closeWallboard); }
    if ($("wb-refresh-btn")) { $("wb-refresh-btn").addEventListener("click", refreshWallboard); }
    if ($("wb-fullscreen-btn")) {
        $("wb-fullscreen-btn").addEventListener("click", () => {
            const el = $("wallboard-backdrop");
            if (el && !document.fullscreenElement) {
                el.requestFullscreen().catch(() => {});
            } else if (document.fullscreenElement) {
                document.exitFullscreen().catch(() => {});
            }
        });
    }
    if ($("rtm-refresh-btn")) { $("rtm-refresh-btn").addEventListener("click", loadRtmMatrix); }
    document.querySelectorAll("#rtm-scope-filter .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            document.querySelectorAll("#rtm-scope-filter .seg-btn").forEach(b => b.classList.remove("active"));
            btn.classList.add("active");
            rtmScopeFilter = btn.dataset.rtmScope || "ALL";
            renderRtmMatrix(rtmCache);
        });
    });
    if ($("rtm-search-input")) {
        $("rtm-search-input").addEventListener("input", () => renderRtmMatrix(rtmCache));
    }
    if ($("tqa-refresh-btn")) { $("tqa-refresh-btn").addEventListener("click", loadTestQualityAudit); }
    document.querySelectorAll(".contract-preset").forEach(chip => {
        chip.addEventListener("click", () => {
            const p = CONTRACT_PRESETS[chip.dataset.preset];
            if (!p) { return; }
            $("ct-url-input").value = p.url;
            $("ct-status-input").value = p.status;
            $("ct-contenttype-input").value = p.contentType;
            $("ct-schema-input").value = p.schema;
            $("ct-sample-input").value = p.sample;
            runApiContractValidation();
        });
    });
    if ($("ct-validate-btn")) { $("ct-validate-btn").addEventListener("click", runApiContractValidation); }
    if ($("exp-start-btn")) {
        $("exp-start-btn").addEventListener("click", async () => {
            const session = await fetchJson("/api/exploratory", {
                method: "POST",
                body: JSON.stringify({
                    action: "start",
                    title: $("exp-title-input").value.trim(),
                    mission: $("exp-mission-input").value.trim(),
                    testerName: $("exp-tester-input").value.trim(),
                    durationMinutes: 15
                })
            });
            expRemainingSecs = (session.durationMinutes || 15) * 60;
            if ($("exp-timer-pill")) { $("exp-timer-pill").textContent = formatDuration(expRemainingSecs); }
            renderExploratorySession(session);
            showToast("Started exploratory charter " + session.sessionId);
        });
    }
    if ($("exp-timer-toggle-btn")) { $("exp-timer-toggle-btn").addEventListener("click", toggleExploratoryTimer); }
    if ($("exp-add-note-btn")) {
        $("exp-add-note-btn").addEventListener("click", async () => {
            try {
                const session = await fetchJson("/api/exploratory", {
                    method: "POST",
                    body: JSON.stringify({
                        action: "add",
                        category: $("exp-note-cat").value,
                        area: $("exp-note-area").value.trim(),
                        note: $("exp-note-text").value.trim()
                    })
                });
                $("exp-note-text").value = "";
                renderExploratorySession(session);
                showToast("Logged exploratory observation!");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("exp-convert-btn")) {
        $("exp-convert-btn").addEventListener("click", async () => {
            const out = await fetchJson("/api/exploratory", {
                method: "POST",
                body: JSON.stringify({ action: "convert" })
            });
            $("exp-gherkin-out").value = out.gherkinFeature || "";
            $("exp-tickets-out").value = out.bugTicketsMarkdown || "";
            showToast(`Converted to ${out.scenarioCount} Gherkin scenario(s) & ${out.bugCount} bug ticket(s)!`);
        });
    }
    if ($("exp-copy-tickets-btn")) {
        $("exp-copy-tickets-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText($("exp-tickets-out").value);
            showToast("Copied bug tickets Markdown!");
        });
    }
    if ($("exp-save-feature-btn")) {
        $("exp-save-feature-btn").addEventListener("click", async () => {
            try {
                const res = await fetchJson("/api/features/save", {
                    method: "POST",
                    body: JSON.stringify({
                        capability: "shopping",
                        filename: "exploratory_charter.feature",
                        content: $("exp-gherkin-out").value
                    })
                });
                showToast("Saved exploratory feature: " + res.path);
                loadWorkspace();
            } catch (err) {
                showToast("Save failed: " + err.message, true);
            }
        });
    }
    if ($("demo-tour-btn")) {
        $("demo-tour-btn").addEventListener("click", () => {
            if (window.AegisDemoTour) { window.AegisDemoTour.start(); }
        });
    }
    document.querySelectorAll(".labs-subtab-btn").forEach(btn => {
        btn.addEventListener("click", () => switchLabsView(btn.dataset.labsView));
    });
    if ($("rec-start-btn")) { $("rec-start-btn").addEventListener("click", () => sendRecorderCommand("start")); }
    if ($("rec-stop-btn")) { $("rec-stop-btn").addEventListener("click", () => sendRecorderCommand("stop")); }
    if ($("rec-sample-btn")) { $("rec-sample-btn").addEventListener("click", () => sendRecorderCommand("sample")); }
    if ($("rec-clear-btn")) { $("rec-clear-btn").addEventListener("click", () => sendRecorderCommand("clear")); }
    if ($("rec-copy-feature-btn")) {
        $("rec-copy-feature-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText($("rec-gherkin-output").value);
            showToast("Copied recorded Gherkin feature!");
        });
    }
    if ($("rec-copy-java-btn")) {
        $("rec-copy-java-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText($("rec-java-output").value);
            showToast("Copied Java BDD Page Objects!");
        });
    }
    if ($("rec-save-feature-btn")) {
        $("rec-save-feature-btn").addEventListener("click", async () => {
            try {
                const res = await fetchJson("/api/features/save", {
                    method: "POST",
                    body: JSON.stringify({
                        capability: "shopping",
                        filename: "recorded_user_journey.feature",
                        content: $("rec-gherkin-output").value
                    })
                });
                showToast("Saved recorded feature: " + res.path);
                loadWorkspace();
            } catch (err) {
                showToast("Save failed: " + err.message, true);
            }
        });
    }
    if ($("chaos-latency-range")) {
        $("chaos-latency-range").addEventListener("input", e => {
            $("chaos-latency-val").textContent = e.target.value + " ms";
        });
    }
    if ($("chaos-error-range")) {
        $("chaos-error-range").addEventListener("input", e => {
            $("chaos-error-val").textContent = e.target.value + "%";
        });
    }
    if ($("chaos-apply-btn")) { $("chaos-apply-btn").addEventListener("click", applyChaosConfig); }
    if ($("chaos-probe-btn")) { $("chaos-probe-btn").addEventListener("click", runChaosProbe); }
    if ($("chaos-reset-btn")) {
        $("chaos-reset-btn").addEventListener("click", async () => {
            const snap = await fetchJson("/api/chaos", {
                method: "POST",
                body: JSON.stringify({ action: "reset" })
            });
            renderChaosSnapshot(snap);
            showToast("Chaos counters reset");
        });
    }
    if ($("sec-scan-btn")) { $("sec-scan-btn").addEventListener("click", runSecurityAuditScan); }
    if ($("ci-copy-cmd-btn")) {
        $("ci-copy-cmd-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText("docker compose up --build");
            showToast("Copied Docker Compose quick-start command!");
        });
    }
    if ($("ci-copy-file-btn")) {
        $("ci-copy-file-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText($("ci-preview-editor").value);
            showToast("Copied CI artifact contents!");
        });
    }
    if ($("ci-sync-workflow-btn")) {
        $("ci-sync-workflow-btn").addEventListener("click", handleSyncGitHubWorkflow);
    }
    if ($("ci-copy-pr-btn")) {
        $("ci-copy-pr-btn").addEventListener("click", handleCopyPrSummary);
    }
    if ($("wh-save-btn")) {
        $("wh-save-btn").addEventListener("click", handleSaveTeamWebhook);
    }
    if ($("wh-send-test-btn")) {
        $("wh-send-test-btn").addEventListener("click", () => handleSendRichWebhook());
    }
    if ($("wh-copy-payload-btn")) {
        $("wh-copy-payload-btn").addEventListener("click", async () => {
            const val = $("wh-preview-editor") ? $("wh-preview-editor").value : "";
            await navigator.clipboard.writeText(val);
            showToast("Copied active payload to clipboard!");
        });
    }
    if ($("wh-refresh-preview-btn")) {
        $("wh-refresh-preview-btn").addEventListener("click", loadTeamWebhookStudio);
    }
    if ($("wh-url-input")) {
        $("wh-url-input").addEventListener("input", () => {
            const info = detectWebhookPlatformLabel(
                $("wh-url-input").value, $("wh-platform-select") ? $("wh-platform-select").value : "auto");
            if ($("wh-detected-pill")) {
                $("wh-detected-pill").textContent = info.label;
                $("wh-detected-pill").className = "pill " + info.pill;
            }
        });
    }
    if ($("wh-platform-select")) {
        $("wh-platform-select").addEventListener("change", () => {
            const info = detectWebhookPlatformLabel(
                $("wh-url-input") ? $("wh-url-input").value : "", $("wh-platform-select").value);
            if ($("wh-detected-pill")) {
                $("wh-detected-pill").textContent = info.label;
                $("wh-detected-pill").className = "pill " + info.pill;
            }
        });
    }
    document.querySelectorAll("#wh-preview-tabs .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            activeWebhookPreviewTab = btn.dataset.whTab || "github";
            document.querySelectorAll("#wh-preview-tabs .seg-btn").forEach(b => {
                b.classList.toggle("active", b === btn);
            });
            renderNotificationPreview(notificationBundleCache);
        });
    });
    if ($("run-webhook-url")) {
        $("run-webhook-url").addEventListener("input", updateRunWebhookPill);
    }
    if ($("wb-target-framework")) {
        $("wb-target-framework").addEventListener("change", e => convertWorkbenchFramework(e.target.value));
    }
    if ($("autopilot-engine-select")) {
        $("autopilot-engine-select").addEventListener("change", e => {
            const fw = engineToCodegenFramework(e.target.value);
            if ($("wb-target-framework")) { $("wb-target-framework").value = fw; }
            if ($("gherkin-editor") && $("gherkin-editor").value.trim()
                    && $("steps-gen-card") && !$("steps-gen-card").classList.contains("hidden")) {
                convertWorkbenchFramework(fw);
            }
        });
    }
    if ($("rec-target-framework")) {
        $("rec-target-framework").addEventListener("change", e => {
            if (e.target.value === "java-screenplay") {
                loadRecorderState();
            } else {
                convertRecorderCode(e.target.value);
            }
        });
    }
    if ($("grid-apply-btn")) {
        $("grid-apply-btn").addEventListener("click", async () => {
            try {
                cloudGridCache = await fetchJson("/api/cloud-grids", {
                    method: "POST",
                    body: JSON.stringify({
                        providerId: $("grid-provider-select").value,
                        matrixId: $("grid-matrix-select").value,
                        customRemoteHubUrl: $("grid-hub-input").value.trim()
                    })
                });
                renderCloudGrids(cloudGridCache);
                showToast("Saved Cloud Grid target!");
            } catch (err) {
                showToast("Cloud Grid error: " + err.message, true);
            }
        });
    }
    if ($("grid-copy-flags-btn")) {
        $("grid-copy-flags-btn").addEventListener("click", async () => {
            if (cloudGridCache && cloudGridCache.resolvedCliFlags) {
                await navigator.clipboard.writeText(cloudGridCache.resolvedCliFlags);
                showToast("Copied Cloud Grid CLI flags!");
            }
        });
    }
    if ($("imp-scan-local-btn")) {
        $("imp-scan-local-btn").addEventListener("click", () => runUniversalImport("scan-local"));
    }
    if ($("imp-sample-pw-btn")) {
        $("imp-sample-pw-btn").addEventListener("click", () => {
            $("imp-raw-input").value = SAMPLE_PLAYWRIGHT_JUNIT;
            runUniversalImport("raw", "Playwright JUnit XML Sample");
        });
    }
    if ($("imp-sample-cuke-btn")) {
        $("imp-sample-cuke-btn").addEventListener("click", () => {
            $("imp-raw-input").value = SAMPLE_CUCUMBER_JSON;
            runUniversalImport("raw", "Cucumber JSON Sample");
        });
    }
    if ($("imp-parse-btn")) {
        $("imp-parse-btn").addEventListener("click", () => runUniversalImport("raw", "Pasted Report"));
    }
    if ($("bp-copy-btn")) {
        $("bp-copy-btn").addEventListener("click", async () => {
            await navigator.clipboard.writeText($("bp-preview-editor").value);
            showToast("Copied Cloud/CI Blueprint!");
        });
    }
    if ($("bp-save-btn")) {
        $("bp-save-btn").addEventListener("click", async () => {
            try {
                const saved = await fetchJson("/api/cloud-blueprints", {
                    method: "POST",
                    body: JSON.stringify({ blueprintId: activeBlueprintId })
                });
                showToast("Saved blueprint to " + saved.targetPath);
                await loadCloudBlueprints();
            } catch (err) {
                showToast("Save failed: " + err.message, true);
            }
        });
    }
    document.querySelectorAll(".runner-subtab-btn").forEach(btn => {
        btn.addEventListener("click", () => switchRunnerView(btn.dataset.runnerView));
    });
    if ($("run-engine-select")) {
        $("run-engine-select").addEventListener("change", syncUnifiedEngineSelector);
    }
    if ($("run-open-setup-btn")) {
        $("run-open-setup-btn").addEventListener("click", () => switchRunnerView("polyglot"));
    }
    if ($("poly-run-btn")) {
        $("poly-run-btn").addEventListener("click", async () => {
            const specFile = $("poly-spec-select") ? $("poly-spec-select").value : "";
            switchRunnerView("java");
            if ($("run-engine-select")) {
                $("run-engine-select").value = selectedPolyEngine;
                document.querySelectorAll("#run-engine-bar .seg-btn").forEach(b => {
                    b.classList.toggle("active", b.dataset.val === selectedPolyEngine);
                });
                syncUnifiedEngineSelector();
                if ($("run-poly-spec-select")) { $("run-poly-spec-select").value = specFile; }
            }
            $("run-form").dispatchEvent(new Event("submit", { cancelable: true, bubbles: true }));
        });
    }
    if ($("poly-install-btn")) {
        $("poly-install-btn").addEventListener("click", () => triggerPolyglotAction("/api/polyglot/install"));
    }
    if ($("poly-install-all-btn")) {
        $("poly-install-all-btn").addEventListener("click", async () => {
            try {
                const status = await fetchJson("/api/polyglot/install", {
                    method: "POST",
                    body: JSON.stringify({ framework: "all", specFile: "" })
                });
                polyglotStatusCache = status;
                renderPolyglotRunner(status);
                showToast("Started 1-click setup for all 4 polyglot engines!");
            } catch (err) {
                showToast("Setup error: " + err.message, true);
            }
        });
    }
    if ($("poly-stop-btn")) {
        $("poly-stop-btn").addEventListener("click", () => triggerPolyglotAction("/api/polyglot/stop"));
    }
    if ($("poly-open-importer-btn")) {
        $("poly-open-importer-btn").addEventListener("click", () => {
            switchTab("reporting");
            switchReportingView("importer");
            runUniversalImport("scan-local");
        });
    }
    if ($("rec-save-spec-btn")) {
        $("rec-save-spec-btn").addEventListener("click", async () => {
            const fw = $("rec-target-framework") ? $("rec-target-framework").value : "java-screenplay";
            const content = $("rec-java-output") ? $("rec-java-output").value : "";
            if (fw === "java-screenplay") {
                await navigator.clipboard.writeText(content);
                showToast("Copied Java BDD Page Objects (switch to Playwright/Cypress/Pytest/Karate to save spec directly)");
                return;
            }
            try {
                const res = await fetchJson("/api/polyglot/save", {
                    method: "POST",
                    body: JSON.stringify({ framework: fw, filename: "recorded_journey", content })
                });
                showToast("Saved recorded spec to " + res.path);
                await loadPolyglotStatus();
            } catch (err) {
                showToast("Save failed: " + err.message, true);
            }
        });
    }
    $("generate-triage-btn").addEventListener("click", handleGenerateTriage);
    if ($("aegis-login-form")) {
        $("aegis-login-form").addEventListener("submit", handleAegisLogin);
    }
    if ($("login-fill-demo-btn")) {
        $("login-fill-demo-btn").addEventListener("click", () => {
            if ($("login-username")) { $("login-username").value = "admin"; }
            if ($("login-password")) { $("login-password").value = "aegis2026"; }
            if ($("login-error-box")) { $("login-error-box").classList.add("hidden"); }
        });
    }
    if ($("sidebar-logout-btn")) {
        $("sidebar-logout-btn").addEventListener("click", handleAegisLogout);
    }
    if ($("sidebar-reset-btn")) {
        $("sidebar-reset-btn").addEventListener("click", openResetWorkspaceModal);
    }
    if ($("reset-modal-close-btn")) {
        $("reset-modal-close-btn").addEventListener("click", closeResetWorkspaceModal);
    }
    if ($("launch-editor-addon-btn")) {
        $("launch-editor-addon-btn").addEventListener("click", () => launchOrOpenEditorAddon());
    }
    if ($("nav-code-editor-btn")) {
        $("nav-code-editor-btn").addEventListener("click", () => launchOrOpenEditorAddon());
    }
    if ($("run-browser")) {
        $("run-browser").addEventListener("change", () => applyHardwareCapacityToUi());
    }
    if ($("reset-modal-backdrop")) {
        $("reset-modal-backdrop").addEventListener("click", e => {
            if (e.target === $("reset-modal-backdrop")) { closeResetWorkspaceModal(); }
        });
    }
    if ($("reset-cleanslate-confirm")) {
        $("reset-cleanslate-confirm").addEventListener("change", e => {
            if ($("reset-cleanslate-btn")) { $("reset-cleanslate-btn").disabled = !e.target.checked; }
        });
    }
    if ($("reset-generated-btn")) {
        $("reset-generated-btn").addEventListener("click", () => executeWorkspaceReset("generated-only"));
    }
    if ($("reset-cleanslate-btn")) {
        $("reset-cleanslate-btn").addEventListener("click", () => executeWorkspaceReset("clean-slate"));
    }
    if ($("reset-restore-btn")) {
        $("reset-restore-btn").addEventListener("click", () => executeWorkspaceReset("restore"));
    }
    if ($("std-rerun-btn")) {
        $("std-rerun-btn").addEventListener("click", () => {
            const u = $("sidebar-user-badge") ? $("sidebar-user-badge").textContent : "admin";
            startBootSplashSelfTest({ username: u, displayName: u });
        });
    }
    if ($("std-live-browser-btn")) {
        $("std-live-browser-btn").addEventListener("click", () => runLiveBrowserSelfTest());
    }
    if ($("std-enter-workbench-btn")) {
        $("std-enter-workbench-btn").addEventListener("click", () => switchTab("workbench"));
    }
    if ($("std-open-playground-btn")) {
        $("std-open-playground-btn").addEventListener("click", () => switchTab("playground"));
    }
    if ($("std-pg-launch-btn")) {
        $("std-pg-launch-btn").addEventListener("click", () => switchTab("playground"));
    }
    if ($("pg-reload-iframe-btn")) {
        $("pg-reload-iframe-btn").addEventListener("click", reloadPlaygroundIframe);
    }
    if ($("pg-reset-btn")) {
        $("pg-reset-btn").addEventListener("click", resetPlayground);
    }
    ["pg-bug-btnid", "pg-bug-math", "pg-bug-alt", "pg-bug-slow", "pg-bug-500"].forEach(id => {
        if ($(id)) { $(id).addEventListener("change", pushPlaygroundBugs); }
    });
    if ($("pg-translate-btn")) {
        $("pg-translate-btn").addEventListener("click", translatePlaygroundStep);
    }
    if ($("pg-syntax-input")) {
        $("pg-syntax-input").addEventListener("keydown", e => {
            if (e.key === "Enter") { e.preventDefault(); translatePlaygroundStep(); }
        });
    }
    document.querySelectorAll(".pg-sample-step").forEach(chip => {
        chip.addEventListener("click", () => {
            if ($("pg-syntax-input")) { $("pg-syntax-input").value = chip.dataset.step || ""; }
            translatePlaygroundStep();
        });
    });
    if ($("std-flush-generated-btn")) {
        $("std-flush-generated-btn").addEventListener("click", () => executeWorkspaceReset("generated-only"));
    }
    if ($("std-cleanslate-btn")) {
        $("std-cleanslate-btn").addEventListener("click", () => openResetWorkspaceModal());
    }
    if ($("std-restore-backup-btn")) {
        $("std-restore-backup-btn").addEventListener("click", () => executeWorkspaceReset("restore"));
    }
    document.querySelectorAll("#std-filter-pills .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => setStdStatusFilter(btn.dataset.stdFilter || "ALL"));
    });
    if ($("std-check-search")) {
        $("std-check-search").addEventListener("input", () => renderStartupSelfTestSuites());
    }
    if ($("std-copy-report-btn")) {
        $("std-copy-report-btn").addEventListener("click", copyStartupSelfTestReport);
    }
}

/* === QA CONFIGURATION PRESETS === */
const QA_PRESETS = [
    {
        id: "ci-smoke",
        name: "Fast CI Smoke Gate",
        badge: "PR Merge Gate",
        description: "Ultra-fast parallel smoke check for every Pull Request using Playwright TS and 4 parallel Elastic Analyst clones.",
        engine: "playwright-ts",
        analystMode: "4",
        maxAnalysts: 4,
        tags: "@smoke",
        viewport: "desktop",
        healing: "heuristic-first",
        headless: true,
        targetTab: "runner"
    },
    {
        id: "full-regression",
        name: "Full Release Regression",
        badge: "Pre-Release",
        description: "Complete functional regression across all active scenarios with SLA-based Auto-Cloning (1 to 4 Analysts) and self-healing.",
        engine: "playwright-ts",
        analystMode: "runtime-auto",
        maxAnalysts: 4,
        tags: "",
        viewport: "desktop",
        healing: "heuristic-first",
        headless: true,
        targetTab: "runner"
    },
    {
        id: "api-microservices",
        name: "API & Contract Gate",
        badge: "Backend / REST",
        description: "Runs Karate DSL API status, schema, and latency checks across 3 parallel Analyst clones.",
        engine: "karate-api",
        analystMode: "3",
        maxAnalysts: 3,
        tags: "@api",
        viewport: "desktop",
        healing: "heuristic-first",
        headless: true,
        targetTab: "runner"
    },
    {
        id: "frontend-cypress",
        name: "Frontend E2E & Filmstrip (Cypress)",
        badge: "UI Team",
        description: "JavaScript Cypress runner with 2 parallel clones and step-by-step browser screenshot Filmstrip capture.",
        engine: "cypress-js",
        analystMode: "2",
        maxAnalysts: 3,
        tags: "",
        viewport: "desktop",
        healing: "heuristic-first",
        headless: true,
        targetTab: "runner"
    },
    {
        id: "shift-left-sprint",
        name: "Shift-Left Sprint Import",
        badge: "Excel / Jira",
        description: "Opens Story-to-Gherkin with the Excel/Jira Importer ready to validate new sprint ACs and Autopilot on Pytest Python.",
        engine: "pytest-playwright",
        analystMode: "runtime-auto",
        maxAnalysts: 3,
        tags: "",
        viewport: "desktop",
        healing: "heuristic-first",
        headless: true,
        targetTab: "workbench",
        openImportDrawer: true
    },
    {
        id: "mobile-quality",
        name: "Mobile, WCAG & Visual Audit",
        badge: "NFR & Quality",
        description: "Responsive Mobile viewport (390x844) with @quality WCAG accessibility and visual regression gates across 2 clones.",
        engine: "playwright-ts",
        analystMode: "2",
        maxAnalysts: 3,
        tags: "@quality",
        viewport: "mobile",
        healing: "heuristic-first",
        headless: true,
        targetTab: "runner"
    }
];

function renderDashboardPresets() {
    const grid = $("std-presets-grid");
    if (!grid) { return; }
    const activeId = localStorage.getItem("aegis_active_preset") || "";
    const activePreset = QA_PRESETS.find(p => p.id === activeId);
    if ($("std-active-preset-pill")) {
        $("std-active-preset-pill").textContent = activePreset ? `Active: ${activePreset.name}` : "Custom Config";
    }
    const engLabels = {
        "playwright-ts": "Playwright TS",
        "cypress-js": "Cypress JS",
        "pytest-playwright": "Pytest Python",
        "karate-api": "Karate API",
        "java-bdd": "Java • BDD"
    };
    const modeLabels = {
        "runtime-auto": "Auto-Clone",
        "1": "1 Analyst",
        "2": "2 Clones",
        "3": "3 Clones",
        "4": "4 Clones"
    };
    grid.innerHTML = QA_PRESETS.map(p => {
        const isActive = p.id === activeId;
        return `<div class="preset-card ${isActive ? "active" : ""}">
            <div>
                <div class="preset-card-top">
                    <strong>${escapeHtml(p.name)}</strong>
                    <span class="pill ${isActive ? "pill-green" : "pill-indigo"}">${isActive ? "ACTIVE" : escapeHtml(p.badge)}</span>
                </div>
                <p class="feature-meta" style="margin:6px 0 10px;">${escapeHtml(p.description)}</p>
                <div class="preset-tags">
                    <span class="pill pill-muted">${escapeHtml(engLabels[p.engine] || p.engine)}</span>
                    <span class="pill pill-muted">${escapeHtml(modeLabels[p.analystMode] || p.analystMode)}</span>
                    <span class="pill pill-muted">${escapeHtml(p.viewport)}</span>
                    <span class="pill pill-muted">${escapeHtml(p.tags || "all runnable")}</span>
                </div>
            </div>
            <div class="preset-actions">
                <button type="button" class="btn btn-secondary btn-sm preset-apply-btn" data-preset="${p.id}">Apply</button>
                <button type="button" class="btn btn-primary btn-sm preset-open-btn" data-preset="${p.id}">Apply &amp; Open &rarr;</button>
            </div>
        </div>`;
    }).join("");

    grid.querySelectorAll(".preset-apply-btn").forEach(btn => {
        btn.addEventListener("click", () => applyQaPreset(btn.dataset.preset, false));
    });
    grid.querySelectorAll(".preset-open-btn").forEach(btn => {
        btn.addEventListener("click", () => applyQaPreset(btn.dataset.preset, true));
    });
}

function applyQaPreset(presetId, navigateAfter) {
    const p = QA_PRESETS.find(item => item.id === presetId);
    if (!p) { return; }
    localStorage.setItem("aegis_active_preset", p.id);

    if ($("autopilot-engine-select")) {
        $("autopilot-engine-select").value = p.engine;
    }
    if ($("wb-target-framework")) {
        $("wb-target-framework").value = engineToCodegenFramework(p.engine);
    }
    if ($("run-engine-select")) {
        $("run-engine-select").value = p.engine;
        document.querySelectorAll("#run-engine-bar .seg-btn").forEach(b => {
            b.classList.toggle("active", b.dataset.val === p.engine);
        });
        syncUnifiedEngineSelector();
    }
    if ($("run-analyst-mode")) {
        $("run-analyst-mode").value = p.analystMode;
        document.querySelectorAll('[data-sync-select="run-analyst-mode"] .seg-btn').forEach(b => {
            b.classList.toggle("active", b.dataset.val === p.analystMode);
        });
    }
    if ($("run-max-analysts")) { $("run-max-analysts").value = String(p.maxAnalysts || 3); }
    if ($("run-tags")) { $("run-tags").value = p.tags || ""; }
    if ($("run-viewport")) { $("run-viewport").value = p.viewport || "desktop"; }
    if ($("run-healing")) { $("run-healing").value = p.healing || "heuristic-first"; }
    if ($("run-headless")) { $("run-headless").checked = !!p.headless; }

    renderDashboardPresets();
    showToast(`Applied preset: ${p.name}`);

    if (navigateAfter) {
        switchTab(p.targetTab || "runner");
        if (p.openImportDrawer) {
            openStoryImportDrawer("excel");
        }
    }
}

async function refreshDashboardResetCard() {
    try {
        const st = await fetchJson("/api/workspace/reset");
        renderResetModalStatus(st);
    } catch {
        // Non-blocking
    }
}

/* === WORKSPACE RESET & RESTORE MODAL === */
async function openResetWorkspaceModal() {
    const backdrop = $("reset-modal-backdrop");
    if (!backdrop) { return; }
    backdrop.classList.remove("hidden");
    if ($("reset-cleanslate-confirm")) { $("reset-cleanslate-confirm").checked = false; }
    if ($("reset-cleanslate-btn")) { $("reset-cleanslate-btn").disabled = true; }
    try {
        const st = await fetchJson("/api/workspace/reset");
        renderResetModalStatus(st);
    } catch (err) {
        if ($("reset-status-meta")) { $("reset-status-meta").textContent = "Error: " + err.message; }
    }
}

function closeResetWorkspaceModal() {
    if ($("reset-modal-backdrop")) { $("reset-modal-backdrop").classList.add("hidden"); }
}

function renderResetModalStatus(st) {
    if (!st) { return; }
    const lockedCount = st.lockedTests || 0;
    const summaryText = `Current workspace: ${st.totalFeatures} feature file(s) `
        + `(${st.generatedFeatures} generated/imported) • ${st.totalStepFiles} step file(s) `
        + `(${st.generatedStepFiles} custom) • ${lockedCount} locked custom test(s)`;
    const backupText = st.hasBackup
        ? `Last auto-backup: ${st.backupCreatedAt} (${st.backupFeatureCount} features, ${st.backupStepCount} step files)`
        : "No backup created yet — an automatic backup is saved right before every reset.";

    if ($("reset-status-meta")) { $("reset-status-meta").textContent = summaryText; }
    if ($("std-reset-meta")) { $("std-reset-meta").textContent = summaryText; }
    if ($("reset-locked-count")) { $("reset-locked-count").textContent = String(lockedCount); }
    if ($("reset-generated-btn")) {
        $("reset-generated-btn").textContent = `Flush Generated (${st.generatedFeatures} features)`;
    }
    if ($("std-flush-generated-btn")) {
        $("std-flush-generated-btn").textContent = `Flush Generated (${st.generatedFeatures})`;
    }
    if ($("reset-backup-meta")) { $("reset-backup-meta").textContent = backupText; }
    if ($("std-backup-note")) { $("std-backup-note").textContent = backupText; }
    if ($("reset-restore-btn")) { $("reset-restore-btn").disabled = !st.hasBackup; }
    if ($("std-restore-backup-btn")) { $("std-restore-backup-btn").disabled = !st.hasBackup; }
}

async function executeWorkspaceReset(action) {
    const btnId = action === "generated-only" ? "reset-generated-btn"
        : (action === "clean-slate" ? "reset-cleanslate-btn" : "reset-restore-btn");
    const btn = $(btnId);
    const orig = btn ? btn.textContent : "";
    if (btn) { btn.disabled = true; btn.textContent = "Working..."; }
    try {
        const payload = { action };
        if (action === "clean-slate") {
            payload.preserveLocked = $("reset-preserve-locked") ? $("reset-preserve-locked").checked : true;
        }
        const res = await fetchJson("/api/workspace/reset", {
            method: "POST",
            body: JSON.stringify(payload)
        });
        renderResetModalStatus(res.status);
        if ($("reset-cleanslate-confirm")) { $("reset-cleanslate-confirm").checked = false; }
        if ($("reset-cleanslate-btn")) { $("reset-cleanslate-btn").disabled = true; }
        if (action !== "restore") {
            if ($("gherkin-editor")) { $("gherkin-editor").value = ""; }
            if ($("steps-editor")) { $("steps-editor").value = ""; }
            if ($("gherkin-card")) { $("gherkin-card").classList.add("hidden"); }
            if ($("steps-gen-card")) { $("steps-gen-card").classList.add("hidden"); }
            if ($("analysis-output")) { $("analysis-output").classList.add("hidden"); }
            if ($("analysis-empty")) { $("analysis-empty").classList.remove("hidden"); }
            latestBacklogItems = [];
            if ($("backlog-input")) { $("backlog-input").value = ""; }
            if ($("backlog-status")) { $("backlog-status").textContent = ""; }
            if ($("backlog-results-container")) { $("backlog-results-container").innerHTML = ""; }
            if ($("save-all-backlog-btn")) { $("save-all-backlog-btn").classList.add("hidden"); }
            if ($("story-import-validation")) { $("story-import-validation").classList.add("hidden"); }
            if ($("import-stories-table-wrap")) { $("import-stories-table-wrap").innerHTML = ""; }
            if ($("import-checks-list")) { $("import-checks-list").innerHTML = ""; }
            setImportDrawerPill("Click to Import", "");
        }
        await loadWorkspace();
        await loadInsights();
        await refreshAllReportingViews();
        if (window.AegisTestDataGraph) {
            window.AegisTestDataGraph.refresh();
        }
        showToast(res.message);
    } catch (err) {
        showToast("Reset failed: " + err.message, true);
    } finally {
        if (btn) { btn.textContent = orig; }
        try {
            const fresh = await fetchJson("/api/workspace/reset");
            renderResetModalStatus(fresh);
            if (btnId === "reset-generated-btn" && btn) { btn.disabled = false; }
        } catch {
            if (btnId === "reset-generated-btn" && btn) { btn.disabled = false; }
        }
    }
}

/* === LOGIN PAGE -> BOOT SPLASH SELF-TEST -> SELF-TEST DASHBOARD === */
let bootSplashSource = null;

async function initAuthAndBootFlow() {
    try {
        const sess = await fetchJson("/api/auth/session");
        if (sess && sess.authenticated) {
            if ($("sidebar-user-badge")) { $("sidebar-user-badge").textContent = sess.username || "admin"; }
            if ($("std-user-pill")) { $("std-user-pill").textContent = `Signed in as ${sess.displayName || sess.username}`; }
            if ($("aegis-login-screen")) { $("aegis-login-screen").classList.add("hidden"); }
            if (sessionStorage.getItem("aegis_boot_selftest_done") === "1") {
                return;
            }
            startBootSplashSelfTest(sess);
        } else {
            showLoginScreen();
        }
    } catch {
        showLoginScreen();
    }
}

function showLoginScreen() {
    if ($("aegis-splash-screen")) { $("aegis-splash-screen").classList.add("hidden"); }
    if ($("aegis-login-screen")) { $("aegis-login-screen").classList.remove("hidden"); }
    if ($("login-username")) { $("login-username").focus(); }
}

async function handleAegisLogin(event) {
    event.preventDefault();
    const username = $("login-username") ? $("login-username").value.trim() : "";
    const password = $("login-password") ? $("login-password").value : "";
    const errBox = $("login-error-box");
    const btn = $("login-submit-btn");
    if (errBox) { errBox.classList.add("hidden"); }
    if (btn) { btn.disabled = true; btn.textContent = "Signing in..."; }
    try {
        const res = await fetchJson("/api/auth/login", {
            method: "POST",
            body: JSON.stringify({ username, password })
        });
        if ($("sidebar-user-badge")) { $("sidebar-user-badge").textContent = res.username || username; }
        if ($("std-user-pill")) { $("std-user-pill").textContent = `Signed in as ${res.displayName || res.username}`; }
        if ($("aegis-login-screen")) { $("aegis-login-screen").classList.add("hidden"); }
        startBootSplashSelfTest(res);
    } catch (err) {
        if (errBox) {
            errBox.textContent = err.message || "Invalid credentials.";
            errBox.classList.remove("hidden");
        }
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = "Sign In & Launch Self-Test"; }
    }
}

async function handleAegisLogout() {
    try {
        await fetchJson("/api/auth/logout", { method: "POST" });
    } catch {
        // Non-blocking
    }
    if (typeof stopFilmstripPlayback === "function") { stopFilmstripPlayback(); }
    if (runEventSource) { runEventSource.close(); runEventSource = null; }
    if (bootSplashSource) { bootSplashSource.close(); bootSplashSource = null; }
    if (typeof selfTestEventSource !== "undefined" && selfTestEventSource) {
        selfTestEventSource.close();
        selfTestEventSource = null;
    }
    if (typeof runPollTimer !== "undefined" && runPollTimer) { clearInterval(runPollTimer); runPollTimer = null; }
    if (typeof polyPollTimer !== "undefined" && polyPollTimer) { clearInterval(polyPollTimer); polyPollTimer = null; }
    if (typeof recorderPollTimer !== "undefined" && recorderPollTimer) {
        clearInterval(recorderPollTimer);
        recorderPollTimer = null;
    }
    if (typeof wallboardTimer !== "undefined" && wallboardTimer) {
        clearInterval(wallboardTimer);
        wallboardTimer = null;
    }
    if (typeof expCountdownTimer !== "undefined" && expCountdownTimer) {
        clearInterval(expCountdownTimer);
        expCountdownTimer = null;
    }
    sessionStorage.removeItem("aegis_boot_selftest_done");
    const layout = document.querySelector(".studio-layout");
    if (layout) { layout.classList.remove("selftest-focus-mode"); }
    if ($("login-password")) { $("login-password").value = ""; }
    if ($("login-error-box")) { $("login-error-box").classList.add("hidden"); }
    showLoginScreen();
}

function startBootSplashSelfTest(userInfo) {
    if (bootSplashSource) {
        bootSplashSource.close();
        bootSplashSource = null;
    }
    const splash = $("aegis-splash-screen");
    if (splash) { splash.classList.remove("hidden"); }
    if ($("splash-welcome-sub")) {
        const who = (userInfo && (userInfo.displayName || userInfo.username)) || "QA Engineer";
        $("splash-welcome-sub").textContent = `Welcome, ${who} — verifying all Aegis QA Studio systems...`;
    }
    updateSplashProgress(0, 1, "Connecting to Aegis Studio Self-Test Analyst...");
    if ($("splash-ticker")) { $("splash-ticker").innerHTML = ""; }

    const bootLogs = [];
    const recentTicks = [];
    const pushLog = (msg) => {
        const t = new Date().toLocaleTimeString([], { hour12: false });
        bootLogs.push(`[${t}] ${msg}`);
    };
    pushLog("Startup Self-Test Lite started.");

    if (typeof EventSource === "undefined") {
        fetchJson("/api/self-test/run?mode=lite", { method: "POST" }).then(report => {
            finishBootSplash(report, bootLogs, userInfo);
        }).catch(() => {
            if (splash) { splash.classList.add("hidden"); }
        });
        return;
    }

    let bootStreamFinished = false;
    bootSplashSource = new EventSource("/api/self-test/stream?mode=lite");
    bootSplashSource.onmessage = evt => {
        try {
            const msg = JSON.parse(evt.data);
            if (msg.type === "init") {
                updateSplashProgress(0, msg.total || 24, `Queued ${msg.total} Self-Test Lite startup checks...`);
                pushLog(`Planned ${msg.total} Self-Test Lite checks across Studio subsystems.`);
            } else if (msg.type === "check_start") {
                const label = `Checking [${msg.suite}] ${msg.name}...`;
                updateSplashProgress(msg.index, msg.total, label);
                if ($("splash-check-counter")) {
                    $("splash-check-counter").textContent = `Running check ${msg.index + 1} of ${msg.total}`;
                }
            } else if (msg.type === "check_done" && msg.check) {
                const c = msg.check;
                const doneCount = msg.index + 1;
                updateSplashProgress(doneCount, msg.total, `[${c.status}] ${c.suite}: ${c.name}`);
                if ($("splash-check-counter")) {
                    $("splash-check-counter").textContent = `Completed ${doneCount} of ${msg.total} checks`;
                }
                pushLog(`${c.status} (${c.durationMs} ms) [${c.suite}] ${c.name} — ${c.detail}`);
                recentTicks.unshift(c);
                if (recentTicks.length > 3) { recentTicks.pop(); }
                if ($("splash-ticker")) {
                    $("splash-ticker").innerHTML = recentTicks.map(item => {
                        const icon = item.status === "PASS" ? "&#10003;" : (item.status === "WARN" ? "!" : "&#10005;");
                        const clr = item.status === "PASS" ? "#22c55e" : (item.status === "WARN" ? "#f59e0b" : "#ef4444");
                        return `<div class="splash-tick-item">
                            <strong style="color:${clr};">${icon}</strong>
                            <span><strong>${escapeHtml(item.suite)}:</strong> ${escapeHtml(item.name)}</span>
                        </div>`;
                    }).join("");
                }
            } else if ((msg.type === "complete" || msg.type === "done") && msg.report) {
                bootStreamFinished = true;
                if (bootSplashSource) {
                    bootSplashSource.close();
                    bootSplashSource = null;
                }
                pushLog(msg.report.summary);
                finishBootSplash(msg.report, bootLogs, userInfo);
            }
        } catch {
            // Ignore malformed SSE frame
        }
    };
    bootSplashSource.onerror = () => {
        if (bootSplashSource) {
            bootSplashSource.close();
            bootSplashSource = null;
        }
        if (bootStreamFinished) {
            return;
        }
        fetchJson("/api/self-test/run?mode=lite", { method: "POST" }).then(report => {
            finishBootSplash(report, bootLogs, userInfo);
        }).catch(() => {
            if (splash) { splash.classList.add("hidden"); }
        });
    };
}

function updateSplashProgress(done, total, statusText) {
    const pct = total > 0 ? Math.min(100, Math.round((done / total) * 100)) : 0;
    if ($("splash-status-text")) { $("splash-status-text").textContent = statusText; }
    if ($("splash-progress-pct")) { $("splash-progress-pct").textContent = pct + "%"; }
    if ($("splash-progress-fill")) { $("splash-progress-fill").style.width = pct + "%"; }
}

function finishBootSplash(report, bootLogs, userInfo) {
    updateSplashProgress(report.totalChecks || 1, report.totalChecks || 1,
        `Self-Test Complete — ${report.passed}/${report.totalChecks} Checks Passed (${report.totalDurationMs} ms)`);
    if ($("splash-check-counter")) {
        $("splash-check-counter").textContent = "Launching Self-Test Dashboard...";
    }
    const sbBadge = $("sidebar-selftest-badge");
    if (sbBadge) {
        sbBadge.textContent = report.failed > 0
            ? `${report.failed} FAIL`
            : `${report.passed}/${report.totalChecks}`;
        sbBadge.className = "nav-badge " + (report.failed > 0 ? "nav-badge-red" : "nav-badge-cyan");
    }
    renderStartupSelfTestDashboard(report, bootLogs, userInfo);
    sessionStorage.setItem("aegis_boot_selftest_done", "1");

    setTimeout(() => {
        if ($("aegis-splash-screen")) { $("aegis-splash-screen").classList.add("hidden"); }
        showStartupSelfTestDashboard();
        loadWorkspace();
    }, 550);
}

function showStartupSelfTestDashboard() {
    const layout = document.querySelector(".studio-layout");
    if (layout) { layout.classList.add("selftest-focus-mode"); }
    document.querySelectorAll(".tab").forEach(t => t.classList.remove("active"));
    document.querySelectorAll(".tab-panel").forEach(p => p.classList.remove("active"));
    if ($("nav-home-dashboard")) { $("nav-home-dashboard").classList.add("active"); }
    if ($("tab-selftest")) { $("tab-selftest").classList.add("active"); }
    renderDashboardPresets();
    refreshDashboardResetCard();
    loadPlaygroundState();
    if ($("std-kpi-row") && !$("std-kpi-row").children.length) {
        fetchJson("/api/self-test/run", { method: "POST" })
            .then(report => renderStartupSelfTestDashboard(report, [report.summary], null))
            .catch(() => {});
    }
}

/* === QA TRAINING PLAYGROUND === */
let playgroundStateCache = null;

async function loadPlaygroundState() {
    try {
        playgroundStateCache = await fetchJson("/api/playground/state");
        renderPlaygroundState(playgroundStateCache);
        if ($("pg-code-pw") && !$("pg-code-pw").textContent.trim()) {
            translatePlaygroundStep();
        }
    } catch {
        // Non-blocking
    }
}

function reloadPlaygroundIframe() {
    const iframe = $("pg-app-iframe");
    if (iframe) {
        iframe.src = "/playground?t=" + Date.now();
    }
}

function renderPlaygroundState(st) {
    if (!st) { return; }
    const progressText = `${st.completedCount} / ${st.totalMissions} Missions`;
    if ($("pg-progress-pill")) {
        $("pg-progress-pill").textContent = `${st.completedCount} / ${st.totalMissions} Missions Completed`;
    }
    if ($("std-pg-progress-pill")) { $("std-pg-progress-pill").textContent = progressText; }
    if ($("nav-badge-playground")) {
        $("nav-badge-playground").textContent = `${st.completedCount}/${st.totalMissions}`;
    }
    if ($("pg-app-url-code") && st.practiceUrl) {
        $("pg-app-url-code").textContent = st.practiceUrl;
    }

    const activeBugs = [
        st.brokenButtonId, st.wrongCartMath, st.missingImageAlt, st.slowApiDelay, st.apiCheckout500
    ].filter(Boolean).length;
    if ($("pg-bug-count-pill")) {
        $("pg-bug-count-pill").textContent = activeBugs === 0
            ? "Clean Mode (0 Bugs)"
            : `${activeBugs} Bug(s) Injected`;
        $("pg-bug-count-pill").className = "pill " + (activeBugs === 0 ? "pill-green" : "pill-amber");
    }

    if ($("pg-bug-btnid")) { $("pg-bug-btnid").checked = !!st.brokenButtonId; }
    if ($("pg-bug-math")) { $("pg-bug-math").checked = !!st.wrongCartMath; }
    if ($("pg-bug-alt")) { $("pg-bug-alt").checked = !!st.missingImageAlt; }
    if ($("pg-bug-slow")) { $("pg-bug-slow").checked = !!st.slowApiDelay; }
    if ($("pg-bug-500")) { $("pg-bug-500").checked = !!st.apiCheckout500; }

    const grid = $("pg-missions-grid");
    if (!grid) { return; }
    const engNames = {
        "playwright-ts": "Playwright TS",
        "cypress-js": "Cypress JS",
        "pytest-playwright": "Pytest Python",
        "karate-api": "Karate API",
        "java-bdd": "Java • BDD"
    };
    const missions = st.missions || [];
    grid.innerHTML = missions.map(m => {
        const diffCls = m.difficulty === "Beginner" ? "pill-green"
            : (m.difficulty === "Intermediate" ? "pill-indigo" : "pill-amber");
        return `<div class="pg-mission-card ${m.completed ? "completed" : ""}">
            <div>
                <div class="pg-mission-top">
                    <span class="pill ${diffCls}">${escapeHtml(m.difficulty)}</span>
                    <span class="pill pill-muted">${escapeHtml(engNames[m.recommendedEngine] || m.recommendedEngine)}</span>
                </div>
                <strong style="font-size:14px;">${escapeHtml(m.title)}</strong>
                <p class="feature-meta" style="margin:6px 0;">${escapeHtml(m.goal)}</p>
                <div class="feature-meta" style="margin:0; color:var(--accent-soft, #38bdf8);">Hint: ${escapeHtml(m.bugHint)}</div>
            </div>
            <div class="pg-mission-actions">
                <label class="inline-check" style="margin:0;">
                    <input type="checkbox" class="pg-mission-check" data-mission-id="${escapeHtml(m.id)}" ${m.completed ? "checked" : ""}>
                    Done
                </label>
                <div style="display:flex; gap:6px; flex-wrap:wrap;">
                    <button type="button" class="btn btn-secondary btn-sm pg-load-wb-btn" data-mission-id="${escapeHtml(m.id)}">Load in Workbench</button>
                    <button type="button" class="btn btn-success btn-sm pg-autopilot-btn" data-mission-id="${escapeHtml(m.id)}">Autopilot &rarr;</button>
                </div>
            </div>
        </div>`;
    }).join("");

    grid.querySelectorAll(".pg-mission-check").forEach(cb => {
        cb.addEventListener("change", () => togglePlaygroundMission(cb.dataset.missionId, cb.checked));
    });
    grid.querySelectorAll(".pg-load-wb-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const m = missions.find(item => item.id === btn.dataset.missionId);
            if (m) { loadMissionIntoWorkbench(m, st.practiceUrl); }
        });
    });
    grid.querySelectorAll(".pg-autopilot-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            const m = missions.find(item => item.id === btn.dataset.missionId);
            if (m) { autopilotPlaygroundMission(m, st.practiceUrl); }
        });
    });
}

async function pushPlaygroundBugs() {
    try {
        const updated = await fetchJson("/api/playground/state", {
            method: "POST",
            body: JSON.stringify({
                action: "bugs",
                brokenButtonId: !!($("pg-bug-btnid") && $("pg-bug-btnid").checked),
                wrongCartMath: !!($("pg-bug-math") && $("pg-bug-math").checked),
                missingImageAlt: !!($("pg-bug-alt") && $("pg-bug-alt").checked),
                slowApiDelay: !!($("pg-bug-slow") && $("pg-bug-slow").checked),
                apiCheckout500: !!($("pg-bug-500") && $("pg-bug-500").checked)
            })
        });
        playgroundStateCache = updated;
        renderPlaygroundState(updated);
        reloadPlaygroundIframe();
        showToast("Updated Playground bug switches and reloaded practice app.");
    } catch (err) {
        showToast("Playground update failed: " + err.message, true);
    }
}

async function togglePlaygroundMission(missionId, completed) {
    try {
        const updated = await fetchJson("/api/playground/state", {
            method: "POST",
            body: JSON.stringify({ action: "mission", missionId, completed })
        });
        playgroundStateCache = updated;
        renderPlaygroundState(updated);
    } catch (err) {
        showToast("Failed to update mission: " + err.message, true);
    }
}

async function resetPlayground() {
    try {
        const updated = await fetchJson("/api/playground/state", {
            method: "POST",
            body: JSON.stringify({ action: "reset" })
        });
        playgroundStateCache = updated;
        renderPlaygroundState(updated);
        reloadPlaygroundIframe();
        showToast("Playground reset: all 5 bugs turned off and mission progress cleared.");
    } catch (err) {
        showToast("Reset failed: " + err.message, true);
    }
}

function loadMissionIntoWorkbench(mission, practiceUrl) {
    if ($("story-id")) { $("story-id").value = "TRAIN-" + mission.id; }
    if ($("story-url")) { $("story-url").value = practiceUrl || (window.location.origin + "/playground"); }
    if ($("story-stage")) { $("story-stage").value = "ready-for-qa"; }
    if ($("story-capability")) { $("story-capability").value = "playground"; }
    if ($("story-input")) { $("story-input").value = mission.acceptanceCriteria || ""; }
    if ($("autopilot-engine-select") && mission.recommendedEngine) {
        $("autopilot-engine-select").value = mission.recommendedEngine;
    }
    if ($("wb-target-framework") && mission.recommendedEngine) {
        $("wb-target-framework").value = engineToCodegenFramework(mission.recommendedEngine);
    }
    switchTab("workbench");
    showToast(`Loaded ${mission.title} into Story-to-Gherkin Workbench!`);
}

function autopilotPlaygroundMission(mission, practiceUrl) {
    openAutopilotConfigModal({
        subtitle: `Run ${mission.title} against your local Practice App (${practiceUrl || window.location.origin + "/playground"}).`,
        defaultEngine: mission.recommendedEngine || "playwright-ts",
        onConfirm: async ({ engine, analystMode, maxAnalysts }) => {
            try {
                const res = await fetchJson("/api/autopilot", {
                    method: "POST",
                    body: JSON.stringify({
                        targetUrl: practiceUrl || (window.location.origin + "/playground"),
                        story: mission.acceptanceCriteria,
                        capability: "playground",
                        storyId: "TRAIN-" + mission.id,
                        engine,
                        devContext: "",
                        scanLivePage: false,
                        autoRun: true,
                        analystMode,
                        maxAnalysts
                    })
                });
                if (res.analysis) {
                    await renderStoryAnalysisResult(res.analysis);
                }
                showToast(`Autopilot launched ${mission.id} on ${res.engine}!`);
                if ($("run-engine-select")) {
                    $("run-engine-select").value = res.engine;
                    document.querySelectorAll("#run-engine-bar .seg-btn").forEach(b => {
                        b.classList.toggle("active", b.dataset.val === res.engine);
                    });
                    syncUnifiedEngineSelector();
                }
                if ($("run-tags")) { $("run-tags").value = res.tagFilter || ""; }
                switchTab("runner");
                connectRunSseStream();
                startPollingRun();
                togglePlaygroundMission(mission.id, true);
            } catch (err) {
                showToast("Mission Autopilot failed: " + err.message, true);
            }
        }
    });
}

async function translatePlaygroundStep() {
    const step = $("pg-syntax-input") ? $("pg-syntax-input").value.trim() : "";
    if (!step) { return; }
    try {
        const res = await fetchJson("/api/playground/translate", {
            method: "POST",
            body: JSON.stringify({ step })
        });
        if ($("pg-code-pw")) { $("pg-code-pw").textContent = res.playwrightTs || ""; }
        if ($("pg-code-cy")) { $("pg-code-cy").textContent = res.cypressJs || ""; }
        if ($("pg-code-py")) { $("pg-code-py").textContent = res.pytestPy || ""; }
        if ($("pg-code-java")) { $("pg-code-java").textContent = res.javaBdd || ""; }
    } catch (err) {
        showToast("Translate failed: " + err.message, true);
    }
}

let lastStartupSelfTestReport = null;
let stdStatusFilter = "ALL";

async function runLiveBrowserSelfTest() {
    try {
        const status = await fetchJson("/api/self-test/live-browser", { method: "POST" });
        wasRunning = !!status.running;
        renderRunStatus(status);
        switchTab("runner");
        connectRunSseStream();
        startPollingRun();
        showToast("Live Browser Self-Test launched (Headless Firefox) — Full Report & Filmstrip will publish automatically!");
    } catch (err) {
        showToast("Live Browser Self-Test failed to start: " + err.message, true);
    }
}

function setStdStatusFilter(status) {
    stdStatusFilter = status || "ALL";
    document.querySelectorAll("#std-filter-pills .seg-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.stdFilter === stdStatusFilter);
    });
    renderStartupSelfTestSuites();
}

function buildSelfTestCheckTooltip(check) {
    const st = (check.status || "").toUpperCase();
    const text = `${check.name || ""} ${check.detail || ""}`.toLowerCase();
    if (st === "PASS") {
        return "PASS: Verified working properly with zero issues detected.";
    }
    if (st === "WARN") {
        let hint = "Safe to continue — this is an informational note, not an error.";
        if (text.includes("clean-slate")) {
            hint = "Clean-slate workspace is empty by design. Import stories, launch a Playground mission, or click Restore Backup below.";
        } else if (text.includes("gemini_api_key") || text.includes("local mode")) {
            hint = "Optional: export GEMINI_API_KEY to enable cloud Gemini AI, or keep running 100% free locally.";
        } else if (text.includes("report") || text.includes("run any suite")) {
            hint = "Run any test suite once (or click Autopilot on a Playground mission) to generate fresh interactive HTML reports.";
        } else if (text.includes("selfhealing") || text.includes("demo locator")) {
            hint = "Expected if SelfHealingSteps.java was patched or flushed during a workspace reset.";
        }
        return `WARN (Non-blocking): ${hint}`;
    }
    return `FAIL (Action Required): ${check.detail || "Check failed — review the detail and re-run Self-Test after fixing."}`;
}

async function copyStartupSelfTestReport() {
    if (!lastStartupSelfTestReport) {
        showToast("No Self-Test report loaded yet.", true);
        return;
    }
    const r = lastStartupSelfTestReport;
    const lines = [
        `Aegis QA Studio Self-Test Report — ${r.overallVerdict}`,
        r.summary,
        ""
    ].concat((r.checks || []).map(c => `[${c.status}] (${c.durationMs}ms) ${c.suite} :: ${c.name} — ${c.detail}`));
    try {
        await navigator.clipboard.writeText(lines.join("\n"));
        showToast("Copied full Self-Test diagnostic report to clipboard.");
    } catch {
        showToast("Could not access clipboard.", true);
    }
}

function renderStartupSelfTestSuites() {
    const grid = $("std-suites-grid");
    if (!grid || !lastStartupSelfTestReport) { return; }
    const query = ($("std-check-search") ? $("std-check-search").value : "").trim().toLowerCase();
    const checks = (lastStartupSelfTestReport.checks || []).filter(c => {
        if (stdStatusFilter !== "ALL" && c.status !== stdStatusFilter) {
            return false;
        }
        if (query) {
            const hay = `${c.suite} ${c.name} ${c.detail} ${c.status}`.toLowerCase();
            if (!hay.includes(query)) { return false; }
        }
        return true;
    });
    if (!checks.length) {
        grid.innerHTML = `<div class="card" style="grid-column:1/-1; text-align:center; padding:24px;">
            <strong>No diagnostic checks match this filter.</strong>
            <div class="feature-meta" style="margin-top:4px;">Switch filter back to All or clear your search term.</div>
        </div>`;
        return;
    }
    const bySuite = new Map();
    checks.forEach(c => {
        if (!bySuite.has(c.suite)) { bySuite.set(c.suite, []); }
        bySuite.get(c.suite).push(c);
    });
    grid.innerHTML = Array.from(bySuite.entries()).map(([suite, items]) => {
        const passCount = items.filter(c => c.status === "PASS").length;
        const warnCount = items.filter(c => c.status === "WARN").length;
        const failCount = items.filter(c => c.status === "FAIL").length;
        const badgeText = failCount > 0
            ? `${failCount} Failed`
            : (warnCount > 0 ? `${passCount}/${items.length} Pass • ${warnCount} Warn` : `${passCount}/${items.length} Passed`);
        const badgeCls = failCount > 0 ? "pill-red" : (warnCount > 0 ? "pill-amber" : "pill-indigo");
        const rows = items.map(c => {
            const pCls = c.status === "PASS" ? "pill-green"
                : (c.status === "WARN" ? "pill-amber" : "pill-red");
            const tip = buildSelfTestCheckTooltip(c);
            return `<div class="std-check-row">
                <div>
                    <strong>${escapeHtml(c.name)}</strong>
                    <div class="feature-meta" style="margin:2px 0 0;">${escapeHtml(c.detail)}</div>
                </div>
                <div style="text-align:right; white-space:nowrap;">
                    <span class="pill ${pCls} std-tip-badge" tabindex="0" data-tooltip="${escapeHtml(tip)}">${escapeHtml(c.status)} &#9432;</span>
                    <div class="feature-meta" style="margin:2px 0 0;">${c.durationMs} ms</div>
                </div>
            </div>`;
        }).join("");
        return `<div class="card">
            <div class="card-header" style="margin-bottom:8px;">
                <h3 style="margin:0;">${escapeHtml(suite)}</h3>
                <span class="pill ${badgeCls}">${badgeText}</span>
            </div>
            ${rows}
        </div>`;
    }).join("");
}

function renderStartupSelfTestDashboard(report, bootLogs, userInfo) {
    if (!report) { return; }
    lastStartupSelfTestReport = report;
    const pill = $("std-verdict-pill");
    if (pill) {
        pill.textContent = report.overallVerdict || "ALL GREEN";
        pill.className = "pill " + (report.failed > 0 ? "pill-red"
            : (report.warnings > 0 ? "pill-amber" : "pill-green"));
    }
    if ($("std-summary-text")) {
        $("std-summary-text").textContent = report.summary
            + " Hover over any PASS, WARN, or FAIL badge for guidance, or use the filter tools below.";
    }
    if ($("std-user-pill") && userInfo) {
        $("std-user-pill").textContent = `Signed in as ${userInfo.displayName || userInfo.username}`;
    }
    if ($("std-kpi-row")) {
        $("std-kpi-row").innerHTML = `
            <div class="chaos-kpi std-kpi-clickable" data-kpi-filter="ALL" title="Show all diagnostic checks"><strong>${report.totalChecks}</strong><span>Total Diagnostics</span></div>
            <div class="chaos-kpi std-kpi-clickable" data-kpi-filter="PASS" title="Filter to verified PASS checks"><strong style="color:#22c55e;">${report.passed}</strong><span>Checks Passed</span></div>
            <div class="chaos-kpi std-kpi-clickable" data-kpi-filter="WARN" title="Filter to non-blocking WARN notes"><strong style="color:${report.warnings ? "#f59e0b" : "#22c55e"};">${report.warnings || 0}</strong><span>Warnings (Notes)</span></div>
            <div class="chaos-kpi std-kpi-clickable" data-kpi-filter="FAIL" title="Filter to blocking FAIL issues"><strong style="color:${report.failed ? "#ef4444" : "#22c55e"};">${report.failed}</strong><span>Failures</span></div>
            <div class="chaos-kpi"><strong>${report.totalDurationMs} ms</strong><span>Boot Audit Time</span></div>
        `;
        $("std-kpi-row").querySelectorAll("[data-kpi-filter]").forEach(tile => {
            tile.addEventListener("click", () => setStdStatusFilter(tile.dataset.kpiFilter));
        });
    }
    const counts = {
        ALL: report.totalChecks || 0,
        PASS: report.passed || 0,
        WARN: report.warnings || 0,
        FAIL: report.failed || 0
    };
    document.querySelectorAll("#std-filter-pills .seg-btn").forEach(b => {
        const key = b.dataset.stdFilter;
        const lbl = key === "ALL" ? "All" : key;
        b.textContent = `${lbl} (${counts[key] ?? 0})`;
    });
    renderStartupSelfTestSuites();
    if ($("std-audit-log")) {
        $("std-audit-log").textContent = (bootLogs || []).join("\n");
    }
}

initThemeAndSidebar();
initCommandPalette();
let latestAboutSnapshot = null;

function formatUptime(totalSecs) {
    const s = Math.max(0, Number(totalSecs) || 0);
    const hrs = Math.floor(s / 3600);
    const mins = Math.floor((s % 3600) / 60);
    const secs = s % 60;
    if (hrs > 0) { return `${hrs}h ${mins}m ${secs}s`; }
    if (mins > 0) { return `${mins}m ${secs}s`; }
    return `${secs}s`;
}

let aboutRoadmapFilter = "ALL";

function switchAboutTab(tab = "info") {
    const showRoadmap = tab === "roadmap";
    if ($("about-pane-info")) { $("about-pane-info").classList.toggle("hidden", showRoadmap); }
    if ($("about-pane-roadmap")) { $("about-pane-roadmap").classList.toggle("hidden", !showRoadmap); }
    document.querySelectorAll("#about-subtab-bar .seg-btn").forEach(b => {
        b.classList.toggle("active", b.dataset.aboutTab === tab);
    });
}

function renderAboutRoadmap(milestones) {
    const box = $("about-roadmap-list");
    if (!box) { return; }
    const items = (milestones || []).filter(m =>
        aboutRoadmapFilter === "ALL" || m.status === aboutRoadmapFilter);
    if (!items.length) {
        box.innerHTML = `<div class="empty-state">No milestones in this category.</div>`;
        return;
    }
    box.innerHTML = items.map(m => {
        const cls = "rm-" + String(m.status || "planned").toLowerCase();
        const badgeCls = m.status === "SHIPPED" ? "pill-green"
            : (m.status === "UP_NEXT" ? "pill-indigo"
                : (m.status === "VISION" ? "pill-cyan" : "pill-amber"));
        const statusLabel = m.status === "UP_NEXT" ? "UP NEXT" : m.status;
        const bullets = (m.highlights || []).map(h => `<li>${escapeHtml(h)}</li>`).join("");
        return `
            <div class="roadmap-card ${cls}">
                <div class="roadmap-card-head">
                    <div style="display:flex; align-items:center; gap:8px; flex-wrap:wrap;">
                        <span class="pill pill-muted">${escapeHtml(m.version)}</span>
                        <strong>${escapeHtml(m.title)}</strong>
                    </div>
                    <div style="display:flex; align-items:center; gap:6px;">
                        <span class="feature-meta" style="margin:0;">${escapeHtml(m.targetWindow || "")}</span>
                        <span class="pill ${badgeCls}">${escapeHtml(statusLabel)}</span>
                    </div>
                </div>
                <ul>${bullets}</ul>
            </div>
        `;
    }).join("");
}

async function openAboutModal(defaultTab = "info") {
    const backdrop = $("about-modal-backdrop");
    if (!backdrop) { return; }
    backdrop.classList.remove("hidden");
    switchAboutTab(defaultTab);
    try {
        const info = await fetchJson("/api/about");
        latestAboutSnapshot = info;
        if ($("about-app-name")) { $("about-app-name").textContent = info.appName || "Aegis QA Studio"; }
        if ($("about-version-badge")) { $("about-version-badge").textContent = info.versionDisplay || "v2701.3"; }
        if ($("about-trigger-btn")) { $("about-trigger-btn").textContent = info.versionDisplay || "v2701.3"; }
        if ($("about-tagline")) { $("about-tagline").textContent = info.tagline || ""; }
        if ($("about-release-label")) {
            $("about-release-label").textContent = `${info.releaseLabel || ""} • Version ${info.version || ""}`;
        }
        if ($("about-runtime-grid")) {
            const cells = [
                ["Version", `${info.versionDisplay} (${info.releaseLabel})`],
                ["Git Revision", `${info.gitBranch || "main"} @ ${info.gitCommit || "local"}`],
                ["Java Runtime", info.javaVersion || "Java 17"],
                ["Host OS", info.osInfo || "Unknown"],
                ["Server Uptime", formatUptime(info.uptimeSeconds)],
                ["AI Analyst Engine", info.aiConfigured ? `Gemini AI (${info.aiModel})` : "Local Heuristic Mode"],
                ["Active Environment", `${info.activeEnvironment} (${info.activeBaseUrl})`],
                ["Workspace Inventory", `${info.featureCount} feature(s) • ${info.stepCount} step pattern(s)`]
            ];
            $("about-runtime-grid").innerHTML = cells.map(([k, v]) =>
                `<div class="about-kv"><span>${escapeHtml(k)}</span><strong>${escapeHtml(v)}</strong></div>`
            ).join("");
        }
        if ($("about-engines-strip")) {
            $("about-engines-strip").innerHTML = (info.engines || []).map(e =>
                `<span class="about-engine-chip" title="${escapeHtml(e.language)} — ${e.ready ? "Ready" : "Install needed"}">
                    <span class="about-engine-dot ${e.ready ? "" : "warn"}"></span>
                    ${escapeHtml(e.label)}
                </span>`
            ).join("");
        }
        if ($("about-capabilities-list")) {
            $("about-capabilities-list").innerHTML = (info.capabilities || [])
                .map(c => `<span class="pill pill-indigo">${escapeHtml(c)}</span>`).join("");
        }
        if ($("about-stack-list")) {
            $("about-stack-list").innerHTML = (info.techStack || [])
                .map(t => `<span class="pill pill-muted">${escapeHtml(t)}</span>`).join("");
        }
        if ($("about-author-line")) {
            $("about-author-line").textContent = `Built by ${info.author || "Graham Thomson"} • ${info.license || ""}`;
        }
        renderAboutRoadmap(info.roadmap || []);
    } catch (err) {
        showToast("Could not load About info: " + err.message, true);
    }
}

function closeAboutModal() {
    if ($("about-modal-backdrop")) {
        $("about-modal-backdrop").classList.add("hidden");
    }
}

async function copyAboutDiagnostics() {
    const info = latestAboutSnapshot;
    if (!info) {
        showToast("Diagnostics not loaded yet.", true);
        return;
    }
    const engines = (info.engines || [])
        .map(e => `${e.label}: ${e.ready ? "READY" : "NOT INSTALLED"}`).join(" | ");
    const text = [
        `${info.appName} ${info.versionDisplay} (${info.releaseLabel})`,
        `Git: ${info.gitBranch} @ ${info.gitCommit}`,
        `Java: ${info.javaVersion} | OS: ${info.osInfo}`,
        `Uptime: ${formatUptime(info.uptimeSeconds)} | AI: ${info.aiConfigured ? info.aiModel : "Local Heuristic"}`,
        `Environment: ${info.activeEnvironment} (${info.activeBaseUrl})`,
        `Workspace: ${info.featureCount} feature(s), ${info.stepCount} step pattern(s)`,
        `Engines: ${engines}`
    ].join("\n");
    try {
        await navigator.clipboard.writeText(text);
        showToast("Copied system diagnostics to clipboard!");
    } catch {
        showToast("Clipboard permission unavailable.", true);
    }
}

let testModePollTimer = null;

function openTestModeModal() {
    const bd = $("test-mode-modal-backdrop");
    if (!bd) { return; }
    bd.classList.remove("hidden");
    fetchJson("/api/test-mode/status").then(st => {
        renderTestModeStatus(st);
        if (st.running) {
            startTestModePolling();
        }
    }).catch(() => {});
}

function closeTestModeModal() {
    const bd = $("test-mode-modal-backdrop");
    if (bd) { bd.classList.add("hidden"); }
}

function startTestModePolling() {
    if (testModePollTimer) { return; }
    testModePollTimer = setInterval(async () => {
        try {
            const st = await fetchJson("/api/test-mode/status");
            renderTestModeStatus(st);
            if (!st.running) {
                clearInterval(testModePollTimer);
                testModePollTimer = null;
            }
        } catch {
            // Keep polling on transient error
        }
    }, 1000);
}

function renderTestModeStatus(st) {
    if (!st) { return; }
    if ($("tm-start-btn")) { $("tm-start-btn").disabled = !!st.running; }
    if ($("tm-stop-btn")) { $("tm-stop-btn").disabled = !st.running; }
    if ($("tm-phase-label")) { $("tm-phase-label").textContent = st.phase || "Ready"; }
    const pct = Math.max(0, Math.min(100, st.progressPercent || 0));
    if ($("tm-pct-label")) { $("tm-pct-label").textContent = `${pct}%`; }
    if ($("tm-elapsed-label")) { $("tm-elapsed-label").textContent = formatDuration(st.elapsedSeconds || 0); }
    const bar = $("tm-progress-bar");
    if (bar) {
        bar.style.width = `${pct}%`;
        bar.className = "progress-fill " + (st.running ? "running"
            : (st.verdict === "FAILED" ? "failed" : (st.verdict === "PASSED" || st.verdict === "PASSED_WITH_WARNINGS" ? "success" : "")));
    }
    const vPill = $("tm-verdict-pill");
    if (vPill) {
        vPill.textContent = st.verdict || "IDLE";
        vPill.className = "pill " + (st.running ? "pill-indigo"
            : (st.verdict === "PASSED" ? "pill-green"
                : (st.verdict === "PASSED_WITH_WARNINGS" ? "pill-amber"
                    : (st.verdict === "FAILED" ? "pill-red" : "pill-muted"))));
    }
    const sideBadge = $("sidebar-testmode-badge");
    if (sideBadge) {
        if (st.running) {
            sideBadge.textContent = "RUN";
            sideBadge.className = "nav-badge nav-badge-cyan";
        } else if (st.verdict === "PASSED") {
            sideBadge.textContent = "PASS";
            sideBadge.className = "nav-badge nav-badge-cyan";
        } else if (st.verdict === "PASSED_WITH_WARNINGS") {
            sideBadge.textContent = "WARN";
            sideBadge.className = "nav-badge nav-badge-amber";
        } else if (st.verdict === "FAILED") {
            sideBadge.textContent = "FAIL";
            sideBadge.className = "nav-badge nav-badge-red";
        }
    }
    if ($("tm-count-passed")) { $("tm-count-passed").textContent = `Passed: ${st.passedSteps || 0}`; }
    if ($("tm-count-warned")) { $("tm-count-warned").textContent = `Warnings: ${st.warnedSteps || 0}`; }
    if ($("tm-count-failed")) { $("tm-count-failed").textContent = `Failed: ${st.failedSteps || 0}`; }
    if ($("tm-shadow-port")) {
        $("tm-shadow-port").textContent = st.shadowPort > 0
            ? `Shadow Port: :${st.shadowPort}` : "Shadow Port: --";
    }
    const listEl = $("tm-steps-list");
    if (listEl) {
        const steps = st.steps || [];
        if (!steps.length) {
            listEl.innerHTML = st.running
                ? `<div class="empty-state">Shadow Aegis server is booting &amp; launching Firefox E2E journey...</div>`
                : `<div class="empty-state">Click <strong>Run App Test Mode</strong> above to watch Aegis verify itself across ${st.totalSteps || 16} end-to-end user journeys.</div>`;
        } else {
            listEl.innerHTML = steps.map(s => {
                const cls = s.status === "PASS" ? "pass" : (s.status === "WARN" ? "warn" : "fail");
                const pill = s.status === "PASS" ? "pill-green" : (s.status === "WARN" ? "pill-amber" : "pill-red");
                return `<div class="tm-step-row ${cls}">
                    <div>
                        <strong>${s.index}. ${escapeHtml(s.name)}</strong>
                        <div class="tm-step-meta">${escapeHtml(s.detail)}</div>
                    </div>
                    <div style="display:flex; align-items:center; gap:6px; flex-shrink:0;">
                        <span class="feature-meta" style="margin:0;">${s.durationMs ? (s.durationMs / 1000).toFixed(1) + "s" : ""}</span>
                        <span class="pill ${pill}">${escapeHtml(s.status)}</span>
                    </div>
                </div>`;
            }).join("");
        }
    }
    const shotsSec = $("tm-shots-section");
    const shotsGrid = $("tm-shots-grid");
    if (shotsSec && shotsGrid) {
        const shots = st.screenshots || [];
        shotsSec.classList.toggle("hidden", !shots.length);
        if (shots.length) {
            const ts = Date.now();
            shotsGrid.innerHTML = shots.map(u => {
                const safeUrl = safeAssetUrl(u);
                if (!safeUrl) { return ""; }
                const name = u.split("/").pop().replace(/\.png$/i, "").replace(/_/g, " ");
                return `<a class="tm-shot-card" href="${escapeHtml(safeUrl)}?t=${ts}" target="_blank" rel="noopener noreferrer">
                    <img src="${escapeHtml(safeUrl)}?t=${ts}" alt="${escapeHtml(name)}">
                    <span>${escapeHtml(name)}</span>
                </a>`;
            }).join("");
        }
    }
    if ($("tm-console-log") && Array.isArray(st.logs) && st.logs.length) {
        const pre = $("tm-console-log");
        pre.textContent = st.logs.join("\n");
        pre.scrollTop = pre.scrollHeight;
    }
}

function initTestModeModal() {
    if ($("test-mode-trigger-btn")) {
        $("test-mode-trigger-btn").addEventListener("click", openTestModeModal);
    }
    if ($("tm-close-btn")) {
        $("tm-close-btn").addEventListener("click", closeTestModeModal);
    }
    if ($("test-mode-modal-backdrop")) {
        $("test-mode-modal-backdrop").addEventListener("click", e => {
            if (e.target === $("test-mode-modal-backdrop")) { closeTestModeModal(); }
        });
    }
    if ($("tm-start-btn")) {
        $("tm-start-btn").addEventListener("click", async () => {
            try {
                const headed = !!($("tm-headed-toggle") && $("tm-headed-toggle").checked);
                const allEngines = !($("tm-engines-toggle") && !$("tm-engines-toggle").checked);
                const st = await fetchJson("/api/test-mode/start", {
                    method: "POST",
                    headers: { "Content-Type": "application/json" },
                    body: JSON.stringify({ headed, allEngines })
                });
                renderTestModeStatus(st);
                startTestModePolling();
                showToast(headed
                    ? "App Test Mode started — watch the Firefox window!"
                    : "App Test Mode running against isolated shadow server!");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
    if ($("tm-stop-btn")) {
        $("tm-stop-btn").addEventListener("click", async () => {
            try {
                const st = await fetchJson("/api/test-mode/stop", { method: "POST" });
                renderTestModeStatus(st);
                showToast("App Test Mode stopped.");
            } catch (err) {
                showToast(err.message, true);
            }
        });
    }
}

/* =========================================================================
   v2701.1 — 2-WEEK SPRINT CYCLES, REGRESSION PACK & THE CONDUCTOR v1
   ========================================================================= */

let latestSprintSnapshot = null;
let latestConductorBriefing = null;
let activeRegressionTierFilter = "all";

async function loadSprintCycleState() {
    try {
        latestSprintSnapshot = await fetchJson("/api/sprints/state");
        renderSprintCycleBanner(latestSprintSnapshot);
        renderRegressionPack(latestSprintSnapshot);
    } catch {
        // Non-fatal during initial boot
    }
}

function renderSprintCycleBanner(snap) {
    if (!snap || !snap.state) { return; }
    const st = snap.state;
    const cycleLabel = `${st.sprintName || ("Sprint " + st.sprintNumber)} · Cycle ${st.cycleNumber || 1}`;
    if ($("sprint-hero-name")) { $("sprint-hero-name").textContent = cycleLabel; }
    if ($("sprint-hero-dates")) {
        $("sprint-hero-dates").textContent = `${st.startDate || ""} → ${st.endDate || ""}`;
    }
    if ($("sprint-hero-goal-pill")) {
        $("sprint-hero-goal-pill").textContent = `2-Week Agile Sprint`;
    }
    if ($("conductor-sprint-pill")) {
        $("conductor-sprint-pill").textContent = cycleLabel;
    }

    const tiles = $("sprint-cycle-tiles");
    if (!tiles) { return; }
    const regTotal = (snap.inSprintRegressionCount || 0) + (snap.shippedRegressionCount || 0);
    tiles.innerHTML = `
        <button type="button" class="sprint-cycle-tile" data-cycle-action="in_dev">
            <span class="tile-label">Waiting in Dev</span>
            <span class="tile-value">${snap.inDevCount || 0}</span>
            <span class="tile-sub">Feature(s) ready for next cycle</span>
        </button>
        <button type="button" class="sprint-cycle-tile tile-active" data-cycle-action="current">
            <span class="tile-label">Current Cycle (Cycle ${st.cycleNumber || 1})</span>
            <span class="tile-value">${snap.currentCycleCount || 0}</span>
            <span class="tile-sub">${snap.currentCyclePassed || 0} passed &bull; ${snap.currentCycleFailed || 0} failed</span>
        </button>
        <button type="button" class="sprint-cycle-tile tile-reg" data-cycle-action="regression">
            <span class="tile-label">Regression Pack</span>
            <span class="tile-value">${regTotal}</span>
            <span class="tile-sub">${snap.inSprintRegressionCount || 0} in-sprint &bull; ${snap.shippedRegressionCount || 0} shipped</span>
        </button>
        <button type="button" class="sprint-cycle-tile tile-heal" data-cycle-action="healing">
            <span class="tile-label">Self-Healing Queue</span>
            <span class="tile-value">${snap.selfHealingCount || 0}</span>
            <span class="tile-sub">Click to fix &amp; verify inline</span>
        </button>
    `;
    tiles.querySelectorAll(".sprint-cycle-tile").forEach(btn => {
        btn.addEventListener("click", () => {
            const act = btn.dataset.cycleAction;
            if (act === "regression") { switchTab("regression"); }
            else if (act === "healing") { switchTab("healing"); }
            else if (act === "current") {
                if ($("run-tags")) { $("run-tags").value = snap.currentCycleTag || "@stage:Ready_in_QA"; }
                showToast("Filtered runner to Current Cycle (@stage:Ready_in_QA)");
            } else if (act === "in_dev") {
                if ($("run-tags")) { $("run-tags").value = "@stage:In_Dev_Backlog"; }
                if ($("run-include-pending")) { $("run-include-pending").checked = true; }
                showToast("Filtered runner to Waiting in Dev (@stage:In_Dev_Backlog)");
            }
        });
    });
}

function renderRegressionPack(snap) {
    if (!snap || !snap.regressionPack) { return; }
    const pack = snap.regressionPack;
    const st = snap.state || {};
    const total = pack.totalScenarios || 0;
    const passed = pack.passedScenarios || 0;
    const failed = pack.failedScenarios || 0;
    const passRate = total > 0 ? Math.round((passed * 100) / total) : 0;
    const totalQuarantined = (pack.activeQuarantinedCount || 0) + (pack.expiredQuarantinedCount || 0);

    const regNav = $("nav-badge-regression");
    if (regNav) { regNav.textContent = String(total); }
    if ($("reg-sprint-badge")) {
        $("reg-sprint-badge").textContent = `${st.sprintName || "Sprint 1"} · Cycle ${st.cycleNumber || 1}`;
    }
    if ($("reg-health-badge")) {
        $("reg-health-badge").textContent = total === 0 ? "Empty Pack" : `${passRate}% Pass Rate`;
        $("reg-health-badge").className = "pill " + (total === 0 ? "pill-muted"
            : (failed > 0 ? "pill-red" : "pill-green"));
    }

    const kpiGrid = $("reg-kpi-grid");
    if (kpiGrid) {
        kpiGrid.innerHTML = `
            <div class="reg-kpi-card">
                <span>Total Regression</span>
                <strong>${total}</strong>
                <small>Protected scenarios across all capabilities</small>
            </div>
            <div class="reg-kpi-card">
                <span>In-Sprint Regression</span>
                <strong>${pack.inSprintScenarios || 0}</strong>
                <small>Passed in earlier cycles of ${escapeHtml(st.sprintName || "this sprint")}</small>
            </div>
            <div class="reg-kpi-card">
                <span>Production Shipped</span>
                <strong>${pack.shippedScenarios || 0}</strong>
                <small>Locked production customer journeys</small>
            </div>
            <div class="reg-kpi-card">
                <span>Latest Health</span>
                <strong>${passed} / ${total}</strong>
                <small>${failed} failing &bull; ${passRate}% green</small>
            </div>
            <div class="reg-kpi-card">
                <span>Flaky / Quarantined</span>
                <strong>${pack.flakyCount || 0} / ${totalQuarantined}</strong>
                <small>${pack.expiredQuarantinedCount ? pack.expiredQuarantinedCount + " expired!" : "Monitored by The Conductor"}</small>
            </div>
        `;
    }

    const capGrid = $("regression-capabilities-grid");
    if (capGrid) {
        const groups = (pack.capabilities || []).map(g => {
            const filtered = (g.features || []).filter(f => {
                if (activeRegressionTierFilter === "in_sprint") { return f.stage === "in_sprint_regression"; }
                if (activeRegressionTierFilter === "shipped") { return f.stage === "shipped"; }
                return true;
            });
            return { ...g, features: filtered };
        }).filter(g => g.features.length > 0);

        if (!groups.length) {
            capGrid.innerHTML = `<div class="empty-state" style="grid-column:1/-1;">No regression tests in this filter yet. Pass scenarios in <strong>Sprint Execution</strong> and click <strong>Start Next Cycle</strong> to lock them into In-Sprint Regression, or <strong>Close Sprint &amp; Ship</strong> to promote them to Production Shipped Regression.</div>`;
        } else {
            capGrid.innerHTML = groups.map(g => {
                const featRows = g.features.map(f => {
                    const isShipped = f.stage === "shipped";
                    const tierPill = isShipped
                        ? `<span class="pill pill-green">Production Shipped</span>`
                        : `<span class="pill pill-indigo">In-Sprint Reg.</span>`;
                    const stUpper = String(f.latestStatus || "NOT_RUN").toUpperCase();
                    const statusPill = stUpper === "FAILED"
                        ? `<span class="pill pill-red">Failed</span>`
                        : ((stUpper === "PASSED" || stUpper === "SUCCESS") ? `<span class="pill pill-green">${f.scenarioCount} passed</span>`
                            : `<span class="pill pill-muted">${f.scenarioCount} test(s)</span>`);
                    const qPill = f.quarantined
                        ? `<span class="pill ${f.quarantineExpired ? "pill-red" : "pill-amber"}">${f.quarantineExpired ? "Quarantine Expired" : "Quarantined"}</span>`
                        : "";
                    return `
                        <div class="reg-feat-row">
                            <div>
                                <strong>${escapeHtml(f.title)}</strong>
                                <div class="feature-meta" style="margin:2px 0 0;"><code>${escapeHtml(f.relativePath)}</code></div>
                            </div>
                            <div class="header-controls">
                                ${qPill}
                                ${tierPill}
                                ${statusPill}
                            </div>
                        </div>
                    `;
                }).join("");
                const capTag = pack.allRegressionTag || "@stage:Shipped_Regression or @stage:In_Sprint_Regression";
                return `
                    <div class="reg-cap-card">
                        <div class="reg-cap-head">
                            <div>
                                <strong style="font-size:15px; text-transform:capitalize;">${escapeHtml(g.capability)}</strong>
                                <div class="feature-meta" style="margin:2px 0 0;">${g.features.length} feature(s) &bull; ${g.inSprintCount} in-sprint &bull; ${g.shippedCount} shipped</div>
                            </div>
                            <button type="button" class="btn btn-primary btn-sm reg-run-cap-btn" data-cap-tag="${escapeHtml(capTag)}">Run Pack</button>
                        </div>
                        <div class="reg-feat-list">${featRows}</div>
                    </div>
                `;
            }).join("");
            capGrid.querySelectorAll(".reg-run-cap-btn").forEach(btn => {
                btn.addEventListener("click", () => triggerTagRun(btn.dataset.capTag));
            });
        }
    }

    const histCard = $("reg-closed-history-card");
    const histList = $("reg-closed-history-list");
    const closed = (st.closedSprints || []);
    if (histCard && histList) {
        histCard.classList.toggle("hidden", closed.length === 0);
        if (closed.length) {
            histList.innerHTML = closed.slice(0, 6).map(c => `
                <div class="reg-feat-row">
                    <div>
                        <strong>${escapeHtml(c.sprintName)}</strong>
                        <span class="feature-meta" style="margin-left:8px;">${c.cyclesCompleted} cycle(s) &bull; closed ${escapeHtml((c.closedAt || "").slice(0, 10))}</span>
                    </div>
                    <span class="pill pill-green">${c.shippedFeatureCount} feature(s) shipped</span>
                </div>
            `).join("");
        }
    }
}

async function handleStartNextCycle(pullInDev = true) {
    try {
        const res = await fetchJson("/api/sprints/next-cycle", {
            method: "POST",
            body: JSON.stringify({ pullInDev })
        });
        showToast(res.message || "Advanced to next Test Cycle!");
        await loadWorkspace();
    } catch (err) {
        showToast("Could not advance cycle: " + err.message, true);
    }
}

async function handleCloseSprintAndShip() {
    try {
        const res = await fetchJson("/api/sprints/close-sprint", {
            method: "POST",
            body: JSON.stringify({})
        });
        showToast(res.message || "Sprint closed and shipped to Production Regression!");
        await loadWorkspace();
    } catch (err) {
        showToast("Could not close sprint: " + err.message, true);
    }
}

let conductorBriefingSeq = 0;

function applyConductorBriefing(briefing) {
    if (!briefing) { return; }
    conductorBriefingSeq++;
    latestConductorBriefing = briefing;
    renderConductorStrip(briefing);
    renderHealingBulkGroups(briefing);
    if ($("conductor-drawer-backdrop") && !$("conductor-drawer-backdrop").classList.contains("hidden")) {
        renderConductorDrawer(briefing);
    }
}

async function loadConductorBriefing() {
    const reqSeq = ++conductorBriefingSeq;
    try {
        const briefing = await fetchJson("/api/conductor/briefing");
        if (reqSeq !== conductorBriefingSeq) {
            return;
        }
        latestConductorBriefing = briefing;
        renderConductorStrip(latestConductorBriefing);
        renderHealingBulkGroups(latestConductorBriefing);
        if ($("conductor-drawer-backdrop") && !$("conductor-drawer-backdrop").classList.contains("hidden")) {
            renderConductorDrawer(latestConductorBriefing);
        }
    } catch {
        // Non-fatal
    }
}

function renderHealingBulkGroups(b) {
    const wrap = $("healing-groups-container");
    const confGate = (b && b.autoHealConfidencePercent) || 90;
    if ($("healing-autoheal-btn")) {
        $("healing-autoheal-btn").textContent = `Auto-Heal \u2265${confGate}%`;
    }
    if (!wrap) { return; }
    const groups = (b && b.locatorGroups) || [];
    const unpatchedGroups = groups.filter(g => !g.allPatched);
    if (!unpatchedGroups.length) {
        wrap.classList.add("hidden");
        wrap.innerHTML = "";
        return;
    }
    wrap.classList.remove("hidden");
    wrap.innerHTML = `
        <div class="conductor-dial-card" style="padding:12px 14px;">
            <div class="card-header" style="margin-bottom:8px;">
                <strong style="font-size:13.5px;">Bulk Locator Groups (${unpatchedGroups.length} unique selector${unpatchedGroups.length === 1 ? "" : "s"})</strong>
                <span class="feature-meta" style="margin:0;">1 broken UI selector affecting multiple tests can be bulk-patched in 1 click</span>
            </div>
            <div class="stack-list" style="gap:6px;">
                ${unpatchedGroups.map((g, i) => `
                    <div class="reg-feat-row">
                        <div>
                            <strong>${escapeHtml(g.targetName)}</strong>
                            <span class="pill ${Math.round(g.maxConfidence * 100) >= confGate ? "pill-green" : "pill-amber"}" style="margin-left:6px;">${Math.round(g.maxConfidence * 100)}% conf</span>
                            <span class="pill pill-indigo" style="margin-left:4px;">${g.unpatchedOccurrences} occurrence(s) &bull; ${(g.matchingFiles || []).length} file(s)</span>
                            <div class="feature-meta" style="margin-top:3px;"><code>${escapeHtml(g.failedLocator)}</code> &rarr; <code>${escapeHtml(g.healedLocator)}</code></div>
                        </div>
                        <button type="button" class="btn btn-primary btn-sm bulk-patch-group-btn" data-grp-idx="${i}">Bulk Patch All</button>
                    </div>
                `).join("")}
            </div>
        </div>
    `;
    wrap.querySelectorAll(".bulk-patch-group-btn").forEach(btn => {
        btn.addEventListener("click", async () => {
            const g = unpatchedGroups[Number(btn.dataset.grpIdx)];
            if (!g) { return; }
            try {
                const res = await fetchJson("/api/healing/bulk-fix", {
                    method: "POST",
                    body: JSON.stringify({
                        targetName: g.targetName,
                        failedLocator: g.failedLocator,
                        healedLocator: g.healedLocator
                    })
                });
                showToast((res && res.result && res.result.message) || "Bulk patch applied!");
                await loadWorkspace();
            } catch (err) {
                showToast("Bulk patch failed: " + err.message, true);
            }
        });
    });
}

async function runConductorAutoHeal() {
    try {
        const res = await fetchJson("/api/conductor/auto-heal", { method: "POST", body: "{}" });
        const sum = res && res.summary;
        showToast((sum && sum.message) || "Confidence-gated auto-heal completed.", !!(sum && sum.blockedByBreaker));
        await loadWorkspace();
    } catch (err) {
        showToast("Auto-heal failed: " + err.message, true);
    }
}

let conductorPolicyDirty = false;

async function saveConductorPolicy() {
    try {
        const autoHealConfidencePercent = Number($("conductor-heal-conf-select") ? $("conductor-heal-conf-select").value : 90);
        const blastRadiusThresholdPercent = Number($("conductor-blast-select") ? $("conductor-blast-select").value : 30);
        const morningBriefEnabled = Boolean($("conductor-brief-enabled") && $("conductor-brief-enabled").checked);
        const morningBriefTime = ($("conductor-brief-time") && $("conductor-brief-time").value) || "09:00";
        const briefing = await fetchJson("/api/conductor/config", {
            method: "POST",
            body: JSON.stringify({
                autoHealConfidencePercent,
                blastRadiusThresholdPercent,
                morningBriefEnabled,
                morningBriefTime
            })
        });
        conductorPolicyDirty = false;
        applyConductorBriefing(briefing);
        showToast("Saved Conductor guardrails & Morning Brief policy!");
    } catch (err) {
        showToast("Could not save policy: " + err.message, true);
    }
}

function formatConductorModeLabel(mode) {
    if (mode === "copilot") { return "Co-Pilot"; }
    if (mode === "autopilot") { return "Autopilot"; }
    return "Advisor";
}

function renderConductorStrip(b) {
    if (!b) { return; }
    const strip = $("conductor-strip");
    if (strip) {
        strip.className = "conductor-strip"
            + (b.criticalCount > 0 ? " sev-critical"
                : (b.warningCount > 0 ? " sev-warning" : ""));
    }
    if ($("conductor-sprint-pill")) {
        $("conductor-sprint-pill").textContent = b.sprintLabel || "Sprint 1 · Cycle 1";
    }
    if ($("conductor-headline")) {
        $("conductor-headline").textContent = b.headline || "Monitoring workspace — all clear.";
    }
    const mode = b.mode || "advisor";
    if ($("conductor-mode-pill")) {
        $("conductor-mode-pill").textContent = formatConductorModeLabel(mode);
        $("conductor-mode-pill").className = "pill " + (mode === "autopilot" ? "pill-green"
            : (mode === "copilot" ? "pill-indigo" : "pill-muted"));
    }
    const actionable = b.actionCount || 0;
    if ($("conductor-alert-count-pill")) {
        $("conductor-alert-count-pill").textContent = actionable === 0
            ? "All Clear" : `${actionable} action${actionable === 1 ? "" : "s"}`;
        $("conductor-alert-count-pill").className = "pill " + (b.criticalCount > 0 ? "pill-red"
            : (b.warningCount > 0 ? "pill-amber" : (actionable > 0 ? "pill-indigo" : "pill-green")));
    }
}

function openConductorDrawer() {
    const bd = $("conductor-drawer-backdrop");
    if (!bd) { return; }
    conductorPolicyDirty = false;
    bd.classList.remove("hidden");
    if (latestConductorBriefing) {
        renderConductorDrawer(latestConductorBriefing);
    }
    loadConductorBriefing();
}

function closeConductorDrawer() {
    conductorPolicyDirty = false;
    const bd = $("conductor-drawer-backdrop");
    if (bd) { bd.classList.add("hidden"); }
}

function renderConductorDrawer(b) {
    if (!b) { return; }
    const mode = b.mode || "advisor";
    if ($("conductor-drawer-verdict")) {
        $("conductor-drawer-verdict").textContent = b.criticalCount > 0 ? "Action Required"
            : (b.warningCount > 0 ? "Attention Needed" : "Healthy");
        $("conductor-drawer-verdict").className = "pill " + (b.criticalCount > 0 ? "pill-red"
            : (b.warningCount > 0 ? "pill-amber" : "pill-green"));
    }
    if ($("conductor-dial-badge")) {
        $("conductor-dial-badge").textContent = formatConductorModeLabel(mode);
    }
    document.querySelectorAll("#conductor-autonomy-dial .seg-btn").forEach(btn => {
        btn.classList.toggle("active", btn.dataset.conductorMode === mode);
    });
    if ($("conductor-dial-desc")) {
        if (mode === "copilot") {
            $("conductor-dial-desc").innerHTML = "<strong>Co-Pilot:</strong> Auto-graduates quarantined tests after 3 consecutive clean passes and recommends cycle &amp; healing actions.";
        } else if (mode === "autopilot") {
            $("conductor-dial-desc").innerHTML = "<strong>Autopilot:</strong> Full hands-free supervision — auto-graduates stable tests and fast-tracks clean cycle handoffs.";
        } else {
            $("conductor-dial-desc").innerHTML = "<strong>Advisor (Safe Default):</strong> Flags sprint cycle readiness, expiring quarantines, and healing actions for your 1-click approval.";
        }
    }
    if ($("conductor-drawer-sprint-label")) {
        $("conductor-drawer-sprint-label").textContent = b.sprintLabel || "Sprint 1 · Cycle 1";
    }
    if ($("conductor-breaker-pill") && b.blastRadius) {
        const br = b.blastRadius;
        $("conductor-breaker-pill").textContent = br.tripped
            ? `TRIPPED (${br.affectedPercent}% / ${br.thresholdPercent}%)`
            : `Breaker Clear (${br.affectedPercent}% / ${br.thresholdPercent}%)`;
        $("conductor-breaker-pill").className = "pill " + (br.tripped ? "pill-red" : "pill-green");
    }
    if (!conductorPolicyDirty) {
        const ensureSelectVal = (sel, val, fmt) => {
            if (!sel || !val) { return; }
            const str = String(val);
            if (!Array.from(sel.options).some(o => o.value === str)) {
                const opt = document.createElement("option");
                opt.value = str;
                opt.textContent = fmt(str);
                sel.appendChild(opt);
            }
            sel.value = str;
        };
        ensureSelectVal($("conductor-heal-conf-select"), b.autoHealConfidencePercent, v => `>= ${v}%`);
        ensureSelectVal($("conductor-blast-select"), b.blastRadiusThresholdPercent, v => `${v}% Suite Limit`);
        if ($("conductor-brief-enabled")) {
            $("conductor-brief-enabled").checked = Boolean(b.morningBriefEnabled);
        }
        if ($("conductor-brief-time") && b.morningBriefTime) {
            $("conductor-brief-time").value = b.morningBriefTime;
        }
    }

    const summary = $("conductor-sprint-summary");
    if (summary && latestSprintSnapshot) {
        const s = latestSprintSnapshot;
        summary.innerHTML = `
            <div class="conductor-mini-kpi"><strong>${s.inDevCount || 0}</strong><span>In Dev</span></div>
            <div class="conductor-mini-kpi"><strong>${s.currentCycleCount || 0}</strong><span>Cycle ${s.state ? s.state.cycleNumber : 1}</span></div>
            <div class="conductor-mini-kpi"><strong>${s.inSprintRegressionCount || 0}</strong><span>In-Sprint Reg</span></div>
            <div class="conductor-mini-kpi"><strong>${s.shippedRegressionCount || 0}</strong><span>Prod Shipped</span></div>
        `;
    }

    const sensors = $("conductor-sensors-strip");
    if (sensors) {
        const qd = b.qualityDrift || { wcagCriticalCount: 0, visualDriftCount: 0 };
        const ih = b.impactHint || { changedFilesCount: 0, impactedScenariosCount: 0, recommendedTagExpression: "" };
        sensors.innerHTML = `
            <div class="conductor-mini-kpi"><strong>${qd.wcagCriticalCount || 0}</strong><span>WCAG Crit</span></div>
            <div class="conductor-mini-kpi"><strong>${qd.visualDriftCount || 0}</strong><span>Visual Drift</span></div>
            <div class="conductor-mini-kpi"><strong>${ih.changedFilesCount || 0}</strong><span>Git Changed</span></div>
            <div class="conductor-mini-kpi"><strong>${ih.impactedScenariosCount || 0}</strong><span>Impacted</span></div>
        `;
    }

    const list = $("conductor-alerts-list");
    if (list) {
        const activeAlerts = (b.alerts || []).filter(a => !a.snoozed);
        const nextHtml = !activeAlerts.length
            ? `<div class="empty-state">All clear — no pending Conductor alerts${b.snoozedCount ? ` (${b.snoozedCount} snoozed)` : ""}.</div>`
            : activeAlerts.map(a => {
                const sevCls = "sev-" + String(a.severity || "info").toLowerCase();
                const pillCls = a.severity === "CRITICAL" ? "pill-red"
                    : (a.severity === "WARNING" ? "pill-amber"
                        : (a.severity === "ACTION" ? "pill-indigo" : "pill-green"));
                const primaryBtn = a.actionType && a.actionLabel
                    ? `<button type="button" class="btn btn-primary btn-sm conductor-act-btn" data-act-type="${escapeHtml(a.actionType)}" data-act-target="${escapeHtml(a.actionTarget || "")}">${escapeHtml(a.actionLabel)}</button>`
                    : "";
                const snoozeBtn = a.severity !== "INFO"
                    ? `<button type="button" class="chip conductor-snooze-btn" data-alert-id="${escapeHtml(a.id)}">Snooze 24h</button>`
                    : "";
                return `
                    <div class="conductor-alert-card ${sevCls}">
                        <div class="conductor-alert-head">
                            <span class="conductor-alert-title">${escapeHtml(a.title)}</span>
                            <span class="pill ${pillCls}">${escapeHtml(a.severity)}</span>
                        </div>
                        <div class="conductor-alert-detail">${escapeHtml(a.detail)}</div>
                        <div class="conductor-alert-actions">
                            ${primaryBtn}
                            ${snoozeBtn}
                        </div>
                    </div>
                `;
            }).join("");
        if (list.dataset.lastRender !== nextHtml) {
            list.dataset.lastRender = nextHtml;
            list.innerHTML = nextHtml;
        }
    }

    const actList = $("conductor-activity-list");
    if (actList) {
        const items = b.recentActivity || [];
        actList.innerHTML = items.length
            ? items.slice(0, 8).map(x => `<div class="conductor-activity-item">${escapeHtml(x)}</div>`).join("")
            : `<div class="feature-meta">No Conductor actions logged yet.</div>`;
    }
}

async function setConductorMode(mode) {
    try {
        const briefing = await fetchJson("/api/conductor/config", {
            method: "POST",
            body: JSON.stringify({ mode })
        });
        applyConductorBriefing(briefing);
        showToast("The Conductor switched to " + formatConductorModeLabel(mode) + " mode.");
    } catch (err) {
        showToast("Could not update Conductor mode: " + err.message, true);
    }
}

async function executeConductorAction(actionType, actionTarget) {
    if (actionType === "open-tab") {
        closeConductorDrawer();
        switchTab(actionTarget || "runner");
        return;
    }
    if (actionType === "run-impacted") {
        closeConductorDrawer();
        triggerTagRun(actionTarget || "");
        return;
    }
    if (actionType === "rerun-scenario") {
        closeConductorDrawer();
        if (actionTarget) {
            handleRerunScenarios([actionTarget], `Re-running "${actionTarget}" via The Conductor...`);
        } else {
            triggerTagRun("@stage:In_Sprint_Regression or @stage:Shipped_Regression or @stage:Ready_in_QA");
        }
        return;
    }
    try {
        const res = await fetchJson("/api/conductor/action", {
            method: "POST",
            body: JSON.stringify({ actionType, actionTarget })
        });
        showToast(res.message || "Conductor action completed.");
        await loadWorkspace();
    } catch (err) {
        showToast("Conductor action failed: " + err.message, true);
    }
}

async function snoozeConductorAlert(alertId) {
    try {
        const briefing = await fetchJson("/api/conductor/snooze", {
            method: "POST",
            body: JSON.stringify({ alertId, hours: 24 })
        });
        applyConductorBriefing(briefing);
        showToast("Alert snoozed for 24 hours.");
    } catch (err) {
        showToast("Snooze failed: " + err.message, true);
    }
}

async function sendConductorDigest() {
    try {
        const res = await fetchJson("/api/conductor/digest", { method: "POST", body: "{}" });
        if (res.briefing) {
            applyConductorBriefing(res.briefing);
        }
        showToast(res.message || "Conductor digest ready.");
    } catch (err) {
        showToast("Digest failed: " + err.message, true);
    }
}

async function runConductorSweep() {
    const btn = $("conductor-sweep-btn");
    if (btn) { btn.disabled = true; btn.textContent = "Sweeping..."; }
    try {
        const res = await fetchJson("/api/conductor/sweep", { method: "POST", body: "{}" });
        if (res.briefing) {
            applyConductorBriefing(res.briefing);
        }
        showToast((res.sweep && res.sweep.summary) || "Conductor sweep complete.");
        await loadWorkspace();
    } catch (err) {
        showToast("Conductor sweep failed: " + err.message, true);
    } finally {
        if (btn) { btn.disabled = false; btn.textContent = "Run Conductor Sweep"; }
    }
}

async function exportConductorPolicy() {
    try {
        const policy = await fetchJson("/api/conductor/policy");
        const json = JSON.stringify(policy, null, 2);
        if (navigator.clipboard && navigator.clipboard.writeText) {
            await navigator.clipboard.writeText(json).catch(() => {});
        }
        showToast("Conductor Policy JSON copied to clipboard for Git sharing.");
    } catch (err) {
        showToast("Policy export failed: " + err.message, true);
    }
}

async function importConductorPolicy() {
    const raw = window.prompt(
        "Paste Conductor Policy JSON to import (from Export Policy or team Git repo):",
        ""
    );
    if (!raw || !raw.trim()) {
        return;
    }
    try {
        const parsed = JSON.parse(raw);
        const res = await fetchJson("/api/conductor/policy", {
            method: "POST",
            body: JSON.stringify(parsed)
        });
        conductorPolicyDirty = false;
        if (res.briefing) {
            applyConductorBriefing(res.briefing);
        }
        showToast("Imported Conductor Policy JSON cleanly.");
    } catch (err) {
        showToast("Policy import failed: " + err.message, true);
    }
}

function initSprintAndConductorUi() {
    if ($("sprint-run-cycle-btn")) {
        $("sprint-run-cycle-btn").addEventListener("click", () => triggerTagRun("@stage:Ready_in_QA"));
    }
    if ($("sprint-run-cycle-reg-btn")) {
        $("sprint-run-cycle-reg-btn").addEventListener("click", () => {
            triggerTagRun("@stage:Ready_in_QA or @stage:In_Sprint_Regression or @stage:Shipped_Regression");
        });
    }
    if ($("sprint-next-cycle-btn")) {
        $("sprint-next-cycle-btn").addEventListener("click", () => handleStartNextCycle(true));
    }
    if ($("sprint-close-ship-btn")) {
        $("sprint-close-ship-btn").addEventListener("click", handleCloseSprintAndShip);
    }

    if ($("reg-run-full-btn")) {
        $("reg-run-full-btn").addEventListener("click", () => {
            triggerTagRun("@stage:In_Sprint_Regression or @stage:Shipped_Regression");
        });
    }
    if ($("reg-run-insprint-btn")) {
        $("reg-run-insprint-btn").addEventListener("click", () => triggerTagRun("@stage:In_Sprint_Regression"));
    }
    if ($("reg-run-shipped-btn")) {
        $("reg-run-shipped-btn").addEventListener("click", () => triggerTagRun("@stage:Shipped_Regression"));
    }
    if ($("reg-close-sprint-btn")) {
        $("reg-close-sprint-btn").addEventListener("click", handleCloseSprintAndShip);
    }
    if ($("reg-refresh-btn")) {
        $("reg-refresh-btn").addEventListener("click", loadSprintCycleState);
    }
    document.querySelectorAll("#reg-tier-filter .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => {
            activeRegressionTierFilter = btn.dataset.regTier || "all";
            document.querySelectorAll("#reg-tier-filter .seg-btn").forEach(b => {
                b.classList.toggle("active", b === btn);
            });
            renderRegressionPack(latestSprintSnapshot);
        });
    });

    if ($("healing-autoheal-btn")) {
        $("healing-autoheal-btn").addEventListener("click", runConductorAutoHeal);
    }
    if ($("healing-verify-all-btn")) {
        $("healing-verify-all-btn").addEventListener("click", startInlineVerifyAll);
    }
    if ($("healing-open-triage-btn")) {
        $("healing-open-triage-btn").addEventListener("click", () => switchTab("triage"));
    }
    if ($("healing-refresh-btn")) {
        $("healing-refresh-btn").addEventListener("click", loadWorkspace);
    }
    if ($("healing-verify-dismiss-btn")) {
        $("healing-verify-dismiss-btn").addEventListener("click", () => {
            latestInlineVerifyStatus = null;
            if ($("healing-verify-banner")) { $("healing-verify-banner").classList.add("hidden"); }
            renderHealingTable((workspaceData && workspaceData.healingEvents) || []);
        });
    }
    if ($("triage-open-healing-btn")) {
        $("triage-open-healing-btn").addEventListener("click", () => switchTab("healing"));
    }
    if ($("triage-open-flaky-btn")) {
        $("triage-open-flaky-btn").addEventListener("click", () => switchTab("insights"));
    }

    document.querySelectorAll(".comms-subtab-btn").forEach(btn => {
        btn.addEventListener("click", () => switchCommsView(btn.dataset.commsView));
    });

    if ($("conductor-open-btn")) {
        $("conductor-open-btn").addEventListener("click", openConductorDrawer);
    }
    if ($("conductor-close-btn")) {
        $("conductor-close-btn").addEventListener("click", closeConductorDrawer);
    }
    if ($("conductor-drawer-backdrop")) {
        $("conductor-drawer-backdrop").addEventListener("click", e => {
            if (e.target === $("conductor-drawer-backdrop")) { closeConductorDrawer(); }
        });
    }
    document.querySelectorAll("#conductor-autonomy-dial .seg-btn").forEach(btn => {
        btn.addEventListener("click", () => setConductorMode(btn.dataset.conductorMode));
    });
    ["conductor-heal-conf-select", "conductor-blast-select",
        "conductor-brief-enabled", "conductor-brief-time"].forEach(id => {
        if ($(id)) {
            $(id).addEventListener("change", () => { conductorPolicyDirty = true; });
            $(id).addEventListener("input", () => { conductorPolicyDirty = true; });
        }
    });
    if ($("conductor-save-policy-btn")) {
        $("conductor-save-policy-btn").addEventListener("click", saveConductorPolicy);
    }
    if ($("conductor-sweep-btn")) {
        $("conductor-sweep-btn").addEventListener("click", runConductorSweep);
    }
    if ($("conductor-autoheal-btn")) {
        $("conductor-autoheal-btn").addEventListener("click", runConductorAutoHeal);
    }
    if ($("conductor-export-policy-btn")) {
        $("conductor-export-policy-btn").addEventListener("click", exportConductorPolicy);
    }
    if ($("conductor-import-policy-btn")) {
        $("conductor-import-policy-btn").addEventListener("click", importConductorPolicy);
    }
    if ($("conductor-alerts-list")) {
        $("conductor-alerts-list").addEventListener("click", e => {
            const actBtn = e.target.closest(".conductor-act-btn");
            if (actBtn) {
                executeConductorAction(actBtn.dataset.actType, actBtn.dataset.actTarget);
                return;
            }
            const snoozeBtn = e.target.closest(".conductor-snooze-btn");
            if (snoozeBtn) {
                snoozeConductorAlert(snoozeBtn.dataset.alertId);
            }
        });
    }
    if ($("conductor-refresh-btn")) {
        $("conductor-refresh-btn").addEventListener("click", loadConductorBriefing);
    }
    if ($("conductor-digest-btn")) {
        $("conductor-digest-btn").addEventListener("click", sendConductorDigest);
    }
}

bindEvents();
initExecutionLayout();
initSprintAndConductorUi();
initTestModeModal();
if (window.AegisNodeCanvas) {
    window.AegisNodeCanvas.init();
}
if (window.AegisPerfDashboard) {
    window.AegisPerfDashboard.init();
}
if (window.AegisTestDataGraph) {
    window.AegisTestDataGraph.init();
}
initAuthAndBootFlow();
loadWorkspace();
loadJiraEnvStatus();
connectRunSseStream();
fetchJson("/api/runs/status").then(status => {
    wasRunning = !!status.running;
    renderRunStatus(status);
    if (status.running) {
        startPollingRun();
    }
}).catch(() => {});
