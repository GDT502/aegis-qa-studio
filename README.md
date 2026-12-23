# Serenity BDD Web Automation & AI Test Analyst Studio

An enterprise-grade **Serenity BDD 5 + Cucumber 8 + Screenplay Pattern** test automation framework paired with an embedded, zero-cost **Serenity Test Analyst Studio** web application featuring **Live Runtime Auto-Cloning Test Analysts**, **4-Tier Self-Healing**, **Interactive Floating Node Canvas**, **Grafana-Style Performance Observability**, **WCAG & Visual Quality Gates**, and a **Unified Reporting Hub**.

---

## Architecture Overview

```mermaid
flowchart LR
    User["QA / Dev / PM"] --> Studio["Serenity Test Analyst Studio<br/>(http://localhost:8080)"]
    Studio --> Story["Story-to-Gherkin &<br/>Live QA DOM Inspector"]
    Studio --> Orchestrator["Elastic Runtime Orchestrator<br/>(Live Work-Stealing Queue)"]
    Orchestrator --> A1["Alex (Analyst 1 — Base)"]
    Orchestrator -. "Auto-Clone if ETA > SLA" .-> A2["Alex-Clone-2 (Runtime Clone)"]
    Orchestrator -. "Auto-Clone" .-> A3["Alex-Clone-3 (Runtime Clone)"]
    A1 & A2 & A3 --> Heal["4-Tier Self-Healing Engine<br/>(Fallback -> DOM -> Gemini Free Tier)"]
    A1 & A2 & A3 --> Gates["Quality Gates<br/>(WCAG 2.1 + Visual Pixel Diff)"]
    A1 & A2 & A3 --> Reports["Unified Reporting Hub<br/>(In-House + Serenity index.html & Summary)"]
    Studio --> Grafana["Grafana-Style Performance Monitor<br/>(CPU, Heap, p95, k6 HTTP Load Probe)"]
    Studio --> Copilot["AI QA Copilot & Cmd+K Palette"]
```

---

## Key Capabilities

### 1. Serenity BDD + Screenplay Framework
- **Stack**: Java 17+, Maven, Serenity BDD `5.4.3`, Cucumber `8.1.0`, JUnit Platform `6.1.3`, Checkstyle (`config/checkstyle/checkstyle.xml`).
- **Multi-Browser & Responsive Viewports**: Firefox (local default), Chrome, Edge, Remote Selenium Grid (`docker-compose.yml`), plus `Desktop (1440x900)`, `Tablet (768x1024)`, and `Mobile (390x844)` viewports.
- **Agile Feature Availability Guard**: Gracefully skips `@pending` / unbuilt sprint features in Agile mode while failing hard under `-Dstrict.features=true` for release gates.
- **2-Stage Sprint Workflow**: Separates `Stage 1: In Dev Backlog (@pending)` from `Stage 2: Ready in QA (@automated)` and `Stage 3: Shipped Regression`, surfaced in both the Studio and Serenity reports (`report.tagtypes = "stage,story,capability"`).

### 2. 4-Tier Self-Healing Engine (`\$0` Local + Optional Gemini Free Tier)
1. **Primary Locator** (`SelfHealingTarget`)
2. **Configured Fallback Locators**
3. **Pure-Java DOM Similarity Healer** (zero API calls, instant local scoring)
4. **Opt-in Gemini Free Tier AI** (`gemini-flash-latest` with `gemini-flash-lite-latest` failover, 5-call safety cap)
- **One-Click Code Fixer**: Preview side-by-side Java diffs for healed locators in Tab 5 and apply fixes directly to source code with a drafted Git commit message.

### 3. Serenity Test Analyst Studio (`./start-analyst-app.sh`)
Eight integrated workspaces accessible from a collapsible sidebar (with **Dark/Light Mode**, **Persistent Live Run Dock**, **Environment Switcher**, **AI QA Copilot**, and **`Cmd + K` Command Palette**):

