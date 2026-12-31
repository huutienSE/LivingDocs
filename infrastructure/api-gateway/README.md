# API Gateway

Spring Cloud Gateway routes public method and path pairs to S01–S04. The Gateway verifies S01 access tokens on protected routes. Domain services must independently authorize tenant, workspace, repository and operation scope. A successful health check alone cannot establish downstream readiness.

## Configuration

Use `S01_SERVICE_URI` through `S04_SERVICE_URI` with the correct scheme and service DNS inside Compose. The default host development ports are 8081 through 8084. Do not append the public API prefix to downstream base URIs. Configure `JWT_ISSUER_URI`, `JWT_AUDIENCE` and `JWT_JWK_SET_URI` consistently with S01. Check JWKS reachability and TLS trust from the Gateway network.

Keep permitted browser origins consistent with S01 session settings. Route signed GitHub deliveries to `/integrations/github/webhooks`. Keep internal APIs and the management listener private.

## Verification

Run `./mvnw -B -ntp clean verify` from this directory. From the repository root run `python3 scripts/validate_gateway_openapi.py`. Compare [application.yaml](src/main/resources/application.yaml) with the [contract inventory](../../contracts/openapi/README.md). Check protected-route rejection, downstream errors and an authorized request separately.

See [local deployment](../../docs/deployment.md) for the packaged smoke test and single-node Kubernetes exercise. The [evidence index](../../docs/evidence.md) records their coverage limits.
