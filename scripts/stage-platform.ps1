param(
    [Parameter(Mandatory=$true)][string]$PlatformPath,
    [Parameter(Mandatory=$true)][string]$PluginDirectory,
    [string]$Version='3.0.8',
    [string]$NativeDirectory=''
)
$ErrorActionPreference='Stop'
if($Version -notmatch '^\d+\.\d+\.\d+$'){throw 'Version must have three numeric components.'}
Add-Type -AssemblyName System.IO.Compression.FileSystem
$repo=Split-Path -Parent $PSScriptRoot
. "$PSScriptRoot/github-repository.ps1"
$repository = Get-NativeCoreRepository
$sdk=(Resolve-Path -LiteralPath $PlatformPath).Path
$plugin=(Resolve-Path -LiteralPath $PluginDirectory).Path
$info=Get-Content -LiteralPath (Join-Path $sdk 'product-info.json') -Raw | ConvertFrom-Json
if($info.productCode -ne 'IC'){throw 'NativeCore packaging requires the open-source Community distribution.'}
# Stage outside OneDrive (in %LOCALAPPDATA%\NativeCore\staged-platform on Windows) so cloud sync never locks or slows JAR/DLL reads.
$stageBase=if($env:LOCALAPPDATA){Join-Path $env:LOCALAPPDATA 'NativeCore'}else{Join-Path $repo 'build'}
New-Item -ItemType Directory -Path $stageBase -Force | Out-Null
# A running workbench can still read its JARs and DLLs after a new build is staged.
$stage=Join-Path $stageBase ('staged-platform-'+[guid]::NewGuid().ToString('N'))
New-Item -ItemType Directory -Path $stage -Force | Out-Null

# Select plugins by their official IDs, then preserve their required dependency closure.
# Keep only essentials for React Native / Expo development so startup remains lean and fast.
$selected=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach($id in @('com.intellij.modules.json',
    'org.jetbrains.plugins.textmate','Git4Idea','com.intellij.platform.images','org.editorconfig.editorconfigjetbrains')) {
    [void]$selected.Add($id)
}
$metadata=@()
foreach($folder in Get-ChildItem -LiteralPath (Join-Path $sdk 'plugins') -Directory) {
    $ids=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    $required=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
    foreach($jar in Get-ChildItem -LiteralPath (Join-Path $folder.FullName 'lib') -Filter '*.jar' -ErrorAction SilentlyContinue) {
        $archive=[IO.Compression.ZipFile]::OpenRead($jar.FullName)
        try {
            $descriptor=$archive.GetEntry('META-INF/plugin.xml')
            if(!$descriptor){continue}
            $reader=[IO.StreamReader]::new($descriptor.Open())
            try {[xml]$xml=$reader.ReadToEnd()} finally {$reader.Dispose()}
            $root=$xml.'idea-plugin'
            if($root.id){[void]$ids.Add([string]$root.id)} elseif($root.name){[void]$ids.Add([string]$root.name)}
            foreach($module in $xml.SelectNodes('/idea-plugin/module[@value]')) {[void]$ids.Add($module.value)}
            foreach($module in $xml.SelectNodes('/idea-plugin/content/module[@name]')) {[void]$ids.Add($module.name)}
            foreach($dependency in $xml.SelectNodes('/idea-plugin/depends[not(@optional="true")]')) {[void]$required.Add($dependency.InnerText.Trim())}
            foreach($dependency in $xml.SelectNodes('/idea-plugin/dependencies/plugin[@id]')) {[void]$required.Add($dependency.id)}
            foreach($dependency in $xml.SelectNodes('/idea-plugin/dependencies/module[@name]')) {[void]$required.Add($dependency.name)}
        } finally {$archive.Dispose()}
    }
    # Product layout also exposes aliases and plugin content modules.
    foreach($entry in $info.layout) {
        if(@($entry.classPath | Where-Object {$_ -like ('plugins/'+$folder.Name+'/*')}).Count -gt 0){[void]$ids.Add($entry.name)}
    }
    $metadata+=@{Folder=$folder;Ids=$ids;Required=$required;Keep=$false}
}
do {
    $changed=$false
    foreach($item in $metadata) {
        if(!$item.Keep -and @($item.Ids | Where-Object {$selected.Contains($_)}).Count -gt 0) {
            $item.Keep=$true
            $changed=$true
            foreach($dependency in $item.Required){[void]$selected.Add($dependency)}
        }
    }
} while($changed)

