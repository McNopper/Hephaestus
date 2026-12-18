# ticker-setup.ps1 - arm the V-pipeline ticker (U-110 chunk 3, unified per
# owner directive 2026-11-14: ONE schedule walks the whole V step by step).
#
# Creates ONE steward session and ONE experimental automation; each tick is
# ONE pass over all stages in canonical V order under the global spawn cap.
# Re-running re-arms: the steward binding is reused (refreshed interval +
# prompt, DS-006 supersession clause) and the record is EDITED IN PLACE via
# experimental.automation.update (T-304), never duplicated - the name-lookup
# guard per docs/unified-ticker-design.md §2 C8.
#
# Autonomy-spectrum schedule lane (E6; docs/autonomy-spectrum-design.md
# C-C3-3): this script is the ARM touchpoint (arm at kickoff, W-2 step 1).
# The DISARM touchpoint - a time-boxed horizon end - is the steward's
# pass-final act, contract-landed in the stage-pipeline skill (kickoff
# horizon read + horizon enforcement) and executed via -Disable: pause the
# ticker-v automation record(s). The record's own `paused` status IS the
# durable disable since T-293 (one source of truth; the retired
# .harness/ticker-state.json flag is gone; probed 2026-12-15: pause
# survives host cycling and the list reports it) so the watchdog cannot
# re-arm a horizon-ended run. No dial value is read or stored here
# (pump invariance, QA-3).
#
# Requirements:
#   - the running opencode service (url + password from service.json, same
#     pattern the Eclipse host uses), or -BaseUrl/-Token overrides
#   - "experimental": { "automations": true } in the service config
#     (2.3.1 renamed schedules -> automations, #64160; the old "schedules"
#     flag still works - either grants the surface; 2.4.0 #65296: the
#     endpoints are FLAGLESS - the flag no longer gates them, kept here
#     for pre-2.4.0 services)
#   - the stage-pipeline skill (this directory)
#
# Usage: pwsh -NoProfile -File ticker-setup.ps1 [-IntervalMinutes 5] [-Cap 4]
#        arm (default) | -Disable (pause the ticker-v record(s) - the disarm)
#        | -RunNow (fire one tick now via experimental.automation.run)
#        | -Status (read-only listing, changes nothing)
param(
    [int]$IntervalMinutes = 5,
    [int]$Cap = 4,
    [switch]$Disable,
    [switch]$RunNow,
    [switch]$Status,
    [string]$BaseUrl,
    [string]$Token,
    [string]$Directory,
    [string]$ParentSessionId
)

$ErrorActionPreference = "Stop"

# C8 step 1 precedence (delta #3 fix, T-104): explicit -BaseUrl/-Token win
# over service.json; each missing value falls back individually. The old
# code tested an undefined $Password (the param is $Token) and clobbered
# explicit overrides wholesale.
if (-not $BaseUrl -or -not $Token) {
    $serviceJson = Join-Path $env:USERPROFILE ".local\state\opencode\service.json"
    if (-not (Test-Path $serviceJson)) {
        throw "service.json not found at $serviceJson - is the opencode service running? (or pass -BaseUrl/-Token overrides)"
    }
    $reg = Get-Content $serviceJson -Raw | ConvertFrom-Json
    if (-not $BaseUrl) { $BaseUrl = $reg.url }
    if (-not $Token) { $Token = $reg.password }
}
$auth = "Basic " + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("opencode:$Token"))

# U-110: ticker sessions must live IN THE REPO and INHERIT the harness config (the
# tasks MCP server + the stage-pipeline skill resolve from the session's project).
# The shared service starts in the home directory, so plain sessions get the
# user-global config only - pixellab, no task tools (observed live 2026-11-14).
# Fix: create the tickers as CHILD sessions of a repo-rooted session (children
# inherit the parent's tools/skills/config context). The parent lookup happens
# on the ARM path only - the -Status/-Disable/-RunNow forms below exit before it.
if (-not $Directory) {
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
    $common = git -C $scriptDir rev-parse --path-format=absolute --git-common-dir 2>$null
    if ($common) {
        $repoRoot = Split-Path -Parent ($common.Trim())
        $Directory = Join-Path $repoRoot ""
        if (-not $Directory) { throw "could not resolve the repository root - pass -Directory" }
    } else {
        throw "could not resolve the repository root (no git) - pass -Directory"
    }
}
$enc = [Uri]::EscapeDataString($Directory)
$suffix = "?directory=$enc"

