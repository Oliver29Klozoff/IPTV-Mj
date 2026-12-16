# Automatic read-only code review with the Gemini CLI (the models Antigravity uses).
# Claude runs this itself after committing, so no one has to start a review by hand.
#
#   pwsh -File .vscode/scripts/gemini-review.ps1              # last commit (HEAD)
#   pwsh -File .vscode/scripts/gemini-review.ps1 -Base main   # branch vs. main
#   pwsh -File .vscode/scripts/gemini-review.ps1 -Uncommitted # working-tree changes
#
# Read-only: the diff goes in on stdin and Gemini runs with --approval-mode plan, so it
# cannot edit files, run commands or switch branches. The report is printed and saved to
# .vscode/scripts/antigravity-review-latest.md (gitignored). The last line of the report is
# VERDICT: CLEAN or VERDICT: CHANGES NEEDED.
param(
    [string]$Base,
    [switch]$Uncommitted,
    [string]$Model,
    [int]$Retries = 4,
    # A try that takes longer than this is stopped (with everything it started) and tried again.
    [int]$AttemptMinutes = 8
)
$ErrorActionPreference = 'Stop'
$repo = (git rev-parse --show-toplevel).Trim()
Set-Location $repo

if ($Uncommitted) {
    $what = 'uncommitted working-tree changes'
    $diff = (git diff HEAD) -join "`n"
} elseif ($Base) {
    $mb = (git merge-base $Base HEAD).Trim()
    $what = "branch $((git rev-parse --abbrev-ref HEAD).Trim()) vs. $Base ($((git rev-parse --short HEAD).Trim()))"
    $diff = (git diff "$mb..HEAD") -join "`n"
} else {
    $what = "commit $((git rev-parse --short HEAD).Trim()): $((git log -1 --format=%s).Trim())"
    $diff = (git show --format='%H%n%s%n%n%b' HEAD) -join "`n"
}
if (-not $diff.Trim()) { Write-Host "Nothing to review."; exit 0 }
# The Gemini CLI treats @name as "attach this file", which mangles code such as return@launch or
# @Test. Send a full-width at sign instead; the prompt tells the reviewer what it stands for.
$diff = $diff.Replace([string][char]0x40, [string][char]0xFF20)

$prompt = @"
You are reviewing a change to MKTV, an Android IPTV app (Kotlin, Media3, Room). Review: $what.
The unified diff is on stdin. In it, the full-width sign U+FF20 stands for a normal at sign. Review
from the diff; open another file only when a finding depends on code the diff doesn't show (at most
about ten files), and never edit anything. Keep the report short.

Report only real problems: bugs, crashes, wrong behavior, data loss, broken saved data or
migrations, threading or lifecycle mistakes, missing cleanup, and security problems. Look hardest at
provider logins on the network, provider-scoped ids, and saved-data changes. Provider credentials or
URLs containing them must never reach logs, search results or analytics.

For each finding give: severity (high/medium/low), file:line, what goes wrong and when, and the fix.
Skip style and naming comments. If there are no real problems, say so.
End with exactly one line: VERDICT: CLEAN or VERDICT: CHANGES NEEDED
"@

$gargs = @('--skip-trust', '--approval-mode', 'plan', '-p', $prompt)
if ($Model) { $gargs = @('-m', $Model) + $gargs }

# Run the CLI's own script with node (not the .cmd shim), so a try that runs too long can be
# stopped together with everything it started.
$npmRoot = (npm root -g).Trim()
$cli = Join-Path $npmRoot '@google/gemini-cli/bundle/gemini.js'
if (-not (Test-Path $cli)) { Write-Error "Gemini CLI not found at $cli"; exit 2 }

function Invoke-GeminiOnce {
    $psi = [System.Diagnostics.ProcessStartInfo]::new('node')
    $psi.ArgumentList.Add($cli)
    foreach ($a in $gargs) { $psi.ArgumentList.Add($a) }
    $psi.WorkingDirectory = $repo
    $psi.RedirectStandardInput = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.UseShellExecute = $false
    $psi.StandardOutputEncoding = [System.Text.Encoding]::UTF8
    $p = [System.Diagnostics.Process]::Start($psi)
    $stdout = $p.StandardOutput.ReadToEndAsync()
    $null = $p.StandardError.ReadToEndAsync()
    $utf8 = [System.IO.StreamWriter]::new($p.StandardInput.BaseStream, [System.Text.UTF8Encoding]::new($false))
    $utf8.Write($diff)
    $utf8.Close()
    if (-not $p.WaitForExit($AttemptMinutes * 60 * 1000)) {
        try { $p.Kill($true) } catch {}
        Write-Host "Gemini took over $AttemptMinutes minutes; stopped."
        return $null
    }
    if ($p.ExitCode -ne 0) { return $null }
    return $stdout.Result
}

$out = $null
for ($i = 1; $i -le $Retries; $i++) {
    $out = Invoke-GeminiOnce
    if ($out -and $out -match 'VERDICT:') { break }
    Write-Host "Gemini attempt $i failed (busy, too slow or no verdict); retrying..."
    if ($i -lt $Retries) { Start-Sleep -Seconds (30 * $i) }
}
if (-not ($out -match 'VERDICT:')) { Write-Error "Gemini review did not finish."; exit 2 }

$report = "# Gemini review: $what`n`n_$(Get-Date -Format 'yyyy-MM-dd HH:mm')_`n`n$out`n"
$path = Join-Path $repo '.vscode/scripts/antigravity-review-latest.md'
Set-Content -Path $path -Value $report -Encoding utf8
Write-Host $report
if ($out -match 'VERDICT:\s*CLEAN') { exit 0 } else { exit 1 }