foreach($item in Get-ChildItem -LiteralPath $sdk -Force | Where-Object Name -ne 'plugins') {
    if ($item.Name -eq 'lib') {
        # The Community test harness is not on the production boot classpath.
        $lib = New-Item -ItemType Directory -Path (Join-Path $stage 'lib')
        Get-ChildItem -LiteralPath $item.FullName -Force | Where-Object Name -ne 'testFramework.jar' |
            Copy-Item -Destination $lib.FullName -Recurse
    } elseif ($item.Name -eq 'jbr') {
        $runtime = New-Item -ItemType Directory -Path (Join-Path $stage 'jbr')
        # Keep the runtime and licenses. This distribution disables the embedded Chromium browser.
        $browserFiles = @('locales','cef_server.exe','chrome_100_percent.pak','chrome_200_percent.pak',
            'chrome_elf.dll','icudtl.dat','jcef_helper.dll','jcef_helper.exe','libcef.dll','libEGL.dll',
            'libGLESv2.dll','resources.pak','v8_context_snapshot.bin','vk_swiftshader.dll','vulkan-1.dll',
            'jcef.dll','snapshot_blob.bin')
        Get-ChildItem -LiteralPath $item.FullName -Force | Where-Object Name -NotIn @('include','bin','lib') |
            Copy-Item -Destination $runtime.FullName -Recurse
        # Android builds use the project's JDK. Keep the desktop VM, CDS archives and diagnostic tools.
        $runtimeLib = New-Item -ItemType Directory -Path (Join-Path $runtime.FullName 'lib')
        Get-ChildItem -LiteralPath (Join-Path $item.FullName 'lib') -Force |
            Where-Object Name -NotIn @('ct.sym','jawt.lib','jvm.lib','vk_swiftshader_icd.json') |
            Copy-Item -Destination $runtimeLib.FullName -Recurse
        $runtimeBin = New-Item -ItemType Directory -Path (Join-Path $runtime.FullName 'bin')
        Get-ChildItem -LiteralPath (Join-Path $item.FullName 'bin') -Force |
            Where-Object Name -NotIn ($browserFiles + @('javac.exe','javadoc.exe','jwebserver.exe','rmiregistry.exe')) | Copy-Item -Destination $runtimeBin.FullName -Recurse
    } else {
        Copy-Item -LiteralPath $item.FullName -Destination (Join-Path $stage $item.Name) -Recurse
    }
}
$plugins=Join-Path $stage 'plugins'
New-Item -ItemType Directory -Path $plugins | Out-Null
$kept=[Collections.Generic.HashSet[string]]::new([StringComparer]::OrdinalIgnoreCase)
foreach($item in $metadata | Where-Object Keep) {
    Copy-Item -LiteralPath $item.Folder.FullName -Destination (Join-Path $plugins $item.Folder.Name) -Recurse
    [void]$kept.Add($item.Folder.Name)
}
# The prepared sandbox contains NativeCore and its declared open-source LSP4IJ dependency.
foreach($folder in Get-ChildItem -LiteralPath (Split-Path -Parent $plugin) -Directory) {
    Copy-Item -LiteralPath $folder.FullName -Destination (Join-Path $plugins $folder.Name) -Recurse -Force
    [void]$kept.Add($folder.Name)
}
# IntelliJ maps entity.other.attribute-name to DEFAULT_ATTRIBUTE, but has no
# color key for meta.object-literal.key. Keep the original scope for selectors.
$bundles=Join-Path $plugins 'textmate/lib/bundles'
foreach($language in 'typescript-basics','javascript') {
    $syntax=Join-Path $bundles "$language/syntaxes"
    foreach($grammar in Get-ChildItem -LiteralPath $syntax -Filter '*Script*.tmLanguage.json') {
        $source=[IO.File]::ReadAllText($grammar.FullName)
        $mapped=$source -creplace '(meta\.object-literal\.key\.([jt]sx?))"', '$1 entity.other.attribute-name.$2"'
        if($mapped -ne $source){[IO.File]::WriteAllText($grammar.FullName,$mapped,[Text.UTF8Encoding]::new($false))}
    }
}
$native=Join-Path $plugins ((Split-Path -Leaf $plugin)+'/native')
New-Item -ItemType Directory -Path $native -Force | Out-Null
Copy-Item -LiteralPath (Join-Path $repo 'core-server/target/release/core-server.exe') -Destination $native
Copy-Item -LiteralPath (Join-Path $repo 'core-server/target/release/nativecore-launcher.exe') -Destination (Join-Path $stage 'bin')
[IO.File]::WriteAllText((Join-Path $stage 'bin/repository.txt'), $repository, [Text.Encoding]::ASCII)
# Keep the official Node distribution private to the IDE. Verify cached downloads too.
$nodeName = 'node-v24.21.0-win-x64'
$nodeZip = Join-Path $repo "build/$nodeName.zip"
if (!(Test-Path -LiteralPath $nodeZip)) {
    & curl.exe --fail --location --silent --show-error --retry 2 --remove-on-error "https://nodejs.org/dist/v24.21.0/$nodeName.zip" -o $nodeZip
    if ($LASTEXITCODE) { throw 'Failed to download the Node.js runtime.' }
}
$digest = [Security.Cryptography.SHA256]::Create()
$stream = [IO.File]::OpenRead($nodeZip)
try { $checksum = [BitConverter]::ToString($digest.ComputeHash($stream)).Replace('-','') }
finally { $stream.Dispose(); $digest.Dispose() }
if ($checksum -ne '158F7685B44DE51F6C0DF1D153526CBCD3E1BC739A8DFC607721CEF75DE9E541') {
    throw "Invalid Node.js archive checksum: $nodeZip"
}
$nodeDir = New-Item -ItemType Directory -Path (Join-Path $native 'node')
& tar.exe -xf $nodeZip --strip-components 1 -C $nodeDir.FullName
if ($LASTEXITCODE) { throw 'Node.js extraction failed.' }
$languageModules=New-Item -ItemType Directory -Path (Join-Path $native 'node_modules')
# npm ci produces a locked runtime tree including vtsls' nested protocol dependencies.
Get-ChildItem -LiteralPath (Join-Path $repo 'core-server/node_modules') -Directory |
    Where-Object Name -ne '.bin' |
    Copy-Item -Destination $languageModules.FullName -Recurse -Exclude '*.map'
