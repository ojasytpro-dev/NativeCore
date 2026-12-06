@echo off
setlocal
cd /d "%~dp0"

title NativeCore Launcher

if exist "%~dp0nativecore-engine\build\build.ninja" (
    where cmake >nul 2>nul
    if not errorlevel 1 (
        cmake --build "%~dp0nativecore-engine\build" >nul
        if errorlevel 1 (
            echo Failed to build nativecore-engine.
            pause
            exit /b 1
        )
    )
)

call "%~dp0gradlew.bat" run --console=plain %*
if errorlevel 1 (
    echo.
    echo NativeCore exited with an error.
    pause
    exit /b 1
)
