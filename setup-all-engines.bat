@echo off
setlocal
cd /d "%~dp0"

echo ==================================================================
echo   Aegis QA Studio — Windows One-Click All-Engines Setup
echo ==================================================================
echo.

echo [1/4] Installing Node dependencies + Playwright TypeScript (Firefox)...
call npm install
if errorlevel 1 goto :error
call npx playwright install firefox
if errorlevel 1 goto :error

echo.
echo [2/4] Verifying Cypress JavaScript binary...
call npx cypress install --force
call npx cypress verify

echo.
echo [3/4] Creating Python .venv + installing Pytest & Playwright...
python -m venv .venv
if errorlevel 1 goto :error
call .venv\Scripts\python.exe -m pip install --upgrade pip
call .venv\Scripts\python.exe -m pip install -r pytest-tests\requirements.txt
call .venv\Scripts\python.exe -m playwright install firefox

echo.
echo [4/4] Native Karate API DSL & Java BDD ready out of the box!
echo.
echo ==================================================================
echo   All 5 Aegis Engines installed & ready on Windows!
echo   Run: start-analyst-app.bat
echo ==================================================================
exit /b 0

:error
echo [ERROR] Setup encountered an error. Check prerequisites (Java 17, Node 18+, Python 3).
exit /b 1
