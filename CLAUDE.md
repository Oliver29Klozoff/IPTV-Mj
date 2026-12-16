# Claude + Antigravity review workflow

Claude Code implements; Gemini (Antigravity's models) reviews automatically. (Codex was the reviewer until 2026-12-15; it is no
longer used, and `.vscode/scripts/codex-review.ps1` is kept only for reference.)

After implementing and committing a change in this repo:

1. Build and test as usual: `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`.
2. Run the automatic review yourself, without waiting to be asked:

       pwsh -File .vscode/scripts/gemini-review.ps1              # reviews last commit (HEAD)
       pwsh -File .vscode/scripts/gemini-review.ps1 -Base main   # reviews branch vs. main
       pwsh -File .vscode/scripts/gemini-review.ps1 -Uncommitted # reviews working-tree changes

   It runs the Gemini CLI (the models Antigravity uses) read-only (`--approval-mode plan`, diff on
   stdin) and saves the report to `.vscode/scripts/antigravity-review-latest.md`. The report ends
   with `VERDICT: CLEAN` or `VERDICT: CHANGES NEEDED` (exit code 0 or 1; 2 = Gemini busy or failed).
3. Fix anything real in new commits and re-run until it is clean, then release as usual. If Gemini
   is unavailable after the retries, say so in the report to the owner instead of skipping silently.

The owner can still ask Antigravity (the IDE) for a deeper review. Antigravity then runs a headless
`claude -p` review in this folder. That review is read-only: it reports findings and never edits
files, commits, pushes or releases. If such a session finds this folder busy (uncommitted changes
or a build running), it reviews the named commit only.

The owner can tell Claude to release without a review; that's their call.

## Work from Gemini

Gemini may implement features, following `GEMINI.md`: only on `gemini/<name>` branches in its
own worktree, never `main`, no version or release changes, no device installs. Its work is not
done until this gate passes:

1. Gemini builds, runs the unit tests, adds tests and commits.
2. Claude Code reviews the branch against `main`. Claude reads the whole diff, re-runs the tests
   and the release build, then fixes problems in new commits on that branch (Gemini's commits
   stay) and tests on emulators. Then Claude runs the automatic review on the branch, as above.
3. The owner approves, then Claude merges, versions and releases as usual.

Look hardest at provider logins on the network, provider-scoped ids, and saved-data changes.
