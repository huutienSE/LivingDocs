package com.livingdocs.analysis.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.livingdocs.analysis.adapter.JavaScriptProjectionAdapter;
import com.livingdocs.analysis.ast.SourceInput;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.SnapshotRef;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.ApplyResultStatus;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptProjectionDiagnostic;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.PersistAnalysisCommand;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.PersistAnalysisOutcome;
import com.livingdocs.analysis.port.DocumentMappingPort;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupResult;
import com.livingdocs.analysis.port.DocumentMappingPort.MappingLookupStatus;
import com.livingdocs.analysis.port.ScopeAuthorizationPort;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.AuthorizationDecision;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.DecisionStatus;
import com.livingdocs.analysis.port.SemanticAssessmentPort;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessVerdict;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolutionStatus;
import com.livingdocs.analysis.port.SourceAuthorityPort.ResolvedSnapshotsResult;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotPair;
import com.livingdocs.analysis.port.SourceAuthorityPort.ValidationReceipt;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
import com.livingdocs.analysis.repository.AnalysisJobRepository;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.DriftAnalysisOrchestratorService.AnalyzeTargetCommand;
import com.livingdocs.analysis.service.DriftAnalysisOrchestratorService.OrchestrationStatus;
import com.livingdocs.analysis.service.impl.DriftAnalysisOrchestratorServiceImpl;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.json.JsonMapper;

class DriftAnalysisOrchestratorProjectionTest {
	@Test void onlyOfficialModeAdmitsTrackedBehavior() {
		for (var mode : com.livingdocs.analysis.model.ControlledDraftWorkflow.BehaviorMode.values()) {
			assertEquals(mode.name().equals("OFFICIAL_ENABLED"), mode.admits(TargetKind.TRACKED_BRANCH));
			assertEquals(!mode.name().equals("OFF"), mode.admits(TargetKind.PULL_REQUEST));
		}
	}

	private static final String BASE = "a".repeat(40);
	private static final String HEAD = "b".repeat(40);
	private static final String TARGET = "refs/pull/4/head";
	private static final String CONFIG = "1";
	private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");
	private final UUID tenant = UUID.randomUUID();
	private final UUID workspace = UUID.randomUUID();
	private final UUID repository = UUID.randomUUID();
	private final UUID job = UUID.randomUUID();
	private final SourceAuthorityPort source = mock(SourceAuthorityPort.class);
	private final JavaScriptProjectionAdapter projection = mock(JavaScriptProjectionAdapter.class);
	private final AnalysisResultWriterService writer = mock(AnalysisResultWriterService.class);

	@Test
	void unpinnedSnapshotNeverReachesParserOrWriter() {
		var service = orchestrator();
		when(source.resolveSnapshots(any())).thenReturn(snapshots("c".repeat(40)));

		var result = service.executeAnalysis(command());

		assertEquals("UNPINNED_OR_WRONG_SNAPSHOT_SHA", result.diagnosticReason().orElseThrow());
		verifyNoInteractions(projection, writer);
	}

	@Test
	void projectionUsesPinnedPairAndWriterOnlyAfterSecondCurrentnessCheck() {
		var service = orchestrator();
		var snapshot = snapshots(HEAD);
		when(source.resolveSnapshots(any())).thenReturn(snapshot);
		var diagnostic = new JavaScriptProjectionDiagnostic(
				"JS_AST_PROJECTION", BASE, HEAD, 1, 1, 1, "STRUCTURAL_VERIFIED", "INCOMPLETE", List.of());
		when(projection.project(BASE, HEAD, snapshot)).thenReturn(diagnostic);
		when(writer.applyResult(any())).thenReturn(new PersistAnalysisOutcome(
				ApplyResultStatus.APPLIED_CURRENT, tenant, job, null, null, null, 0, 0, 0, 0, 0, false));

		var result = service.executeAnalysis(command());

		assertEquals(OrchestrationStatus.APPLIED_CURRENT, result.status());
		var order = inOrder(source, projection, writer);
		var command = ArgumentCaptor.forClass(PersistAnalysisCommand.class);
		order.verify(source).validateCurrentness(any());
		order.verify(source).resolveSnapshots(any());
		order.verify(projection).project(BASE, HEAD, snapshot);
		order.verify(source).validateCurrentness(any());
		order.verify(writer).applyResult(command.capture());
		assertSame(diagnostic, command.getValue().javaScriptProjection());
		assertEquals(Optional.empty(), Optional.ofNullable(command.getValue().controlledDraft()));
	}

	@Test
	void structuralCoverageCannotPromoteUnboundOrMissingEvidence() {
		var projection = new JavaScriptProjectionDiagnostic("JS_AST_PROJECTION", BASE, HEAD,
				1, 1, 1, "STRUCTURAL_VERIFIED", "INCOMPLETE", List.of());
		assertSame(projection, projection.forSeed(null));
		assertSame(projection, projection.forSeed(new com.livingdocs.analysis.model.ControlledDraftWorkflow.Seed(
				null, List.of(), "BEHAVIOR_DOCUMENT_BINDING_UNVERIFIED")));
	}

	private DriftAnalysisOrchestratorServiceImpl orchestrator() {
		var auth = mock(ScopeAuthorizationPort.class);
		when(auth.verifyWorkerScope(any())).thenReturn(
				new AuthorizationDecision(DecisionStatus.AUTHORIZED, Optional.empty(), Optional.of(1L)));
		when(source.validateCurrentness(any())).thenReturn(new CurrentnessCheckResult(CurrentnessVerdict.CURRENT,
				Optional.of(new ValidationReceipt(UUID.randomUUID(), tenant, repository, TargetKind.PULL_REQUEST,
						TARGET, HEAD, CONFIG, 1, Optional.empty(), NOW, NOW.plusSeconds(60))), Optional.empty()));
		var mapping = mock(DocumentMappingPort.class);
		when(mapping.lookupBySourceKeys(any())).thenReturn(new MappingLookupResult(
				MappingLookupStatus.COMPLETE, List.of(), Optional.empty()));
		var tenantContext = mock(S03TenantContext.class);
		when(tenantContext.readInTenant(eq(tenant), any())).thenAnswer(call -> call.<Supplier<?>>getArgument(1).get());
		var jobs = mock(AnalysisJobRepository.class);
		when(jobs.findScopedByExternalKey(tenant, "external")).thenReturn(Optional.empty());
		return new DriftAnalysisOrchestratorServiceImpl(auth, source, mapping, mock(SemanticAssessmentPort.class),
				writer, tenantContext, jobs, mock(AnalysisFindingRepository.class), JsonMapper.builder().build(),
				Clock.fixed(NOW, ZoneOffset.UTC), projection);
	}

	private AnalyzeTargetCommand command() {
		return new AnalyzeTargetCommand(job, "s03", tenant, workspace, repository, "external", "attempt",
				NOW.plusSeconds(120), TargetKind.PULL_REQUEST, TARGET, Intent.REVISION_COMPARISON, Optional.of(BASE),
				HEAD, CONFIG, false, List.of(), false, Duration.ofSeconds(1), Optional.empty(), Optional.empty());
	}

	private ResolvedSnapshotsResult snapshots(String head) {
		String path = "src/invoice.js";
		return new ResolvedSnapshotsResult(ResolutionStatus.RESOLVED, Optional.empty(), List.of(new SnapshotPair(
				Optional.of(new Present(new SnapshotRef(repository.toString(), BASE), new SourceInput(path, "const a = 1;"))),
				new Present(new SnapshotRef(repository.toString(), head), new SourceInput(path, "const a = 2;")),
				Optional.empty())), List.of(), List.of(), Optional.empty());
	}
}
