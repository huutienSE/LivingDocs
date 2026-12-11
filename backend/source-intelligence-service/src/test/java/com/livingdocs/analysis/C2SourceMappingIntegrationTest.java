package com.livingdocs.analysis;

import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.model.C2Models;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import com.livingdocs.analysis.service.impl.SourceMappingServiceImpl;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.slf4j.MDC;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;

/** Real S03 HTTP adapters against controlled authorities; not evidence of a real-stack/job persistence flow. */
class C2SourceMappingIntegrationTest {
    private static final String A="a".repeat(40), B="b".repeat(40), C="c".repeat(40), F="f".repeat(64), M="e".repeat(64);
    private final UUID tenant=UUID.randomUUID(), workspace=UUID.randomUUID(), connection=UUID.randomUUID();
    private final JsonMapper json=new JsonMapper();
    private final AtomicInteger tokens=new AtomicInteger(), resolutions=new AtomicInteger();
    private final Set<Integer> mappingPages=new HashSet<>();
    private final Set<String> batches=new HashSet<>();
    private final Set<String> correlations=new HashSet<>();
    private HttpServer server;
    private Path secret;
    private SourceMappingServiceImpl service;
    private String scenario="empty";

    @BeforeEach void start() throws Exception {
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/",this::receive);
        server.start();
        secret=Files.createTempFile("liv186-c2-test-", ".secret");
        Files.writeString(secret,"test-only-workload-secret");
        C2Properties properties=new C2Properties();
        URI base=URI.create("http://127.0.0.1:"+server.getAddress().getPort());
        properties.setIdentityBaseUrl(base); properties.setRepositoryBaseUrl(base); properties.setDocumentBaseUrl(base);
        properties.setSecretPath(secret); properties.setAllowInsecureLoopback(true);
        properties.setTimeout(Duration.ofSeconds(5)); properties.setMaxPages(10);
        service=new SourceMappingServiceImpl(new C2SnapshotClient(properties,Mappers.getMapper(C2RequestMapper.class)));
    }
    @AfterEach void close() throws Exception {server.stop(0); Files.deleteIfExists(secret);}

    @Test void completeEmptyRequiresAllManifestPagesPathBatchesAndEmptyMappingPages() {
        var result=service.inspect(target());
        assertThat(result.getOutcome()).isEqualTo(C2Models.Outcome.COMPLETE_EMPTY);
        assertThat(result.getMatches()).isEmpty();
        assertThat(mappingPages).contains(0,1,2);
        assertThat(batches).hasSize(2);
        assertThat(tokens.get()).isGreaterThan(100);
        assertThat(resolutions.get()).isEqualTo(2);
    }

    @Test void authoritativeMatchesRemainBoundToExactVersions() {
        scenario="matches";
        var result=service.inspect(target());
        assertThat(result.getOutcome()).isEqualTo(C2Models.Outcome.COMPLETE_MATCHES);
        assertThat(result.getMatches()).hasSize(1);
        assertThat(result.getMatches().getFirst().getDocumentVersionId()).isNotNull();
    }

    @Test void correlationIsPropagatedToTokenAndAuthorityRequests() {
        String correlation=UUID.randomUUID().toString();
        try(var ignored=MDC.putCloseable("correlationId",correlation)) {
            assertThat(service.inspect(target()).getOutcome()).isEqualTo(C2Models.Outcome.COMPLETE_EMPTY);
        }
        assertThat(correlations).containsExactly(correlation);
    }

    @ParameterizedTest
    @CsvSource({"partial,INCONCLUSIVE","source_partial,INCONCLUSIVE","binary,INCONCLUSIVE","missing_page,INCONCLUSIVE","wrong_blob,INCONCLUSIVE",
            "mapping_changed,INCONCLUSIVE","stale,STALE","revoked,DENIED","unavailable,UNAVAILABLE","absent,STALE"})
    void incompleteUnverifiedOrStaleEvidenceNeverBecomesCompleteEmpty(String failure,C2Models.Outcome expected) {
        scenario=failure;
        assertThat(service.inspect(target()).getOutcome()).isEqualTo(expected);
    }

    @Test void generationMustBeRecheckedAgainAtTheCallerCommitBoundary() {
        var result=service.inspect(target());
        assertThat(result.getOutcome()).isEqualTo(C2Models.Outcome.COMPLETE_EMPTY);
        scenario="stale";
        assertThat(service.revalidate(result).getOutcome()).isEqualTo(C2Models.Outcome.STALE);
    }

    private C2Models.Target target() {return new C2Models.Target(tenant,workspace,connection,"TRACKED_BRANCH","refs/heads/main",B,null);}

