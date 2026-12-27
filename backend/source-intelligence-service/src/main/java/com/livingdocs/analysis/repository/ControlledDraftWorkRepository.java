package com.livingdocs.analysis.repository;

import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.entity.DriftIssueEntity;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.util.AnalysisHashing;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.List;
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
    private final DriftIssueRepository driftIssues;
    private final boolean enabled;
    private final int deadlineSeconds;

    @org.springframework.beans.factory.annotation.Autowired
    public ControlledDraftWorkRepository(JdbcTemplate jdbc, S03TenantContext tenants, JsonMapper json,
            DriftIssueRepository driftIssues,
            @Value("${livingdocs.s03.ai.enabled:false}") boolean enabled,
            @Value("${livingdocs.s03.ai.deadline-seconds:300}") int deadlineSeconds) {
        if (deadlineSeconds < 1 || deadlineSeconds > 300) throw new IllegalArgumentException("Invalid C3 deadline");
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.json = json;
        this.driftIssues = driftIssues;
        this.enabled = enabled;
        this.deadlineSeconds = deadlineSeconds;
    }

    public ControlledDraftWorkRepository(JdbcTemplate jdbc, S03TenantContext tenants, JsonMapper json,
                                         boolean enabled, int deadlineSeconds) {
        this(jdbc, tenants, json, null, enabled, deadlineSeconds);
    }

    /** Part of the original, fenced AST result transaction. Replays cannot generate new execution identities. */
    public void enqueue(Scope scope, UUID jobId, String attempt, Seed seed) {
        if (!enabled || seed == null) return;
        for (var candidate : seed.candidates()) {
            if (candidate.supportingFacts().isEmpty()) continue;
            var source = seed.source();
            if (source.targetKind() != com.livingdocs.analysis.impact.ImpactClassifier.TargetKind.PULL_REQUEST
                    || candidate.verifiedFacts().size() != 8 || candidate.verifiedFacts().stream()
                    .map(Fact::evidenceId).distinct().count() != 8
                    || candidate.verifiedFacts().stream().anyMatch(f -> !"BEHAVIOR".equals(f.facet())
                    || f.after() == null || !source.headSha().equals(f.after().sha())
                    || f.supports().stream().anyMatch(s -> !source.headSha().equals(s.sha())))) {
                throw new IllegalArgumentException("Unpinned behavioral chain");
            }
        }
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
        return current(work, false);
    }

    public boolean currentForCompletedPreview(Work work) {
        return work.state() == State.EXECUTING && work.execution() != null
                && work.seed().source().targetKind() == com.livingdocs.analysis.impact.ImpactClassifier.TargetKind.PULL_REQUEST
                && current(work, true);
    }

    private boolean current(Work work, boolean previewRead) {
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
                      AND (w.deadline_at > clock_timestamp() OR
                           (? AND j.target_kind = 'PULL_REQUEST' AND w.state = 'EXECUTING'
                              AND w.execution_id = ? AND w.execution_request IS NOT NULL))
                      AND j.workspace_id = w.workspace_id AND j.repository_connection_id = w.repository_connection_id
                      AND j.applied_attempt_id = w.attempt_id AND j.result_disposition = 'APPLIED_CURRENT'
                      AND f.last_fenced_job_id = j.job_id AND f.latest_source_revision = ?
                      AND f.latest_validated_sha = ?
                )
                """, Boolean.class, c.scope().tenantId(), c.scope().workspaceId(), c.scope().repositoryConnectionId(),
                c.jobId(), c.lease(), previewRead, work.executionId(), s.authority().targetGeneration(), s.headSha());
        }));
    }

    public void checkpointExecution(Work work, JsonNode payload) {
        update(work, """
                SET state = 'EXECUTING', execution_request = CAST(? AS jsonb), execution_fingerprint = ?,
                    lease = NULL, lease_until = NULL, next_poll_at = clock_timestamp(), reason = NULL
                """, "AND execution_request IS NULL AND deadline_at > clock_timestamp()", payload.toString(), hash(payload));
    }

    public void checkpointCandidate(Work work, JsonNode payload, JsonNode summary) {
        if ("BEHAVIOR".equals(work.seed().candidates().getFirst().fact().facet())) {
            checkpointGroundedBehavior(work, payload, summary);
            return;
        }
        update(work, """
                SET state = 'MATERIALIZING', candidate_request = CAST(? AS jsonb), candidate_fingerprint = ?,
                    result_provenance = CAST(? AS jsonb), lease = NULL, lease_until = NULL,
                    next_poll_at = clock_timestamp(), reason = NULL
                """, "AND candidate_request IS NULL AND deadline_at > clock_timestamp()",
                payload.toString(), hash(payload), summary.toString());
    }

    private void checkpointGroundedBehavior(Work work, JsonNode payload, JsonNode summary) {
        var scope = work.claim().scope();
        var source = work.seed().source();
        var candidate = work.seed().candidates().getFirst();
        if (source.targetKind() != com.livingdocs.analysis.impact.ImpactClassifier.TargetKind.TRACKED_BRANCH) {
            throw new IllegalArgumentException("Only tracked branch work can record a behavioral drift candidate");
        }
        tenants.writeInTenant(scope.tenantId(), () -> {
            bind(scope);
            var fence = jdbc.queryForList("""
                    SELECT last_fenced_job_id FROM intelligence.target_analysis_fences
                     WHERE tenant_id=? AND repository_connection_id=? AND target_kind=? AND target_ref=?
                        AND latest_source_revision=? AND latest_validated_sha=? FOR UPDATE
                    """, UUID.class, scope.tenantId(), scope.repositoryConnectionId(), source.targetKind().name(),
                    source.targetRef(), source.authority().targetGeneration(), source.headSha());
            if (!fence.equals(List.of(work.claim().jobId())) || !current(work)) return false;
            String subject = "BEHAVIOR:" + candidate.fact().path() + "#" + candidate.fact().symbol();
            String identity = AnalysisHashing.sha256LengthPrefixed(List.of(candidate.documentId().toString(),
                    candidate.bindingId().toString(), candidate.claimId(), subject));
            var now = jdbc.queryForObject("SELECT clock_timestamp()", (rs, row) -> rs.getTimestamp(1).toInstant());
            var issue = driftIssues.findOpenForUpdate(scope.tenantId(), scope.repositoryConnectionId(),
                    source.targetKind().name(), source.targetRef(), identity)
                    .orElseGet(() -> new DriftIssueEntity(UUID.randomUUID(), scope.tenantId(), scope.workspaceId(),
                            scope.repositoryConnectionId(), source.targetKind().name(), source.targetRef(),
                            candidate.documentId(), candidate.documentVersionId().toString(), candidate.bindingId().toString(),
                            candidate.claimId(), subject, identity, "SEMANTIC", "SEVERITY_NOT_EVALUATED", null,
                            "ANALYZED", source.headSha(), now));
            issue.applyMismatchObservation(source.headSha(), true, "SEMANTIC", "SEVERITY_NOT_EVALUATED", null, now);
            driftIssues.saveAndFlush(issue);
            var metadata = json.createObjectNode();
            summary.properties().forEach(field -> metadata.set(field.getKey(), field.getValue()));
            metadata.put("behaviorDriftId", issue.getDriftIssueId().toString());
            int count = jdbc.update("""
                    UPDATE intelligence.controlled_draft_work
                       SET state='MATERIALIZING',candidate_request=CAST(? AS jsonb),candidate_fingerprint=?,
                           result_provenance=CAST(? AS jsonb),lease=NULL,lease_until=NULL,next_poll_at=clock_timestamp()
                    """ + MATCH + " AND candidate_request IS NULL AND deadline_at > clock_timestamp()",
                    payload.toString(), hash(payload), metadata.toString(), scope.tenantId(), scope.workspaceId(),
                    scope.repositoryConnectionId(), work.claim().jobId(), work.claim().lease());
            if (count != 1) throw new IllegalStateException("Behavior candidate lease expired during checkpoint");
            return true;
        });
    }

    public record BehavioralReceipt(UUID operation, UUID driftId, String headSha, JsonNode claims) {}

    public Optional<BehavioralReceipt> behavioralReceipt(Scope scope, UUID draftVersion) {
        bind(scope);
        var matches = jdbc.query("""
                SELECT operation_id, result_provenance->>'behaviorDriftId' AS drift_id,
                       candidate_request->'source'->>'headSha' AS head, candidate_request->'patch'->'claims' AS claims
                  FROM intelligence.controlled_draft_work
                 WHERE tenant_id=? AND workspace_id=? AND repository_connection_id=? AND draft_version_id=?
                    AND state='DRAFT_CREATED' AND result_provenance->>'behaviorDriftId' IS NOT NULL
                """, (rs, row) -> new BehavioralReceipt(id(rs, "operation_id"),
                UUID.fromString(rs.getString("drift_id")), rs.getString("head"), parse(rs.getString("claims"))),
                scope.tenantId(), scope.workspaceId(), scope.repositoryConnectionId(), draftVersion);
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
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
                       result_provenance->>'verdict' AS verdict,
                       CASE WHEN state = 'PREVIEW' THEN result_provenance->'previewPatch' END AS preview_patch
                FROM intelligence.controlled_draft_work
                WHERE tenant_id = ? AND workspace_id = ? AND repository_connection_id = ? AND job_id = ?
                """, (rs, row) -> new Readback(rs.getString("state"), rs.getString("reason"), id(rs, "execution_id"),
                id(rs, "draft_version_id"), rs.getString("confidence_band"), rs.getBoolean("needs_attention"), rs.getString("verdict"),
                parse(rs.getString("preview_patch"))),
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
