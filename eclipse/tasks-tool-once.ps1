# tasks-tool-once.ps1 - run ONE task_* tool through THIS checkout's freshly built
# engine, print the payload, exit (T-271).
#
# Why it exists: a deployed or already-running server keeps the jars it started
# with (B-005 staging, and the dropins-first resolution in tasks-tools.ps1), so a
# verb that only exists in this checkout - task_migrate_refs at first - cannot be
# called through the live MCP server until deploy + restart. This script speaks
# exactly one stdio MCP round trip against the store and exits; unlike
# tasks-tools.ps1 it prefers this checkout's target/ jars, so the code under
# version control is what runs (dropins remain the fallback).
#
# Usage:
#   .\tasks-tool-once.ps1 -Tool task_migrate_refs -Arguments '{"project":"hephaestus","dry_run":true}'
#   .\tasks-tool-once.ps1 -Tool task_doctor -Arguments '{"project":"hephaestus"}'
#
# Options:
#   -Tool        the task_* tool name (required)
#   -Arguments   JSON arguments object (default: {"project":"hephaestus"})
#   -Root        store root (default: <this repo>/.harness/tasks)
#   -PreferDeployed  resolve jars the way tasks-tools.ps1 does (dropins first)
param(
    [Parameter(Mandatory = $true)][string]$Tool,
    [string]$Arguments = '{"project":"hephaestus"}',
    [string]$Root = "",
    [switch]$PreferDeployed
)
$ErrorActionPreference = "Stop"

$here = Split-Path -Parent $MyInvocation.MyCommand.Path       # <repo>/eclipse
if (-not $Root) { $Root = Join-Path (Split-Path -Parent $here) ".harness\tasks" }

# java (same rule as tasks-tools.ps1: PATH first, then JAVA_HOME)
$javaCmd = Get-Command java -ErrorAction SilentlyContinue
$java = if ($javaCmd) { $javaCmd.Source } else { $null }
if (-not $java -and $env:JAVA_HOME) {
    $candidate = Join-Path $env:JAVA_HOME $(if ($IsWindows) { "bin/java.exe" } else { "bin/java" })
    if (Test-Path -LiteralPath $candidate) { $java = $candidate }
}
if (-not $java) { throw "java not found on PATH and JAVA_HOME does not point at a JDK." }

# engine jars: this checkout's build output first (the code under review), unless
# the caller wants the deployed resolution; staged copies stay the last resort.
function Find-CheckoutJar([string]$bundle) {
    $jar = Get-ChildItem (Join-Path $here "bundles/$bundle/target/$bundle-*.jar") -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources' } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($jar) { return $jar }
    return $null
}
function Find-DeployedJar([string]$bundle) {
    $eclipseHome = if ($env:ECLIPSE_HOME) { $env:ECLIPSE_HOME } else { 'C:\eclipse-cpp' }
    $jar = Get-ChildItem (Join-Path $eclipseHome "dropins/opencode-ide/plugins/$bundle-*.jar") -ErrorAction SilentlyContinue |
        Where-Object { $_.Name -notmatch 'sources' } |
        Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($jar) { return $jar }
    return $null
}
function Resolve-EngineJar([string]$bundle) {
    if (-not $PreferDeployed) {
        $jar = Find-CheckoutJar $bundle
        if ($jar) { return $jar.FullName }
    }
    $jar = Find-DeployedJar $bundle
    if ($jar) { return $jar.FullName }
    $jar = Find-CheckoutJar $bundle
    if ($jar) { return $jar.FullName }
    throw "no jar found for $bundle - build it first: cd eclipse; .\build.ps1 -pl bundles/$bundle clean package"
}
$tasksJar = Resolve-EngineJar "com.opencode.ide.tasks"
$toolsJar = Resolve-EngineJar "com.opencode.ide.tools"

# gson (identical resolution to tasks-tools.ps1: local Tycho p2 cache, then ECLIPSE_HOME)
$gsonCandidates = @()
$gsonCandidates += Get-ChildItem (Join-Path $HOME ".m2/repository/p2/osgi/bundle/com.google.gson/*/com.google.gson-*.jar") -ErrorAction SilentlyContinue
foreach ($install in @($env:ECLIPSE_HOME)) {
    if ($install -and (Test-Path $install)) {
        $gsonCandidates += Get-ChildItem (Join-Path $install "plugins/com.google.gson_*.jar") -ErrorAction SilentlyContinue
    }
}
$gsonJar = $gsonCandidates | Sort-Object LastWriteTime -Descending | Select-Object -First 1
if (-not $gsonJar) { throw "gson jar not found (Tycho p2 cache or ECLIPSE_HOME/plugins)." }

Write-Host "[once] tool=$Tool root=$Root preferDeployed=$PreferDeployed"
Write-Host "[once] tasks=$tasksJar"
Write-Host "[once] tools=$toolsJar"

$cp = (@($tasksJar, $toolsJar, $gsonJar.FullName) -join [IO.Path]::PathSeparator)
$request = '{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"' +
    $Tool + '","arguments":' + $Arguments + '}}'

# One request line in, then stdin EOF: the engine answers and exits on the clean-EOF
# path (StdioServer), so nothing here waits on a blocked read - the reply is the one
# stdout line carrying our request id; the engine's stderr stays on this console.
$lines = @($request | & $java -cp $cp com.opencode.ide.tasks.TasksStdioMain --root $Root)
$javaExit = $LASTEXITCODE

$response = $lines | Where-Object { $_ -match '"id"\s*:\s*1' } | Select-Object -First 1
if (-not $response) {
    Write-Error "no reply from the engine (java exit=$javaExit); stdout was: $($lines -join ' | ')"
    exit 1
}
$parsed = $response | ConvertFrom-Json
if ($parsed.error) {
    Write-Error ("JSON-RPC error: " + ($parsed.error | ConvertTo-Json -Compress -Depth 6))
    exit 1
}
$result = $parsed.result
Write-Host $result.content[0].text
if ($result.isError) { exit 1 }
if ($javaExit -ne 0) { exit $javaExit }
exit 0
