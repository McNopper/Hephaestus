# releng/lint.ps1 - the single local+CI entry for the prose/code lint surfaces
# (U-086, code-quality-matrix rows PowerShell + Markdown). One path, never a
# parallel script: CI calls this file; locally you call the same file.
#
#   .\releng\lint.ps1
#
# Exit 0 = both surfaces clean; anything else = findings (printed) or a tool
# failure.
param()
$ErrorActionPreference = "Stop"
$repo = Split-Path -Parent $PSScriptRoot
Push-Location $repo
try {
    # ---- PowerShell: PSScriptAnalyzer with the repo settings ----
    $settings = Join-Path $repo "PSScriptAnalyzerSettings.psd1"
    if (-not (Get-Module -ListAvailable PSScriptAnalyzer)) {
        # non-interactive install (CI runners ship it; bare machines get it once).
        # pwsh 7.5+ ships PSResourceGet - the supported path there (the legacy
        # Install-PackageProvider NuGet feed is retired and fails on it). Older
        # stacks keep the classic PowerShellGet bootstrap.
        [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
        $ConfirmPreference = 'None'
        if (Get-Module -ListAvailable Microsoft.PowerShell.PSResourceGet) {
            # PSResourceGet does not create its repository store dir on first use;
            # Install-PSResource -Trust skips the untrusted-repo prompt (no Set-PSResourceRepository
            # needed - it fails on a virgin store where PSResourceRepository.xml does not exist yet)
            $storeDir = Join-Path $env:LOCALAPPDATA "PSResourceGet"
            if (-not (Test-Path $storeDir)) { New-Item -ItemType Directory -Path $storeDir -Force | Out-Null }
            Install-PSResource PSScriptAnalyzer -Scope CurrentUser -Trust -WarningAction SilentlyContinue
        } else {
            Install-PackageProvider -Name NuGet -MinimumVersion 2.8.5.201 -Force -Confirm:$false -Scope CurrentUser | Out-Null
            Set-PSRepository -Name PSGallery -InstallationPolicy Trusted
            Install-Module PSScriptAnalyzer -Scope CurrentUser -Force -Confirm:$false -AllowClobber
        }
    }
    # T-260 -> T-277: the script file set comes from GIT, never from a
    # directory walk. T-260 first: Invoke-ScriptAnalyzer cannot exclude paths
    # at all (-Path is one non-pipeline string, no -Exclude parameter, no
    # ExcludePath in the settings), so -Recurse from the repo root died
    # mid-run on the reactor's churn zones - exit 1 with NO findings, a
    # false-red gate; the bounded Get-ChildItem walk replaced it, but a walk
    # lints whatever the working tree carries: gitignored scratch
    # (.harness/trash evidence scripts) and any lane's untracked .ps1, so one
    # lane's scratch failed everyone's pre-push gate (T-277: exit 1 on
    # T-271's two evidence scripts, six git-unknown files scanned next to
    # the 20 tracked ones). `git ls-files` scopes the scan to what git knows:
    # exactly the set verify.yml lints on its clean clone, so local pre-push
    # and CI agree by construction; untracked/ignored scratch never reaches
    # the analyzer, in ANY directory (a trash-only exclusion would fix the
    # instance and leave the class). Tracked files keep the same settings and
    # the same path exclusions as before - only the set is scoped.
    $scriptRels = @(git ls-files -- '*.ps1' '*.psm1' '*.psd1')
    if ($LASTEXITCODE -ne 0 -or $scriptRels.Count -eq 0) {
        # fail closed: without the enumeration there is no lint - an empty or
        # failed `git ls-files` must not turn the gate into a silent pass.
        Write-Error "git ls-files failed (exit $LASTEXITCODE, $($scriptRels.Count) paths): cannot enumerate the tracked script set"
        exit 1
    }
    $excludeRe = '(^|\\)(target|node_modules|__pycache__|\.venv|\.git)\\'
    # Exclusions still apply to tracked paths (a force-added build-output
    # script stays out, as before); Test-Path covers a script deleted from
    # the worktree but still in the index - the T-260 deletion race class.
    # (the foreach must be wrapped in @(...) before the pipe: a foreach
    # STATEMENT cannot be a pipeline element - caught by the T-277 teeth run.)
    $scriptFiles = @(foreach ($relPath in $scriptRels) {
            $rel = $relPath -replace '/', '\'
            if (($rel -notmatch $excludeRe) -and
                ($rel -notmatch '^cpp\\build[^\\]*\\') -and
                ($rel -notmatch '^mcp\\graphics\\data\\')) {
                $full = Join-Path $repo $rel
                if (Test-Path -LiteralPath $full) { Get-Item -LiteralPath $full }
            }
        }) | Sort-Object FullName
    $findings = @(foreach ($file in $scriptFiles) { Invoke-ScriptAnalyzer -Path $file.FullName -Settings $settings })
    if ($findings.Count -gt 0) {
        $findings | Format-Table Severity, RuleName, ScriptName, Line -AutoSize | Out-String | Write-Output
        Write-Error "PSScriptAnalyzer: $($findings.Count) finding(s)"
        exit 1
    }
    Write-Host "powershell: clean"

    # ---- Markdown: markdownlint-cli2 with .markdownlint-cli2.yaml ----
    npx -y markdownlint-cli2
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    Write-Host "markdown: clean"

    exit 0
} finally {
    Pop-Location
}
