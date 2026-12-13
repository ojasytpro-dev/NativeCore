@echo off
setlocal DisableDelayedExpansion
rem Preserve the caller's working directory for "." and relative paths.
start "" "%~dp0nativecore-launcher.exe" %*
exit /b %errorlevel%
