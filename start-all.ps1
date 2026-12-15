$ErrorActionPreference = "Stop"
$root = $PSScriptRoot

$java = Get-ChildItem "$env:USERPROFILE\.jdks\temurin-21*\bin\java.exe" -ErrorAction SilentlyContinue |
    Select-Object -First 1 -ExpandProperty FullName
if (-not $java) {
    $java = (Get-Command java.exe -ErrorAction Stop).Source
}

$apps = @(
    @{ Name = "ecommerce-site"; Jar = "ecommerce-site\target\ecommerce-site-1.0.0.jar"; Port = 8081 },
    @{ Name = "ad-platform"; Jar = "ad-platform\target\ad-platform-1.0.0.jar"; Port = 8082 },
    @{ Name = "media-news"; Jar = "media-news\target\media-news-1.0.0.jar"; Port = 8083 },
    @{ Name = "media-feed"; Jar = "media-feed\target\media-feed-1.0.0.jar"; Port = 8084 },
    @{ Name = "media-video"; Jar = "media-video\target\media-video-1.0.0.jar"; Port = 8085 }
)

$missing = $apps | Where-Object { -not (Test-Path (Join-Path $root $_.Jar)) }
if ($missing.Count -gt 0) {
    $maven = Get-ChildItem "$env:USERPROFILE\inelij\IntelliJ IDEA *\plugins\maven\lib\maven3\bin\mvn.cmd" -ErrorAction SilentlyContinue |
        Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    if (-not $maven) {
        throw "JAR files are missing. Run Maven package in IDEA first."
    }
    $env:JAVA_HOME = Split-Path (Split-Path $java)
    & $maven -DskipTests package
    if ($LASTEXITCODE -ne 0) {
        throw "Maven build failed."
    }
}

$logs = Join-Path $root "logs"
New-Item -ItemType Directory -Force -Path $logs | Out-Null
$runDirectory = Join-Path $root ".run"
New-Item -ItemType Directory -Force -Path $runDirectory | Out-Null
$pids = @()

foreach ($app in $apps) {
    $client = [System.Net.Sockets.TcpClient]::new()
    try {
        $client.Connect("127.0.0.1", $app.Port)
        $portInUse = $true
    }
    catch {
        $portInUse = $false
    }
    finally {
        $client.Dispose()
    }

    if ($portInUse) {
        $listening = Get-NetTCPConnection -LocalPort $app.Port -State Listen -ErrorAction SilentlyContinue
        if ($listening) {
            $pids += $listening | Select-Object -ExpandProperty OwningProcess -Unique
        }
        Write-Host "$($app.Name) is already running on port $($app.Port)."
        continue
    }
    $jar = Join-Path $root $app.Jar
    $process = Start-Process -FilePath $java -ArgumentList @("-jar", $jar) `
        -WorkingDirectory $root -WindowStyle Hidden `
        -RedirectStandardOutput (Join-Path $logs "$($app.Name).log") `
        -RedirectStandardError (Join-Path $logs "$($app.Name).err.log") `
        -PassThru
    $pids += $process.Id
    Write-Host "$($app.Name) started with PID $($process.Id)."
}

$pids | ConvertTo-Json | Set-Content (Join-Path $runDirectory "pids.json")
Write-Host "E-commerce: http://localhost:8081"
Write-Host "Ad platform: http://localhost:8082"
Write-Host "News media:  http://localhost:8083"
Write-Host "Feed media:  http://localhost:8084"
Write-Host "Video media: http://localhost:8085"
