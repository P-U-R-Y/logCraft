@echo off
rem logCraft  (http://127.0.0.1:18080)
rem Finds Java 17+ on this PC without changing the default Java (company projects may need Java 8).
setlocal
chcp 65001 > nul
cd /d %~dp0
set "JAVA_EXE="

rem 1) Path written in java-home.txt (optional)
if exist java-home.txt (
  set /p JH=<java-home.txt
)
if defined JH call :try "%JH%"

rem 2) java on PATH
if not defined JAVA_EXE for /f "delims=" %%J in ('where java 2^>nul') do if not defined JAVA_EXE call :tryexe "%%J"

rem 3) JDKs downloaded by IntelliJ, IntelliJ bundled runtime, common install folders
if not defined JAVA_EXE for /d %%D in ("%USERPROFILE%\.jdks\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\JetBrains\*") do if not defined JAVA_EXE call :try "%%~D\jbr"
if not defined JAVA_EXE for /d %%D in ("%LOCALAPPDATA%\Programs\*") do if not defined JAVA_EXE call :try "%%~D\jbr"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\Eclipse Adoptium\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\Java\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\Microsoft\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\Zulu\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\Program Files\Amazon Corretto\*") do if not defined JAVA_EXE call :try "%%~D"
if not defined JAVA_EXE for /d %%D in ("C:\tools\*") do if not defined JAVA_EXE call :try "%%~D"

if not defined JAVA_EXE (
  echo.
  echo [ERROR] Java 17 or later was not found on this PC.
  echo         Your default Java can stay as it is. Do one of these:
  echo         a^) Download a JDK 21 zip, unzip it ^(e.g. C:\tools\jdk-21^) and run again.
  echo         b^) Write the JDK folder path into java-home.txt next to this file.
  echo            e.g. C:\tools\jdk-21.0.5+11
  pause
  exit /b 1
)

for %%I in ("%JAVA_EXE%\..\..") do set "JAVA_HOME=%%~fI"
echo [INFO] Using Java: %JAVA_EXE%
"%JAVA_EXE%" -version
echo.
set "JAR=target\logcraft.jar"
rem Release package (zip from GitHub Releases): logcraft.jar next to this file and no source -> run as is, no build
if exist "logcraft.jar" if not exist "pom.xml" (
  set "JAR=logcraft.jar"
  goto :run
)
set "NEED_BUILD="
if not exist "%JAR%" set "NEED_BUILD=1"
rem After git pull, rebuild when any source file is newer than the jar
if not defined NEED_BUILD powershell -NoProfile -Command "$j=(Get-Item '%JAR%').LastWriteTime; if (Get-ChildItem src,pom.xml -Recurse -File | Where-Object { $_.LastWriteTime -gt $j } | Select-Object -First 1) { exit 1 }" || set "NEED_BUILD=1"
if defined NEED_BUILD (
  echo [INFO] Building with Maven wrapper... ^(first run or source changed, 1-3 min^)
  call .\mvnw.cmd -q package -DskipTests
  if errorlevel 1 (
    echo [ERROR] Build failed. If logCraft is already running, close that window first. Otherwise check the messages above.
    pause
    exit /b 1
  )
)
:run
echo [INFO] Starting... the browser opens when you see the "started" message.
rem  run.bat --demo : try with sample data (http://127.0.0.1:18081)
"%JAVA_EXE%" -Dfile.encoding=UTF-8 -jar "%JAR%" %*
rem 10 = logCraft was already running and it opened the browser: nothing to read here
if "%ERRORLEVEL%"=="10" exit /b 0
echo.
echo [INFO] The program has stopped. Check the messages above.
pause
exit /b 0

:try
if exist "%~1\bin\java.exe" call :tryexe "%~1\bin\java.exe"
exit /b 0

:tryexe
"%~1" -version 2>&1 | findstr /R /C:"version .1[7-9]" /C:"version .2[0-9]" >nul
if not errorlevel 1 set "JAVA_EXE=%~1"
exit /b 0
