@echo off
rem career-log-assistant  (http://127.0.0.1:18080)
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
if not exist target\career-log-assistant-0.1.0.jar (
  echo [INFO] jar not found. Building with Maven wrapper...
  call mvnw.cmd -q package -DskipTests
)
echo [INFO] Starting... the browser opens when you see the "started" message.
"%JAVA_EXE%" -Dfile.encoding=UTF-8 -jar target\career-log-assistant-0.1.0.jar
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
