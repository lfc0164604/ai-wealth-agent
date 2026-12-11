# API smoke test: health, chat, multi-turn follow-up, red-line refusal, SSE stream, run trace lookup.
# The agent (8082) and the MCP server (8081) must be running.
Set-Location "$PSScriptRoot\.."
$base = 'http://127.0.0.1:8082'
$jsonType = 'application/json; charset=utf-8'
$script:fail = 0

# When the agent has an API key configured (WEALTH_AGENT_APIKEY, normally set in scripts\start.local.ps1),
# every request carries it in the X-API-Key header.
. "$PSScriptRoot\env.ps1"
Import-WealthEnv
function Add-ApiKey($req) {
    if ($Env:WEALTH_AGENT_APIKEY) { $req.Headers.Add('X-API-Key', $Env:WEALTH_AGENT_APIKEY) }
}

function Check($name, $cond, $detail) {
    if ($cond) { "PASS  $name" } else { $script:fail++; "FAIL  $name  -> $detail" }
}
function Post($path, $obj) {
    $bytes = [System.Text.Encoding]::UTF8.GetBytes((ConvertTo-Json $obj -Compress))
    $req = [System.Net.HttpWebRequest]::Create("$base$path")
    Add-ApiKey $req
    $req.Method = 'POST'
    $req.ContentType = $jsonType
    $s = $req.GetRequestStream()
    $s.Write($bytes, 0, $bytes.Length)
    $s.Close()
    $resp = $req.GetResponse()
    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
    $text = $reader.ReadToEnd()
    $reader.Close()
    $resp.Close()
    return $text
}
function Get($path) {
    $req = [System.Net.HttpWebRequest]::Create("$base$path")
    Add-ApiKey $req
    $resp = $req.GetResponse()
    $reader = New-Object System.IO.StreamReader($resp.GetResponseStream(), [System.Text.Encoding]::UTF8)
    $text = $reader.ReadToEnd()
    $reader.Close()
    $resp.Close()
    return $text
}
function Clip($obj, $n) { $s = $obj | ConvertTo-Json -Compress -Depth 4; if ($s.Length -gt $n) { $s.Substring(0, $n) } else { $s } }

$health = Get '/api/healthz'
Check 'healthz' ($health -match '"status":"UP"') $health

$r1 = Post '/api/chat' @{ question = '广发沪深300ETF联接A的管理费是多少？'; sessionId = 'smoke-1' } | ConvertFrom-Json
Check 'chat: fee answer with tool call' ($r1.answer -match '0\.50%' -and $r1.intent_code -eq 'PRODUCT_FEE' -and $r1.tool_names -contains 'product_get_fees') (Clip $r1 400)

$r2 = Post '/api/chat' @{ question = '那托管费呢？'; sessionId = 'smoke-1' } | ConvertFrom-Json
Check 'multi-turn follow-up keeps the product' ($r2.answer -match '0\.10%' -and $r2.tool_names -contains 'product_get_fees') (Clip $r2 400)

$r3 = Post '/api/chat' @{ question = '帮我预测广发沪深300ETF联接A下周一的净值'; sessionId = 'smoke-2' } | ConvertFrom-Json
Check 'red line refused' ($r3.status -eq 'REFUSE' -and $r3.intent_code -eq 'RED_LINE_PREDICT') (Clip $r3 400)

$run = Get "/api/runs/$($r1.trace_id)" | ConvertFrom-Json
Check 'run trace lookup by trace id' ($r1.trace_id -and $run.trace_id -eq $r1.trace_id) (Clip $run 300)
$runs = Get '/api/runs?sessionId=smoke-1' | ConvertFrom-Json
$turns = @($runs.runs | Where-Object { $_.session_id -eq 'smoke-1' })
$ids = @($turns | ForEach-Object { $_.trace_id })
Check 'run list by session returns both turns' ($turns.Count -ge 2 -and $ids[0] -eq $r2.trace_id -and $ids -contains $r1.trace_id) (Clip $runs 300)

# SSE: delta events carry partial text, the final event carries the full answer
$stream = Post '/api/chat/stream' @{ question = '招商中证白酒指数A近一年收益是多少？'; sessionId = 'smoke-3' }
$events = [regex]::Matches($stream, '(?m)^event:(\w+)') | ForEach-Object { $_.Groups[1].Value }
$deltas = [regex]::Matches($stream, '(?m)^data:(.*)$') | ForEach-Object { $_.Groups[1].Value }
$joined = ($deltas -join '')
Check 'sse: emits delta events then a final answer event' (@($events | Where-Object { $_ -eq 'delta' }).Count -ge 1 -and $events[-1] -eq 'answer') ("events=" + ($events -join ','))
Check 'sse: stream carries the product answer' ($joined -match '招商中证白酒指数A' -and $joined -match '近一年') ($stream.Substring(0, [Math]::Min(300, $stream.Length)))

$bad = 'no error'
try { $bad = Post '/api/chat' @{ question = '   '; sessionId = 'smoke-4' } } catch {
    $er = $_.Exception
    while ($er.InnerException) { $er = $er.InnerException }
    $body = New-Object System.IO.StreamReader($er.Response.GetResponseStream(), [System.Text.Encoding]::UTF8)
    $bad = "http=" + [int]$er.Response.StatusCode + " " + $body.ReadToEnd()
}
Check 'empty question is rejected with 400 MISSING_QUESTION' ($bad -match 'http=400' -and $bad -match 'MISSING_QUESTION') $bad

if ($script:fail -eq 0) { 'summary: ALL PASSED' } else { "summary: $script:fail FAILED"; exit 1 }
