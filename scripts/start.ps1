param(
    [ValidateSet("all", "mcp", "agent")]
    [string]$Service = "all",
    # Rebuild the jars before starting
    [switch]$Build
)
# Starts the services with the settings from scripts\start.local.ps1 (copy start.local.example.ps1).
# Settings given there override application.yml through environment variables, so model changes
# take effect on the next start without repackaging.
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\start.ps1
#   powershell -NoProfile -ExecutionPolicy Bypass -File scripts\start.ps1 -Service agent -Build
Set-Location "$PSScriptRoot\.."
. "$PSScriptRoot\env.ps1"
Import-WealthEnv

if ($Build) {
    $mvn = Get-Command mvn.cmd -ErrorAction SilentlyContinue
    if (-not $mvn) { $mvn = Get-Command mvn -ErrorAction SilentlyContinue }
    if (-not $mvn) { "mvn was not found on PATH"; exit 1 }
    & $mvn.Source -B -DskipTests package
    if ($LASTEXITCODE -ne 0) { "BUILD FAILED"; exit 1 }
}

$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
$services = @{
    mcp    = @{ port = 8081; jar = "wealth-mcp-server\target\wealth-mcp-server-1.0.0-SNAPSHOT-exec.jar"; log = "wealth-mcp.log" }
    agent  = @{ port = 8082; jar = "wealth-agent\target\wealth-agent-1.0.0-SNAPSHOT-exec.jar"; log = "wealth-agent.log" }
}
$wanted = if ($Service -eq "all") { @("mcp", "agent") } else { @($Service) }
foreach ($name in $wanted) {
    $s = $services[$name]
    if (-not (Test-Path $s.jar)) { "MISSING JAR: $($s.jar). Run with -Build first."; exit 1 }
    if (Get-NetTCPConnection -LocalPort $s.port -State Listen -ErrorAction SilentlyContinue) {
        "$name is already listening on port $($s.port), skipped"
        continue
    }
    Start-Process -FilePath $java -WorkingDirectory (Get-Location).Path `
        -ArgumentList "-Dfile.encoding=UTF-8", "-Dstdout.encoding=UTF-8", "-jar", $s.jar `
        -RedirectStandardOutput $s.log -RedirectStandardError ($s.Log -replace '\.log$', '.err.log')
    "$name starting on port $($s.port), log: $($s.log)"
}
