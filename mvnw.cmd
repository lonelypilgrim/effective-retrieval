@echo off
where mvn >nul 2>nul
if errorlevel 1 goto missing
call mvn %*
exit /b %ERRORLEVEL%
:missing
echo Apache Maven is required. Install Maven or replace this shim with the full Maven Wrapper distribution. 1>&2
exit /b 127
