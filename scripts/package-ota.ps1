[CmdletBinding()]
param([string]$Notes = 'NativeCore 3.0.8 adds state-aware React Native completions, smarter auto-imports, NativeWind suggestions, multi-device preview, a redesigned Device Manager, automatic Metro startup and improved Windows tooling detection.')
$ErrorActionPreference = 'Stop'
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
. "$PSScriptRoot/github-repository.ps1"
$repo = Get-NativeCoreRepository
$root = Split-Path -Parent $PSScriptRoot
$stage = (Get-Content "$root/build/nativecore-platform.path" -Raw).Trim().TrimEnd('\','/')
$info = Get-Content "$stage/product-info.json" -Raw | ConvertFrom-Json
$v = $info.version
if ($info.name -ne 'NativeCore' -or $v -notmatch '^\d+\.\d+\.\d+$' -or
    (Get-Content "$stage/bin/repository.txt" -Raw).Trim() -ne $repo) { throw 'Incorrect release stage or repository.' }
if ($env:GITHUB_REF_TYPE -eq 'tag' -and $env:GITHUB_REF_NAME -ne "v$v") { throw 'Release tag/version mismatch.' }
$dist = Join-Path $root 'dist'
$setupName = "NativeCore-Setup-$v-win64.exe"
$patchName = "NativeCore-patch-$v-win64.zip"
$setup = Get-Item -LiteralPath "$dist/$setupName"
if ("$($setup.VersionInfo.ProductVersion)".Trim() -ne $v) { throw 'Installer and staged versions differ.' }
$required = @('product-info.json','lib/app.jar','bin/nativecore64.exe.vmoptions','bin/nativecore.properties')
foreach ($relative in ($required + @("plugins/ide-platform/lib/NativeCore-$v.jar","plugins/ide-platform/lib/ide-platform-$v.jar",
    'plugins/ide-platform/native/core-server.exe','plugins/ide-platform/native/nativecore-engine.exe',
    'plugins/ide-platform/native/models/rn_intellisense.onnx','plugins/ide-platform/native/models/rn_vocab.json'))) {
    if (!(Test-Path -LiteralPath "$stage/$relative" -PathType Leaf)) { throw "Missing patch file: $relative" }
}
function Write-ReleaseDigest([string]$Name) {
    $hash = (Get-FileHash -LiteralPath "$dist/$Name" -Algorithm SHA256).Hash.ToLowerInvariant()
    [IO.File]::WriteAllText("$dist/$Name.sha256", "$hash  $Name" + [Environment]::NewLine, [Text.Encoding]::ASCII)
    return $hash
}
# Replace whole plugin trees to avoid retaining versioned JARs from the previous release.
# The JBR, platform libraries and other bundled plugins are reused on the client.
$temp = Join-Path $dist ($patchName + '.' + [guid]::NewGuid().ToString('N'))
try {
    $archive = [IO.Compression.ZipFile]::Open($temp, [IO.Compression.ZipArchiveMode]::Create)
    try {
        $files = foreach ($relative in $required) { Get-Item -LiteralPath "$stage/$relative" }
        foreach ($plugin in 'ide-platform','lsp4ij') {
            $files += @(Get-ChildItem -LiteralPath "$stage/plugins/$plugin" -File -Recurse -Force)
        }
        foreach ($file in ($files | Sort-Object FullName)) {
            $entry = $file.FullName.Substring($stage.Length + 1).Replace('\','/')
            [void][IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$file.FullName,$entry,[IO.Compression.CompressionLevel]::Optimal)
        }
    } finally { $archive.Dispose() }
    if ((Get-Item $temp).Length -gt 512MB) { throw 'Patch is larger than the updater limit.' }
    Move-Item -LiteralPath $temp -Destination "$dist/$patchName" -Force
} finally {
    if (Test-Path -LiteralPath $temp) { Remove-Item -LiteralPath $temp }
}
$url = "https://github.com/$repo/releases/download/v$v"
$manifest = [ordered]@{
    version = $v
    published_at = [DateTime]::UtcNow.ToString('o')
    patch_url = "$url/$patchName"
    patch_sha256 = Write-ReleaseDigest $patchName
    installer_url = "$url/$setupName"
    installer_sha256 = Write-ReleaseDigest $setupName
    notes = $Notes
}
[IO.File]::WriteAllText("$dist/latest.json", ($manifest | ConvertTo-Json), [Text.UTF8Encoding]::new($false))
Write-Host "Prepared $patchName, both checksums and latest.json for $repo v$v"
