@echo off
setlocal
set "DOTNET_ROOT=D:\Downloads\AndroidRemote\.dotnet"
set "DOTNET_MULTILEVEL_LOOKUP=0"
set "DOTNET_CLI_HOME=D:\Downloads\AndroidRemote\.dotnet"
set "DOTNET_CLI_TELEMETRY_OPTOUT=1"
set "DOTNET_NOLOGO=1"
set "APPDATA=D:\Downloads\AndroidRemote\.dotnet\appdata"
set "LOCALAPPDATA=D:\Downloads\AndroidRemote\.dotnet\localappdata"
set "PATH=%DOTNET_ROOT%;%PATH%"
"%DOTNET_ROOT%\dotnet.exe" %*
