package com.livingdocs.analysis.repository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.model.RepositoryEventAuthority;
import com.livingdocs.analysis.security.S03TenantContext;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class ControlledDraftWorkRepositoryTest {
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final S03TenantContext tenants = mock(S03TenantContext.class);
    private final JsonMapper json = new JsonMapper();
    private final ControlledDraftWorkRepository store = new ControlledDraftWorkRepository(jdbc, tenants, json, true, 300);
    private final Scope scope = new Scope(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

    private Work work(TargetKind kind, State state) {
        var source = new Source(kind, "ref", "head", "base", "config",
                new RepositoryEventAuthority(1, 2, 7, "1", "1", null, null, null));
        return new Work(new Claim(scope, UUID.randomUUID(), UUID.randomUUID()), "a", UUID.randomUUID(),
                UUID.randomUUID(), Instant.now().minusSeconds(2), new Seed(source, List.of(), null),
                state, json.createObjectNode(), null, 3);
    }

    @Test void deniesTrackedChainWhenDisabledBeforeTouchingStorage() {
        var target = work(TargetKind.TRACKED_BRANCH, State.PREPARING).seed().source();
        var fact = new Fact("e", "app.jsx", "start", "BEHAVIOR", null, null);
        var candidate = new Candidate("c", UUID.randomUUID(), UUID.randomUUID(), "base", UUID.randomUUID(),
                "link:invalid", null, fact, null, List.of(fact));
        assertThrows(IllegalArgumentException.class, () -> store.enqueue(scope, UUID.randomUUID(), "attempt",
                new Seed(target, List.of(candidate), null)));
        verifyNoInteractions(jdbc);
    }

    @Test void excludesTrackedAndMaterializing() {
        assertFalse(store.currentForCompletedPreview(work(TargetKind.TRACKED_BRANCH, State.EXECUTING)));
        assertFalse(store.currentForCompletedPreview(work(TargetKind.PULL_REQUEST, State.MATERIALIZING)));
        verifyNoInteractions(jdbc, tenants);
    }

    @Test void bindsScopeLeaseExecutionAndGenerationForBothChecks() {
        var w = work(TargetKind.PULL_REQUEST, State.EXECUTING);
        when(tenants.readInTenant(eq(scope.tenantId()), any())).thenAnswer(i -> i.getArgument(1, Supplier.class).get());
        for (boolean preview : List.of(false, true)) {
            assertFalse(preview ? store.currentForCompletedPreview(w) : store.current(w));
            verify(jdbc).queryForObject(argThat((String sql) -> sql.contains("w.lease_until > clock_timestamp()")
                    && sql.contains("w.deadline_at > clock_timestamp()") && sql.contains("j.target_kind = 'PULL_REQUEST'")
                    && sql.contains("f.last_fenced_job_id = j.job_id") && sql.contains("f.latest_source_revision = ?")
                    && sql.contains("w.execution_id = ?") && sql.contains("w.state = 'EXECUTING'")),
                    eq(Boolean.class), eq(scope.tenantId()), eq(scope.workspaceId()), eq(scope.repositoryConnectionId()),
                    eq(w.claim().jobId()), eq(w.claim().lease()), eq(preview), eq(w.executionId()), eq(7L), eq("head"));
        }
    }
}
