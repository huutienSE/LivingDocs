package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.exception.S03ApiException;
import com.livingdocs.analysis.exception.S03ErrorCode;
import com.livingdocs.analysis.security.S03CorrelationFilter;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Calls S01 {@code API-038} ({@code GET /api/v1/users/me/access-context}) to resolve
 * the actor's authoritative tenant and workspace/repository grants. Never accesses S01 DB tables.
 */
@Component
@ConditionalOnProperty(name = "livingdocs.c2.enabled", havingValue = "true")
@EnableConfigurationProperties(C2Properties.class)
public class S01UserAccessContextClient {

	private static final int MAX_RESPONSE_BYTES = 256 * 1024;
	private static final Duration MAX_SNAPSHOT_AGE = Duration.ofSeconds(30);
	private static final Set<String> DENIED_CODES = Set.of(
			"IDENTITY_INACTIVE", "TENANT_INACTIVE", "TENANT_MEMBERSHIP_REQUIRED", "AUTHZ_DENIED");
	private static final UUID NIL_UUID = new UUID(0, 0);

	private final URI accessContextUri;
	private final Duration timeout;
	private final JsonMapper json;
	private final Clock clock;
	private final HttpClient http;

	public record WorkspaceGrant(Set<String> roles, Set<String> permissions, Set<UUID> repositoryIds) {
	}

	public record AccessSnapshot(
			UUID tenantId,
			Set<String> tenantPermissions,
			long authzRevision,
			Instant evaluatedAt,
			Map<UUID, WorkspaceGrant> workspaceGrants) {
	}

	@Autowired
	public S01UserAccessContextClient(C2Properties properties, JsonMapper json) {
		this(properties, json, Clock.systemUTC());
	}

	public S01UserAccessContextClient(C2Properties properties, JsonMapper json, Clock clock) {
		Objects.requireNonNull(properties, "properties");
		URI base = properties.getIdentityBaseUrl();
		boolean loopback = base != null && base.getHost() != null
				&& Set.of("localhost", "127.0.0.1", "[::1]", "::1").contains(base.getHost());
		boolean allowedHttp = base != null && "http".equals(base.getScheme())
				&& (properties.isAllowInsecureHttp() || (properties.isAllowInsecureLoopback() && loopback));
		if (base == null || base.getHost() == null || base.getUserInfo() != null
				|| base.getQuery() != null || base.getFragment() != null
				|| (!"https".equals(base.getScheme()) && !allowedHttp)) {
			throw new IllegalArgumentException("S01 access-context endpoint requires HTTPS or explicit local/test HTTP transport");
		}
		if (properties.getTimeout() == null || properties.getTimeout().isNegative() || properties.getTimeout().isZero()) {
			throw new IllegalArgumentException("C2 timeout must be positive");
		}
		this.accessContextUri = base.resolve("/api/v1/users/me/access-context");
		this.timeout = properties.getTimeout();
		this.json = Objects.requireNonNull(json, "json");
		this.clock = Objects.requireNonNull(clock, "clock");
		this.http = HttpClient.newBuilder()
				.connectTimeout(timeout)
				.followRedirects(HttpClient.Redirect.NEVER)
				.build();
	}

