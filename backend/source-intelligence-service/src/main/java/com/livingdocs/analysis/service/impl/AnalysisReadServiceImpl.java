package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.model.ControlledDraftWorkflow.Readback;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Scope;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository;
import com.livingdocs.analysis.adapter.S01UserAccessContextClient;
import com.livingdocs.analysis.adapter.S01UserAccessContextClient.AccessSnapshot;
import com.livingdocs.analysis.adapter.S01UserAccessContextClient.WorkspaceGrant;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisFindingView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobEvidenceView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobPageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.AnalysisJobView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftEvidenceListView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftEvidenceView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssuePageView;
import com.livingdocs.analysis.dto.response.S03ReadModels.DriftIssueView;
import com.livingdocs.analysis.dto.response.S03ReadModels.SourceBindingView;
import com.livingdocs.analysis.entity.AnalysisFindingEntity;
import com.livingdocs.analysis.entity.AnalysisJobEntity;
import com.livingdocs.analysis.entity.DriftEvidenceEntity;
import com.livingdocs.analysis.entity.DriftIssueEntity;
import com.livingdocs.analysis.exception.S03ApiException;
import com.livingdocs.analysis.exception.S03ErrorCode;
import com.livingdocs.analysis.port.ScopeAuthorizationPort;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.AuthorizationDecision;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.DecisionStatus;
import com.livingdocs.analysis.port.ScopeAuthorizationPort.UserScopeRequest;
import com.livingdocs.analysis.repository.AnalysisFindingRepository;
import com.livingdocs.analysis.repository.AnalysisJobRepository;
import com.livingdocs.analysis.repository.DriftEvidenceRepository;
import com.livingdocs.analysis.repository.DriftIssueRepository;
import com.livingdocs.analysis.security.S03TenantContext;
import com.livingdocs.analysis.service.AnalysisReadService;
import jakarta.persistence.criteria.Predicate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Service
public class AnalysisReadServiceImpl implements AnalysisReadService {

	private static final int MAX_PAGE_SIZE = 100;
	private static final String ACTION_ANALYSIS_READ = "ANALYSIS_READ";
	private static final String ACTION_DRIFT_READ = "DRIFT_READ";
	private static final Set<String> VALID_JOB_STATUSES = Set.of(
			"QUEUED", "CLAIMED", "COMPLETED", "SUPPRESSED", "FAILED", "RETRY_PENDING");
	private static final Set<String> VALID_ISSUE_STATES = Set.of(
			"DETECTED", "ANALYZED", "SUGGESTED", "RESOLVED", "DISMISSED");
	private static final Set<String> VALID_SEVERITIES = Set.of(
			"LOW", "MEDIUM", "HIGH", "CRITICAL");
	private static final Set<String> VALID_TARGET_KINDS = Set.of(
			"PULL_REQUEST", "TRACKED_BRANCH");

	private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
	private static final TypeReference<List<Map<String, Object>>> LIST_MAP_TYPE = new TypeReference<>() {};

	private final S01UserAccessContextClient accessContextClient;
	private final ScopeAuthorizationPort scopeAuthorizationPort;
	private final S03TenantContext tenantContext;
	private final AnalysisJobRepository jobRepository;
	private final AnalysisFindingRepository findingRepository;
	private final DriftIssueRepository issueRepository;
	private final DriftEvidenceRepository evidenceRepository;
	private final EvidenceLocationExtractor locationExtractor;
	private final JsonMapper jsonMapper;
	private ControlledDraftWorkRepository controlledDrafts;

	@Autowired
	public AnalysisReadServiceImpl(
			ObjectProvider<S01UserAccessContextClient> accessContextClientProvider,
			ObjectProvider<ScopeAuthorizationPort> scopeAuthorizationPortProvider,
			S03TenantContext tenantContext,
			AnalysisJobRepository jobRepository,
			AnalysisFindingRepository findingRepository,
			DriftIssueRepository issueRepository,
			DriftEvidenceRepository evidenceRepository,
			EvidenceLocationExtractor locationExtractor,
			JsonMapper jsonMapper) {
		this.accessContextClient = accessContextClientProvider.getIfAvailable();
		this.scopeAuthorizationPort = scopeAuthorizationPortProvider.getIfAvailable();
		this.tenantContext = Objects.requireNonNull(tenantContext, "tenantContext");
		this.jobRepository = Objects.requireNonNull(jobRepository, "jobRepository");
		this.findingRepository = Objects.requireNonNull(findingRepository, "findingRepository");
		this.issueRepository = Objects.requireNonNull(issueRepository, "issueRepository");
		this.evidenceRepository = Objects.requireNonNull(evidenceRepository, "evidenceRepository");
		this.locationExtractor = Objects.requireNonNull(locationExtractor, "locationExtractor");
		this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
	}

