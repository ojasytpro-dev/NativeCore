param([string]$DistributionDirectory='')
$ErrorActionPreference='Stop'
$repo=Split-Path -Parent $PSScriptRoot
if(!$DistributionDirectory){$DistributionDirectory=(Get-Content -LiteralPath (Join-Path $repo 'build/nativecore-platform.path') -Raw).Trim()}
$launcher=Join-Path $DistributionDirectory 'bin/nativecore64.exe'
if(!(Test-Path -LiteralPath $launcher)){throw 'Build the NativeCore platform distribution first.'}
$process=Start-Process -FilePath $launcher -WorkingDirectory $DistributionDirectory -PassThru -WindowStyle Normal
$process.WaitForExit()
if($process.ExitCode -ne 0){throw "NativeCore exited with code $($process.ExitCode)"}
