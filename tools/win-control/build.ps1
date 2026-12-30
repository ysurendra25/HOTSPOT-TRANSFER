$ErrorActionPreference = 'Stop'
$source = Join-Path $PSScriptRoot 'upstream-v0.1.0\web-remote-desktop-0.1.0'
$dist = Join-Path $PSScriptRoot 'dist'
New-Item -ItemType Directory -Force -Path $dist | Out-Null

# Run a go command, echo its output, and (on failure) re-emit the error lines
# as GitHub annotations so the failing file:line is visible without the raw log.
function Invoke-GoStep {
    param([string[]]$GoArgs, [string]$FailureMessage)
    $output = & go @GoArgs 2>&1
    $code = $LASTEXITCODE
    $output | ForEach-Object { Write-Host $_ }
    if ($code -ne 0) {
        $output | Where-Object { "$_" -match '\.go:\d+|error|FAIL' } | Select-Object -First 10 | ForEach-Object {
            Write-Host ("::error::" + ("$_" -replace '%', '%25'))
        }
        throw $FailureMessage
    }
}

Push-Location $source
try {
    Invoke-GoStep @('test', './...') 'Go tests failed.'
    Invoke-GoStep @('build', '-trimpath', '-ldflags', '-s -w -H windowsgui', '-o', (Join-Path $dist 'pc-remote.exe'), '.') 'Windows helper build failed.'
} finally {
    Pop-Location
}