| Workspace | Highlights |
| --- | --- |
| **Story-to-Gherkin** | Parallel multi-analyst story splitting, Dev Handoff Context parser, **Scan Live QA Page** (headless Firefox DOM scanner), **+ Generate Edge-Case Data** (synthetic boundary/fuzz tables), zero-duplicate `*Steps.java` scaffolding, and syntax-highlighted Gherkin/Java views. |
| **Coverage Explorer** | Live inventory of every `.feature` file, sprint stage tag, and reusable Cucumber step pattern. |
| **Test Runner** | **Live Work-Stealing Runtime Auto-Cloning** (`Analyst 1` auto-clones into `Analyst 2` / `Analyst 3` mid-run if ETA exceeds SLA, plus live **`+ Clone Now`** button), real-time **SSE streaming**, viewport switcher, and **Re-run Failed Only**. |
| **Live Node Canvas** | MongoDB/React-Flow–style draggable floating node graph with glowing animated Bezier connectors, dynamic clone pop-in animations, **Corner Mini-Map**, node search/impact highlighting, inline Gherkin editor (double-click any Feature node), resizable splitters + Full View, and **Export SVG / PNG**. |
| **Self-Healing & Debug** | Self-healing telemetry with **One-Click Code Patcher**, plus **AI Failure Debugger** with root-cause classification, screenshots, and ready-to-copy **Jira / GitHub Bug Tickets**. |
| **Insights & Quality** | **AI Git Diff Impact Analysis** (Smart Test Selection), **Continuous QA Scheduler & Slack/Teams/Discord Webhooks**, **Run History & Autoscaling Speed ROI**, **Flaky-Test Radar**, **WCAG 2.1 Accessibility Audits**, **Visual Regression Pixel-Diff Baselines**, and **Sprint Backlog Batch Import**. |
| **Performance** | **Grafana Labs–style Observability Dashboard**: 6 sparkline KPI tiles, live CPU/Heap/Analysts SVG time-series stream, **k6-style HTTP Load Probe** with 500ms SLA line, semi-circle threshold gauges, and slowest-scenarios bottleneck bar gauge. |
| **Reporting** | Unified reporting hub combining the **In-House Executive Dashboard** (SVG pass-rate donut, stage bars, searchable outcomes table, Slack/Markdown/PDF export), embedded **Serenity Interactive Report** (`index.html`), embedded **Serenity Single-Page Summary** (`serenity-summary.html`), **Step-by-Step Screenshot Filmstrip Replay**, and **AI Release Sign-Off**. |

---

## Quick Start

### 1. Launch Serenity Test Analyst Studio
```bash
# Optional: enable Gemini Free Tier AI ($0 — Google AI Studio key, no billing required)
export GEMINI_API_KEY="your-free-tier-key"

# Start Studio on http://localhost:8080
./start-analyst-app.sh
```
Open **http://localhost:8080** in your browser. Everything works 100% locally even without `GEMINI_API_KEY`.

### 2. Run Tests from the CLI
```bash
# Checkstyle + fast unit tests (85+ tests)
mvn clean test

# Default QA + Regression suite in headless Firefox
mvn clean verify -Denvironment=firefox

# Run specific tags (@smoke, @self-healing, @quality, @api)
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@smoke"
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@self-healing" -Dself.healing.strategy=ai-first
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@quality" -Dtest.viewport=mobile

# Strict release gate (fails if any @pending feature is unbuilt)
mvn clean verify -Denvironment=firefox -Dstrict.features=true
```

### 3. Reports
- **Interactive Serenity Report**: `target/site/serenity/index.html`
- **Single-Page Executive Summary**: `target/site/serenity/serenity-summary.html`
- **Self-Healing Telemetry**: `target/healing-report.json`

---

## CI & Docker Selenium Grid
- **GitHub Actions**: [.github/workflows/serenity-tests.yml](.github/workflows/serenity-tests.yml)
- **Local Grid**: `docker compose up -d` then `mvn clean verify -Denvironment=remote`