	public AccessSnapshot read(UUID expectedIdentityId, String bearerToken, String correlationId) {
		if (expectedIdentityId == null || bearerToken == null || bearerToken.isBlank()) {
			throw new S03ApiException(S03ErrorCode.UNAUTHENTICATED, "A valid access token is required.");
		}
		String corr = (correlationId != null && !correlationId.isBlank()) ? correlationId : resolveCorrelationId();
		try {
			HttpRequest request = HttpRequest.newBuilder(accessContextUri)
					.timeout(timeout)
					.header("Authorization", "Bearer " + bearerToken)
					.header("Accept", "application/json, application/problem+json")
					.header(S03CorrelationFilter.HEADER, corr)
					.GET()
					.build();
			HttpResponse<byte[]> response = http.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray())
					.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
			int status = response.statusCode();
			if (status == 401) {
				throw new S03ApiException(S03ErrorCode.UNAUTHENTICATED, "Access token was rejected.");
			}
			byte[] body = response.body();
			if (body == null || body.length > MAX_RESPONSE_BYTES) {
				throw unavailable();
			}
			String contentType = response.headers().firstValue("Content-Type").orElse("")
					.split(";", 2)[0].trim();
			if (status == 403) {
				if (!"application/problem+json".equalsIgnoreCase(contentType)) {
					throw unavailable();
				}
				JsonNode problem = json.readTree(body);
				if (DENIED_CODES.contains(problem.path("code").asString(""))) {
					return new AccessSnapshot(null, Set.of(), 0L, clock.instant(), Map.of());
				}
				throw unavailable();
			}
			if (status != 200 || !"application/json".equalsIgnoreCase(contentType)) {
				throw unavailable();
			}
			JsonNode root = json.readTree(body);
			if (!"ACCESS_CONTEXT_LOADED".equals(root.path("code").asString("")) || !root.path("message").isString()) {
				throw unavailable();
			}
			JsonNode data = root.path("data");
			if (!expectedIdentityId.toString().equals(data.path("identityId").asString(""))
					|| !data.path("authzRevision").isIntegralNumber()
					|| !data.path("authzRevision").canConvertToLong()) {
				throw unavailable();
			}
			long authzRevision = data.path("authzRevision").asLong();
			if (authzRevision < 0) {
				throw unavailable();
			}
			Instant evaluatedAt = Instant.parse(data.path("evaluatedAt").asString(""));
			if (Duration.between(evaluatedAt, clock.instant()).abs().compareTo(MAX_SNAPSHOT_AGE) > 0) {
				throw unavailable();
			}
			JsonNode tenantNode = data.path("tenantId");
			UUID tenantId = tenantNode.isNull() ? null : parseUuid(tenantNode);
			readStringSet(data.path("tenantRoles"));
			Set<String> tenantPermissions = readStringSet(data.path("tenantPermissions"));
			JsonNode grantsNode = data.path("workspaceGrants");
			if (!grantsNode.isArray()) {
				throw unavailable();
			}
			Map<UUID, WorkspaceGrant> grants = new HashMap<>();
			for (JsonNode grant : grantsNode) {
				UUID workspaceId = parseUuid(grant.path("workspaceId"));
				Set<String> roles = readStringSet(grant.path("roles"));
				Set<String> permissions = readStringSet(grant.path("permissions"));
				JsonNode repoArray = grant.path("repositoryIds");
				if (!repoArray.isArray()) {
					throw unavailable();
				}
				Set<UUID> repoIds = new HashSet<>();
				for (JsonNode repo : repoArray) {
					repoIds.add(parseUuid(repo));
				}
				if (grants.putIfAbsent(workspaceId, new WorkspaceGrant(
						Set.copyOf(roles), Set.copyOf(permissions), Set.copyOf(repoIds))) != null) {
					throw unavailable();
				}
			}
			return new AccessSnapshot(tenantId, Set.copyOf(tenantPermissions), authzRevision, evaluatedAt, Map.copyOf(grants));
		} catch (S03ApiException ex) {
			throw ex;
		} catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw unavailable();
		} catch (Exception ex) {
			throw unavailable();
		}
	}

	private static UUID parseUuid(JsonNode node) {
		if (!node.isString()) {
			throw unavailable();
		}
		String raw = node.asString();
		UUID id = UUID.fromString(raw);
		if (!id.toString().equalsIgnoreCase(raw) || id.equals(NIL_UUID)) {
			throw unavailable();
		}
		return id;
	}

	private static Set<String> readStringSet(JsonNode node) {
		if (!node.isArray()) {
			throw unavailable();
		}
		Set<String> values = new HashSet<>();
		for (JsonNode item : node) {
			if (!item.isString()) {
				throw unavailable();
			}
			values.add(item.asString());
		}
		return values;
	}

	private static String resolveCorrelationId() {
		String corr = MDC.get("correlationId");
		return (corr != null && corr.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
				? corr
				: UUID.randomUUID().toString();
	}

	private static S03ApiException unavailable() {
		return new S03ApiException(
				S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE,
				"Authorization service is temporarily unavailable.");
	}
}
