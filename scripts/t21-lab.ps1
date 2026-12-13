param(
    [Parameter(Position = 0)]
    [ValidateSet("init", "up", "down", "smoke-registration", "smoke-withdrawal",
        "peak-registration", "peak-withdrawal")]
    [string]$Action = "init",
    [int]$Run = 0,
    [int]$Rate = 0,
    [int]$Seconds = 0,
    [int]$Students = 30000,
    [int]$Classes = 1500,
    [int]$Baseline = 5,
    [int]$SampleEvery = 997,
    [int]$StartVus = 64,
    [int]$MaxVus = 400,
    [int]$Drain = 180,
    [string]$BaseUrl = "",
    [string]$RedisHost = "127.0.0.1",
    [int]$RedisPort = 0,
    [string]$MysqlHost = "127.0.0.1",
    [int]$MysqlPort = 0,
    [string]$ResultsDir = ""
)

$ErrorActionPreference = "Stop"
$Root = Split-Path -Parent $PSScriptRoot
$ComposeFile = Join-Path $Root "infra/compose/docker-compose.t21.yml"
$TemplateFile = Join-Path $Root "infra/compose/t21.env.example"
$EnvFile = Join-Path $Root ".env.t21"
$KeyFile = if ($env:T21_KEY_FILE) {
    [IO.Path]::GetFullPath($env:T21_KEY_FILE)
} else {
    Join-Path $HOME ".dhu-t21/jwt.key"
}
$DefaultResults = Join-Path $HOME ".dhu-t21/results"

function New-Hex([int]$Bytes) {
    $buffer = New-Object byte[] $Bytes
    $random = [Security.Cryptography.RandomNumberGenerator]::Create()
    try {
        $random.GetBytes($buffer)
    } finally {
        $random.Dispose()
    }
    return -join ($buffer | ForEach-Object { $_.ToString("x2") })
}

function Read-DotEnv([string]$Path) {
    $values = @{}
    foreach ($line in Get-Content -LiteralPath $Path) {
        $trimmed = $line.Trim()
        if (!$trimmed -or $trimmed.StartsWith("#")) { continue }
        $split = $trimmed.IndexOf("=")
        if ($split -lt 1) { throw "Invalid environment line: $line" }
        $values[$trimmed.Substring(0, $split)] = $trimmed.Substring($split + 1)
    }
    return $values
}

function Initialize-Lab {
    $keyDirectory = Split-Path -Parent $KeyFile
    New-Item -ItemType Directory -Force -Path $keyDirectory | Out-Null
    if (!(Test-Path -LiteralPath $KeyFile)) {
        [IO.File]::WriteAllText($KeyFile, (New-Hex 32), [Text.UTF8Encoding]::new($false))
    }
    if (!(Test-Path -LiteralPath $EnvFile)) {
        $content = Get-Content -Raw -LiteralPath $TemplateFile
        $content = $content.Replace("__CHANGE_ME__", (New-Hex 24))
        [IO.File]::WriteAllText($EnvFile, $content, [Text.UTF8Encoding]::new($false))
    }
    Write-Host "Initialized $EnvFile"
    Write-Host "JWT key is isolated at $KeyFile"
}

function Import-LabEnvironment {
    if (!(Test-Path -LiteralPath $EnvFile)) { Initialize-Lab }
    if (!(Test-Path -LiteralPath $KeyFile)) {
        throw "JWT key missing. Run: ./scripts/t21-lab.ps1 init"
    }
    $values = Read-DotEnv $EnvFile
    $env:T21_MYSQL_PASSWORD = $values["T21_MYSQL_PASSWORD"]
    $env:MYSQL_ROOT_PASSWORD = $values["MYSQL_ROOT_PASSWORD"]
    $env:JWT_SECRET = (Get-Content -Raw -LiteralPath $KeyFile).Trim()
    return $values
}

function Import-StageEnvironment {
    $values = @{}
    if (Test-Path -LiteralPath $EnvFile) { $values = Read-DotEnv $EnvFile }
    foreach ($name in @("T21_MYSQL_PASSWORD", "T21_EDGE_PORT", "T21_REDIS_PORT", "T21_MYSQL_PORT")) {
        if (![Environment]::GetEnvironmentVariable($name) -and $values[$name]) {
            [Environment]::SetEnvironmentVariable($name, $values[$name], "Process")
        }
    }
    if (!$env:T21_MYSQL_PASSWORD) {
        throw "T21_MYSQL_PASSWORD is required on the load machine"
    }
    if (!(Test-Path -LiteralPath $KeyFile)) {
        throw "JWT key missing. Copy the server key and set T21_KEY_FILE."
    }
    return $values
}

