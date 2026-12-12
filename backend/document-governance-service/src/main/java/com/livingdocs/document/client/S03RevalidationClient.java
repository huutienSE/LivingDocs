package com.livingdocs.document.client;

import com.livingdocs.document.model.CanonicalSourceTarget;
import com.livingdocs.document.model.DocumentVersion;
import com.livingdocs.document.model.SourceReviewValidation;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.VersionLink;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Component
public class S03RevalidationClient {
    static final String PATH = "/internal/v1/revalidation/impact";
    private final S01FreshAuthorizationClient authority;
    private final JsonMapper json;
    private final URI endpoint;

    public S03RevalidationClient(S01FreshAuthorizationClient authority, JsonMapper json,
            @Value("${livingdocs.revalidation.enabled:false}") boolean enabled,
            @Value("${livingdocs.s03.revalidation-uri:}") String uri,
            @Value("${livingdocs.s03.allow-insecure-http:false}") boolean localHttp) {
        this.authority = authority;
        this.json = json;
        endpoint = enabled && !uri.isBlank() ? URI.create(uri) : null;
        if (endpoint != null && (endpoint.getHost() == null || endpoint.getUserInfo() != null
                || endpoint.getQuery() != null || endpoint.getFragment() != null || !PATH.equals(endpoint.getRawPath())
                || !("https".equals(endpoint.getScheme()) || localHttp && "http".equals(endpoint.getScheme())))) {
            throw new IllegalArgumentException("Configure the exact HTTPS API-097 endpoint or explicitly enable local HTTP.");
        }
    }

    public record Impact(String outcome, String evidenceStatus, String evaluatedHeadSha, String reasonCode) {}

    @Transactional(propagation = Propagation.NEVER)
    public Impact evaluate(DocumentVersion version, String head, List<VersionLink> links, String correlation) {
        if (endpoint == null) throw SourceReviewValidation.unavailable();
        var target = CanonicalSourceTarget.from(version);
        try {
            String token = authority.issueRevalidationToken(version, correlation);
            var body = json.createObjectNode()
                    .put("tenantId", version.tenantId().toString()).put("workspaceId", version.workspaceId().toString())
                    .put("repositoryConnectionId", version.repositoryConnectionId().toString())
                    .put("documentId", version.documentId().toString()).put("documentVersionId", version.id().toString())
                    .put("targetKind", target.kind()).put("targetRef", target.ref())
                    .put("boundSha", version.sourceSha().toLowerCase(Locale.ROOT)).put("currentHeadSha", head)
                    .put("correlationId", correlation);
            body.set("sourceLinks", json.valueToTree(links));
            var response = InternalJsonHttp.post(endpoint, "Bearer " + token, null, json.writeValueAsString(body),
                    correlation, Duration.ofSeconds(15));
            if (response.statusCode() != 200 || !InternalJsonHttp.hasMediaType(response, "application/json")) {
                throw SourceReviewValidation.unavailable();
            }
            var root = json.readTree(response.body());
            var data = root.path("data");
            if (!"REVALIDATION_IMPACT_EVALUATED".equals(root.path("code").asString(""))
                    || !head.equals(data.path("evaluatedHeadSha").asString(""))
                    || !data.path("evidenceRefs").isArray() || !data.path("reasonCode").isString()
                    || data.path("reasonCode").asString().isBlank()
                    || !Set.of("NO_RELEVANT_IMPACT", "RELEVANT_IMPACT").contains(data.path("outcome").asString(""))
                    || !"VERIFIED".equals(data.path("evidenceStatus").asString(""))) {
                throw SourceReviewValidation.unavailable();
            }
            return new Impact(data.path("outcome").asString(), "VERIFIED", head, data.path("reasonCode").asString());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw SourceReviewValidation.unavailable();
        } catch (Exception unavailable) {
            throw SourceReviewValidation.unavailable();
        }
    }
}
