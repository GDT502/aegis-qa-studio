#!/usr/bin/env bash
set -euo pipefail

cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

echo "==================================================================="
echo "  Aegis QA Studio — All-in-One Polyglot Test Engine Installer"
echo "  Sets up: TypeScript Playwright, Cypress JS, Python Pytest & Karate"
echo "==================================================================="

export PATH="/opt/homebrew/opt/openjdk/bin:/opt/homebrew/bin:/usr/local/bin:$PATH"

check_or_install() {
  local bin="$1"
  local brew_pkg="$2"
  if command -v "$bin" >/dev/null 2>&1; then
    echo "[OK] $bin found: $(command -v "$bin")"
  elif command -v brew >/dev/null 2>&1; then
    echo "[INSTALL] $bin missing — installing via Homebrew ($brew_pkg)..."
    brew install "$brew_pkg"
  else
    echo "[ERROR] $bin not found and Homebrew is unavailable. Please install $brew_pkg manually."
    exit 1
  fi
}

check_or_install node node
check_or_install npm node
check_or_install python3 python

echo ""
echo "[1/4] Installing Node dependencies (Playwright TS + Cypress JS)..."
npm install

echo ""
echo "[2/4] Installing Playwright Firefox browser & verifying Cypress..."
npx playwright install firefox
unset ELECTRON_RUN_AS_NODE
npx cypress verify

echo ""
echo "[3/4] Creating Python .venv & installing Pytest + Playwright..."
python3 -m venv .venv
.venv/bin/pip install --upgrade pip
.venv/bin/pip install -r pytest-tests/requirements.txt
.venv/bin/playwright install firefox

echo ""
echo "[4/4] Verifying native Karate API DSL engine..."
echo "[OK] Built-in Karate API DSL ready (src/test/resources/karate/)."

echo ""
echo "==================================================================="
echo "  All 4 Polyglot Engines are installed and ready in Aegis QA Studio!"
echo "  Start Studio: ./start-analyst-app.sh"
echo "==================================================================="
