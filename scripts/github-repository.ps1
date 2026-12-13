function Get-NativeCoreRepository {
    $remote = git -C (Split-Path -Parent $PSScriptRoot) remote get-url origin
    if ($LASTEXITCODE -ne 0 -or $remote -notmatch '^(?:https://github\.com/|git@github\.com:|ssh://git@github\.com/)([a-z0-9-]+/[a-z0-9_.-]+?)(?:\.git)?/?$') {
        throw 'A GitHub origin remote is required to identify the release repository.'
    }
    return $Matches[1]
}