function Invoke-Compose([string[]]$Arguments) {
    & docker compose --env-file $EnvFile -f $ComposeFile @Arguments
    if ($LASTEXITCODE -ne 0) { throw "docker compose failed with exit code $LASTEXITCODE" }
}

function Wait-Edge([int]$Port) {
    for ($attempt = 0; $attempt -lt 90; $attempt++) {
        try {
            $response = Invoke-WebRequest -UseBasicParsing -TimeoutSec 2 "http://127.0.0.1:$Port/healthz"
            if ($response.StatusCode -eq 200) { return }
        } catch {
            Start-Sleep -Seconds 2
        }
    }
    throw "T21 edge did not become healthy on port $Port"
}

function Invoke-Stage([string]$Scenario) {
    $values = Import-StageEnvironment
    $edgePort = if ($values["T21_EDGE_PORT"]) { [int]$values["T21_EDGE_PORT"] } else { 18081 }
    $redisPort = if ($RedisPort) { $RedisPort }
        elseif ($values["T21_REDIS_PORT"]) { [int]$values["T21_REDIS_PORT"] } else { 16379 }
    $mysqlPort = if ($MysqlPort) { $MysqlPort }
        elseif ($values["T21_MYSQL_PORT"]) { [int]$values["T21_MYSQL_PORT"] } else { 19306 }
    $origin = if ($BaseUrl) { $BaseUrl.TrimEnd("/") } else { "http://127.0.0.1:$edgePort" }
    $out = if ($ResultsDir) { $ResultsDir } else { $DefaultResults }
    New-Item -ItemType Directory -Force -Path $out | Out-Null
    if (!$Run) { $Run = Get-Random -Minimum 1 -Maximum 999999999 }

    $effectiveRate = $Rate
    $effectiveSeconds = $Seconds
    if ($Action -like "smoke-*") {
        if (!$effectiveRate) { $effectiveRate = 1 }
        if (!$effectiveSeconds) { $effectiveSeconds = 5 }
        $Students = 20
        $Classes = 40
        $Baseline = if ($Scenario -eq "registration") { 1 } else { 0 }
        $SampleEvery = 1
        $StartVus = 4
        $MaxVus = 10
    } elseif (!$effectiveRate) {
        $effectiveRate = 10000
    }
    if (!$effectiveSeconds) { $effectiveSeconds = 180 }

    $arguments = @(
        "perf/run.py", $Scenario,
        "--run", "$Run",
        "--rate", "$effectiveRate",
        "--seconds", "$effectiveSeconds",
        "--students", "$Students",
        "--classes", "$Classes",
        "--baseline", "$Baseline",
        "--sample-every", "$SampleEvery",
        "--start-vus", "$StartVus",
        "--max-vus", "$MaxVus",
        "--drain", "$Drain",
        "--base-url", $origin,
        "--redis-host", $RedisHost,
        "--redis-port", "$redisPort",
        "--mysql-host", $MysqlHost,
        "--mysql-port", "$mysqlPort",
        "--out", $out,
        "--key-file", $KeyFile
    )
    Write-Host "Running T21 $Scenario run=$Run rate=$effectiveRate duration=${effectiveSeconds}s origin=$origin"
    & python @arguments
    if ($LASTEXITCODE -ne 0) { throw "T21 stage failed with exit code $LASTEXITCODE" }
}

switch ($Action) {
    "init" { Initialize-Lab }
    "up" {
        $values = Import-LabEnvironment
        Invoke-Compose @("up", "-d", "--build")
        $edgePort = if ($values["T21_EDGE_PORT"]) { [int]$values["T21_EDGE_PORT"] } else { 18081 }
        Wait-Edge $edgePort
        Write-Host "T21 lab is ready at http://127.0.0.1:$edgePort"
    }
    "down" { Import-LabEnvironment | Out-Null; Invoke-Compose @("down") }
    "smoke-registration" { Invoke-Stage "registration" }
    "smoke-withdrawal" { Invoke-Stage "withdrawal" }
    "peak-registration" { Invoke-Stage "registration" }
    "peak-withdrawal" { Invoke-Stage "withdrawal" }
}
