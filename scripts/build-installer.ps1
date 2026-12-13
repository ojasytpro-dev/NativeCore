[CmdletBinding()]
param([switch]$SkipStage, [string]$IsccPath, [string]$JdkHome)

$ErrorActionPreference = 'Stop'
$repo = Split-Path -Parent $PSScriptRoot
$installer = Join-Path $repo 'installer'
$dist = Join-Path $repo 'dist'
$scriptFile = Join-Path $installer 'NativeCoreSetup.iss'
$oldJava = $env:JAVA_HOME

function Assert-Payload([string]$Path) {
    if (!(Test-Path -LiteralPath $Path -PathType Leaf) -or (Get-Item -LiteralPath $Path).Length -eq 0) {
        throw "Missing or empty installer input: $Path"
    }
}

function Assert-X64([string]$Path) {
    Assert-Payload $Path
    $reader = [IO.BinaryReader]::new([IO.File]::OpenRead($Path))
    try {
        $reader.BaseStream.Position = 60
        $reader.BaseStream.Position = $reader.ReadInt32()
        if ($reader.ReadInt32() -ne 0x4550 -or $reader.ReadUInt16() -ne 0x8664) {
            throw "Expected a Windows x64 binary: $Path"
        }
    } finally { $reader.Dispose() }
}

function Read-JarResource($Archive, [string]$Name) {
    $entry = $Archive.GetEntry($Name)
    if (!$entry -or !$entry.Length) { throw "Missing JAR resource: $Name" }
    $reader = [IO.StreamReader]::new($entry.Open())
    try { $reader.ReadToEnd() } finally { $reader.Dispose() }
}

function Find-InnoCompiler {
    if ($IsccPath) { Assert-Payload $IsccPath; return (Resolve-Path -LiteralPath $IsccPath).Path }
    $cmd = Get-Command iscc.exe -CommandType Application -ErrorAction SilentlyContinue
    if ($cmd) { return $cmd.Source }
    foreach ($root in @([Environment]::GetFolderPath('ProgramFilesX86'),$env:ProgramFiles,"$env:LOCALAPPDATA\Programs")) {
        $candidate = Join-Path $root 'Inno Setup 6\ISCC.exe'
        if (Test-Path -LiteralPath $candidate) { return $candidate }
    }
    foreach ($root in @("$env:LOCALAPPDATA\Microsoft\WinGet","$env:ProgramFiles\WinGet")) {
        $link = Join-Path $root 'Links\ISCC.exe'
        if (Test-Path -LiteralPath $link) { return $link }
        $match = Get-ChildItem "$root\Packages\JRSoftware.InnoSetup*" -Recurse -Filter ISCC.exe -File -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($match) { return $match.FullName }
    }
}

