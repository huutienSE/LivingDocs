package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.security.S03TenantContext;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Repository
public class ControlledDraftWorkRepository {
    private static final String MATCH = """
            WHERE tenant_id = ? AND workspace_id = ? AND repository_connection_id = ? AND job_id = ?
              AND lease = ? AND lease_until > clock_timestamp()
            """;
    private final JdbcTemplate jdbc;
    private final S03TenantContext tenants;
    private final JsonMapper json;
    private final boolean enabled;
    private final int deadlineSeconds;

    public ControlledDraftWorkRepository(JdbcTemplate jdbc, S03TenantContext tenants, JsonMapper json,
            @Value("${livingdocs.s03.ai.enabled:false}") boolean enabled,
            @Value("${livingdocs.s03.ai.deadline-seconds:300}") int deadlineSeconds) {
        if (deadlineSeconds < 1 || deadlineSeconds > 300) throw new IllegalArgumentException("Invalid C3 deadline");
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.json = json;
        this.enabled = enabled;
        this.deadlineSeconds = deadlineSeconds;
    }

    /** Part of the original, fenced AST result transaction. Replays cannot generate new execution identities. */
    public void enqueue(Scope scope, UUID jobId, String attempt, Seed seed) {
        if (!enabled || seed == null) return;
        bind(scope);
        jdbc.update("""
                INSERT INTO intelligence.controlled_draft_work
                  (tenant_id, workspace_id, repository_connection_id, job_id, attempt_id, seed,
                   deadline_at, state, reason)
                VALUES (?, ?, ?, ?, ?, CAST(? AS jsonb), clock_timestamp() + make_interval(secs => ?), ?, ?)
                ON CONFLICT (tenant_id, job_id) DO NOTHING
                """, scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), jobId, attempt,
                json.writeValueAsString(seed), deadlineSeconds,
                seed.candidates().isEmpty() ? State.INCONCLUSIVE.name() : State.PREPARING.name(), seed.reason());
    }

    public Optional<Claim> claim() {
        return jdbc.query("SELECT * FROM intelligence.claim_controlled_draft_work()", (rs, row) ->
                new Claim(new Scope(id(rs, "tenant"), id(rs, "workspace"), id(rs, "repository")),
                        id(rs, "job"), id(rs, "claim_token"))).stream().findFirst();
    }

    public Optional<Work> load(Claim claim) {
        return tenants.readInTenant(claim.scope().tenantId(), () -> {
            bind(claim.scope());
            return jdbc.query("""
                SELECT attempt_id, execution_id, operation_id, deadline_at, seed, state, execution_request,
                       candidate_request, polls
                FROM intelligence.controlled_draft_work
                """ + MATCH, (rs, index) -> new Work(claim, rs.getString("attempt_id"), id(rs, "execution_id"),
                id(rs, "operation_id"), rs.getTimestamp("deadline_at").toInstant(),
                json.readValue(rs.getString("seed"), Seed.class), State.valueOf(rs.getString("state")),
                parse(rs.getString("execution_request")), parse(rs.getString("candidate_request")), rs.getInt("polls")),
                args(claim)).stream().findFirst();
        });
    }

    public boolean current(Work work) {
        var c = work.claim();
        var s = work.seed().source();
        return Boolean.TRUE.equals(tenants.readInTenant(c.scope().tenantId(), () -> {
            bind(c.scope());
            return jdbc.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM intelligence.controlled_draft_work w
                    JOIN intelligence.analysis_jobs j ON j.tenant_id = w.tenant_id AND j.job_id = w.job_id
                    JOIN intelligence.target_analysis_fences f ON f.tenant_id = j.tenant_id
                      AND f.repository_connection_id = j.repository_connection_id
                      AND f.target_kind = j.target_kind AND f.target_ref = j.target_ref
                    WHERE w.tenant_id = ? AND w.workspace_id = ? AND w.repository_connection_id = ?
                      AND w.job_id = ? AND w.lease = ? AND w.lease_until > clock_timestamp()
                      AND w.deadline_at > clock_timestamp()
                      AND j.workspace_id = w.workspace_id AND j.repository_connection_id = w.repository_connection_id
                      AND j.applied_attempt_id = w.attempt_id AND j.result_disposition = 'APPLIED_CURRENT'
                      AND f.last_fenced_job_id = j.job_id AND f.latest_source_revision = ?
                      AND f.latest_validated_sha = ?
                )
                """, Boolean.class, c.scope().tenantId(), c.scope().workspaceId(), c.scope().repositoryConnectionId(),
                c.jobId(), c.lease(), s.authority().targetGeneration(), s.headSha());
        }));
    }

    public void checkpointExecution(Work work, JsonNode payload) {
        update(work, """
                SET state = 'EXECUTING', execution_request = CAST(? AS jsonb), execution_fingerprint = ?,
                    lease = NULL, lease_until = NULL, next_poll_at = clock_timestamp(), reason = NULL
                """, "AND execution_request IS NULL AND deadline_at > clock_timestamp()", payload.toString(), hash(payload));
    }

    public void checkpointCandidate(Work work, JsonNode payload, JsonNode summary) {
        update(work, """
                SET state = 'MATERIALIZING', candidate_request = CAST(? AS jsonb), candidate_fingerprint = ?,
                    result_provenance = CAST(? AS jsonb), lease = NULL, lease_until = NULL,
                    next_poll_at = clock_timestamp(), reason = NULL
                """, "AND candidate_request IS NULL AND deadline_at > clock_timestamp()",
                payload.toString(), hash(payload), summary.toString());
    }

    public void reschedule(Work work, State state, String reason, int delaySeconds) {
        update(work, """
                SET state = ?, reason = ?, lease = NULL, lease_until = NULL,
                    next_poll_at = GREATEST(clock_timestamp() + interval '1 second',
                        LEAST(GREATEST(deadline_at, clock_timestamp() + interval '10 seconds'),
                        clock_timestamp() + make_interval(secs => ?)))
                """, "", state.name(), reason, delaySeconds);
    }

    public void finish(Work work, State state, String reason, UUID draft, String confidenceBand, JsonNode metadata) {
        update(work, """
                SET state = ?, reason = ?, draft_version_id = ?, confidence_band = ?, needs_attention = ?,
                    result_provenance = COALESCE(CAST(? AS jsonb), result_provenance), lease = NULL, lease_until = NULL
                """, "", state.name(), reason, draft, confidenceBand, "MEDIUM".equals(confidenceBand),
                metadata == null ? null : metadata.toString());
    }

    /** Called inside the API-078 existing tenant transaction after its fresh repository guard. */
    public Readback readback(Scope scope, UUID jobId) {
        bind(scope);
        return jdbc.query("""
                SELECT state, reason, execution_id, draft_version_id, confidence_band, needs_attention,
                       result_provenance->>'verdict' AS verdict
                FROM intelligence.controlled_draft_work
                WHERE tenant_id = ? AND workspace_id = ? AND repository_connection_id = ? AND job_id = ?
                """, (rs, row) -> new Readback(rs.getString("state"), rs.getString("reason"), id(rs, "execution_id"),
                id(rs, "draft_version_id"), rs.getString("confidence_band"), rs.getBoolean("needs_attention"), rs.getString("verdict")),
                scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), jobId)
                .stream().findFirst().orElse(null);
    }

    private void update(Work work, String set, String predicate, Object... values) {
        Object[] scope = args(work.claim());
        Object[] all = java.util.Arrays.copyOf(values, values.length + scope.length);
        System.arraycopy(scope, 0, all, values.length, scope.length);
        tenants.writeInTenant(work.claim().scope().tenantId(), () -> {
            bind(work.claim().scope());
            return jdbc.update("UPDATE intelligence.controlled_draft_work " + set + MATCH + predicate, all);
        });
    }

    private void bind(Scope scope) {
        jdbc.queryForObject("""
                SELECT set_config('app.ai_workspace_id', ?, true) || set_config('app.ai_repository_id', ?, true)
                """, String.class, scope.workspaceId().toString(), scope.repositoryConnectionId().toString());
    }

    private static Object[] args(Claim c) {
        return new Object[] { c.scope().tenantId(), c.scope().workspaceId(), c.scope().repositoryConnectionId(),
                c.jobId(), c.lease() };
    }

    private static UUID id(ResultSet rs, String field) throws SQLException {
        return rs.getObject(field, UUID.class);
    }

    private JsonNode parse(String value) {
        return value == null ? null : json.readTree(value);
    }

    private String hash(JsonNode node) {
        return com.livingdocs.analysis.util.AnalysisHashing.sha256LengthPrefixed(java.util.List.of(node.toString()));
    }
}
