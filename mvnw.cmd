@echo off
where mvn >nul 2>nul
if %ERRORLEVEL% EQU 0 (
  mvn %*
  exit /b %ERRORLEVEL%
)
echo Apache Maven is required. Install Maven or replace this shim with the full Maven Wrapper distribution. 1>&2
exit /b 127
