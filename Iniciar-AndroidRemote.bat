@echo off
setlocal
REM Lanzador permanente de AndroidRemote Receptor Windows (privilegios estandar, instancia unica)
set "APP_ROOT=%~dp0"
set "RECEIVER_EXE=%APP_ROOT%Actual\Windows\AndroidRemote.Receiver.exe"
if not exist "%RECEIVER_EXE%" (
    echo [ERROR] No se encontro el ejecutable estable en: "%RECEIVER_EXE%"
    echo Verifique que la carpeta Actual\Windows contenga el entorno de ejecucion completo.
    pause
    exit /b 1
)
if exist "%APP_ROOT%.dotnet\dotnet.exe" (
    set "DOTNET_ROOT=%APP_ROOT%.dotnet"
    set "DOTNET_MULTILEVEL_LOOKUP=0"
    set "PATH=%APP_ROOT%.dotnet;%PATH%"
)
start "" "%RECEIVER_EXE%" %*
endlocal
