@echo off
setlocal
cd /d "%~dp0"

set "PORT=%ANALYST_PORT%"
if "%PORT%"=="" set "PORT=8080"

set "MVN_CMD=mvnw.cmd"
where mvn >nul 2>nul
if %ERRORLEVEL%==0 set "MVN_CMD=mvn"

echo Starting Aegis QA Studio on http://localhost:%PORT% ...
call "%MVN_CMD%" -q compile exec:java -Dcheckstyle.skip=true -Danalyst.port=%PORT%
endlocal
