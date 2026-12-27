package com.livingdocs.analysis.client;

import com.livingdocs.analysis.client.C2HttpModels.*;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.model.C2Models.*;
import com.livingdocs.analysis.model.RepositoryEventAuthority;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.ResolvableType;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Fresh workload token for every authority request; no user JWT or cached authorization fallback. */
@Component @ConditionalOnProperty(name="livingdocs.c2.enabled",havingValue="true")
@EnableConfigurationProperties(C2Properties.class)
public class C2SnapshotClient {
    private static final JsonMapper PROBLEM_JSON = new JsonMapper();
    private final C2Properties properties;
    private final RestClient http;
    private final C2RequestMapper mapper;

    public C2SnapshotClient(C2Properties properties, C2RequestMapper mapper) {
        this.properties=properties;
        this.mapper=mapper;
        for(URI uri:Arrays.asList(properties.getIdentityBaseUrl(),properties.getRepositoryBaseUrl(),properties.getDocumentBaseUrl())) {
            boolean loopback=uri!=null && uri.getHost()!=null
                    && List.of("localhost","127.0.0.1","[::1]","::1").contains(uri.getHost());
            boolean allowedHttp="http".equals(uri!=null?uri.getScheme():null)
                    && (properties.isAllowInsecureHttp() || (properties.isAllowInsecureLoopback() && loopback));
            if(uri==null || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                    || !("https".equals(uri.getScheme()) || allowedHttp))
                throw new IllegalArgumentException("C2 authority endpoints require HTTPS or explicit local/test HTTP transport");
        }
        if(properties.getSecretPath()==null || properties.getTimeout()==null || properties.getTimeout().isNegative()
                || properties.getTimeout().isZero() || properties.getMaxPages()<1) throw new IllegalArgumentException("C2 authority configuration required");
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(properties.getTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(properties.getTimeout());
        http=RestClient.builder().requestFactory(factory).build();
    }

    public int maxPages() { return properties.getMaxPages(); }

    public C2Properties properties() { return properties; }

    public String readWorkloadSecret() {
        try {
            if (Files.size(properties.getSecretPath()) > 4096) {
                throw new DependencyFailure(Outcome.UNAVAILABLE);
            }
            String secret = Files.readString(properties.getSecretPath(), StandardCharsets.UTF_8).strip();
            if (secret.isEmpty()) {
                throw new DependencyFailure(Outcome.UNAVAILABLE);
            }
            return secret;
        } catch (java.io.IOException unavailable) {
            throw new DependencyFailure(Outcome.UNAVAILABLE);
        }
    }

    public Snapshot resolve(Target target) {
        return authorized(target,"source:resolve","/internal/v1/source/resolve",properties.getRepositoryBaseUrl(),
                mapper.resolve(target),
                Snapshot.class,"SOURCE_RESOLVED");
    }

    public ValidationReceiptDto validate(Target target, String boundHeadSha, String configRevision) {
        return validate(target, boundHeadSha, configRevision, null);
    }

    public ValidationReceiptDto validate(Target target, String boundHeadSha, String configRevision,
                                         RepositoryEventAuthority authority) {
        var body = mapper.validate(target, boundHeadSha, configRevision);
        body.setEventAuthority(authority);
        return authorized(target, "source:validate", "/internal/v1/source/validate", properties.getRepositoryBaseUrl(),
                body,
                ValidationReceiptDto.class, "SOURCE_VALIDATED");
    }

    public ContentPage manifest(Target target,Snapshot snapshot,int page) {
        return content(target,request(target,snapshot,"MANIFEST",page));
    }

    public ContentPage file(Target target,Snapshot snapshot,ManifestFile file) {
        ContentRequest request=request(target,snapshot,"FILE",0);
        if(!"added".equals(file.getStatus())) {
            request.setBeforePath("renamed".equals(file.getStatus())?file.getPreviousPath():file.getPath());
            request.setBeforeBlobSha(file.getBaseBlob().getBlobSha());
        }
        if(!"removed".equals(file.getStatus())) {request.setAfterPath(file.getPath());request.setAfterBlobSha(file.getHeadBlob().getBlobSha());}
        return content(target,request);
    }

    public ContentPage dependency(Target target, Snapshot snapshot, String anchor, String path) {
        return content(target, new C2HttpModels.DependencyRequest(request(target, snapshot, "DEPENDENCY_FILE", 0), anchor, path));
    }

    public MappingPage mapping(Target target,List<String> paths,int page) {
        return authorized(target,"document-mapping:lookup","/internal/v1/documents/source-links/lookup",properties.getDocumentBaseUrl(),
                mapper.mapping(target,paths,page),
                MappingPage.class,"DOCUMENT_SOURCE_LINKS_MATCHED");
    }

    private ContentPage content(Target target,ContentRequest request) {
        return authorized(target,"source:content","/internal/v1/source/content",properties.getRepositoryBaseUrl(),
                request,ContentPage.class,"SOURCE_CONTENT_READ");
    }

    private ContentRequest request(Target target,Snapshot snapshot,String mode,int page) {
        return mapper.content(target,snapshot,mode,page);
    }

    private <T> T authorized(Target target,String operation,String path,URI base,Object body,Class<T> type,String code) {
        String secret=readWorkloadSecret();
        String basic=Base64.getEncoder().encodeToString(("s03:"+secret).getBytes(StandardCharsets.UTF_8));
        String audience=operation.equals("document-mapping:lookup")?"livingdocs-s04-internal":"livingdocs-s02-internal";
        String correlation=MDC.get("correlationId");
        if(correlation==null||!correlation.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}"))correlation=UUID.randomUUID().toString();
        Token token=post(properties.getIdentityBaseUrl().resolve("/internal/v1/auth/service-tokens"),
                mapper.token(target,audience,operation,path),
                Token.class,"Basic "+basic,"SERVICE_TOKEN_ISSUED",correlation);
        if(token.getAccessToken()==null || token.getAccessToken().isBlank() || !"Bearer".equals(token.getTokenType())
                || token.getExpiresIn()==null || token.getExpiresIn()<=0 || token.getExpiresIn()>60) throw new DependencyFailure(Outcome.INCONCLUSIVE);
        return post(base.resolve(path),body,type,"Bearer "+token.getAccessToken(),code,correlation);
    }

    public enum WorkflowCall {
        RETRIEVE("s05", "ai:context:retrieve", "POST", "/internal/v1/ai/context/retrieval"),
        INDEX("s05", "ai:index-sync", "POST", "/internal/v1/ai/index-sync"),
        START("s05", "ai:execution:create", "POST", "/internal/v1/ai/executions"),
        STATUS("s05", "ai:execution:status", "GET", "/internal/v1/ai/executions/%s"),
        RESULT("s05", "ai:execution:result", "GET", "/internal/v1/ai/executions/%s/result"),
        CANCEL("s05", "ai:execution:cancel", "POST", "/internal/v1/ai/executions/%s/cancel"),
        CANDIDATE("s04", "document-candidate:write", "POST", "/internal/v1/document-candidates"),
        RECEIPT("s04", "document-candidate:read", "GET", "/internal/v1/document-candidates/%s");

        private final String service;
        private final String operation;
        private final String method;
        private final String path;

        WorkflowCall(String service, String operation, String method, String path) {
            this.service = service;
            this.operation = operation;
            this.method = method;
            this.path = path;
        }
    }

    public static class WorkflowFailure extends RuntimeException {
        private final int status;
        WorkflowFailure(int status) {
            super("Controlled Draft dependency could not complete its scoped request");
            this.status = status;
        }
        public int status() { return status; }
    }

    public void validateWorkflowUri(URI uri) {
        boolean loopback = uri != null && List.of("localhost", "127.0.0.1", "[::1]").contains(
                java.util.Objects.toString(uri.getHost(), ""));
        if (uri == null || uri.getHost() == null || uri.getUserInfo() != null || uri.getQuery() != null
                || uri.getFragment() != null || !("https".equals(uri.getScheme()) || ("http".equals(uri.getScheme())
                && (properties.isAllowInsecureHttp() || properties.isAllowInsecureLoopback() && loopback)))) {
            throw new IllegalArgumentException("S05 endpoint requires configured HTTPS or local HTTP opt-in");
        }
    }

    public JsonNode workflow(URI s05, com.livingdocs.analysis.model.ControlledDraftWorkflow.Scope scope,
                             WorkflowCall call, UUID resource, String idempotencyKey, JsonNode body) {
        String path = call.path.contains("%s") ? call.path.formatted(java.util.Objects.requireNonNull(resource)) : call.path;
        String correlation = MDC.get("correlationId");
        if (correlation == null) correlation = UUID.randomUUID().toString();
        String basic = Base64.getEncoder().encodeToString(("s03:" + readWorkloadSecret()).getBytes(StandardCharsets.UTF_8));
        Token token = post(properties.getIdentityBaseUrl().resolve("/internal/v1/auth/service-tokens"),
                new TokenRequest("livingdocs-" + call.service + "-internal", call.operation, call.method, path,
                        scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId()),
                Token.class, "Basic " + basic, "SERVICE_TOKEN_ISSUED", correlation);
        if (token.getAccessToken() == null || token.getAccessToken().isBlank() || !"Bearer".equals(token.getTokenType())
                || token.getExpiresIn() == null || token.getExpiresIn() <= 0 || token.getExpiresIn() > 60) {
            throw new WorkflowFailure(503);
        }
        URI base = call.service.equals("s04") ? properties.getDocumentBaseUrl() : s05;
        var request = http.method(org.springframework.http.HttpMethod.valueOf(call.method)).uri(base.resolve(path))
                .accept(MediaType.APPLICATION_JSON).header("Authorization", "Bearer " + token.getAccessToken())
                .header("X-Correlation-ID", correlation);
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).body(body);
        try {
            return request.exchange((req, res) -> {
                if (!res.getStatusCode().is2xxSuccessful()) throw new WorkflowFailure(res.getStatusCode().value());
                byte[] bytes = res.getBody().readNBytes(256 * 1024 + 1);
                if (bytes.length > 256 * 1024) throw new WorkflowFailure(502);
                JsonNode result = PROBLEM_JSON.readTree(bytes);
                if (!result.isObject()) throw new WorkflowFailure(502);
                return result;
            });
        } catch (RestClientException unavailable) {
            throw new WorkflowFailure(503);
        } catch (tools.jackson.core.JacksonException invalid) {
            throw new WorkflowFailure(502);
        }
    }

