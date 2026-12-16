@echo off
setlocal
cd /d "%~dp0"

if not exist "target\tello-mission-control-hub.jar" (
    echo Construyendo el proyecto...
    call mvnw.cmd -q -DskipTests package
    if errorlevel 1 exit /b 1
)

java -cp "target\tello-mission-control-hub.jar" com.tello.hub.client.WasdKt %*
endlocal
