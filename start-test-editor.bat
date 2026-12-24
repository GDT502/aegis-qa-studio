@echo off
setlocal
cd /d "%~dp0"

set "PORT=%EDITOR_PORT%"
if "%PORT%"=="" set "PORT=8081"

set "STUDIO_URL=%AEGIS_STUDIO_URL%"
if "%STUDIO_URL%"=="" set "STUDIO_URL=http://localhost:8080"

set "MVN_CMD=mvnw.cmd"
where mvn >nul 2>nul
if %ERRORLEVEL%==0 set "MVN_CMD=mvn"

echo Starting Aegis Test Code Editor on http://localhost:%PORT% (Studio: %STUDIO_URL%) ...
call "%MVN_CMD%" -q compile exec:java -Dcheckstyle.skip=true -Dexec.mainClass="automation.analyst.TestEditorAddOnApp" -Deditor.port=%PORT% -Daegis.studio.url=%STUDIO_URL%
endlocal
