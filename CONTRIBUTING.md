# Contributing

1. Read the applicable issue, requirements and contracts before changing a capability.
2. Start from the current `develop` branch and work on a topic branch. Use the assigned key in the branch (e.g. `fix/LIV-123-short-description`), commit (`fix(LIV-123): description`) and English PR title. Only omit the key for Owner-approved work without a ticket. Never invent one.
3. Keep changes scoped to one reviewable outcome. When changing a contract, update its caller and its tests. Keep Flyway as the schema authority and preserve prior migration checksums.
4. Run targeted tests and the relevant regression suite. For behavior that spans services, include the exact SHA, fixture scope, assertions, and results.
5. Open a pull request into `develop`. Use the team PR template and include a summary, implementation details, evidence, and any acceptance steps that remain. Use draft status while evidence is pending.
6. Merge after required checks and reviewer approval. A merge confirms integration. Fresh-clone, Golden Flow and release acceptance have their own gates.

Use the [local setup guide](docs/local-setup.md) for a clean environment. Keep any real GitHub/OAuth fixture and database outside other developers’ environments. Consult [Security](SECURITY.md) for private issue reporting.

## Review and integration

Keep controllers thin and apply authorization in the owning service. Scope database access to the tenant and verify failure cases. Preserve event idempotency and durable admission. Check the [contracts](contracts/openapi/README.md) and [tests](docs/testing.md) together.

For agent-assisted changes, inspect read-only first. Present the exact paths, expected diff, risks and validation before editing. Obtain approval for the scope and return the diff and results for review. Git publication, runtime changes and data operations need separate authorization.

Keep credentials and identifying evidence out of commits and PRs. Do not push directly to protected branches. Only designated maintainers may merge reviewed work or promote a frozen release to `main`. Keep release fixes synchronized with `develop`.