function Invoke-Api {
    param([string]$Method, [string]$Path, $Body)
    $headers = @{ Authorization = $auth }
    $json = if ($Body) { $Body | ConvertTo-Json -Depth 8 -Compress } else { $null }
    if ($json) {
        Invoke-RestMethod -Method $Method -Uri "$BaseUrl$Path" -Headers $headers `
            -ContentType "application/json" -Body $json -TimeoutSec 30
    } else {
        Invoke-RestMethod -Method $Method -Uri "$BaseUrl$Path" -Headers $headers -TimeoutSec 30
    }
}

# ONE schedule walks the whole V (owner directive 2026-11-14): a single
# steward session + a single experimental automation; each tick is ONE pass
# over all stages in canonical V order under the global spawn cap.
function Get-TickerSchedule {
    # the list GET takes a directory filter (T-293): ONE call returns every
    # ticker-v record of this repo - session-bound and directory-bound alike -
    # so the per-session enumeration this function used before is gone;
    # a response is either a bare array or the v2 {data:[...]} envelope.
    $sch = Invoke-Api -Method "GET" -Path "/api/experimental/automation$suffix"
    $perDir = @($sch); if ($sch.data) { $perDir = @($sch.data) }
    return @($perDir | Where-Object { $_.name -eq "ticker-v" })
}

# The three record-status forms (T-293, piece 1 + piece 3): each exits BEFORE
# the arm path, and none touches the parent-session lookup - -Status is the
# read-only no-op validation form.
if ($Status) {
    $listed = @(Get-TickerSchedule)
    if ($listed.Count -eq 0) {
        Write-Host "[ticker] status: no ticker-v record for $Directory - disarmed (nothing runs, nothing re-arms)"
    }
    foreach ($t in $listed) {
        $binding = if ($t.sessionID) { "session $($t.sessionID)" } else { "no session (directory-bound)" }
        Write-Host "[ticker] status: ticker-v $($t.id) status=$($t.status) $binding runs=$($t.runCount) lastOutcome=$($t.lastOutcome)"
    }
    exit 0
}
if ($Disable) {
    # the disarm touchpoint: pause every ticker-v record - the record's own
    # `paused` status IS the durable disable (Gate X probe 2026-12-15: pause
    # survives host cycling and the list reports it; the watchdog re-arms
    # against neither a paused nor an absent record)
    $listed = @(Get-TickerSchedule)
    if ($listed.Count -eq 0) {
        Write-Host "[ticker] disarm: no ticker-v record for $Directory - already disarmed"
        exit 0
    }
    foreach ($t in $listed) {
        if ($t.status -eq "active") {
            Invoke-Api -Method "POST" -Path "/api/experimental/automation/$($t.id)/pause" | Out-Null
            Write-Host "[ticker] disarm: paused $($t.id)"
        } else {
            Write-Host "[ticker] disarm: $($t.id) already $($t.status)"
        }
    }
    Write-Host "[ticker] disarm: ticker-v not running - disabled stays durable"
    exit 0
}
if ($RunNow) {
    # run-now (piece 3): fire ONE tick on demand via experimental.automation.run
    # (2.4.5 #68034) instead of waiting for the interval. Probed 2026-12-15:
    # an active record answers 200 and fires (runCount/lastOutcome update); a
    # paused record answers 400 "Resume the automation before running it" -
    # the disarmed state is refused here too, by the service itself.
    $listed = @(Get-TickerSchedule | Where-Object { $_.status -eq "active" })
    if ($listed.Count -eq 0) {
        Write-Host "[ticker] run-now: no ACTIVE ticker-v record for $Directory - arm first (a paused record is refused: resume = re-arm via ticker-setup.ps1)"
        exit 1
    }
    $target = $listed | Sort-Object { $_.time.updated } -Descending | Select-Object -First 1
    $fired = Invoke-Api -Method "POST" -Path "/api/experimental/automation/$($target.id)/run"
    $f = $fired; if ($f.data) { $f = $f.data }
    Write-Host "[ticker] run-now: fired $($target.id) (runCount $($f.runCount), lastOutcome $($f.lastOutcome))"
    exit 0
}

# Arm path (default): the U-110 parent-session lookup first - the tickers are
# CHILD sessions of a repo-rooted session so they inherit the harness config.
if (-not $ParentSessionId) {
    $dir0 = if ($Directory) { $Directory } else { (Get-Location).Path }
    $enc0 = [Uri]::EscapeDataString($dir0)
    $s = Invoke-RestMethod -Method GET -Uri "$BaseUrl/api/session?directory=$enc0" -Headers @{ Authorization = "Basic " + [Convert]::ToBase64String([Text.Encoding]::UTF8.GetBytes("opencode:$Token")) } -TimeoutSec 30
    $rootSession = $s.data | Where-Object { -not $_.parentID } | Sort-Object { $_.time.updated } -Descending | Select-Object -First 1
    if (-not $rootSession) { throw "no repo-rooted parent session found - open the harness chat first or pass -ParentSessionId" }
    $ParentSessionId = $rootSession.id
}

# Re-arm guard (C8 step 2, delta #1 fix): look up BEFORE creating. Found +
# live steward binding -> reuse it (S-3, DS-002); binding dead (the host
# cycling eats sessions, T-052) or not found -> fresh steward (S-4). A re-arm
# always refreshes interval + prompt (DS-006) and never duplicates
# (INV-1/INV-2). Q-001 RESTATED (T-304, 2026-12-18): the "no update" premise
# behind retire-and-recreate was STALE - the automation API HAS update since
# 2.6.0 (PATCH .../automation/{id}, experimental.automation.update,
# #69833/#69595). A live-binding re-arm now EDITS the record in place (id,
# runCount and state kept - probed live on 2.6.3, evidence
# .harness/trash/evidence/T-304-probe-transcript-1*.txt); retire-and-recreate
# stays ONLY where a REBIND is owed - no record yet, or the steward binding
# dead - because the update payload carries no sessionID and a sessionID PATCH
# is silently IGNORED (probed: the binding is immutable; only the prompt target
# moves, via action.to). Either way the end state is exactly one record.
$tickers = @(Get-TickerSchedule)
# The enumeration is eventually-consistent on the live service: a transient EMPTY read on a
# repo that has armed before made this script conclude "first arm" - it created a SECOND
# steward and deleted nothing (observed 2026-11-17: two ticker-v automations, INV-1 violated).
# Retry the lookup before concluding "no automations yet"; a genuine first arm just pays this
# bounded delay. The post-create INV-1 check below (retried until exactly one) is the backstop
# if this read stays empty while an automation actually exists.
for ($i = 0; $i -lt 10 -and $tickers.Count -eq 0; $i++) {
    Start-Sleep -Milliseconds 300
    $tickers = @(Get-TickerSchedule)
}
$repoSessions = Invoke-Api -Method "GET" -Path "/api/session$suffix"
$sessionList = @($repoSessions); if ($repoSessions.data) { $sessionList = @($repoSessions.data) }
$newest = $tickers | Sort-Object { $_.time.updated } -Descending | Select-Object -First 1
$binding = $null
if ($newest -and $newest.sessionID) {
    $binding = $sessionList | Where-Object { $_.id -eq $newest.sessionID } | Select-Object -First 1
}
if ($binding) {
    $sessionId = $binding.id
} else {
    if ($newest) {
        Write-Host "[ticker] stale ticker-v binding $($newest.sessionID) (session gone) - creating a fresh steward (S-4)"
    }
    $session = Invoke-Api -Method "POST" -Path "/api/session$suffix" -Body @{ title = "ticker-v"; parentID = $ParentSessionId }
    $sessionId = if ($session.data) { $session.data.id } else { $session.id }
    if (-not $sessionId) { throw "session creation returned no id" }
}
# The record that survives this arm: the newest record when its steward binding
# is alive (edited in place below via experimental.automation.update), else
# nothing survives and the create path runs (rebind owed - see the Q-001
# restatement above). Retire every non-survivor first so the end state is
# exactly one record whatever the path (INV-1).
$keep = $null
if ($binding -and $newest) { $keep = $newest }
foreach ($t in $tickers) {
    if (-not $keep -or $t.id -ne $keep.id) {
        Invoke-Api -Method "DELETE" -Path "/api/experimental/automation/$($t.id)" | Out-Null
    }
}
$stages = "requirements, system, architecture, design, implementation, test-implementation, test-design, test-architecture, test-system, test-requirements"
# DS-006 supersession clause (design §2 C3, verbatim; §2 C7 lands it in this
# script's tick-prompt template): static arm-time prompt text, never carried
# state - each firing is a complete, independent pass (E2). It exists because
# DS-002 reuses the steward session on a live re-arm: a refreshed prompt must
# not be second-guessed by an older prompt's parameters in the session history.
$prompt =
    "You are the V-pipeline ticker. Load the stage-pipeline skill and run ONE pass " +
    "through the whole V, stage by stage in this order: $stages. For EACH stage: " +
    "(1) readiness scan via task_readiness, take only this stage's tickets; " +
    "(2) BLOCKED tickets escalate to their basis (task_set_blocked on the basis, " +
    "NEEDS-HUMAN when stuck); (3) IN-REVIEW tickets of this stage get their engine " +
    "verdict: spawn ONE reviewer subagent per ticket (the reviewer agent, read-only) - " +
    "PASS: task_update done; FAIL: task_set_blocked with the reasons; UNCLEAR: one " +
    "retry round-trip to the fulfiller; (4) DONE tickets without downstream children " +
    "divide: create the linked downstream ticket(s) per the division map (task_create " +
    "with stage/basis - the basis chain to the requirement is the scope; " +
    "task_doctor reports missing divisions and missing right-leg joins) plus the " +
    "paired test ticket; (4b) STALE rows of this stage (readiness kind STALE, top " +
    "of the engine's report): status ready + unassigned -> RE-DISPATCH: targeted " +
    "claim (in-progress + assignee ticker-v:<id>) under the cap, spawn with the " +
    "stage's agent and the fulfillment brief PLUS a re-run note: the basis changed " +
    "after this ticket's last run - re-read the CURRENT basis artifacts and revise " +
    "what no longer holds; done rows -> REPORT-ONLY (terminal: never claimed, " +
    "never blocked, never spawned - one count line 'stale-done: <n> report-only " +
    "rows' in the pass digest); paused -> never claimed (the pump's resume path " +
    "only). STALE re-dispatches run BEFORE (5) and count against the same spawn " +
    "cap. (5) READY tickets: claim only ids whose step-1 readiness row read " +
    "kind READY (the verb HAS filtered readiness since T-226: TaskStore.claim() " +
    "evaluates StageReadiness inside the claim transaction and skips a " +
    "basis-linked candidate whose verdict reads WAIT_UPSTREAM or STALE, while a " +
    "basis-less flow-WAIT_UPSTREAM stays claimable (T-220's loop pin) - keep " +
    "your own pre-check anyway: skip any id the (4b) list named, never scoop " +
    "it blind), under the spawn cap of " +
    "$Cap concurrent subagents (check your running subagents first - never exceed " +
    "it) and spawn one background subagent per claimed ticket with the fulfillment " +
    "brief: ticket + basis artifacts + skills, finish this exact ticket, record the " +
    "artifact, set in-review - never done. A landed markdown doc must be lint-clean " +
    "under the repository's own verification gate - the gate its AGENTS.md/README " +
    "documents (docs/own-project.md step 4): run that gate before landing the touched " +
    "files; no push-time CI is assumed. Once for the whole pass BEFORE the close: " +
    "STAGELESS in-review tickets (no stage - the per-stage scan reports them " +
    "NOT_APPLICABLE and never sees them) get the same engine verdict step, skipping " +
    "tickets owned by your running subagents and tickets with review:human (the owner's " +
    "verdict): one read-only reviewer each under the cap - PASS: task_update done; " +
    "FAIL: task_set_blocked with the reasons (no basis edge: it surfaces to the PO); " +
    "UNCLEAR: the doubt stays as a comment on the in-review ticket. Verdicts only - " +
    "stageless tickets are never divided, claimed or kicked off. After the last stage, close the pass " +
    "with a digest. An empty V is a successful pass. " +
    "SUPERSESSION: this prompt is the current parameterization; it supersedes any earlier tick prompt still visible in this session's history."
$schedule = $null
if ($keep) {
    # EDIT IN PLACE (experimental.automation.update, 2.6.0 #69833/#69595):
    # patch the refreshed trigger + prompt (DS-006), keep id/runCount/state.
    # Probed semantics (2026-12-18): omitted members are kept, a paused record
    # STAYS paused through an edit and a done record is reactivated by its new
    # trigger - so the explicit arm resumes the -Disable pause here (only the
    # watchdog honors paused as the durable disable; INV-2 unchanged).
    try {
        $patch = @{
            trigger = @{ type = "every"; every = "$IntervalMinutes minutes" }
            action = @{ type = "prompt"; prompt = $prompt; to = @{ session = $sessionId } }
        }
        $schedule = Invoke-Api -Method "PATCH" -Path "/api/experimental/automation/$($keep.id)" -Body $patch
        $statusAfter = if ($schedule.data) { $schedule.data.status } else { $schedule.status }
        if ($statusAfter -ne "active") {
            $schedule = Invoke-Api -Method "POST" -Path "/api/experimental/automation/$($keep.id)/resume"
            Write-Host "[ticker] re-armed the $statusAfter record $($keep.id) (resume = the explicit arm; paused stays the watchdog's durable disable)"
        }
        Write-Host "[ticker] ticker-v re-armed in place: automation $($keep.id) edited (id/runCount/state kept)"
    } catch {
        # the edit failed (e.g. the record vanished mid-flight - the enumeration
        # is eventually consistent): retire-and-recreate is the fallback, so the
        # end state stays exactly one record (INV-1)
        Write-Host "[ticker] in-place edit of $($keep.id) failed ($($_.Exception.Message)) - retire-and-recreate fallback"
        Invoke-Api -Method "DELETE" -Path "/api/experimental/automation/$($keep.id)" | Out-Null
        $schedule = $null
    }
}
if (-not $schedule) {
    # 2.3.1 rename (#64160): CreatePayload is now {sessionID, name, trigger,
    # action:{type:"prompt", prompt}} - the old {when, prompt} shape is gone.
    $body = @{
        sessionID = $sessionId
        name = "ticker-v"
        trigger = @{ type = "every"; every = "$IntervalMinutes minutes" }
        action = @{ type = "prompt"; prompt = $prompt }
    }
    try {
        $schedule = Invoke-Api -Method "POST" -Path "/api/experimental/automation" -Body $body
    } catch {
        # duplicate-name race on create (C8 error contract): re-lookup and reuse;
        # fail only if the second lookup is also inconsistent
        $raced = Get-TickerSchedule | Select-Object -First 1
        if (-not $raced) { throw }
        $schedule = $raced
        Write-Host "[ticker] create raced an existing ticker-v automation - reused $($schedule.id)"
    }
}
$scheduleId = if ($schedule.data) { $schedule.data.id } else { $schedule.id }
if (-not $scheduleId) { throw "automation creation returned no id" }
# assert exactly one automation and one steward afterwards (C8 step 3, INV-1/INV-2);
# the enumeration lags the POST by a moment on the live service, so re-read until it
# settles on EXACTLY ONE ACTIVE record (retrying past 0 alone was not enough: a stale
# duplicate or a lagging delete also transiently misreports - false negatives here made
# a successful arm look like a failure AND let a real duplicate pass, U-075/T-174-era
# fixes; same semantics: the end state MUST be exactly one ACTIVE automation bound to
# this steward - armed means active)
$final = @()
for ($i = 0; $i -lt 20 -and ($final.Count -ne 1 -or $final[0].status -ne "active"); $i++) {
    $final = @(Get-TickerSchedule)
    if ($final.Count -ne 1 -or $final[0].status -ne "active") { Start-Sleep -Milliseconds 500 }
}
if ($final.Count -ne 1) { throw "arming invariant violated: $($final.Count) ticker-v automations exist after arming (INV-1: exactly one)" }
if ($final[0].sessionID -ne $sessionId) { throw "arming invariant violated: ticker-v automation bound to $($final[0].sessionID), not the steward $sessionId (INV-2)" }
if ($final[0].status -ne "active") { throw "arming invariant violated: ticker-v automation $($final[0].id) is $($final[0].status) after arming (armed means active)" }
$sessionsAfter = Invoke-Api -Method "GET" -Path "/api/session$suffix"
$sessionAfter = @($sessionsAfter); if ($sessionsAfter.data) { $sessionAfter = @($sessionsAfter.data) }
if (-not ($sessionAfter | Where-Object { $_.id -eq $sessionId })) { throw "arming invariant violated: steward session $sessionId not found on the service (INV-2)" }
Write-Host "[ticker] ticker-v armed: session $sessionId, automation $scheduleId, every $IntervalMinutes min, cap $Cap"
