@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
call :build "%~1"
set "result=%errorlevel%"
popd
exit /b %result%

:build
if not "%~1"=="" if /i not "%~1"=="run" (
    echo Usage: build.bat [run] 1>&2
    exit /b 1
)
set "SDK=%ANDROID_HOME%"
if not defined SDK set "SDK=%LOCALAPPDATA%\Android\Sdk"
if not exist "%SDK%\platforms\" (
    echo Android SDK not found. Set ANDROID_HOME to the SDK directory. 1>&2
    exit /b 1
)

rem Compare version numbers numerically. Pass paths through the environment so
rem spaces, parentheses and apostrophes in SDK and JDK locations are harmless.
set "PLATFORM="
set "TOOLS="
set "JDK="
for /f "delims=" %%D in ('powershell.exe -NoProfile -NonInteractive -Command "Get-ChildItem -LiteralPath (Join-Path $env:SDK 'platforms') -Directory | Where-Object { $_.Name -match '^android-\d+$' -and [int]$_.Name.Substring(8) -ge 35 -and (Test-Path -LiteralPath (Join-Path $_.FullName 'android.jar')) } | Sort-Object { [int]$_.Name.Substring(8) } -Descending | Select-Object -First 1 -ExpandProperty Name"') do set "PLATFORM=%%D"
if not defined PLATFORM (
    echo Install an Android SDK platform with API 35 or higher. 1>&2
    exit /b 1
)
for /f "delims=" %%D in ('powershell.exe -NoProfile -NonInteractive -Command "Get-ChildItem -LiteralPath (Join-Path $env:SDK 'build-tools') -Directory | Where-Object { $_.Name -match '^\d+\.\d+\.\d+(-rc\d+)?$' -and (Test-Path -LiteralPath (Join-Path $_.FullName 'd8.bat')) } | Sort-Object { [version]($_.Name.Split('-')[0]) },{ $_.Name -notmatch '-rc' } -Descending | Select-Object -First 1 -ExpandProperty Name"') do set "TOOLS=%%D"
if not defined TOOLS (
    echo Install Android SDK Build-Tools with d8.bat. 1>&2
    exit /b 1
)
call :tryJdk "%JAVA17_HOME%"
call :tryJdk "%JAVA_HOME%"
if not defined JDK for /f "delims=" %%D in ('where.exe javac.exe 2^>nul') do call :tryJdk "%%~dpD.."
if not defined JDK for /d %%D in (
    "%ProgramFiles%\Java\jdk-17*"
    "%ProgramFiles%\Microsoft\jdk-17*"
    "%ProgramFiles%\Eclipse Adoptium\jdk-17*"
    "%USERPROFILE%\.jdks\*17*"
    "%USERPROFILE%\develop\jdk-17*"
) do call :tryJdk "%%~fD"
if not defined JDK (
    echo JDK 17 is required. Set JAVA17_HOME to its installation directory. 1>&2
    exit /b 1
)
set "JAVA_HOME=%JDK%"
set "ANDROID_JAR=%SDK%\platforms\%PLATFORM%\android.jar"
set "D8=%SDK%\build-tools\%TOOLS%\d8.bat"
echo Building with JDK 17, %PLATFORM%, Build-Tools %TOOLS%
if not exist "out\classes" mkdir "out\classes"
if errorlevel 1 (
    echo Could not create out\classes. 1>&2
    exit /b 1
)
"%JDK%\bin\javac.exe" --release 11 -encoding UTF-8 -classpath "%ANDROID_JAR%" -sourcepath "src" -d "out\classes" "src\com\dexclone\server\Main.java"
if errorlevel 1 (
    echo Java compilation failed. 1>&2
    exit /b 1
)
"%JDK%\bin\jar.exe" --create --file "out\server.jar" -C "out\classes" .
if errorlevel 1 (
    echo Packaging Java classes failed. 1>&2
    exit /b 1
)
call "%D8%" --min-api 34 --lib "%ANDROID_JAR%" --output "out" "out\server.jar"
if errorlevel 1 (
    echo D8 compilation failed. 1>&2
    exit /b 1
)
copy /y "out\classes.dex" "out\server.dex" >nul
if errorlevel 1 (
    echo Could not create out\server.dex. 1>&2
    exit /b 1
)
echo Built out\server.dex
adb push "out\server.dex" "/data/local/tmp/server.dex"
if errorlevel 1 (
    echo ADB push failed. Check adb devices and authorize one connected device. 1>&2
    exit /b 1
)
if /i not "%~1"=="run" exit /b 0
adb shell CLASSPATH=/data/local/tmp/server.dex app_process / com.dexclone.server.Main
if errorlevel 1 (
    echo Server exited with an error. 1>&2
    exit /b 1
)
exit /b 0

:tryJdk
if defined JDK exit /b 0
if "%~1"=="" exit /b 0
if not exist "%~1\bin\javac.exe" exit /b 0
if not exist "%~1\bin\jar.exe" exit /b 0
"%~1\bin\javac.exe" -version 2>&1 | findstr.exe /b /l /c:"javac 17." >nul
if not errorlevel 1 set "JDK=%~f1"
exit /b 0
