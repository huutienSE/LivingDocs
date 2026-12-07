package com.livingdocs.analysis.client;

import com.livingdocs.analysis.client.C2HttpModels.*;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.model.C2Models.*;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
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

/** Fresh workload token for every authority request; no user JWT or cached authorization fallback. */
@Component @ConditionalOnProperty(name="livingdocs.c2.enabled",havingValue="true")
@EnableConfigurationProperties(C2Properties.class)
public class C2SnapshotClient {
    private final C2Properties properties;
    private final RestClient http;

    public C2SnapshotClient(C2Properties properties) {
        this.properties=properties;
        for(URI uri:List.of(properties.getIdentityBaseUrl(),properties.getRepositoryBaseUrl(),properties.getDocumentBaseUrl())) {
            boolean loopback=List.of("localhost","127.0.0.1","[::1]","::1").contains(uri.getHost());
            if(uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null
                    || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme())&&properties.isAllowInsecureLoopback()&&loopback))
                throw new IllegalArgumentException("C2 authority endpoints require HTTPS or explicit test loopback transport");
        }
        if(properties.getSecretPath()==null || properties.getTimeout()==null || properties.getTimeout().isNegative()
                || properties.getTimeout().isZero() || properties.getMaxPages()<1) throw new IllegalArgumentException("C2 authority configuration required");
        var factory=new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(properties.getTimeout())
                .followRedirects(HttpClient.Redirect.NEVER).build());
        factory.setReadTimeout(properties.getTimeout());
        http=RestClient.builder().requestFactory(factory).build();
    }

    public int maxPages() { return properties.getMaxPages(); }

    public Snapshot resolve(Target target) {
        return authorized(target,"source:resolve","/internal/v1/source/resolve",properties.getRepositoryBaseUrl(),
                new ResolveRequest(target.getRepositoryConnectionId(),target.getTargetKind(),target.getTargetRef(),target.getExpectedHeadSha()),
                Snapshot.class,"SOURCE_RESOLVED");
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

    public MappingPage mapping(Target target,List<String> paths,int page) {
        return authorized(target,"document-mapping:lookup","/internal/v1/documents/source-links/lookup",properties.getDocumentBaseUrl(),
                new MappingRequest(target.getTenantId(),target.getWorkspaceId(),target.getRepositoryConnectionId(),paths,page,100),
                MappingPage.class,"DOCUMENT_SOURCE_LINKS_MATCHED");
    }

    private ContentPage content(Target target,ContentRequest request) {
        return authorized(target,"source:content","/internal/v1/source/content",properties.getRepositoryBaseUrl(),
                request,ContentPage.class,"SOURCE_CONTENT_READ");
    }

    private ContentRequest request(Target target,Snapshot snapshot,String mode,int page) {
        ContentRequest request=new ContentRequest();
        request.setRepositoryConnectionId(target.getRepositoryConnectionId());request.setTargetKind(target.getTargetKind());
        request.setTargetRef(target.getTargetRef());request.setHeadSha(snapshot.getResolvedSha());
        request.setBaseSha("PR".equals(target.getTargetKind())?snapshot.getBaseSha():target.getBranchBaseSha());
        request.setConfigRevision(snapshot.getConfigRevision());request.setTargetGeneration(snapshot.getTargetGeneration());
        request.setSnapshotFingerprint(snapshot.getSnapshotFingerprint());request.setMode(mode);request.setPage(page);request.setSize(100);
        return request;
    }

    private <T> T authorized(Target target,String operation,String path,URI base,Object body,Class<T> type,String code) {
        String secret;
        try {
            if(Files.size(properties.getSecretPath())>4096) throw new DependencyFailure(Outcome.UNAVAILABLE);
            secret=Files.readString(properties.getSecretPath()).strip();
            if(secret.isEmpty()) throw new DependencyFailure(Outcome.UNAVAILABLE);
        } catch(java.io.IOException unavailable) {throw new DependencyFailure(Outcome.UNAVAILABLE);}
        String basic=Base64.getEncoder().encodeToString(("s03:"+secret).getBytes(StandardCharsets.UTF_8));
        String audience=operation.equals("document-mapping:lookup")?"livingdocs-s04-internal":"livingdocs-s02-internal";
        Token token=post(properties.getIdentityBaseUrl().resolve("/internal/v1/auth/service-tokens"),
                new TokenRequest(audience,operation,"POST",path,target.getTenantId(),target.getWorkspaceId(),target.getRepositoryConnectionId()),
                Token.class,"Basic "+basic,"SERVICE_TOKEN_ISSUED");
        if(token.getAccessToken()==null || token.getAccessToken().isBlank() || !"Bearer".equals(token.getTokenType())
                || token.getExpiresIn()==null || token.getExpiresIn()<=0 || token.getExpiresIn()>60) throw new DependencyFailure(Outcome.INCONCLUSIVE);
        return post(base.resolve(path),body,type,"Bearer "+token.getAccessToken(),code);
    }

    private <T> T post(URI uri,Object request,Class<T> type,String authorization,String code) {
        try {
            ParameterizedTypeReference<Envelope<T>> envelope=ParameterizedTypeReference.forType(
                    ResolvableType.forClassWithGenerics(Envelope.class,type).getType());
            Envelope<T> response=http.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                    .header("Authorization",authorization).body(request).retrieve().body(envelope);
            if(response==null || !code.equals(response.getCode()) || response.getData()==null) throw new DependencyFailure(Outcome.INCONCLUSIVE);
            return response.getData();
        } catch(RestClientResponseException failure) {
            int status=failure.getStatusCode().value();
            throw new DependencyFailure(status==401||status==403?Outcome.DENIED:status==404||status==409?Outcome.STALE:
                    status>=500?Outcome.UNAVAILABLE:Outcome.INCONCLUSIVE);
        } catch(RestClientException failure) {throw new DependencyFailure(Outcome.UNAVAILABLE);}
    }
}