$customNativeDirectory = [bool]$NativeDirectory
if(!$NativeDirectory){$NativeDirectory=Join-Path $repo 'nativecore-engine/build'}
if(Test-Path -LiteralPath $NativeDirectory) {
    # The in-tree engine links avcodec, avutil, and swscale. Keep their transitive dependencies.
    Get-ChildItem -LiteralPath $NativeDirectory -Filter '*.dll' |
        Where-Object { $_.Name -notmatch 'before-|previous' -and
            ($customNativeDirectory -or $_.Name -notmatch '^av(?:device|filter|format)-\d+\.dll$') } |
        Copy-Item -Destination $native
}
$tailwindSource=Join-Path $repo 'ide-platform/tailwind/node_modules/@tailwindcss/language-server'
$tailwindTarget=New-Item -ItemType Directory -Path (Join-Path $native 'tailwind/bin')
Get-ChildItem -LiteralPath (Join-Path $tailwindSource 'bin') -File |
    Where-Object Name -ne 'css-language-server' | Copy-Item -Destination $tailwindTarget.FullName
foreach($file in @('package.json','LICENSE','ThirdPartyNotices.txt')) {
    Copy-Item -LiteralPath (Join-Path $tailwindSource $file) -Destination $tailwindTarget.Parent.FullName
}
Copy-Item -LiteralPath (Join-Path $repo 'nativecore-engine/licenses') -Destination (Join-Path $native 'licenses') -Recurse
if(Test-Path (Join-Path $NativeDirectory 'nativecore-predictor.exe')) {
    Copy-Item (Join-Path $NativeDirectory 'nativecore-predictor.exe') -Destination (Join-Path $native 'nativecore-engine.exe')
    $models = New-Item -ItemType Directory -Path (Join-Path $native 'models')
    Get-ChildItem (Join-Path $repo 'nativecore-engine/models') -File |
        Where-Object Name -in 'rn_vocab.json','rn_intellisense.onnx' | Copy-Item -Destination $models.FullName
    $ortLicense = New-Item -ItemType Directory -Path (Join-Path $native 'licenses/onnxruntime')
    foreach($notice in 'LICENSE','ThirdPartyNotices.txt') {
        Copy-Item (Join-Path $NativeDirectory $notice) -Destination $ortLicense.FullName
    }
}
Copy-Item -LiteralPath (Join-Path $repo 'LICENSE') -Destination (Join-Path $stage 'NativeCore-LICENSE.txt')
Copy-Item -LiteralPath (Join-Path $repo 'THIRD-PARTY-NOTICES.md') -Destination $stage

