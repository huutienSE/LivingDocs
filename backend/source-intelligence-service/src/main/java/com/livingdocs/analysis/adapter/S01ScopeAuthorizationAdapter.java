package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.client.C2HttpModels.AuthzEvaluateRequest;
import com.livingdocs.analysis.client.C2HttpModels.AuthzEvaluateResponse;
import com.livingdocs.analysis.client.C2HttpModels.AuthzTokenRequest;
import com.livingdocs.analysis.client.C2HttpModels.Envelope;
import com.livingdocs.analysis.client.C2HttpModels.Token;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.port.ScopeAuthorizationPort;
import com.livingdocs.analysis.repository.AnalysisWorkerStore;
import com.livingdocs.analysis.security.S03CorrelationFilter;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Live {@link ScopeAuthorizationPort} calling S01 {@code API-039} ({@code POST /internal/v1/authorization/evaluate})
 * with {@code workload:s03} service assertions bound to {@code actor_token_sha256} (Lệch #3).
 */
@Component
@ConditionalOnProperty(name = "livingdocs.c2.enabled", havingValue = "true")
public class S01ScopeAuthorizationAdapter implements ScopeAuthorizationPort {

	private static final String EVALUATE_PATH = "/internal/v1/authorization/evaluate";
	private static final String TOKEN_PATH = "/internal/v1/auth/service-tokens";
	private static final String REQUIRED_WORKER_CAPABILITY = "s03:analysis:execute";
	private static final Set<String> SUPPORTED_USER_ACTIONS = Set.of(
			"ANALYSIS_READ", "ANALYSIS_TRIGGER", "DRIFT_READ",
			"DRIFT_DISMISS", "DRIFT_SUGGESTION_DECIDE", "DRIFT_POLICY_CONFIGURE");

	private final C2SnapshotClient c2Client;
	private final URI tokenUri;
	private final URI evaluateUri;
	private final RestClient http;
	private final JsonMapper json;
	private final Clock clock;
	private final AnalysisWorkerStore workerStore;

	@Autowired
	public S01ScopeAuthorizationAdapter(C2SnapshotClient c2Client, JsonMapper json, AnalysisWorkerStore workerStore) {
		this(c2Client, json, Clock.systemUTC(), workerStore);
	}

	public S01ScopeAuthorizationAdapter(C2SnapshotClient c2Client, JsonMapper json, Clock clock) {
        this(c2Client, json, clock, null);
    }

    private S01ScopeAuthorizationAdapter(C2SnapshotClient c2Client, JsonMapper json, Clock clock,
                                         AnalysisWorkerStore workerStore) {
        this.workerStore = workerStore;
		this.c2Client = Objects.requireNonNull(c2Client, "c2Client");
		this.json = Objects.requireNonNull(json, "json");
		this.clock = Objects.requireNonNull(clock, "clock");
		C2Properties props = c2Client.properties();
		this.tokenUri = props.getIdentityBaseUrl().resolve(TOKEN_PATH);
		this.evaluateUri = props.getIdentityBaseUrl().resolve(EVALUATE_PATH);
		var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
				.connectTimeout(props.getTimeout())
				.followRedirects(HttpClient.Redirect.NEVER)
				.build());
		factory.setReadTimeout(props.getTimeout());
		this.http = RestClient.builder().requestFactory(factory).build();
	}

	@Override
	public AuthorizationDecision verifyUserScope(UserScopeRequest request) {
		Objects.requireNonNull(request, "request");
		if (request.repositoryConnectionId() == null
				|| !SUPPORTED_USER_ACTIONS.contains(request.action())
				|| request.bearerToken().isEmpty()
				|| request.bearerToken().get().isBlank()) {
			return unavailable("USER_SCOPE_INVALID_OR_UNCONFIGURED");
		}
		String userToken = request.bearerToken().get();
		String correlation = request.correlationId()
				.filter(c -> !c.isBlank())
				.orElseGet(S01ScopeAuthorizationAdapter::resolveCorrelationId);

		String secret;
		try {
			secret = c2Client.readWorkloadSecret();
		} catch (DependencyFailure failure) {
			return unavailable("WORKLOAD_SECRET_UNAVAILABLE");
		}

		String actorHash = sha256Hex(userToken);
		String basic = Base64.getEncoder().encodeToString(("s03:" + secret).getBytes(StandardCharsets.UTF_8));
		AuthzTokenRequest tokenReq = new AuthzTokenRequest(
				"livingdocs-s01-internal",
				"authorization:evaluate",
				"POST",
				EVALUATE_PATH,
				request.tenantId(),
				request.workspaceId(),
				request.repositoryConnectionId(),
				request.action(),
				actorHash);

		String serviceJwt;
		try {
			Envelope<Token> tokenResp = http.post()
					.uri(tokenUri)
					.contentType(MediaType.APPLICATION_JSON)
					.header("Authorization", "Basic " + basic)
					.header(S03CorrelationFilter.HEADER, correlation)
					.body(tokenReq)
					.retrieve()
					.body(new ParameterizedTypeReference<>() {});
			if (tokenResp == null || !"SERVICE_TOKEN_ISSUED".equals(tokenResp.getCode()) || tokenResp.getData() == null) {
				return unavailable("SERVICE_TOKEN_INVALID");
			}
			Token tok = tokenResp.getData();
			if (tok.getAccessToken() == null || tok.getAccessToken().isBlank()
					|| !"Bearer".equals(tok.getTokenType())
					|| tok.getExpiresIn() == null || tok.getExpiresIn() <= 0 || tok.getExpiresIn() > 60) {
				return unavailable("SERVICE_TOKEN_INVALID");
			}
			serviceJwt = tok.getAccessToken();
		} catch (RestClientResponseException ex) {
			int code = ex.getStatusCode().value();
			if (code == 401 || code == 403) {
				return new AuthorizationDecision(DecisionStatus.DENIED, Optional.of("WORKLOAD_SCOPE_DENIED"), Optional.empty());
			}
			return unavailable("AUTHORIZATION_SERVICE_UNAVAILABLE");
		} catch (RestClientException ex) {
			return unavailable("AUTHORIZATION_SERVICE_UNAVAILABLE");
		}

		AuthzEvaluateRequest evalReq = new AuthzEvaluateRequest(
				request.action(),
				request.tenantId(),
				request.workspaceId(),
				request.repositoryConnectionId());
		Instant started = clock.instant();
		try {
			Envelope<AuthzEvaluateResponse> evalResp = http.post()
					.uri(evaluateUri)
					.contentType(MediaType.APPLICATION_JSON)
					.header("Authorization", "Bearer " + userToken)
					.header("X-LD-Service-Assertion", "Bearer " + serviceJwt)
					.header("Cache-Control", "no-store")
					.header(S03CorrelationFilter.HEADER, correlation)
					.body(evalReq)
					.retrieve()
					.body(new ParameterizedTypeReference<>() {});
			if (evalResp == null || !"AUTHORIZATION_EVALUATED".equals(evalResp.getCode()) || evalResp.getData() == null) {
				return unavailable("AUTHORIZATION_RESPONSE_INVALID");
			}
			AuthzEvaluateResponse data = evalResp.getData();
			if (!request.action().equals(data.getAction())
					|| !request.tenantId().equals(data.getTenantId())
					|| !request.workspaceId().equals(data.getWorkspaceId())
					|| !request.repositoryConnectionId().equals(data.getRepositoryConnectionId())
					|| data.getDecisionId() == null
					|| data.getEvaluatedAt() == null
					|| data.getEvaluatedAt().isBefore(started.minusSeconds(5))
					|| data.getEvaluatedAt().isAfter(clock.instant().plusSeconds(5))) {
				return unavailable("AUTHORIZATION_RESPONSE_INVALID");
			}
			Optional<Long> authzRevision = data.getAuthzRevision() != null && data.getAuthzRevision() >= 0
					? Optional.of(data.getAuthzRevision())
					: Optional.empty();
			if ("DENY".equals(data.getDecision())) {
				return new AuthorizationDecision(
						DecisionStatus.DENIED,
						Optional.ofNullable(data.getReasonCode()).filter(s -> !s.isBlank()).or(() -> Optional.of("NOT_AUTHORIZED")),
						authzRevision);
			}
			if ("ALLOW".equals(data.getDecision()) && data.getReasonCode() == null && authzRevision.isPresent()) {
				return new AuthorizationDecision(DecisionStatus.AUTHORIZED, Optional.empty(), authzRevision);
			}
			return unavailable("AUTHORIZATION_RESPONSE_INVALID");
		} catch (RestClientResponseException ex) {
			if (ex.getStatusCode().value() == 401) {
				String problemCode = extractProblemCode(ex.getResponseBodyAsString());
				if ("UNAUTHENTICATED".equals(problemCode)) {
					return new AuthorizationDecision(DecisionStatus.DENIED, Optional.of("UNAUTHENTICATED"), Optional.empty());
				}
			}
			return unavailable("AUTHORIZATION_SERVICE_UNAVAILABLE");
		} catch (RestClientException ex) {
			return unavailable("AUTHORIZATION_SERVICE_UNAVAILABLE");
		}
	}

	@Override
	public AuthorizationDecision verifyWorkerScope(WorkerScopeRequest request) {
		Objects.requireNonNull(request, "request");
        if (!"workload:s03".equals(request.servicePrincipal())
                || !request.requiredCapabilities().equals(Set.of(REQUIRED_WORKER_CAPABILITY))
                || request.jobId() == null || request.externalJobKey().isBlank() || request.attemptId().isBlank()) {
            return new AuthorizationDecision(DecisionStatus.DENIED, Optional.of("WORKER_SCOPE_INVALID"), Optional.empty());
        }
        if (workerStore == null) return unavailable("WORKER_LEASE_STORE_UNAVAILABLE");
        if (!workerStore.active(request)) {
            return new AuthorizationDecision(DecisionStatus.DENIED, Optional.of("WORKER_LEASE_INVALID"), Optional.empty());
        }
        return new AuthorizationDecision(DecisionStatus.AUTHORIZED, Optional.empty(), Optional.empty());
	}

	private String extractProblemCode(String body) {
		if (body == null || body.isBlank() || body.length() > 16384) {
			return null;
		}
		try {
			JsonNode node = json.readTree(body).path("code");
			return node.isString() && !node.asString().isBlank() ? node.asString() : null;
		} catch (RuntimeException ignored) {
			return null;
		}
	}

	private static String sha256Hex(String token) {
		try {
			byte[] digest = MessageDigest.getInstance("SHA-256")
					.digest(token.getBytes(StandardCharsets.US_ASCII));
			return HexFormat.of().formatHex(digest);
		} catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException("SHA-256 unavailable", ex);
		}
	}

	private static String resolveCorrelationId() {
		String corr = MDC.get("correlationId");
		return (corr != null && corr.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))
				? corr
				: UUID.randomUUID().toString();
	}

	private static AuthorizationDecision unavailable(String reason) {
		return new AuthorizationDecision(DecisionStatus.UNAVAILABLE, Optional.of(reason), Optional.empty());
	}
}
