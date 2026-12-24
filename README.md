# Aegis QA Studio — Autonomous Quality Command Center

An enterprise-grade **Multi-Engine Autonomous QA Studio** supporting **TypeScript • Playwright**, **JavaScript • Cypress**, **Python • Pytest + Playwright**, **Karate API DSL**, and **Java • BDD (Cucumber 8 + Selenium WebDriver 4)** — paired with **Elastic Auto-Cloning Test Analysts**, **Excel & Live Jira Import**, **Built-in QA Training Playground**, **4-Tier Self-Healing**, **Interactive Floating Node Canvas**, **Synthetic Test Data Lineage**, **Performance Observability**, **7 QA Labs**, **Unified Reporting & RTM Compliance Hub**, **Executive Go / No-Go Wallboard**, and a **Live-Streaming Studio Self-Test Analyst**.

---

## Quick Start

### 1. Launch Aegis QA Studio Locally
```bash
# Optional: enable Gemini Free Tier AI ($0 — Google AI Studio key, no billing required)
export GEMINI_API_KEY="your-free-tier-key"

# Start Studio on http://localhost:8080
./start-analyst-app.sh
```
Open **http://localhost:8080** in your browser and sign in (`admin` / `aegis2026`). The Studio runs its live Startup Self-Test automatically, then opens the **Dashboard Home** with **QA Configuration Presets**, **Workspace Reset & Clean-Slate**, **Live Browser Check**, and the **QA Training Playground**.

### 2. Run with Docker Compose
```bash
# Launch Aegis QA Studio in Docker on http://localhost:8080
docker compose up --build

# Run one-shot headless Firefox CI suite in Docker
docker compose --profile ci run --rm aegis-ci-suite
```

### 3. Run Unit Tests & Self-Test Guard from CLI
```bash
# Checkstyle + all unit tests + Studio Self-Test CI guard
mvn clean test

# Run Java BDD Cucumber suite in headless Firefox
mvn clean verify -Denvironment=firefox
```

### 4. Reports & Compliance Artifacts
- **Interactive Test Report**: `target/site/aegis-reports/index.html`
- **Single-Page Executive Summary**: `target/site/aegis-reports/executive-summary.html`
- **Requirements Traceability Matrix (CSV / HTML)**: `GET /api/rtm/export?format=csv` or `?format=html`
- **Self-Healing Telemetry**: `target/healing-report.json`
- **OWASP Security Audit Cache**: `target/security-audit.json`