# Replace the Community product descriptor in this copy, never in Gradle's SDK cache.
$descriptor=Get-Content -LiteralPath (Join-Path $repo 'ide-platform/src/main/resources/idea/ApplicationInfo.xml') -Raw
$descriptor=$descriptor.Replace('__BUILD__',$info.buildNumber).Replace('__BUILD_DATE__',[DateTime]::UtcNow.ToString('yyyyMMddHHmm'))
$parts=$Version.Split('.')
$descriptor=$descriptor.Replace('__MAJOR__',$parts[0]).Replace('__MINOR__',$parts[1]).Replace('__PATCH__',$parts[2])
$patched=0
foreach($jar in Get-ChildItem -LiteralPath (Join-Path $stage 'lib') -Filter '*.jar') {
    $archive=[IO.Compression.ZipFile]::Open($jar.FullName,[IO.Compression.ZipArchiveMode]::Update)
    try {
        $entry=$archive.GetEntry('idea/IdeaApplicationInfo.xml')
        if(!$entry){continue}
        $entry.Delete()
        $writer=[IO.StreamWriter]::new($archive.CreateEntry('idea/IdeaApplicationInfo.xml').Open(),[Text.UTF8Encoding]::new($false))
        try {$writer.Write($descriptor)} finally {$writer.Dispose()}
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $repo 'ide-platform/src/main/resources/icon.svg'),'nativecore.svg') | Out-Null
        $logoEntry=$archive.GetEntry('nativecore.png')
        if($logoEntry){$logoEntry.Delete()}
        [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,(Join-Path $repo 'ui-swing/resources/branding/nativecore.png'),'nativecore.png') | Out-Null
        foreach($asset in 'splash.png','splash@2x.png','icon.svg','icon_16.png','icon_32.png','icon_128.png'){
            $existing=$archive.GetEntry($asset)
            if($existing){$existing.Delete()}
            $source=Join-Path $repo "ide-platform/src/main/resources/$asset"
            [IO.Compression.ZipFileExtensions]::CreateEntryFromFile($archive,$source,$asset) | Out-Null
        }
        $patched++
    } finally {$archive.Dispose()}
}
if($patched -ne 1){throw "Expected one Community ApplicationInfo descriptor, found $patched"}
$launch=$info.launch | Where-Object {$_.os -eq 'Windows' -and $_.arch -eq 'amd64'} | Select-Object -First 1
if(!$launch){throw 'Windows x64 launcher is unavailable in the selected platform'}
$launcher=Join-Path $stage $launch.launcherPath
# Native launcher paths stay relative to bin, as in the Community distribution.
Copy-Item -LiteralPath $launcher -Destination (Join-Path $stage 'bin/nativecore64.exe')
$vmTarget=Join-Path $stage 'bin/nativecore64.exe.vmoptions'
Copy-Item -LiteralPath (Join-Path $stage $launch.vmOptionsFilePath) -Destination $vmTarget
$vmLines=@(Get-Content -LiteralPath $vmTarget | Where-Object {
    $_ -notmatch '^-Xm[sx]' -and
    $_ -notmatch '^-XX:(CICompilerCount=|SoftRefLRUPolicyMSPerMB=|[+-]UseG1GC)' -and $_ -notmatch '^-Dide\.browser\.jcef\.enabled=' -and $_ -notmatch '^-Dwsl\.use\.remote\.agent\.for\.nio\.filesystem='
})
$vmLines=@('-Xms256m','-Xmx1536m','-XX:+UseG1GC','-XX:SoftRefLRUPolicyMSPerMB=50')+$vmLines+@(
    '-Dide.browser.jcef.enabled=false',
    '-Dwsl.use.remote.agent.for.nio.filesystem=false',
    '-Dide.show.tips.on.startup.default.value=false',
    '-Didea.initially.ask.config=false',
    '-Djb.consents.confirmation.enabled=false',
    '-Dide.updates.AutoCheckEnabled=false'
)
[IO.File]::WriteAllLines($vmTarget,$vmLines,[Text.UTF8Encoding]::new($false))
Copy-Item -LiteralPath (Join-Path $repo 'ui-swing/resources/branding/nativecore.ico') -Destination (Join-Path $stage 'bin/nativecore.ico')
Copy-Item -LiteralPath (Join-Path $repo 'ide-platform/src/main/resources/icon.svg') -Destination (Join-Path $stage 'bin/nativecore.svg')
& (Join-Path $PSScriptRoot 'set-launcher-icon.ps1') -Executable (Join-Path $stage 'bin/nativecore64.exe') -Icon (Join-Path $stage 'bin/nativecore.ico')
# The platform can also fall back to the original bin icon filenames.
Copy-Item -LiteralPath (Join-Path $stage 'bin/nativecore.ico') -Destination (Join-Path $stage 'bin/idea.ico') -Force
Copy-Item -LiteralPath (Join-Path $stage 'bin/nativecore.svg') -Destination (Join-Path $stage 'bin/idea.svg') -Force
$launch.launcherPath='bin/nativecore64.exe'
$launch.vmOptionsFilePath='bin/nativecore64.exe.vmoptions'
$launch.additionalJvmArguments=@($launch.additionalJvmArguments | Where-Object {$_ -notlike '-Didea.vendor.name=*' -and $_ -notlike '-Didea.paths.selector=*' -and $_ -ne '-Dsplash=true' -and $_ -notlike '-Dwsl.use.remote.agent*'})+@(
    '-Dsplash=true','-Didea.vendor.name=NativeCore',('-Didea.paths.selector=NativeCore'+$Version),
    '-Dskiko.library.path=%IDE_HOME%/lib/skiko-awt-runtime-all',
    '-Dintellij.platform.load.app.info.from.resources=true','-Didea.properties.file=%IDE_HOME%/bin/nativecore.properties',
    '-Didea.disable.collect.statistics=true','-Didea.suppress.statistics.report=true',
    '-Dide.browser.jcef.enabled=false','-Dwsl.use.remote.agent.for.nio.filesystem=false',
    '-Dide.updates.AutoCheckEnabled=false','-Dide.show.tips.on.startup.default.value=false',
    '--enable-native-access=ALL-UNNAMED')
