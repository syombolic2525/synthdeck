# Kanaame GitHub operating contract

Applies to ChatGPT, Codex and other AI agents working with repositories registered in this hub.

1. Private by default.
   - New repositories MUST be private unless the user explicitly requests public visibility.
   - Never change repository visibility without explicit user approval.

2. Normal autonomous scope.
   - Reading repositories, creating feature branches, editing ordinary project files, committing, pushing a feature branch and opening a PR are allowed when they are part of an already-authorized implementation task.
   - Prefer branch names `ai/<short-task>`, `chatgpt/<short-task>` or `codex/<short-task>`.
   - Do not force-push main, delete repositories, rewrite published history, change secrets, billing, collaborators, or repository visibility without explicit approval.

3. Safety before push.
   - Run the installed Kanaame git guard before commit/push.
   - A guard failure is fail-closed. Do not bypass with --no-verify merely to make a push succeed.
   - Never commit credentials, auth tokens, .env files, private keys, paid/licensed raw data, model weights, databases or large generated artifacts.

4. Sources of truth.
   - Project Hub / Semantica describe current project state and decisions.
   - GitHub records code/design/history. GitHub does not automatically supersede a separately declared local/VPS canonical data source.
   - For stock research, raw market/provider/literature data remains outside GitHub; only code, tests, allowed configs and non-restricted research metadata may be versioned.

5. Completion evidence.
   - After push, verify remote branch/commit identity.
   - After creating a PR, record its URL/number.
   - Never report backup complete unless the bundle/mirror exists and its read-back verification succeeds.

6. Documentation, screenshots & release notes.
   - Before editing `README.md`, `PRIVACY.md`, `tools/cfg-studio/README.md`, `fastlane/metadata/android/*`, or drafting GitHub Release notes, read `docs/DOCS_AND_RELEASE_GUIDE.md`.
   - Keep copy concise, factual, and understated: write features for first-time readers (no release-note phrasing like "clarified/refreshed", no marketing hype, no micro-toggle instructions or internal calibration numbers in top-level README bullets).
   - Keep English and Japanese descriptions aligned in scope and tone, and verify version/SDK/permission/UI-label claims against `app/build.gradle`, `AndroidManifest.xml`, `strings.xml`/`studio.xml`, and `tools/cfg-studio/MainWindow.xaml`.
   - Crop Android status bars and navigation bars from all phone screenshots, verify no personal info or EXIF remains, match dimensions for side-by-side layout, and sync both `en-US` and `ja-JP`.
   - Treat `REBORN.md` as historical v4.0.0 archive only; point current build/signing docs to `BUILD-PUBLIC.md`.

7. Open PRs, WIP & prior-fix hygiene.
   - Before starting a bug fix, UI change, or new branch, run `gh pr list --state open`, `git branch -vv`, and `git status --short --branch` to catch open PRs, unmerged preview branches, or uncommitted WIP.
   - Also check prior project decisions/memory (e.g., Semantica `brain_recall`) when available so the same screen or bug is not fixed twice on diverging branches.
   - After installing a side-branch preview build on a device, record the PR number, branch name, unmerged status, and scope right away, and merge or close the PR promptly once accepted or superseded.
   - For Android Gradle builds (`Gradle 8.14.3`), use **JDK 17 or JDK 21** (not JDK 25, which fails compiling modified Groovy build scripts with `Unsupported class file major version 69`).
