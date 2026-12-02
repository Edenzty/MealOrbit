@echo off
setlocal
set "JAVA_HOME="
for /d %%J in ("%~dp0..\.tools\jdk17\*") do if exist "%%~fJ\bin\javac.exe" set "JAVA_HOME=%%~fJ"
if not defined JAVA_HOME (
  echo Workspace portable JDK missing. Use JDK 17 and Maven as described in README.md.
  pause
  exit /b 1
)
set "PATH=%JAVA_HOME%\bin;%PATH%"
set "MAVEN_OPTS=-Xmx1024m -Dfile.encoding=UTF-8 -Duser.language=en"
cd /d "%~dp0order-service"
call "%~dp0..\.tools\maven\apache-maven-3.9.11\bin\mvn.cmd" -s "%~dp0..\.tools\maven-settings.xml" -B -ntp package
if errorlevel 1 pause
