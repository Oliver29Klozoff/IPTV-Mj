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
    [int]$Retries = 4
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
The unified diff is on stdin. In it, the full-width sign U+FF20 stands for a normal at sign. You may read other files in the repository for context, but never
edit anything.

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

$out = $null
for ($i = 1; $i -le $Retries; $i++) {
    $out = ($diff | gemini @gargs 2>$null) -join "`n"
    if ($LASTEXITCODE -eq 0 -and $out -match 'VERDICT:') { break }
    Write-Host "Gemini attempt $i failed (busy or no verdict); retrying..."
    Start-Sleep -Seconds (30 * $i)
}
if (-not ($out -match 'VERDICT:')) { Write-Error "Gemini review did not finish."; exit 2 }

$report = "# Gemini review: $what`n`n_$(Get-Date -Format 'yyyy-MM-dd HH:mm')_`n`n$out`n"
$path = Join-Path $repo '.vscode/scripts/antigravity-review-latest.md'
Set-Content -Path $path -Value $report -Encoding utf8
Write-Host $report
if ($out -match 'VERDICT:\s*CLEAN') { exit 0 } else { exit 1 }
