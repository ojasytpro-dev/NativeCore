@echo off
setlocal
cd /d "%~dp0"

title NativeCore Launcher

rem A staged IDE is self-contained. Keep explicit Gradle arguments on the build path.
set "stage="
if "%~1"=="" if exist "build\nativecore-platform.path" set /p "stage="<"build\nativecore-platform.path"
if defined stage if exist "%stage%\bin\nativecore-launcher.exe" (
    start "" /D "%stage%" "%stage%\bin\nativecore-launcher.exe"
    exit /b
)

if not exist "nativecore-engine\build\libnativecore_engine.dll" if exist "%~dp0nativecore-engine\build\build.ninja" (
    where cmake >nul 2>nul
    if not errorlevel 1 (
        cmake --build "%~dp0nativecore-engine\build"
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
