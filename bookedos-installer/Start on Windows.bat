@echo off
REM SPDX-License-Identifier: AGPL-3.0-only
setlocal
rem BookedOS installer for Windows. Double-click this file.
rem the installer itself is in installer-files (a kit from before 3.2 had it next to this file)
set "SRC=%~dp0installer-files\"
if not exist "%SRC%bookedos.py" set "SRC=%~dp0"
cd /d "%SRC%"
set "PY="
rem the Python that ships in this folder (python.org's embeddable package): nothing to install
rem the x64 Python on every Windows: the USB library in this folder is x64 only, and Windows on ARM runs x64
rem programs itself; an ARM64 Python cannot load it (installer 3.6). The ARM64 one is used only without it.
set "ARCH=amd64"
if not exist "%SRC%payload\python\windows-amd64\python.exe" if /i "%PROCESSOR_ARCHITECTURE%"=="ARM64" set "ARCH=arm64"
if not exist "%SRC%payload\python\windows-amd64\python.exe" if /i "%PROCESSOR_ARCHITEW6432%"=="ARM64" set "ARCH=arm64"
if exist "%SRC%payload\python\windows-%ARCH%\python.exe" set "PY="%SRC%payload\python\windows-%ARCH%\python.exe""
if defined PY goto run
py -3 -c "import sys; sys.exit(0 if sys.version_info >= (3,10) else 1)" >nul 2>&1
if not errorlevel 1 set "PY=py -3"
if not defined PY (
  python -c "import sys; sys.exit(0 if sys.version_info >= (3,10) else 1)" >nul 2>&1
  if not errorlevel 1 set "PY=python"
)
if not defined PY (
  echo.
  echo Python 3.10 or newer is needed. Its download page opens now:
  echo install it, tick "Add python.exe to PATH" in its installer,
  echo then double-click "Start on Windows.bat" again.
  start "" "https://www.python.org/downloads/windows/"
  echo.
  pause
  exit /b 1
)
:run
%PY% -I -W ignore bookedos.py %*
echo.
pause