    private void receive(HttpExchange exchange) {
        try {
            correlations.add(exchange.getRequestHeaders().getFirst("X-Correlation-ID"));
            JsonNode request=json.readTree(exchange.getRequestBody().readAllBytes());
            String path=exchange.getRequestURI().getPath();
            if(path.equals("/internal/v1/auth/service-tokens")) {
                tokens.incrementAndGet();
                if(!exchange.getRequestHeaders().getFirst("Authorization").startsWith("Basic ")) {send(exchange,401,Map.of());return;}
                assertThat(request.path("tenantId").asString()).isEqualTo(tenant.toString());
                assertThat(request.path("workspaceId").asString()).isEqualTo(workspace.toString());
                assertThat(request.path("repositoryConnectionId").asString()).isEqualTo(connection.toString());
                assertThat(request.path("method").asString()).isEqualTo("POST");
                assertThat(request.path("action").isMissingNode()).isTrue();
                if(scenario.equals("revoked")&&tokens.get()>2){send(exchange,403,Map.of());return;}
                ok(exchange,"SERVICE_TOKEN_ISSUED",Map.of("accessToken","service:"+request.path("operation").asString(),"tokenType","Bearer","expiresIn",60));return;
            }
            assertThat(exchange.getRequestHeaders().getFirst("Authorization")).startsWith("Bearer service:");
            if(path.endsWith("/resolve")) {
                int observation=resolutions.incrementAndGet();
                if(scenario.equals("unavailable")){send(exchange,503,Map.of());return;}
                Map<String,Object> snapshot=new LinkedHashMap<>(Map.of("tenantId",tenant,"workspaceId",workspace,
                        "repositoryConnectionId",connection,"targetKind","TRACKED_BRANCH","targetRef","refs/heads/main",
                        "configRevision","cfg-1","snapshotFingerprint",F,"baseRepositoryId","100","sourceRepositoryId","100"));
                long generation=scenario.equals("stale")&&observation>1?2:1;
                snapshot.put("sourceRevision",Long.toString(generation)); snapshot.put("targetGeneration",generation);
                snapshot.put("targetState",scenario.equals("absent")?"ABSENT":"PRESENT");
                snapshot.put("resolvedSha",scenario.equals("absent")?null:A);
                ok(exchange,"SOURCE_RESOLVED",snapshot);return;
            }
            if(path.endsWith("/content")) {
                int page=request.path("page").asInt(), size=request.path("size").asInt();
                Map<String,Object> result=new LinkedHashMap<>(Map.of("repositoryConnectionId",connection,"targetKind","BRANCH",
                        "targetRef","refs/heads/main","headSha",A,"baseSha",B,"sourceRepositoryId","100",
                        "configRevision","cfg-1","snapshotFingerprint",F,"targetGeneration",1,"completeness",scenario.equals("source_partial")?"PARTIAL":"COMPLETE"));
                result.put("page",page);result.put("size",size);result.put("totalFiles",101);result.put("hasMore",page==0);
                List<Map<String,Object>> files=new ArrayList<>();
                for(int i=page*size;i<Math.min((page+1)*size,101);i++)files.add(Map.of("path","src/F"+i+".java","status","added",
                        "headBlob",Map.of("blobSha",C,"byteSize",1,"availability",scenario.equals("binary")?"BINARY":"AVAILABLE")));
                if(scenario.equals("missing_page")){files.clear();result.put("hasMore",false);}
                if(request.path("mode").asString().equals("FILE")) {
                    result.put("hasMore",false);result.put("files",List.of());
                    result.put("after",Map.of("path",request.path("afterPath").asString(),"blobSha",scenario.equals("wrong_blob")?B:C,
                            "byteSize",1,"availability","AVAILABLE","content","x"));
                } else result.put("files",files);
                ok(exchange,"SOURCE_CONTENT_READ",result);return;
            }
            List<String> paths=new ArrayList<>();request.path("changedPaths").forEach(p->paths.add(p.asString()));
            int page=request.path("page").asInt();
            boolean firstBatch=!paths.isEmpty()&&paths.getFirst().equals("src/F0.java");
            if(!paths.isEmpty()){batches.add(paths.getFirst());mappingPages.add(page);}
            boolean more=firstBatch&&page<2;
            List<Map<String,Object>> matches=new ArrayList<>();
            if(scenario.equals("matches")&&firstBatch&&page==2)matches.add(Map.of("sourceLinkId",connection,"documentId",workspace,
                    "documentVersionId",tenant,"sourcePath",paths.getFirst(),"versionState","DRAFT","documentStatus","ACTIVE"));
            ok(exchange,"DOCUMENT_SOURCE_LINKS_MATCHED",Map.of("status",scenario.equals("partial")?"PARTIAL":"COMPLETE",
                    "repositoryConnectionId",connection,"page",page,"size",request.path("size").asInt(),"hasMore",more,
                    "evaluatedVersionCount",1,"incompleteVersionCount",scenario.equals("partial")?1:0,
                    "mappingFingerprint",scenario.equals("mapping_changed")&&paths.isEmpty()?F:M,"matches",matches));
        } catch(Throwable failure) {try{send(exchange,500,Map.of());}catch(Exception ignored){}} finally {exchange.close();}
    }
    private void ok(HttpExchange exchange,String code,Object data) throws Exception {send(exchange,200,Map.of("code",code,"message","fixture","data",data));}
    private void send(HttpExchange exchange,int status,Object body) throws Exception {
        byte[] bytes=json.writeValueAsString(body).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status,bytes.length);
        exchange.getResponseBody().write(bytes);
    }
}
