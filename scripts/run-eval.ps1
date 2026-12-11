param([string]$Out = "wealth-eval/eval-out", [string]$Mode = "offline", [string]$Label = "", [string]$Gold = "eval/goldset.tsv", [int]$Repeat = 1)
# Run the evaluation and archive a snapshot of this round so results can be compared across tuning rounds.
# -Gold eval/holdout.tsv runs the held-out set, which is not used during tuning.
# The evaluator reads paths and model settings from wealth-agent's application.yml, relative to the project root.
# Settings in scripts\start.local.ps1 override them, the same way as for the services.
Set-Location "$PSScriptRoot\.."
. "$PSScriptRoot\env.ps1"
Import-WealthEnv
# Java is taken from JAVA_HOME when set, otherwise from PATH.
$java = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME "bin\java.exe" } else { "java" }
& $java "-Dfile.encoding=UTF-8" "-Dstdout.encoding=UTF-8" -jar wealth-eval\target\wealth-eval-1.0.0-SNAPSHOT.jar --mode $Mode --out $Out --gold $Gold --repeat $Repeat *> "$env:TEMP\wealth-eval.log"
$err = @(Get-Content "$env:TEMP\wealth-eval.log" -Encoding UTF8 | Where-Object { $_ -match 'Exception|Caused by' } | Select-Object -First 6)
if ($err.Count -gt 0) { $err; "EVALUATION CRASHED - results below are stale"; exit 1 }
if ($Label) {
    New-Item -ItemType Directory -Force "$Out\history" | Out-Null
    Copy-Item "$Out\report.md" "$Out\history\$Label.md" -Force
    Copy-Item "$Out\results.json" "$Out\history\$Label.json" -Force
}
$j = Get-Content "$Out\results.json" -Raw -Encoding UTF8 | ConvertFrom-Json
$colon = [string][char]0xFF1A
"=== failure types"
$j.cases | Where-Object { -not $_.pass } | ForEach-Object { $_.failures | ForEach-Object { ($_ -split $colon)[0] } } | Group-Object | Sort-Object Count -Descending | ForEach-Object { "{0,4}  {1}" -f $_.Count, $_.Name }
