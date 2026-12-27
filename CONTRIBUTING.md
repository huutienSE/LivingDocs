# Contributing

1. Read the applicable issue, requirements and contracts before changing a capability.
2. Start from the current `develop` branch and follow the [team Gitflow](docs/gitflow.md). Use a Jira key in the branch, commit and pull-request title.
3. Keep changes scoped to one reviewable outcome. When changing a contract, update its caller and its tests. Keep Flyway as the schema authority and preserve prior migration checksums.
4. Run targeted tests and the relevant regression suite. For behavior that spans services, include the exact SHA, fixture scope, assertions, and results.
5. Open a pull request into `develop`. Include a summary, implementation details, evidence, and any acceptance steps that remain. Use draft status while evidence is pending.
6. Merge after required checks and reviewer approval. A merge confirms integration. Fresh-clone, Golden Flow and release acceptance have their own gates.

Use the [local setup guide](docs/local-setup.md) for a clean environment. Keep any real GitHub/OAuth fixture and database outside other developers’ environments. Consult [Security](SECURITY.md) for private issue reporting.