$info.name='NativeCore'
$info.version=$Version
$info.productVendor='NativeCore'
$info.dataDirectoryName='NativeCore'+$Version
$info.svgIconPath='bin/nativecore.svg'
$info.envVarBaseName='NATIVECORE'
$info.layout=@($info.layout | Where-Object {
    $paths=@($_.classPath | Where-Object {$_ -like 'plugins/*'})
    @($paths | Where-Object {!$kept.Contains(($_ -split '/')[1])}).Count -eq 0
})
[IO.File]::WriteAllText((Join-Path $stage 'product-info.json'),($info | ConvertTo-Json -Depth 60),[Text.UTF8Encoding]::new($false))
# Keep the versioned profile selected by idea.paths.selector. A BOM previously
# made Java ignore the first property, so existing settings live in AppData.
$properties=@'
idea.system.path=${user.home}/.nativecore/platform/system
idea.log.path=${user.home}/.nativecore/platform/log
'@
[IO.File]::WriteAllText((Join-Path $stage 'bin/nativecore.properties'),$properties,[Text.UTF8Encoding]::new($false))
[IO.File]::WriteAllText((Join-Path $repo 'build/nativecore-platform.path'),$stage,[Text.UTF8Encoding]::new($false))
$removed=@($metadata | Where-Object {!$_.Keep} | ForEach-Object {$_.Folder.Name})
"Staged NativeCore at $stage"
"Kept $($kept.Count) plugins with required dependencies. Excluded $($removed.Count) optional plugins."
$removed -join ', '
