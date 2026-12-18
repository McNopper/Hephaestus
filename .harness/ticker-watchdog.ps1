# ticker-watchdog.ps1 - check-once: reconcile the ticker-v automation with the desired state.
# Designed to run on a Windows scheduled task every ~5 minutes. Exits after one check.
#
# Desired state:  the ticker-v automation records themselves - status `active` = armed,
#                 `paused` (or absent) = disarmed. ONE source of truth since T-293
#                 (the retired .harness/ticker-state.json file is gone): pause is
#                 host-cycle-durable (probed 2026-12-15: a paused record survived a
#                 serve kill+respawn and the list reported `paused`).
# Enable action:  .opencode/skills/stage-pipeline/ticker-setup.ps1 (T-304: edits the
#                 existing record in place when its steward binding is alive - id,
#                 runCount and state kept; a fresh steward + fresh record only when
#                 the binding is dead or no record exists - which is exactly this
#                 script's re-arm edge below)
# Disable action: ticker-setup.ps1 -Disable - pause the ticker-v record(s). Nothing re-arms
#                 against a paused or an absent record (the durable disable).
#
# The watchdog makes ENABLE self-healing against the T-052 cycling: if the cycling kills
# the steward session under an ACTIVE record, the next check re-arms. A record that died
# entirely stays dead until a human arms again (no repo file re-creates it - that was the
# retired flag's power and its risk). Disable stays durable.
#
# S6 (T-223): nothing machine-specific is pinned anymore - every value is DERIVED (or
# overridable), so the same script works in any checkout on any machine:
#   -Repo     default: this script's git root (the ticker-setup.ps1:70-80 pattern);
#             outside git it falls back to the parent of its own directory (.harness/..)
#   -BaseUrl  default: the running opencode service's `url` from the registration file
#             service.json (~/.local/state/opencode/service.json, field "url"), falling
#             back to http://127.0.0.1:28894 (this machine's historical port)
#   -TaskName default: "<repo folder>TickerWatchdog" - THIS checkout resolves to
#             HephaestusTickerWatchdog: the name this script WOULD register under
#             (registration is a one-time MACHINE step run outside the script - this
#             script only prints the command; whether a task of that name exists is
#             machine state, check with `schtasks /query /tn <name>` - never asserted here)
#   -JavaHome default: this machine's JDK; only exported when the path exists (a new
#             machine keeps whatever JAVA_HOME it already has)
#   -DryRun   print the resolved values + the registration command (with the RESOLVED
#             absolute pwsh path, not bare pwsh.exe), exit - no state read, no API
#             call, no re-arm
param(
    [string]$Repo,
    [string]$BaseUrl,
    [string]$TaskName,
    [string]$JavaHome = 'C:\Program Files\Java\jdk-21.0.12.1',
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$serviceJson = Join-Path $env:USERPROFILE '.local\state\opencode\service.json'

if (-not $Repo) {
    # repo root from the script's own location - the ticker-setup.ps1:70-80 pattern
    # (git common-dir -> its parent), wrapped so a git-less machine degrades to the
    # .harness-parent fallback instead of dying (a watchdog must never throw)
    $scriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
    $common = $null
    try {
        $common = git -C $scriptDir rev-parse --path-format=absolute --git-common-dir 2>$null
    } catch { $common = $null }
    if ($common) {
        $Repo = Split-Path -Parent ($common.Trim())
    } else {
        $Repo = Split-Path -Parent $scriptDir
    }
}
$setupScript = Join-Path $Repo '.opencode\skills\stage-pipeline\ticker-setup.ps1'

if (-not $BaseUrl) {
    $regUrl = $null
    if (Test-Path $serviceJson) {
        try { $regUrl = (Get-Content $serviceJson -Raw | ConvertFrom-Json).url } catch { $regUrl = $null }
    }
    $BaseUrl = if ($regUrl) { [string]$regUrl } else { 'http://127.0.0.1:28894' }
}
if (-not $TaskName) {
    $TaskName = (Split-Path -Leaf $Repo).TrimEnd('\') + 'TickerWatchdog'
}

# RESOLVED absolute pwsh path for the printed register= line (T-223 review rework /
# T-228): bare pwsh.exe resolves only through the USER-PATH Appx alias, while a
# scheduled task runs with machine PATH only - there bare pwsh.exe is not found and
# the task run fails 0x80070002. Empty resolution falls back to bare 'pwsh' and SAYS SO.
$pwshExe = $null
try { $pwshExe = (Get-Command pwsh -ErrorAction Stop).Source } catch { $pwshExe = $null }
if ($pwshExe) {
    $pwshExeNote = ''
} else {
    $pwshExe = 'pwsh'
    $pwshExeNote = ' (FALLBACK: (Get-Command pwsh).Source was empty - bare pwsh, PATH resolution at run time)'
}

if ($DryRun) {
    # resolution proof (S6/T-223): what a scheduled run WOULD use - exits before
    # any API call or re-arm
    "repo=$Repo"
    "baseUrl=$BaseUrl"
    "taskName=$TaskName"
    "pwshExe=$pwshExe$pwshExeNote"
    $exeForTask = if ($pwshExe -match '\s') { '"' + $pwshExe + '"' } else { $pwshExe }
    $register = 'schtasks /create /tn {0} /sc minute /mo 5 /it /rl LIMITED /f /tr "{1} -NoProfile -ExecutionPolicy Bypass -File \"{2}\""' -f $TaskName, $exeForTask, "$Repo\.harness\ticker-watchdog.ps1"
    "register=$register"
    exit 0
}

# reconcile: the list GET takes a directory filter - ONE call returns every ticker-v
# record of this repo (T-293; the state file and the per-session walk are gone)
$pw = (Get-Content $serviceJson -Raw | ConvertFrom-Json).password
$token = [Convert]::ToBase64String([Text.Encoding]::ASCII.GetBytes("opencode:$pw"))
$h = @{ Authorization = "Basic $token" }

$dir = [uri]::EscapeDataString($Repo)
$records = $null
try {
    $r = Invoke-RestMethod -Uri "$BaseUrl/api/experimental/automation?directory=$dir" -Headers $h -TimeoutSec 30
    $records = @($r); if ($r.data) { $records = @($r.data) }
} catch {
    # the service is unreachable: nothing to reconcile this cycle
    exit 0
}
$mine = @($records | Where-Object { $_.name -eq 'ticker-v' })

if ($mine.Count -eq 0) {
    # no ticker-v record: never armed (a fresh checkout) or the cycling ate the record
    # entirely - either way nothing runs and NOTHING is re-created here: the arm is the
    # owner's explicit act (ticker-setup.ps1). The retired state file used to let this
    # script re-create an armed schedule from a repo flag; the record status is now the
    # one source of truth, so a vanished record stays vanished until a human arms.
    exit 0
}
if (@($mine | Where-Object { $_.status -eq 'active' }).Count -eq 0) {
    # every record is paused: the durable disable - nothing re-arms (Gate X 2026-12-15:
    # pause survives host cycling and the list reports it)
    exit 0
}

# an ACTIVE record exists: reconcile its steward binding - the cycling kills sessions
$active = @($mine | Where-Object { $_.status -eq 'active' }) | Select-Object -First 1
$bindingAlive = $false
if ($active.sessionID) {
    try {
        $s = Invoke-RestMethod -Uri "$BaseUrl/api/session?directory=$dir" -Headers $h -TimeoutSec 30
        $sessions = @($s); if ($s.data) { $sessions = @($s.data) }
        $bindingAlive = @($sessions | Where-Object { $_.id -eq $active.sessionID }).Count -gt 0
    } catch {
        # the session read failed mid-cycle: conservative - no re-arm this cycle
        exit 0
    }
}
# a record without a sessionID cannot fire its prompt - a dead binding either way
if ($bindingAlive) {
    # enabled and armed: nothing to do
    exit 0
}

# an ACTIVE ticker-v record whose steward binding is dead or missing: the cycling
# ate the session - re-arm (fresh steward + fresh record via ticker-setup.ps1)
$log = Join-Path $Repo '.harness\ticker-watchdog.log'
"[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] ACTIVE ticker-v record with a dead/missing steward binding ($($active.id)) - re-arming" | Out-File $log -Append -Encoding utf8
try {
    if ($JavaHome -and (Test-Path $JavaHome)) {
        # machine-local JDK pin, kept only when it actually exists on THIS machine
        $env:JAVA_HOME = $JavaHome
    }
    & $setupScript -IntervalMinutes 5 -Cap 4 2>&1 | Out-File $log -Append -Encoding utf8
    "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] re-arm done" | Out-File $log -Append -Encoding utf8
} catch {
    "[$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss')] re-arm FAILED: $($_.Exception.Message)" | Out-File $log -Append -Encoding utf8
}
