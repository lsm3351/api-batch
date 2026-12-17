@echo off
rem ============================================================================
rem  Run the jar (for PCs with Java 11+ installed).
rem    run.cmd                 -> GUI
rem    run.cmd --help          -> console commands (--run, --recover, --scheduler ...)
rem  Settings are stored in data\ and history in logs\ next to the jar.
rem ============================================================================
setlocal
set "JAR=%~dp0batch-runner.jar"
if not exist "%JAR%" set "JAR=%~dp0target\batch-runner.jar"
if not exist "%JAR%" (
    echo batch-runner.jar not found. Run build.cmd first.
    exit /b 1
)
set "JAVA=java"
set "JAVAW=javaw"
if defined JAVA_HOME (
    set "JAVA=%JAVA_HOME%\bin\java"
    set "JAVAW=%JAVA_HOME%\bin\javaw"
)
if "%~1"=="" (
    start "" "%JAVAW%" -Dbatchrunner.home="%~dp0." -jar "%JAR%"
) else (
    "%JAVA%" -Dbatchrunner.home="%~dp0." -jar "%JAR%" %*
)
