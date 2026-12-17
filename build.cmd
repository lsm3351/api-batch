@echo off
rem ============================================================================
rem  Batch Runner build script (works on a closed network)
rem
rem  Usage:
rem    build.cmd            offline build  -> target\batch-runner.jar
rem    build.cmd online     online build   (only to refill repo\ after changing plugin versions)
rem
rem  - Maven      : tools\maven       (bundled in this project)
rem  - Repository : repo\             (all plugins/test libs bundled, see .mvn\maven.config)
rem  - JDK        : JAVA_HOME (11+ to build the jar, 14+ to make the exe)
rem ============================================================================
setlocal
cd /d "%~dp0"

call :find_java
if errorlevel 1 exit /b 1

set MVN_OPTS_EXTRA=-o
if /i "%~1"=="online" set MVN_OPTS_EXTRA=

echo [build] JAVA_HOME=%JAVA_HOME%
call "%~dp0tools\maven\bin\mvn.cmd" -B %MVN_OPTS_EXTRA% clean package
if errorlevel 1 (
    echo [build] FAILED
    exit /b 1
)
echo.
echo [build] OK : %~dp0target\batch-runner.jar
echo [build] run: run.cmd   /  make exe: package-exe.cmd
exit /b 0

:find_java
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" exit /b 0
for /d %%D in ("%USERPROFILE%\.jdks\*") do (
    if exist "%%D\bin\javac.exe" set "JAVA_HOME=%%D"
)
if defined JAVA_HOME if exist "%JAVA_HOME%\bin\javac.exe" exit /b 0
for /f "delims=" %%J in ('where javac 2^>nul') do (
    for %%P in ("%%~dpJ..") do set "JAVA_HOME=%%~fP"
    exit /b 0
)
echo [build] JDK not found. Set JAVA_HOME to a JDK 11+ folder.
exit /b 1
