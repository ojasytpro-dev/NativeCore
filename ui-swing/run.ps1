param([string]$Engine = "", [string]$NativeLibrary = "", [string]$UiScale = "")

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $MyInvocation.MyCommand.Path
$maven = Get-Command mvn -ErrorAction SilentlyContinue
if ($maven) { $mavenPath = $maven.Source }
else {
    $cached = Get-ChildItem -Path (Join-Path $env:USERPROFILE '.m2\wrapper\dists') -Filter mvn.cmd -Recurse -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $cached) { throw 'Maven 3.9+ is required to build the Swing UI.' }
    $mavenPath = $cached.FullName
}
$dependencies = Join-Path $project 'target\lib'
& $mavenPath -f (Join-Path $project 'pom.xml') -q -DskipTests package 'org.apache.maven.plugins:maven-dependency-plugin:3.8.1:copy-dependencies' "-DoutputDirectory=$dependencies"
if ($LASTEXITCODE -ne 0) { throw 'Java build failed.' }

$options = @('--enable-native-access=ALL-UNNAMED', "-Dnativecore.home=$project")
if ($Engine) { $options += "-Dnativecore.engine=$Engine" }
if (-not $NativeLibrary) {
    foreach ($candidate in @('libnativecore_engine.dll', 'nativecore_engine.dll')) {
        $path = Join-Path $project "..\nativecore-engine\build\$candidate"
        if (Test-Path -LiteralPath $path) { $NativeLibrary = (Resolve-Path -LiteralPath $path).Path; break }
    }
}
if ($NativeLibrary) { $options += "-Dnativecore.library=$NativeLibrary" }
if ($UiScale) { $options += "-Dsun.java2d.uiScale=$UiScale" }
$classpath = (Join-Path $project 'target\classes') + ';' + (Join-Path $dependencies '*')
& java @options -cp $classpath nativecore.NativeCore
if ($LASTEXITCODE -ne 0) { throw "NativeCore exited with code $LASTEXITCODE." }
