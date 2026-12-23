# Serenity BDD Web Automation & AI Test Analyst Studio

An enterprise-grade **Serenity BDD 5 + Cucumber 8 + Screenplay Pattern** test automation framework paired with an embedded, zero-cost **Serenity Test Analyst Studio** web application featuring **Live Runtime Auto-Cloning Test Analysts**, **4-Tier Self-Healing**, **Interactive Floating Node Canvas**, **Synthetic Test Data Upstream & Downstream Lineage**, **Grafana-Style Performance Observability**, **7 QA Labs** (Click-to-Gherkin Recorder, Chaos Proxy, OWASP Security, Mutation Quality, API Contract Drift, Exploratory Charter, Docker & CI Pack), **Unified Reporting & RTM Compliance Hub**, **Executive Go / No-Go Release Wallboard**, and a **Live-Streaming Studio Self-Test Analyst**.

---

## Architecture Overview

```mermaid
flowchart LR
    User["QA / Dev / PM"] --> Studio["Serenity Test Analyst Studio<br/>(http://localhost:8080)"]
    Studio --> Design["Design<br/>Story-to-Gherkin • Coverage • Synthetic Test Data"]
    Studio --> Orchestrator["Execute<br/>Elastic Auto-Cloning Runner • Live Node Canvas"]
    Orchestrator --> A1["Alex (Analyst 1 — Base)"]
    Orchestrator -. "Auto-Clone if ETA > SLA" .-> A2["Alex-Clone-2 (Runtime Clone)"]
    A1 & A2 --> Heal["4-Tier Self-Healing + 1-Click Code Patcher<br/>(Fallback -> DOM -> Gemini Free Tier)"]
    A1 & A2 --> Reports["Observe<br/>Grafana Perf • Unified Reporting • RTM Audit • Wallboard"]
    Studio --> Labs["QA Labs & Security<br/>Recorder • Chaos Proxy • OWASP • Mutation • Contracts • Exploratory • CI Pack"]
    Studio --> SelfTest["Studio Self-Test Analyst<br/>(22 Live SSE Health Checks + CI Guard)"]
    Studio --> Copilot["AI QA Copilot • Guided Demo Tour • Cmd+K"]
```

---

## Key Capabilities

### 1. Serenity BDD + Screenplay Framework
- **Stack**: Java 17+, Maven, Serenity BDD `5.4.3`, Cucumber `8.1.0`, JUnit Platform `6.1.3`, Checkstyle (`config/checkstyle/checkstyle.xml`).
- **Multi-Browser & Responsive Viewports**: Firefox (local default), Chrome, Edge, plus `Desktop (1440x900)`, `Tablet (768x1024)`, and `Mobile (390x844)`.
- **Agile Feature Availability Guard**: Gracefully marks `@pending` / unbuilt sprint features in Agile mode while failing hard under `-Dstrict.features=true` for release gates.
- **Sprint Workflow Stages**: Separates `Stage 1: In Dev Backlog (@pending)`, `Stage 2: Ready in QA (@ready-for-qa)`, `Stage 3: Shipped Regression`, and `Self-Healing Resilience` across both the Studio and Serenity reports.
- **Parameterized Step Deduplication**: Automatically detects existing `{int}`/`{long}`/`{string}`/`{actor}` step definitions to prevent ambiguous Cucumber glue collisions.

### 2. 4-Tier Self-Healing Engine ($0 Local + Optional Gemini Free Tier)
1. **Primary Locator** (`SelfHealingTarget`)
2. **Configured Fallback Locators**
3. **Pure-Java DOM Similarity Healer** (zero API calls, instant local scoring)
4. **Opt-in Gemini Free Tier AI** (`gemini-flash-latest` with `gemini-flash-lite-latest` failover and safety cap)
- **One-Click Code Patcher**: Preview side-by-side Java locator diffs and apply fixes directly to source files.

### 3. Serenity Test Analyst Studio (`./start-analyst-app.sh`)
Ten grouped workspaces in a collapsible sidebar — **DESIGN**, **EXECUTE**, **OBSERVE**, and **LABS** — plus **Dark/Light Mode**, **Persistent Live Run Dock**, **Multi-Environment Switcher**, **AI QA Copilot**, **Executive Release Wallboard (TV Mode)**, **10-Stop Guided Demo Tour**, **`Cmd + K` Command Palette**, and the **Studio Self-Test Analyst**:

| Section & Workspace | Highlights |
| --- | --- |
| **DESIGN — Story-to-Gherkin** | Elastic multi-analyst story splitting, Dev Handoff Context parser, **Scan Live QA Page** (headless Firefox DOM scanner), synthetic edge-case table generation, zero-duplicate `*Steps.java` scaffolding, and syntax-highlighted Gherkin/Java views. |
| **DESIGN — Coverage Explorer** | Live inventory of every `.feature` file, sprint stage tag, and searchable Cucumber step pattern. |
| **DESIGN — Test Data Graph** | **Synthetic Test Data — Upstream & Downstream Lineage**: resizable interactive floating graph tracing Upstream Sources → Core Synthetic Entities & Fuzz Mutations → Downstream Tests & Reports, with **Save & Run Tests** live execution (`synthetic_data_driven.feature`). |
| **EXECUTE — Test Runner** | **Live Work-Stealing Runtime Auto-Cloning** (`Analyst 1` dynamically clones mid-run if ETA exceeds SLA, plus **`+ Clone Now`**), real-time **SSE streaming**, viewport switcher, and **Re-run Failed Only**. |
| **EXECUTE — Live Node Canvas** | Resizable interactive floating node graph with animated Bezier edges, live clone pop-ins, **Corner Mini-Map**, search/impact focus, inline Gherkin editor, Full View, and **Export SVG / PNG**. |
| **EXECUTE — Self-Healing** | Self-healing telemetry with **One-Click Code Patcher** and **AI Failure Debugger** generating root-cause summaries and Jira/GitHub bug tickets. |
| **OBSERVE — Performance** | **Grafana-style Observability Dashboard**: 6 sparkline KPI tiles, live CPU/Heap/Threads/Analysts time-series stream, **k6-style HTTP Load Probe** with 500 ms SLA line, threshold gauges, and slowest-scenarios bottleneck bar gauge. |
| **OBSERVE — Reporting** | Unified reporting hub combining **In-House Dashboard** (SVG pass-rate donut, accurate `% passed` Sprint Stage bars, searchable outcomes table, Slack/Markdown/PDF export), **RTM & Audit Export** (filterable Requirements Traceability Matrix with 1-click **CSV** & **Audit HTML** downloads), embedded **Serenity Full** (`index.html`), **Summary** (`serenity-summary.html`), **Screenshot Filmstrip Replay**, and **AI Sign-Off**. |
| **OBSERVE — Insights & Quality** | **Git Diff Impact Analysis**, **Continuous QA Scheduler & Webhooks**, **Run History & Autoscaling Speed ROI**, **Flaky-Test Radar**, **WCAG 2.1 Accessibility Audits**, **Visual Regression Pixel-Diff Baselines**, and **Backlog Batch Import**. |
| **LABS — QA Labs & Security** | 7 integrated engineering labs: **Click-to-Gherkin Live Firefox Recorder**, **Chaos & Fault-Injection Proxy** (latency, 5xx rate, offline mode & live probe), **OWASP Security Quick-Audit** (`A+`–`F` header/cookie/leak grading), **Test Quality & Mutation Readiness Auditor**, **OpenAPI / API Contract Drift Tester**, **Session-Based Exploratory Charter & Bug Notebook**, and **Docker & GitHub Actions CI Pack**. |
| **META-QA — Studio Self-Test Analyst** | Streams **22 live SSE health checks** across UI assets, all 10 tabs, unique HTML IDs, zero ambiguous Cucumber glue, elastic autoscaling, synthetic data lineage, OWASP/Contract/RTM engines, live Studio HTTP probes, and CI pack readiness — also enforced automatically on every `mvn test`. |

---

## Quick Start

### 1. Launch Serenity Test Analyst Studio Locally
```bash
# Optional: enable Gemini Free Tier AI ($0 — Google AI Studio key, no billing required)
export GEMINI_API_KEY="your-free-tier-key"

# Start Studio on http://localhost:8080
./start-analyst-app.sh
```
Open **http://localhost:8080** in your browser (click **Tour** in the top bar for a 10-stop guided walkthrough, or **Studio Self-Test** in the bottom-left sidebar to watch all 22 health checks stream live). Everything works 100% locally even without `GEMINI_API_KEY`.

### 2. Run with Docker Compose
```bash
# Launch Serenity Test Analyst Studio in Docker on http://localhost:8080
docker compose up --build

# Run one-shot headless Firefox CI suite in Docker
docker compose --profile ci run --rm serenity-ci-suite
```

### 3. Run Tests from the CLI
```bash
# Checkstyle + all 98 unit tests (including Studio Self-Test Analyst CI guard)
mvn clean test

# Default QA + Regression suite in headless Firefox
mvn clean verify -Denvironment=firefox

# Run targeted suites (@smoke, @self-healing, @quality, @synthetic-data, @api)
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@smoke"
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@self-healing" -Dself.healing.strategy=ai-first
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@synthetic-data"
mvn clean verify -Denvironment=firefox -Dcucumber.filter.tags="@quality" -Dtest.viewport=mobile

# Strict release gate (fails if any @pending feature is unbuilt)
mvn clean verify -Denvironment=firefox -Dstrict.features=true
```

### 4. Reports & Compliance Artifacts
- **Interactive Serenity Report**: `target/site/serenity/index.html`
- **Single-Page Executive Summary**: `target/site/serenity/serenity-summary.html`
- **Requirements Traceability Matrix (CSV / HTML)**: `GET /api/rtm/export?format=csv` or `?format=html`
- **Self-Healing Telemetry**: `target/healing-report.json`
- **OWASP Security Audit Cache**: `target/security-audit.json`

---

## CI / CD Pipeline
- **GitHub Actions**: [.github/workflows/qa-pipeline.yml](.github/workflows/qa-pipeline.yml) — runs Checkstyle + 98 unit tests + Studio Self-Test Analyst guard, followed by the headless Firefox Serenity BDD suite with uploaded HTML report artifacts and `$GITHUB_STEP_SUMMARY`.
- **Docker**: [Dockerfile](Dockerfile) & [docker-compose.yml](docker-compose.yml) (with health check wired directly to `/api/self-test/run`).
