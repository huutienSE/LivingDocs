# Security policy

## Reporting

Use the repository’s private vulnerability reporting feature if it is enabled. Otherwise, contact a maintainer privately and ask for a secure reporting channel. Share the affected commit or version, the component, the impact, and the smallest safe reproduction you can provide. Use synthetic values. Keep credentials, private document content, tenant data, and live service details out of public issues and pull requests.

The maintainers will confirm the scope and coordinate remediation and disclosure through the reporting channel. The project is under Core Release acceptance. There is no published security support schedule.

## Local and CI handling

- Keep keys, tokens, passwords, and app secrets outside the repository. Mount caller secrets read-only and keep them separate from identity signing keys.
- Bind infrastructure and management endpoints to local or private interfaces. Use TLS and explicitly approved callback URLs for deployed GitHub and OAuth traffic.
- Use separate least-privilege Flyway and runtime database roles. Preserve tenant isolation and authorization checks on reads and writes.
- Share only sanitized evidence. Remove request and response bodies, tokens, credentials, and tenant identifiers before sharing logs or screenshots.
- Run security and recovery checks only against an authorized fixture or isolated environment.
