package com.livingdocs.analysis.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.entity.AnalysisJobEntity;
import com.livingdocs.analysis.entity.TargetAnalysisFenceEntity;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.Coverage;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.EvidenceResult;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.EvidenceStatus;
import com.livingdocs.analysis.impact.ImpactClassifier.AssessmentContext;
import com.livingdocs.analysis.impact.ImpactClassifier.ScopeCompleteness;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.ApplyResultStatus;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.AuthorizedJobWriteContext;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.CurrentnessProof;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.CurrentnessReceiptState;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptProjectionDiagnostic;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.PersistAnalysisCommand;
import com.livingdocs.analysis.port.SourceAuthorityPort.ValidationReceipt;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
import com.livingdocs.analysis.repository.AnalysisJobRepository;
import com.livingdocs.analysis.repository.DriftEvidenceRepository;
import com.livingdocs.analysis.repository.DriftIssueRepository;
import com.livingdocs.analysis.repository.TargetAnalysisFenceRepository;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.impl.AnalysisResultWriterServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class AnalysisResultWriterProjectionTest {

	private static final JsonMapper JSON = JsonMapper.builder().build();
	private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");
	private static final String BASE = "a".repeat(40);
	private static final String HEAD = "b".repeat(40);
	private static final String TARGET = "refs/pull/4/head";
	private final UUID tenant = UUID.randomUUID();
	private final UUID workspace = UUID.randomUUID();
	private final UUID repository = UUID.randomUUID();
	private final UUID jobId = UUID.randomUUID();
	private final AnalysisJobEntity job = new AnalysisJobEntity(jobId, tenant, workspace, repository, "external",
			"PULL_REQUEST", TARGET, "REVISION_COMPARISON", BASE, HEAD, null, "1", "COMPLETE", false, "attempt",
			NOW.plusSeconds(120), NOW);

	@Test
	void acceptedDiagnosticsPersistWithoutUpgradingCoverageAndReplayKeepsFirstResult() {
		var writer = writer();
		var receipt = receipt(NOW.plusSeconds(60));
		var outcome = writer.applyResult(command(receipt, projection("STRUCTURAL_VERIFIED")));

		assertEquals(ApplyResultStatus.APPLIED_CURRENT, outcome.status());
		assertFalse(outcome.coverageCheckpointEligible());
		var persisted = JSON.readTree(job.getSafeDiagnostics()).get(0);
		assertEquals("JS_AST_PROJECTION", persisted.path("code").asString());
		assertEquals(HEAD, persisted.path("headSha").asString());
		assertEquals("INCOMPLETE", persisted.path("behavioralEvidence").asString());
		assertFalse(JSON.readTree(job.getCoverageSummary()).path("completeCoverage").asBoolean());

		var replay = writer.applyResult(command(receipt, projection("INCOMPLETE")));
		assertEquals(ApplyResultStatus.IDEMPOTENT_REPLAY, replay.status());
		assertEquals(persisted, JSON.readTree(job.getSafeDiagnostics()).get(0));
	}

	@Test
	void expiredCurrentnessReceiptDoesNotExposeProjection() {
		var outcome = writer().applyResult(command(receipt(NOW), projection("STRUCTURAL_VERIFIED")));
		assertEquals(ApplyResultStatus.DEFERRED_UNKNOWN_CURRENTNESS, outcome.status());
		assertTrueArrayIsEmpty();
	}

	private void assertTrueArrayIsEmpty() {
		var diagnostics = JSON.readTree(job.getSafeDiagnostics());
		assertEquals(JSON.createArrayNode(), diagnostics);
	}

	private AnalysisResultWriterServiceImpl writer() {
		var jobs = mock(AnalysisJobRepository.class);
		when(jobs.findForUpdateByExternalKey(tenant, "external")).thenReturn(Optional.of(job));
		var tenantContext = mock(S03TenantContext.class);
		when(tenantContext.writeInTenant(eq(tenant), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
		var fences = mock(TargetAnalysisFenceRepository.class);
		var fence = mock(TargetAnalysisFenceEntity.class);
		when(fence.acceptsRevision(1)).thenReturn(true);
		when(fences.findForUpdateByTarget(tenant, repository, "PULL_REQUEST", TARGET)).thenReturn(Optional.of(fence));
		return new AnalysisResultWriterServiceImpl(tenantContext, jobs, fences, mock(DriftIssueRepository.class),
				mock(AnalysisFindingRepository.class), mock(DriftEvidenceRepository.class), mock(JdbcTemplate.class),
				JSON, Clock.fixed(NOW, ZoneOffset.UTC));
	}

	private ValidationReceipt receipt(Instant expires) {
		return new ValidationReceipt(UUID.randomUUID(), tenant, repository, TargetKind.PULL_REQUEST, TARGET, HEAD,
				"1", 1, Optional.empty(), NOW.minusSeconds(1), expires);
	}

	private PersistAnalysisCommand command(ValidationReceipt receipt, JavaScriptProjectionDiagnostic diagnostic) {
		var ctx = new AssessmentContext(tenant.toString(), workspace.toString(), repository.toString(),
				TargetKind.PULL_REQUEST, TARGET, "external", "attempt", Optional.of("1"), HEAD, Optional.of(BASE),
				Intent.REVISION_COMPARISON, ScopeCompleteness.COMPLETE, false, Optional.empty());
		return new PersistAnalysisCommand(new AuthorizedJobWriteContext(jobId, NOW.plusSeconds(120), ctx, true),
				new CurrentnessProof(CurrentnessReceiptState.CURRENT, Optional.of(receipt), Optional.empty()),
				new EvidenceResult(EvidenceStatus.PARTIAL, Optional.empty(), Optional.empty(),
						Optional.of(new Coverage(1, 0, 1, false)), List.of(), List.of()),
				NOW, false, null, diagnostic);
	}

	private static JavaScriptProjectionDiagnostic projection(String status) {
		return new JavaScriptProjectionDiagnostic("JS_AST_PROJECTION", BASE, HEAD, 1, 1, 1, status,
				"INCOMPLETE", List.of());
	}
}
