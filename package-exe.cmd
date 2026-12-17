@echo off
rem ============================================================================
rem  Make a Windows executable folder with an embedded Java runtime.
rem  The target PC does NOT need Java installed.
rem
rem  Output: dist\BatchRunner\
rem           BatchRunner.exe       GUI
rem           BatchRunnerCli.exe    console (--run, --recover, --scheduler ...)
rem           app\                  jar
rem           runtime\              minimal Java runtime (jlink)
rem           data\, logs\          created at first run (settings / history)
rem
rem  Copy the whole dist\BatchRunner folder to the VDI and run BatchRunner.exe.
rem  Requires JDK 14+ (jlink, jpackage). No internet needed.
rem ============================================================================
setlocal
cd /d "%~dp0"

call "%~dp0build.cmd"
if errorlevel 1 exit /b 1

if not exist "%JAVA_HOME%\bin\jpackage.exe" (
    for /d %%D in ("%USERPROFILE%\.jdks\*") do if exist "%%D\bin\jpackage.exe" set "JAVA_HOME=%%D"
)
if not exist "%JAVA_HOME%\bin\jpackage.exe" (
    echo [exe] jpackage not found. JDK 14+ is required. Use run.cmd with the jar instead.
    exit /b 1
)

set VERSION=1.0.0
if exist dist\BatchRunner rmdir /s /q dist\BatchRunner
if exist target\runtime rmdir /s /q target\runtime
if exist target\jpackage-input rmdir /s /q target\jpackage-input
mkdir target\jpackage-input
copy /y target\batch-runner.jar target\jpackage-input\ >nul

echo [exe] jlink: building minimal runtime ...
"%JAVA_HOME%\bin\jlink.exe" --add-modules java.base,java.desktop,java.logging,jdk.charsets,jdk.crypto.ec,jdk.localedata,jdk.zipfs ^
  --include-locales=en,ko --strip-debug --no-header-files --no-man-pages --compress=zip-6 ^
  --output target\runtime
if errorlevel 1 (
    echo [exe] jlink FAILED
    exit /b 1
)

echo [exe] jpackage: creating app image ...
"%JAVA_HOME%\bin\jpackage.exe" --type app-image ^
  --name BatchRunner --app-version %VERSION% --vendor "BatchRunner" ^
  --input target\jpackage-input --main-jar batch-runner.jar --main-class com.batchrunner.Main ^
  --runtime-image target\runtime ^
  --add-launcher BatchRunnerCli=src\package\cli-launcher.properties ^
  --dest dist
if errorlevel 1 (
    echo [exe] jpackage FAILED
    exit /b 1
)

copy /y README.md dist\BatchRunner\ >nul 2>nul
echo.
echo [exe] OK : %~dp0dist\BatchRunner\BatchRunner.exe
exit /b 0
