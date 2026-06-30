@echo off
setlocal

set "ROOT=%~dp0"
set "JAR=%ROOT%desktop\build\libs\MeetingArchiveRecorder.jar"

if not exist "%JAR%" (
  echo Arquivo nao encontrado: "%JAR%"
  echo Rode o build antes ou use o JAR gerado em desktop\build\libs.
  pause
  exit /b 1
)

where javaw >nul 2>nul
if errorlevel 1 (
  echo Java nao encontrado no PATH.
  echo Instale Java 17+ e tente novamente.
  pause
  exit /b 1
)

start "" javaw -jar "%JAR%"
exit /b 0
