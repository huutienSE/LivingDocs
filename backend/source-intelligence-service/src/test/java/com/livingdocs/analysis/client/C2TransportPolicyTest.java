package com.livingdocs.analysis.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.livingdocs.analysis.adapter.DurableSemanticAssessmentAdapter;
import com.livingdocs.analysis.adapter.S01UserAccessContextClient;
import com.livingdocs.analysis.config.C2Properties;
import com.livingdocs.analysis.mapper.C2RequestMapper;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Claim;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Scope;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.State;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Work;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class C2TransportPolicyTest {

    private static final C2RequestMapper MAPPER = Mappers.getMapper(C2RequestMapper.class);
    private static final JsonMapper JSON = new JsonMapper();

    @Test
    void defaultPolicyRejectsPlainHttpAndAcceptsHttps() {
        C2Properties httpDocker = baseProperties("http://identity-organization-service:8081");
        assertThatThrownBy(() -> new C2SnapshotClient(httpDocker, MAPPER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTPS or explicit local/test HTTP transport");
        assertThatThrownBy(() -> new S01UserAccessContextClient(httpDocker, JSON))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HTTPS or explicit local/test HTTP transport");

        C2Properties httpLoopback = baseProperties("http://127.0.0.1:8081");
        assertThatThrownBy(() -> new C2SnapshotClient(httpLoopback, MAPPER))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new S01UserAccessContextClient(httpLoopback, JSON))
                .isInstanceOf(IllegalArgumentException.class);

        C2Properties https = baseProperties("https://s01.internal.example");
        assertThatNoException().isThrownBy(() -> new C2SnapshotClient(https, MAPPER));
        assertThatNoException().isThrownBy(() -> new S01UserAccessContextClient(https, JSON));
    }

    @Test
    void loopbackFlagAcceptsLoopbackButRejectsDockerHostname() {
        C2Properties loopbackProps = baseProperties("http://127.0.0.1:8081");
        loopbackProps.setAllowInsecureLoopback(true);
        assertThatNoException().isThrownBy(() -> new C2SnapshotClient(loopbackProps, MAPPER));
        assertThatNoException().isThrownBy(() -> new S01UserAccessContextClient(loopbackProps, JSON));

        C2Properties dockerHostProps = baseProperties("http://identity-organization-service:8081");
        dockerHostProps.setAllowInsecureLoopback(true);
        assertThatThrownBy(() -> new C2SnapshotClient(dockerHostProps, MAPPER))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new S01UserAccessContextClient(dockerHostProps, JSON))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void allowInsecureHttpAcceptsComposeServiceUrls() {
        C2Properties props = baseProperties("http://identity-organization-service:8081");
        props.setRepositoryBaseUrl(URI.create("http://repository-integration-service:8082"));
        props.setDocumentBaseUrl(URI.create("http://document-governance-service:8084"));
        props.setAllowInsecureHttp(true);

        assertThatNoException().isThrownBy(() -> new C2SnapshotClient(props, MAPPER));
        assertThatNoException().isThrownBy(() -> new S01UserAccessContextClient(props, JSON));
    }

    @Test
    void malformedOrNullUrisAreRejectedEvenWhenAllowInsecureHttpEnabled() {
        for (String bad : new String[]{
                "http://user:pass@identity-organization-service:8081",
                "http://identity-organization-service:8081?a=1",
                "http://identity-organization-service:8081#frag",
                "ftp://identity-organization-service:8081"
        }) {
            C2Properties props = baseProperties(bad);
            props.setAllowInsecureHttp(true);
            assertThatThrownBy(() -> new C2SnapshotClient(props, MAPPER))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> new S01UserAccessContextClient(props, JSON))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        C2Properties nullUriProps = baseProperties("https://s01.internal.example");
        nullUriProps.setAllowInsecureHttp(true);
        nullUriProps.setDocumentBaseUrl(null);
        assertThatThrownBy(() -> new C2SnapshotClient(nullUriProps, MAPPER))
                .isInstanceOf(IllegalArgumentException.class);

        nullUriProps.setIdentityBaseUrl(null);
        assertThatThrownBy(() -> new S01UserAccessContextClient(nullUriProps, JSON))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void indexSyncSendsTheSameCanonicalUuidOnEachAttempt() {
        URI s05 = URI.create("https://s05.internal.example");
        Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID executionId = UUID.randomUUID();
        Work work = new Work(new Claim(scope, UUID.randomUUID(), UUID.randomUUID()), "attempt",
                executionId, UUID.randomUUID(), Instant.now().plusSeconds(60), null, State.INDEXING,
                null, null, 1);
        var keys = new ArrayList<String>();
        var client = new C2SnapshotClient(baseProperties("https://s01.internal.example"), MAPPER) {
            @Override
            public JsonNode workflow(URI base, Scope actualScope, WorkflowCall call, UUID resource,
                                     String idempotencyKey, JsonNode body) {
                assertThat(base).isEqualTo(s05);
                assertThat(actualScope).isEqualTo(scope);
                assertThat(call).isEqualTo(WorkflowCall.INDEX);
                keys.add(idempotencyKey);
                return JSON.createObjectNode().put("status", "QUEUED");
            }
        };
        var adapter = new DurableSemanticAssessmentAdapter(client, JSON, s05.toString());
        var query = JSON.createObjectNode();
        adapter.index(work, query);
        adapter.index(work, query);
        assertThat(keys).containsExactly(executionId.toString(), executionId.toString());
    }

    private static C2Properties baseProperties(String baseUrl) {
        URI uri = URI.create(baseUrl);
        C2Properties props = new C2Properties();
        props.setEnabled(true);
        props.setIdentityBaseUrl(uri);
        props.setRepositoryBaseUrl(uri);
        props.setDocumentBaseUrl(uri);
        props.setSecretPath(Path.of("/run/secrets/s03/s03.secret"));
        props.setTimeout(Duration.ofSeconds(5));
        props.setMaxPages(100);
        return props;
    }
}
