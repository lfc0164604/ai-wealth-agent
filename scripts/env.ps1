# Shared by start.ps1 and run-eval.ps1: loads scripts\start.local.ps1 when it exists.
# That file sets environment variables which override application.yml (see start.local.example.ps1).
function Import-WealthEnv {
    $local = Join-Path $PSScriptRoot "start.local.ps1"
    if (Test-Path $local) {
        . $local
        "Loaded local settings from scripts\start.local.ps1"
    }
}