Push-Location $repo
try {
    if (!$SkipStage) {
        if ($JdkHome) { $env:JAVA_HOME = (Resolve-Path -LiteralPath $JdkHome).Path }
        elseif (!$env:JAVA_HOME -or !(Select-String -LiteralPath "$env:JAVA_HOME\release" -Pattern '^JAVA_VERSION="21[."]' -Quiet -ErrorAction SilentlyContinue)) {
            $local = Get-ChildItem build -Directory -Filter 'jdk21*' -ErrorAction SilentlyContinue | Select-Object -First 1
            if ($local) { $env:JAVA_HOME = $local.FullName }
        }
        if (!(Test-Path nativecore-engine/build/CMakeCache.txt)) {
            & cmake -S nativecore-engine -B nativecore-engine/build -G Ninja -DCMAKE_BUILD_TYPE=Release "-DFFMPEG_ROOT=$env:FFMPEG_ROOT"
            if ($LASTEXITCODE) { throw 'CMake configure failed.' }
        }
        & cmake --build nativecore-engine/build --config Release -j 2
        if ($LASTEXITCODE) { throw 'C++ build failed.' }
        & .\gradlew.bat :ide-platform:stageNativeCore --console=plain
        if ($LASTEXITCODE) { throw 'Gradle staging failed.' }
    }
    $stage = (Get-Content build/nativecore-platform.path -Raw).Trim()
    $info = Get-Content -LiteralPath "$stage/product-info.json" -Raw | ConvertFrom-Json
    $version = $info.version
    if ($info.name -ne 'NativeCore' -or $version -notmatch '^\d+\.\d+\.\d+$' -or
        $info.launch[0].launcherPath -ne 'bin/nativecore64.exe') { throw 'Unexpected staged product metadata.' }
    Write-Host "Verifying NativeCore $version at $stage"
    $plugin = Join-Path $stage 'plugins/ide-platform'
    $native = Join-Path $plugin 'native'
    Assert-X64 "$stage/bin/nativecore64.exe"
    Assert-X64 "$stage/bin/nativecore-launcher.exe"
    . "$PSScriptRoot/github-repository.ps1"
    if ((Get-Content "$stage/bin/repository.txt" -Raw).Trim() -ne (Get-NativeCoreRepository)) {
        throw 'Staged updater origin does not match the current GitHub repository.'
    }
    Assert-X64 "$stage/jbr/bin/java.exe"
    foreach ($file in 'bin/nativecore64.exe.vmoptions','bin/nativecore.properties','jbr/lib/modules','bin/nativecore.ico') {
        Assert-Payload "$stage/$file"
    }
    foreach ($file in 'core-server.exe','nativecore-engine.exe','node/node.exe','onnxruntime.dll') {
        Assert-X64 "$native/$file"
    }
    $dll = Get-ChildItem -LiteralPath $native -File | Where-Object Name -Match '^(lib)?nativecore_engine\.dll$' | Select-Object -First 1
    if (!$dll) { throw 'Missing C++ device bridge DLL.' }
    Assert-X64 $dll.FullName
    foreach ($file in 'node/LICENSE','node/node_modules/npm/bin/npm-cli.js','node_modules/typescript/lib/tsserver.js',
        'node_modules/@vtsls/language-server/bin/vtsls.js','node_modules/@vtsls/language-server/dist/main.js',
        'tailwind/bin/tailwindcss-language-server','models/rn_intellisense.onnx','models/rn_vocab.json') {
        Assert-Payload "$native/$file"
    }
    foreach ($model in 'rn_vocab.json','rn_intellisense.onnx') {
        if ((Get-FileHash "$native/models/$model").Hash -ne (Get-FileHash "nativecore-engine/models/$model").Hash) {
            throw "Staged model pair is stale: $model. Run without -SkipStage."
        }
    }
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $jar = [IO.Compression.ZipFile]::OpenRead("$plugin/lib/ide-platform-$version.jar")
    try {
        [xml]$manifest = Read-JarResource $jar 'META-INF/plugin.xml'
        foreach ($theme in 'NativeCoreDark','NativeCoreVesper','NativeCoreOneDark') {
            $name = "$theme.theme.json"
            if (!$manifest.SelectSingleNode("//themeProvider[@path='/$name']")) { throw "Unregistered theme: $name" }
            $json = Read-JarResource $jar $name | ConvertFrom-Json
            [xml]$scheme = Read-JarResource $jar $json.editorScheme.TrimStart('/')
            if ($scheme.scheme.name -ne $json.name) { throw "Invalid color scheme: $name" }
        }
    } finally { $jar.Dispose() }

    & "$PSScriptRoot/installer-assets.ps1"
    foreach ($name in 'sidebar','header') {
        $bitmap = [Drawing.Image]::FromFile("$installer/assets/wizard-$name.bmp")
        try {
            $expected = if ($name -eq 'sidebar') { '164x314' } else { '55x58' }
            if ("$($bitmap.Width)x$($bitmap.Height)" -ne $expected) { throw "Invalid $name dimensions." }
        } finally { $bitmap.Dispose() }
    }
    $ico = [IO.File]::ReadAllBytes("$installer/assets/nativecore.ico")
    $sizes = for ($i=0; $i -lt [BitConverter]::ToUInt16($ico,4); $i++) {
        $offset = 6 + 16*$i
        if ($ico[$offset] -eq $ico[$offset+1]) { if ($ico[$offset]) { [int]$ico[$offset] } else { 256 } }
    }
    foreach ($size in 16,32,48,256) { if ($sizes -notcontains $size) { throw "Missing $size px ICO image." } }
    Assert-Payload "$installer/bin/nativecore.cmd"
    Assert-Payload $scriptFile
    $source = Get-Content -LiteralPath $scriptFile -Raw
    foreach ($section in 'Setup','Tasks','Files','Icons','Registry','Code') {
        if (!$source.Contains("[$section]")) { throw "Missing Inno section: $section" }
    }
    foreach ($task in 'desktopicon','addcontextmenu','addtopath','associatefiles') {
        if ($source -notmatch "(?m)^Name: $task;") { throw "Missing installer task: $task" }
    }
    Write-Host 'Staging, brand assets and Inno source preflight passed.'
    $compiler = Find-InnoCompiler
    if (!$compiler) {
        Write-Warning 'Inno Setup 6 compiler not found. No executable or checksum was generated. Install it and rerun with -SkipStage.'
        Write-Host 'winget install JRSoftware.InnoSetup'
        return
    }
    New-Item -ItemType Directory -Path $dist -Force | Out-Null
    $base = "NativeCore-Setup-$version-win64"
    $output = Join-Path $dist "$base.exe"
    & $compiler /Qp "/DAppVersion=$version" "/DStageDir=$stage" "/O$dist" "/F$base" $scriptFile
    if ($LASTEXITCODE) { throw "ISCC failed with exit code $LASTEXITCODE." }
    Assert-Payload $output
    $hash = (Get-FileHash -LiteralPath $output -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$output.sha256", "$hash  $base.exe" + [Environment]::NewLine, [Text.Encoding]::ASCII)
    Write-Host "Created $output and $output.sha256"
} finally {
    $env:JAVA_HOME = $oldJava
    Pop-Location
}
