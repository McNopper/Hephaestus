# init-local-task-roots.ps1 - generate the LOCAL task-store root registry on a
# fresh machine (never committed; T-271 - the durable artifact-ref contract).
#
# Why this file exists: a file/path artifact ref that points OUTSIDE the store's
# own repository is stored as ../<name>/<path>, where <name> is a key of this
# registry (name -> machine path). The registry is MACHINE state - like the
# provider/model settings init-local-settings.ps1 bootstraps - so it lives in the
# user config, never in the repository and never inside the task store:
#
#   ~\.config\opencode\task-roots.json      { "MarkdownViewer": "C:\\...\\MarkdownViewer" }
#
# Overrides (for tests and one-off runs): -Dopencode.taskRoots=<file> / the
# OPENCODE_TASK_ROOTS environment variable.
#
# What it registers: every SIBLING checkout of this repository that is itself a
# git working copy (the workspace convention the store already resolves by layout
# when no registry exists yet), plus anything passed via -Extra (name=path).
# It never overwrites an existing registry unless -Force is given - the owner may
# have pointed a root at a moved checkout, and that line is the heal.
param(
    [hashtable]$Extra = @{},
    [switch]$Force
)
$ErrorActionPreference = "Stop"

$dir = Join-Path $env:USERPROFILE ".config\opencode"
$file = Join-Path $dir "task-roots.json"

if ((Test-Path $file) -and -not $Force) {
    Write-Host "[init-roots] $file already exists - left untouched."
    Write-Host "[init-roots] edit it by hand (or re-run with -Force) to repoint a moved checkout."
    exit 0
}

# This script sits in <repo>/releng, so the store's repository is one level up.
$repo = Split-Path -Parent $PSScriptRoot
$entries = [ordered]@{}
foreach ($candidate in (Get-ChildItem -Path (Split-Path -Parent $repo) -Directory -ErrorAction SilentlyContinue)) {
    if ($candidate.FullName -eq $repo) { continue }           # the repo itself is implicit (repo-relative refs)
    if (-not (Test-Path (Join-Path $candidate.FullName ".git"))) { continue }  # tracked roots only
    $entries[$candidate.Name] = $candidate.FullName
}
foreach ($name in $Extra.Keys) { $entries[$name] = [string]$Extra[$name] }

if ($entries.Count -eq 0) {
    Write-Host "[init-roots] no sibling git checkouts found - creating an empty registry skeleton."
}
New-Item -ItemType Directory -Force -Path $dir | Out-Null
$json = (ConvertTo-Json -InputObject $entries -Depth 3) + "`n"
[IO.File]::WriteAllText($file, $json, (New-Object System.Text.UTF8Encoding($false)))

Write-Host "[init-roots] created $file with $($entries.Count) root(s):"
foreach ($key in $entries.Keys) {
    Write-Host "           $key -> $($entries[$key])"
}
Write-Host "[init-roots] LOCAL file, never committed - refs to these roots store as ../<name>/..."
