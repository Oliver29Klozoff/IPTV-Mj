# Claude + Antigravity review workflow

Claude Code implements; Antigravity reviews. (Codex was the reviewer until 2026-12-15; it is no
longer used, and `.vscode/scripts/codex-review.ps1` is kept only for reference.)

After implementing and committing a change in this repo:

1. Build and test as usual: `:app:testDebugUnitTest :app:assembleDebug :app:assembleRelease`.
2. Report the commit or branch to the owner as ready for an Antigravity review, with its name
   (for example `feature/<name>` or the commit hash).
3. The owner asks Antigravity to review it. Antigravity gathers the diff, runs a headless
   `claude -p` review in this folder, checks the findings against the code, and returns one
   Unified Review Report (saved to `.vscode/scripts/antigravity-review-latest.md` when it can write
   files).
4. Claude fixes anything real in new commits, then asks for another review until it's clean.

A `claude -p` review started by Antigravity is read-only: it reports findings and never edits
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
   stay) and tests on emulators. Then the branch goes to Antigravity for review, as above.
3. The owner approves, then Claude merges, versions and releases as usual.

Look hardest at provider logins on the network, provider-scoped ids, and saved-data changes.
