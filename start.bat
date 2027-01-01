@echo off
setlocal EnableExtensions DisableDelayedExpansion
pushd "%~dp0" || exit /b 1
call :start
set "result=%errorlevel%"
popd
if not "%result%"=="0" pause
exit /b %result%

:start
set "PYTHON_EXE="
if exist "%LOCALAPPDATA%\Programs\Python\Python312\python.exe" set "PYTHON_EXE=%LOCALAPPDATA%\Programs\Python\Python312\python.exe"
if not defined PYTHON_EXE for /f "delims=" %%P in ('py -3.12 -c "import sys; print(sys.executable)" 2^>nul') do set "PYTHON_EXE=%%P"
if not defined PYTHON_EXE if exist "%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe" set "PYTHON_EXE=%USERPROFILE%\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
if not defined PYTHON_EXE set "PYTHON_EXE=python"
"%PYTHON_EXE%" -c "import tkinter,sys; sys.exit(sys.version_info[:2] != (3,12))"
if errorlevel 1 (
    echo Install Python 3.12 with Tcl/Tk and pip to run the Windows client.
    exit /b 1
)
adb get-state || exit /b 1
"%PYTHON_EXE%" -c "import sys; sys.path.insert(0,'windows-client/.deps'); import av; from PIL import Image, ImageWin" 2>nul
if errorlevel 1 (
    echo Installing video dependencies into windows-client\.deps...
    "%PYTHON_EXE%" -m pip install --disable-pip-version-check --only-binary=:all: --target "windows-client\.deps" -r "windows-client\requirements.txt"
    if errorlevel 1 exit /b 1
)
call "android-server\build.bat"
if errorlevel 1 exit /b 1
"%PYTHON_EXE%" -B "windows-client\desktop.py"
exit /b %errorlevel%