	@Autowired
	void setControlledDrafts(ControlledDraftWorkRepository controlledDrafts) {
		this.controlledDrafts = controlledDrafts;
	}

	@Override
	public AnalysisJobView getAnalysisJob(ReadActor actor, UUID jobId) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(jobId, "jobId");
		UUID tenantId = resolveTenantOrNotFound(actor, S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.");

		AnalysisJobEntity job = tenantContext.readInTenant(tenantId, () -> jobRepository
				.findScopedByJobId(tenantId, jobId)
				.orElseThrow(() -> notFound(S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.")));

		authorizeRepositoryScope(
				actor, tenantId, job.getWorkspaceId(), job.getRepositoryConnectionId(),
				ACTION_ANALYSIS_READ, S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.");
		return toJobView(job);
	}

	@Override
	public AnalysisJobPageView listAnalysisJobs(ReadActor actor, UUID repositoryId, int page, int size, String status) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(repositoryId, "repositoryId");
		Pageable pageable = toPageable(page, size, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.asc("jobId")));
		if (status != null && !VALID_JOB_STATUSES.contains(status)) {
			throw invalidRequest("Invalid status filter value.");
		}

		AccessSnapshot snapshot = readAccessSnapshot(actor);
		UUID tenantId = authorizeRepositoryFromSnapshot(actor, snapshot, repositoryId, ACTION_ANALYSIS_READ);

		Page<AnalysisJobEntity> result = tenantContext.readInTenant(tenantId, () -> {
			Specification<AnalysisJobEntity> spec = (root, query, cb) -> {
				List<Predicate> predicates = new ArrayList<>(3);
				predicates.add(cb.equal(root.get("tenantId"), tenantId));
				predicates.add(cb.equal(root.get("repositoryConnectionId"), repositoryId));
				if (status != null) {
					predicates.add(cb.equal(root.get("status"), status));
				}
				return cb.and(predicates.toArray(Predicate[]::new));
			};
			return jobRepository.findAll(spec, pageable);
		});

		List<AnalysisJobView> items = result.getContent().stream().map(this::toJobView).toList();
		return new AnalysisJobPageView(items, result.getNumber(), result.getSize(), result.getTotalElements());
	}

	@Override
	public AnalysisJobEvidenceView getAnalysisJobEvidence(ReadActor actor, UUID jobId) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(jobId, "jobId");
		UUID tenantId = resolveTenantOrNotFound(actor, S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.");

		AnalysisJobEntity job = tenantContext.readInTenant(tenantId, () -> jobRepository
				.findScopedByJobId(tenantId, jobId)
				.orElseThrow(() -> notFound(S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.")));

		authorizeRepositoryScope(
				actor, tenantId, job.getWorkspaceId(), job.getRepositoryConnectionId(),
				ACTION_ANALYSIS_READ, S03ErrorCode.ANALYSIS_JOB_NOT_FOUND, "Analysis job was not found.");

		List<AnalysisFindingEntity> findings = tenantContext.readInTenant(
				tenantId, () -> findingRepository.findScopedByJobId(tenantId, jobId));
		List<AnalysisFindingView> items = findings.stream().map(this::toFindingView).toList();
		return new AnalysisJobEvidenceView(job.getJobId(), job.getOverallOutcome(), job.getEvidenceStatus(), items, aiWorkflow(job));
	}

	@Override
	public DriftIssuePageView listDriftIssues(
			ReadActor actor,
			UUID repositoryId,
			int page,
			int size,
			String state,
			String severity,
			String targetKind) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(repositoryId, "repositoryId");
		Pageable pageable = toPageable(page, size, Sort.by(Sort.Order.desc("lastObservedAt"), Sort.Order.asc("driftIssueId")));
		if (state != null && !VALID_ISSUE_STATES.contains(state)) {
			throw invalidRequest("Invalid state filter value.");
		}
		if (severity != null && !VALID_SEVERITIES.contains(severity)) {
			throw invalidRequest("Invalid severity filter value.");
		}
		if (targetKind != null && !VALID_TARGET_KINDS.contains(targetKind)) {
			throw invalidRequest("Invalid targetKind filter value.");
		}

		AccessSnapshot snapshot = readAccessSnapshot(actor);
		UUID tenantId = authorizeRepositoryFromSnapshot(actor, snapshot, repositoryId, ACTION_DRIFT_READ);

		Page<DriftIssueEntity> result = tenantContext.readInTenant(tenantId, () -> {
			Specification<DriftIssueEntity> spec = (root, query, cb) -> {
				List<Predicate> predicates = new ArrayList<>(5);
				predicates.add(cb.equal(root.get("tenantId"), tenantId));
				predicates.add(cb.equal(root.get("repositoryConnectionId"), repositoryId));
				if (state != null) {
					predicates.add(cb.equal(root.get("state"), state));
				}
				if (severity != null) {
					predicates.add(cb.equal(root.get("severity"), severity));
				}
				if (targetKind != null) {
					predicates.add(cb.equal(root.get("targetKind"), targetKind));
				}
				return cb.and(predicates.toArray(Predicate[]::new));
			};
			return issueRepository.findAll(spec, pageable);
		});

		List<DriftIssueView> items = result.getContent().stream().map(AnalysisReadServiceImpl::toDriftIssueView).toList();
		return new DriftIssuePageView(items, result.getNumber(), result.getSize(), result.getTotalElements());
	}

	@Override
	public DriftIssueView getDriftIssue(ReadActor actor, UUID driftIssueId) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(driftIssueId, "driftIssueId");
		UUID tenantId = resolveTenantOrNotFound(actor, S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.");

		DriftIssueEntity issue = tenantContext.readInTenant(tenantId, () -> issueRepository
				.findScopedByIssueId(tenantId, driftIssueId)
				.orElseThrow(() -> notFound(S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.")));

		authorizeRepositoryScope(
				actor, tenantId, issue.getWorkspaceId(), issue.getRepositoryConnectionId(),
				ACTION_DRIFT_READ, S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.");
		return toDriftIssueView(issue);
	}

	@Override
	public DriftEvidenceListView getDriftIssueEvidence(ReadActor actor, UUID driftIssueId) {
		Objects.requireNonNull(actor, "actor");
		Objects.requireNonNull(driftIssueId, "driftIssueId");
		UUID tenantId = resolveTenantOrNotFound(actor, S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.");

		DriftIssueEntity issue = tenantContext.readInTenant(tenantId, () -> issueRepository
				.findScopedByIssueId(tenantId, driftIssueId)
				.orElseThrow(() -> notFound(S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.")));

		authorizeRepositoryScope(
				actor, tenantId, issue.getWorkspaceId(), issue.getRepositoryConnectionId(),
				ACTION_DRIFT_READ, S03ErrorCode.DRIFT_ISSUE_NOT_FOUND, "Drift issue was not found.");

		List<DriftEvidenceView> items = tenantContext.readInTenant(tenantId, () -> {
			List<DriftEvidenceEntity> evidenceList = evidenceRepository.findScopedByIssueId(tenantId, driftIssueId);
			if (evidenceList.isEmpty()) {
				return List.<DriftEvidenceView>of();
			}
			Set<UUID> findingIds = new LinkedHashSet<>();
			for (DriftEvidenceEntity ev : evidenceList) {
				if (ev.getFindingId() != null) {
					findingIds.add(ev.getFindingId());
				}
			}
			Map<UUID, AnalysisFindingEntity> findingsById = new LinkedHashMap<>();
			if (!findingIds.isEmpty()) {
				for (AnalysisFindingEntity f : findingRepository.findScopedByFindingIds(tenantId, findingIds)) {
					findingsById.put(f.getFindingId(), f);
				}
			}
			List<DriftEvidenceView> mapped = new ArrayList<>(evidenceList.size());
			for (DriftEvidenceEntity ev : evidenceList) {
				if ("DOCUMENT_PUBLISHED_RESOLVED".equals(ev.getObservationKind())) {
					mapped.add(new DriftEvidenceView(null, ev.getObservationKind(), ev.getEvaluatedTargetSha(),
							ev.getDocumentVersion(), ev.getDocumentBoundSha(), ev.getObservedAt(),
							"RESOLVED", "VERIFIED", ev.getObservationKind(), null));
					continue;
				}
				AnalysisFindingEntity finding = findingsById.get(ev.getFindingId());
				String impactOutcome = finding != null ? finding.getImpactOutcome() : "INCONCLUSIVE";
				String evidenceStatus = finding != null ? finding.getEvidenceStatus() : "PARTIAL";
				String primaryReason = finding != null ? finding.getPrimaryReason() : "FINDING_UNAVAILABLE";
				var location = finding != null ? locationExtractor.extract(finding.getEvidencePayload()) : null;
				mapped.add(new DriftEvidenceView(
						ev.getFindingId(),
						ev.getObservationKind(),
						ev.getEvaluatedTargetSha(),
						ev.getDocumentVersion(),
						ev.getDocumentBoundSha(),
						ev.getObservedAt(),
						impactOutcome,
						evidenceStatus,
						primaryReason,
						location));
			}
			return List.copyOf(mapped);
		});
		return new DriftEvidenceListView(issue.getDriftIssueId(), items);
	}

	private AccessSnapshot readAccessSnapshot(ReadActor actor) {
		if (accessContextClient == null || scopeAuthorizationPort == null) {
			throw new S03ApiException(
					S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE,
					"Authorization service is temporarily unavailable.");
		}
		return accessContextClient.read(actor.actorIdentityId(), actor.bearerToken(), actor.correlationId());
	}

	private UUID resolveTenantOrNotFound(ReadActor actor, S03ErrorCode notFoundCode, String message) {
		AccessSnapshot snapshot = readAccessSnapshot(actor);
		if (snapshot.tenantId() == null) {
			throw notFound(notFoundCode, message);
		}
		return snapshot.tenantId();
	}

	private UUID authorizeRepositoryFromSnapshot(
			ReadActor actor,
			AccessSnapshot snapshot,
			UUID repositoryId,
			String action) {
		UUID tenantId = snapshot.tenantId();
		if (tenantId == null) {
			throw notFound(S03ErrorCode.REPOSITORY_NOT_FOUND, "Repository was not found.");
		}
		UUID workspaceId = null;
		for (Map.Entry<UUID, WorkspaceGrant> entry : snapshot.workspaceGrants().entrySet()) {
			WorkspaceGrant grant = entry.getValue();
			if (grant.permissions().contains(action) && grant.repositoryIds().contains(repositoryId)) {
				workspaceId = entry.getKey();
				break;
			}
		}
		if (workspaceId == null) {
			throw notFound(S03ErrorCode.REPOSITORY_NOT_FOUND, "Repository was not found.");
		}
		authorizeRepositoryScope(
				actor, tenantId, workspaceId, repositoryId,
				action, S03ErrorCode.REPOSITORY_NOT_FOUND, "Repository was not found.");
		return tenantId;
	}

	private void authorizeRepositoryScope(
			ReadActor actor,
			UUID tenantId,
			UUID workspaceId,
			UUID repositoryId,
			String action,
			S03ErrorCode notFoundCode,
			String notFoundMessage) {
		if (scopeAuthorizationPort == null) {
			throw new S03ApiException(
					S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE,
					"Authorization service is temporarily unavailable.");
		}
		AuthorizationDecision decision = scopeAuthorizationPort.verifyUserScope(new UserScopeRequest(
				actor.actorIdentityId(),
				tenantId,
				workspaceId,
				repositoryId,
				action,
				Optional.of(actor.bearerToken()),
				Optional.ofNullable(actor.correlationId())));
		if (decision.isAuthorized()) {
			return;
		}
		if (decision.status() == DecisionStatus.DENIED) {
			if ("UNAUTHENTICATED".equals(decision.denyReasonCode().orElse(""))) {
				throw new S03ApiException(S03ErrorCode.UNAUTHENTICATED, "A valid access token is required.");
			}
			throw notFound(notFoundCode, notFoundMessage);
		}
		throw new S03ApiException(
				S03ErrorCode.AUTHORIZATION_SERVICE_UNAVAILABLE,
				"Authorization service is temporarily unavailable.");
	}

	private AnalysisJobView toJobView(AnalysisJobEntity job) {
		return new AnalysisJobView(
				job.getJobId(),
				job.getRepositoryConnectionId(),
				job.getWorkspaceId(),
				new SourceBindingView(
						job.getRepositoryConnectionId(),
						job.getTargetKind(),
						job.getTargetRef(),
						job.getAuthoritativeTargetSha(),
						job.getComparisonBeforeSha()),
				job.getComparisonIntent(),
				job.getStatus(),
				job.getResultDisposition(),
				job.getProcessingStatus(),
				job.getOverallOutcome(),
				job.getEvidenceStatus(),
				parseJsonMap(job.getCoverageSummary()),
				parseJsonList(job.getSafeDiagnostics()),
				job.getCreatedAt(),
				job.getUpdatedAt(),
				aiWorkflow(job));
	}

	private Readback aiWorkflow(AnalysisJobEntity job) {
		if (controlledDrafts == null) return null;
		var scope = new Scope(job.getTenantId(), job.getWorkspaceId(), job.getRepositoryConnectionId());
		return tenantContext.readInTenant(job.getTenantId(), () -> controlledDrafts.readback(scope, job.getJobId()));
	}

	private AnalysisFindingView toFindingView(AnalysisFindingEntity finding) {
		return new AnalysisFindingView(
				finding.getFindingId(),
				finding.getDriftIssueId(),
				finding.getUnitDisposition(),
				finding.getImpactOutcome(),
				finding.getDriftClassification(),
				finding.getSeverityStatus(),
				finding.getSeverity(),
				finding.getIssueAdmission(),
				finding.getPrimaryReason(),
				finding.getEvidenceStatus(),
				locationExtractor.extract(finding.getEvidencePayload()));
	}

	private static DriftIssueView toDriftIssueView(DriftIssueEntity issue) {
		return new DriftIssueView(
				issue.getDriftIssueId(),
				issue.getRepositoryConnectionId(),
				issue.getWorkspaceId(),
				issue.getTargetKind(),
				issue.getTargetRef(),
				issue.getDocumentId(),
				issue.getDocumentVersion(),
				issue.getDriftClassification(),
				issue.getSeverityStatus(),
				issue.getSeverity(),
				issue.getState(),
				issue.getOpenedAtSha(),
				issue.getLastObservedSha(),
				issue.getLastConsistentSha(),
				issue.getLastObservedAt(),
				issue.isRevertObserved());
	}

	private Map<String, Object> parseJsonMap(String json) {
		if (json == null || json.isBlank()) {
			return Map.of();
		}
		try {
			Map<String, Object> parsed = jsonMapper.readValue(json, MAP_TYPE);
			return parsed != null ? parsed : Map.of();
		} catch (RuntimeException ignored) {
			return Map.of();
		}
	}

	private List<Map<String, Object>> parseJsonList(String json) {
		if (json == null || json.isBlank()) {
			return List.of();
		}
		try {
			List<Map<String, Object>> parsed = jsonMapper.readValue(json, LIST_MAP_TYPE);
			return parsed != null ? parsed : List.of();
		} catch (RuntimeException ignored) {
			return List.of();
		}
	}

	private static Pageable toPageable(int page, int size, Sort sort) {
		if (page < 0 || size < 1) {
			throw invalidRequest("page must be >= 0 and size must be >= 1.");
		}
		return PageRequest.of(page, Math.min(size, MAX_PAGE_SIZE), sort);
	}

	private static S03ApiException invalidRequest(String detail) {
		return new S03ApiException(S03ErrorCode.INVALID_REQUEST, detail);
	}

	private static S03ApiException notFound(S03ErrorCode code, String detail) {
		return new S03ApiException(code, detail);
	}
}
