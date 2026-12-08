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