    private <T> T post(URI uri,Object request,Class<T> type,String authorization,String code,String correlation) {
        try {
            ParameterizedTypeReference<Envelope<T>> envelope=ParameterizedTypeReference.forType(
                    ResolvableType.forClassWithGenerics(Envelope.class,type).getType());
            Envelope<T> response=http.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization",authorization).header("X-Correlation-ID",correlation)
                    .body(request).retrieve().body(envelope);
            if(response==null || !code.equals(response.getCode()) || response.getData()==null) throw new DependencyFailure(Outcome.INCONCLUSIVE);
            return response.getData();
        } catch(RestClientResponseException failure) {
            int status=failure.getStatusCode().value();
            String errorCode=extractProblemCode(failure.getResponseBodyAsString());
            if (status == 409 && ("SOURCE_OBSERVATION_CONFLICT".equals(errorCode)
                    || "VALIDATION_EXPIRED".equals(errorCode))) {
                throw new DependencyFailure(Outcome.UNAVAILABLE, errorCode);
            }
            throw new DependencyFailure(status==401||status==403?Outcome.DENIED:status==404||status==409?Outcome.STALE:
                    status>=500?Outcome.UNAVAILABLE:Outcome.INCONCLUSIVE, errorCode);
        } catch(RestClientException failure) {throw new DependencyFailure(Outcome.UNAVAILABLE);}
    }

    private static String extractProblemCode(String body) {
        if (body == null || body.isBlank() || body.length() > 16384) {
            return null;
        }
        try {
            JsonNode tree = PROBLEM_JSON.readTree(body);
            JsonNode codeNode = tree.path("code");
            return codeNode.isString() && !codeNode.asString().isBlank() ? codeNode.asString() : null;
        } catch (RuntimeException ignored) {
            return null;
        }
    }
}
