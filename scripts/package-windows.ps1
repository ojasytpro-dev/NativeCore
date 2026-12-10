param(
    [string]$Version = '3.0.3',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$NativeDirectory = '',
    [string]$Makensis = '',
    [string]$OutputDirectory = ''
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
if (!$Makensis) {
    $compiler = Get-Command makensis -ErrorAction SilentlyContinue
    $Makensis = if ($compiler) { $compiler.Source } else { Join-Path $env:LOCALAPPDATA 'tauri/NSIS/makensis.exe' }
}
if (!(Test-Path -LiteralPath $Makensis)) { throw 'Supply the NSIS makensis.exe path.' }
if (!$OutputDirectory) { $OutputDirectory = Join-Path $repo 'release' }
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$OutputDirectory = (Resolve-Path -LiteralPath $OutputDirectory).Path
$stage = Join-Path $repo ('build/windows-package-' + [guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Force -Path $stage | Out-Null

$previousJavaHome = $env:JAVA_HOME
if ($JdkHome) { $env:JAVA_HOME = $JdkHome }
Push-Location $repo
try {
    $gradleArgs = @(':ide-platform:stageNativeCore', '--console=plain', "-Pnativecore.version=$Version")
    if ($NativeDirectory) {
        $nativePath = (Resolve-Path -LiteralPath $NativeDirectory).Path
        $gradleArgs += "-Pnativecore.nativeDirectory=$nativePath"
    }
    & (Join-Path $repo 'gradlew.bat') @gradleArgs
    if ($LASTEXITCODE -ne 0) { throw 'NativeCore distribution staging failed.' }
    $image = (Get-Content -LiteralPath (Join-Path $repo 'build/nativecore-platform.path') -Raw).Trim()
    if (!(Test-Path -LiteralPath (Join-Path $image 'bin/nativecore64.exe'))) {
        throw 'Staged NativeCore launcher is missing.'
    }

    $imagePrefix = $image.TrimEnd('\', '/') + '\'
    $uninstall = Join-Path $stage 'uninstall-files.nsh'
    $lines = [System.Collections.Generic.List[string]]::new()
    Get-ChildItem -LiteralPath $image -Recurse -File | ForEach-Object {
        $relative = $_.FullName.Substring($imagePrefix.Length)
        $lines.Add('Delete "$INSTDIR\' + $relative + '"')
    }
    Get-ChildItem -LiteralPath $image -Recurse -Directory | Sort-Object { $_.FullName.Length } -Descending | ForEach-Object {
        $relative = $_.FullName.Substring($imagePrefix.Length)
        $lines.Add('RMDir "$INSTDIR\' + $relative + '"')
    }
    [IO.File]::WriteAllLines($uninstall, $lines)
    $installer = Join-Path $OutputDirectory ("NativeCore_" + $Version + "_x64-setup.exe")
    & $Makensis "/DVERSION=$Version" "/DAPP_IMAGE=$image" "/DOUTPUT_FILE=$installer" "/DUNINSTALL_FILES=$uninstall" (Join-Path $PSScriptRoot 'windows-installer.nsi')
    if ($LASTEXITCODE -ne 0) { throw 'NSIS installer creation failed.' }
    $hash = Get-FileHash -LiteralPath $installer -Algorithm SHA256
    ($hash.Hash.ToLowerInvariant() + '  ' + (Split-Path -Leaf $installer)) |
        Set-Content -LiteralPath ($installer + '.sha256') -Encoding utf8
    [pscustomobject]@{ Installer = $installer; AppImage = $image; SHA256 = $hash.Hash }
} finally {
    Pop-Location
    $env:JAVA_HOME = $previousJavaHome
}
