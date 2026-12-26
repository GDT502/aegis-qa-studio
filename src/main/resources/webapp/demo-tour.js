(function () {
    "use strict";

    const STOPS = [
        {
            title: "Welcome to Aegis QA Studio",
            tab: "workbench",
            selector: ".topbar",
            badge: "Stop 1 of 11 • Overview",
            body: "Welcome to Aegis QA Studio — your Autonomous Quality Command Center. The top bar gives you live workspace KPIs, multi-environment switching, Executive Wallboard, AI status, and the slide-out AI QA Copilot.",
            talkingPoint: "Talking Point: Everything runs 100% locally at $0 with optional Gemini Free Tier AI."
        },
        {
            title: "Story-to-Gherkin Workbench & Sprint Stages",
            tab: "workbench",
            selector: "#story-form",
            badge: "Stop 2 of 11 • Shift-Left BDD",
            body: "Paste any Jira story or Acceptance Criteria. The AI Test Analyst spots coverage gaps, drafts a Dev Testability Contract (data-test hooks), and separates Stage 1 (@pending In-Dev) from Stage 2 (@ready-for-qa live tests).",
            talkingPoint: "Talking Point: Agile teams write BDD specs before code is built without breaking CI."
        },
        {
            title: "Coverage Explorer & Duplicate-Free Glue",
            tab: "coverage",
            selector: "#tab-coverage",
            badge: "Stop 3 of 11 • Living Inventory",
            body: "Inspect every Cucumber feature file and searchable step definition across the repo. Built-in parameterized deduplication guarantees zero ambiguous {int}/{string} step collisions.",
            talkingPoint: "Talking Point: New stories automatically reuse existing BDD step definitions first."
        },
        {
            title: "Elastic Multi-Analyst Runner & Live Cloning",
            tab: "runner",
            selector: "#tab-runner",
            badge: "Stop 4 of 11 • Elastic Scaling",
            body: "Start with 1 Test Analyst and let the Runtime Autoscaler dynamically clone Analyst 2 mid-run if scenarios take too long — or click + Clone Analyst Now to watch work-stealing kick in immediately.",
            talkingPoint: "Talking Point: Cuts regression time in half using live work-stealing queues."
        },
        {
            title: "Live Floating Node Canvas",
            tab: "runner",
            selector: "#canvas-card",
            badge: "Stop 5 of 11 • Visual Architecture",
            body: "Drag, zoom, resize, and inspect your entire test suite as floating connected nodes with animated Bezier data flows, an interactive mini-map, inline feature editing, and SVG/PNG export.",
            talkingPoint: "Talking Point: Stakeholders can literally see Test Analysts claiming batches live."
        },
        {
            title: "Synthetic Test Data — Upstream & Downstream Lineage",
            tab: "testdata",
            selector: "#tab-testdata",
            badge: "Stop 6 of 11 • Data Engineering",
            body: "Generate realistic + fuzz synthetic users, carts, and checkout personas, trace their Upstream → Core Data → Downstream test impact, and click Save & Run Tests to execute data-driven scenarios live.",
            talkingPoint: "Talking Point: Synthetic test data isn't just visual — it powers live Cucumber tests."
        },
        {
            title: "Self-Healing Locators & Inline Fix & Verify",
            tab: "healing",
            selector: "#tab-healing",
            badge: "Stop 7 of 11 • Resilience",
            body: "When UI selectors break, heuristic + Gemini AI self-healing recovers the run automatically — and the 1-Click Code Patcher previews and updates your Java locator source code safely.",
            talkingPoint: "Talking Point: Turns flaky locator failures into 1-click self-remediating PR fixes."
        },
        {
            title: "Performance Observability & Unified Reporting Hub",
            tab: "reporting",
            selector: "#tab-reporting",
            badge: "Stop 8 of 11 • Observability",
            body: "Monitor live JVM CPU/Heap/Threads + HTTP load probes under Performance, and view In-House Pass-Rate Donuts, RTM Audit Exports, Sprint Stage breakdowns, embedded Interactive & Executive Summary reports, Filmstrip Replay & AI Sign-Off under Reporting.",
            talkingPoint: "Talking Point: Executives get 1-click Slack/Markdown sign-off, RTM compliance CSV/HTML, and interactive test docs."
        },
        {
            title: "QA Labs: Click-to-Gherkin, Chaos Proxy, OWASP & CI Pack",
            tab: "labs",
            selector: "#tab-labs",
            badge: "Stop 9 of 11 • QA Superpowers",
            body: "Record real browser clicks straight into Gherkin + Page Object Targets, inject live latency/503/offline faults via the Chaos Proxy, run an OWASP Security Header audit, and inspect your ready-to-ship Docker + GitHub Actions CI Pack.",
            talkingPoint: "Talking Point: Functional, resilience, security, and CI/CD gates all in one Studio."
        },
        {
            title: "QA Training Playground & Bug Injection Lab",
            tab: "playground",
            selector: "#tab-playground",
            badge: "Stop 10 of 11 • Hands-On Training",
            body: "Practice on the built-in offline Aegis Training Store & REST API with 5 live bug-injection switches, 6 guided missions (Beginner to Advanced), and a side-by-side 4-language automation syntax translator.",
            talkingPoint: "Talking Point: Onboard new QA engineers safely with zero external dependencies."
        },
        {
            title: "Aegis Studio Full Self-Test & Executive Wallboard",
            tab: "labs",
            selector: "#self-test-trigger-btn",
            badge: "Stop 11 of 11 • Meta-QA",
            body: "Click Full Self-Test in the bottom-left sidebar to watch Aegis stream live health & security hardening checks across UI wiring, BDD glue, HTTP endpoints, RTM, Conductor v2 & CI pack — also enforced automatically on every build!",
            talkingPoint: "Talking Point: The Studio even QA-tests itself automatically on every build."
        }
    ];

    let activeIndex = -1;
    let overlayEl = null;
    let spotlightEl = null;
    let cardEl = null;

    function ensureElements() {
        if (overlayEl) {
            return;
        }
        overlayEl = document.createElement("div");
        overlayEl.className = "tour-overlay hidden";

        spotlightEl = document.createElement("div");
        spotlightEl.className = "tour-spotlight hidden";

        cardEl = document.createElement("div");
        cardEl.className = "tour-card hidden";
        cardEl.setAttribute("role", "dialog");
        cardEl.setAttribute("aria-label", "Guided Stakeholder Demo Tour");

        document.body.appendChild(overlayEl);
        document.body.appendChild(spotlightEl);
        document.body.appendChild(cardEl);

        overlayEl.addEventListener("click", stop);
        document.addEventListener("keydown", e => {
            if (activeIndex < 0) {
                return;
            }
            if (e.key === "Escape") {
                stop();
            } else if (e.key === "ArrowRight") {
                next();
            } else if (e.key === "ArrowLeft") {
                prev();
            }
        });
        window.addEventListener("resize", () => {
            if (activeIndex >= 0) {
                positionSpotlight(STOPS[activeIndex]);
            }
        });
    }

    function activateTab(tabKey) {
        const btn = document.querySelector(`.tab[data-tab="${tabKey}"]`);
        if (btn) {
            btn.click();
        }
    }

    function positionSpotlight(stop) {
        const target = document.querySelector(stop.selector);
        if (!target) {
            spotlightEl.classList.add("hidden");
            return;
        }
        target.scrollIntoView({ behavior: "smooth", block: "nearest" });
        const rect = target.getBoundingClientRect();
        const pad = 6;
        spotlightEl.style.top = Math.max(4, rect.top - pad) + "px";
        spotlightEl.style.left = Math.max(4, rect.left - pad) + "px";
        spotlightEl.style.width = Math.min(window.innerWidth - 8, rect.width + pad * 2) + "px";
        spotlightEl.style.height = Math.min(window.innerHeight - 8, Math.max(44, rect.height + pad * 2)) + "px";
        spotlightEl.classList.remove("hidden");
    }

    function renderStop(idx) {
        ensureElements();
        activeIndex = idx;
        const stop = STOPS[idx];
        activateTab(stop.tab);

        overlayEl.classList.remove("hidden");
        cardEl.classList.remove("hidden");

        const dots = STOPS.map((_, i) =>
            `<button type="button" class="tour-dot ${i === idx ? "active" : ""}" data-tour-idx="${i}" title="Stop ${i + 1}"></button>`
        ).join("");

        const isLast = idx === STOPS.length - 1;
        cardEl.innerHTML = `
            <div class="tour-card-top">
                <span class="pill pill-indigo">${stop.badge}</span>
                <button type="button" id="tour-exit-btn" class="icon-btn" title="Exit Tour (Esc)">&times;</button>
            </div>
            <h3 class="tour-title">${stop.title}</h3>
            <p class="tour-body">${stop.body}</p>
            <div class="tour-tip">${stop.talkingPoint}</div>
            <div class="tour-dots">${dots}</div>
            <div class="tour-actions">
                <button type="button" id="tour-prev-btn" class="btn btn-secondary btn-sm" ${idx === 0 ? "disabled" : ""}>&larr; Back</button>
                <div class="header-controls">
                    ${isLast ? `<button type="button" id="tour-run-selftest-btn" class="btn btn-success btn-sm">Run Live Self-Test</button>` : ""}
                    <button type="button" id="tour-next-btn" class="btn btn-primary btn-sm">${isLast ? "Finish Tour" : "Next &rarr;"}</button>
                </div>
            </div>
        `;

        cardEl.querySelector("#tour-exit-btn").addEventListener("click", stop);
        cardEl.querySelector("#tour-prev-btn").addEventListener("click", prev);
        cardEl.querySelector("#tour-next-btn").addEventListener("click", () => {
            if (isLast) {
                stop();
            } else {
                next();
            }
        });
        const stBtn = cardEl.querySelector("#tour-run-selftest-btn");
        if (stBtn) {
            stBtn.addEventListener("click", () => {
                stop();
                const trigger = document.getElementById("self-test-trigger-btn");
                if (trigger) {
                    trigger.click();
                }
            });
        }
        cardEl.querySelectorAll(".tour-dot").forEach(dot => {
            dot.addEventListener("click", () => renderStop(Number(dot.dataset.tourIdx)));
        });

        setTimeout(() => positionSpotlight(stop), 120);
    }

    function start() {
        renderStop(0);
    }

    function next() {
        if (activeIndex < STOPS.length - 1) {
            renderStop(activeIndex + 1);
        } else {
            stop();
        }
    }

    function prev() {
        if (activeIndex > 0) {
            renderStop(activeIndex - 1);
        }
    }

    function stop() {
        activeIndex = -1;
        if (overlayEl) { overlayEl.classList.add("hidden"); }
        if (spotlightEl) { spotlightEl.classList.add("hidden"); }
        if (cardEl) { cardEl.classList.add("hidden"); }
    }

    window.AegisDemoTour = { start, stop, next, prev };
})();
