# ROOTs development guide

Read [CONTRIBUTING.md](CONTRIBUTING.md), [AI_POLICY.md](AI_POLICY.md), and [SECURITY.md](SECURITY.md) before changing the project. ROOTs is a verification-first directory. Its value is a trustworthy real-world next step, not volume of features.

- Scala 3 is the application runtime; use the Python reference to check existing behavior. Keep access decisions and the public projection explicit.
- Run `sh tools/check.sh` for native tests; use `--full` for integration and `--browser` for UI changes. Record skipped checks. Only use synthetic fixtures.
- Keep the directory, map and export aligned on approval, expiration, scope and withdrawal. Never infer ownership, issue real invitations, add personal data, or access an actual pilot database.
- Prefer a small reviewable change. Discuss major features or new services before implementing. Do not introduce new paid services or tracking scripts without an agreed need.
- Follow the source-release allowlist when adding runnable or test files; the source distribution must be independently usable. Do not publish private history, notes, records, correspondence or credentials.
- Stay on an isolated branch. Report the diff, verification and unresolved risks; do not claim that an automated test is human review.
