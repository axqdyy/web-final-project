$root = $PSScriptRoot
$pidFile = Join-Path $root ".run\pids.json"
if (-not (Test-Path $pidFile)) {
    Write-Host "No managed process list found."
    exit 0
}

$ids = Get-Content $pidFile -Raw | ConvertFrom-Json
foreach ($id in $ids) {
    $process = Get-CimInstance Win32_Process -Filter "ProcessId = $id" -ErrorAction SilentlyContinue
    if ($process -and $process.CommandLine -like "*$root*") {
        Stop-Process -Id $id -Force
        Write-Host "Stopped PID $id."
    }
}
Remove-Item -LiteralPath $pidFile -Force
