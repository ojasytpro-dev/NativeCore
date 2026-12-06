param(
    [string]$Version = '0.3.0',
    [string]$JdkHome = $env:JAVA_HOME,
    [string]$NativeDirectory = '',
    [string]$Makensis = '',
    [string]$OutputDirectory = ''
)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
if (!$JdkHome -or !(Test-Path -LiteralPath (Join-Path $JdkHome 'bin/jpackage.exe'))) {
    throw 'Set JdkHome to a full JDK with jlink and jpackage.'
}
if (!$NativeDirectory) { $NativeDirectory = Join-Path $repo 'nativecore-engine/build' }
if (!$Makensis) {
    $compiler = Get-Command makensis -ErrorAction SilentlyContinue
    $Makensis = if ($compiler) { $compiler.Source } else { Join-Path $env:LOCALAPPDATA 'tauri/NSIS/makensis.exe' }
}
if (!(Test-Path -LiteralPath $Makensis)) { throw 'Supply the NSIS makensis.exe path.' }
if (!$OutputDirectory) { $OutputDirectory = Join-Path $repo 'release' }
New-Item -ItemType Directory -Force -Path $OutputDirectory | Out-Null
$OutputDirectory = (Resolve-Path -LiteralPath $OutputDirectory).Path
$stage = Join-Path $repo ('build/windows-package-' + [guid]::NewGuid().ToString('N'))
$inputDir = Join-Path $stage 'input'
New-Item -ItemType Directory -Force -Path $inputDir | Out-Null

Push-Location $repo
try {
    & (Join-Path $repo 'gradlew.bat') stageWindows --console=plain
    if ($LASTEXITCODE -ne 0) { throw 'Swing build failed.' }
    & cargo build --release --locked --manifest-path core-server/Cargo.toml
    if ($LASTEXITCODE -ne 0) { throw 'Rust backend build failed.' }
    Copy-Item -Path (Join-Path $repo 'build/windows-input/*') -Destination $inputDir
    Copy-Item -LiteralPath (Join-Path $repo 'core-server/target/release/core-server.exe') -Destination $inputDir
    $library = Join-Path $NativeDirectory 'libnativecore_engine.dll'
    if (!(Test-Path -LiteralPath $library)) { $library = Join-Path $NativeDirectory 'nativecore_engine.dll' }
    if (!(Test-Path -LiteralPath $library)) { throw 'Build nativecore-engine before packaging.' }
    Get-ChildItem -LiteralPath $NativeDirectory -Filter '*.dll' |
        Where-Object Name -NotMatch 'before-|previous' | Copy-Item -Destination $inputDir
    if ((Split-Path -Leaf $library) -ne 'libnativecore_engine.dll') {
        Copy-Item -LiteralPath $library -Destination (Join-Path $inputDir 'libnativecore_engine.dll')
    }
    Copy-Item -LiteralPath (Join-Path $repo 'LICENSE') -Destination $inputDir
    Copy-Item -LiteralPath (Join-Path $repo 'THIRD-PARTY-NOTICES.md') -Destination $inputDir
    Copy-Item -LiteralPath (Join-Path $repo 'nativecore-engine/licenses') -Destination (Join-Path $inputDir 'licenses') -Recurse
    $runtime = Join-Path $stage 'runtime'
    & (Join-Path $JdkHome 'bin/jlink.exe') --add-modules java.base,java.desktop,java.net.http,java.logging,java.management,java.naming,java.security.jgss,jdk.crypto.ec,jdk.unsupported --strip-debug --no-header-files --no-man-pages --compress=zip-6 --output $runtime
    if ($LASTEXITCODE -ne 0) { throw 'Java runtime image creation failed.' }
    $images = Join-Path $stage 'image'
    & (Join-Path $JdkHome 'bin/jpackage.exe') --type app-image --name NativeCore --app-version $Version --vendor NativeCore --description 'React Native and Expo IDE' --input $inputDir --main-jar NativeCore.jar --main-class nativecore.NativeCoreApp --runtime-image $runtime --dest $images --icon (Join-Path $repo 'src-tauri/icons/icon.ico') --java-options '--enable-native-access=ALL-UNNAMED' --java-options '-Dnativecore.home=$APPDIR' --java-options '-Dnativecore.engine=$APPDIR/core-server.exe' --java-options '-Dnativecore.library=$APPDIR/libnativecore_engine.dll'
    if ($LASTEXITCODE -ne 0) { throw 'Windows application image creation failed.' }
    $image = Join-Path $images 'NativeCore'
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
} finally { Pop-Location }
