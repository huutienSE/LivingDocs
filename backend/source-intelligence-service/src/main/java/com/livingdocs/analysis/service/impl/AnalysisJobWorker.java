package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.adapter.S02TargetRefCodec;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.AnalysisPersistenceModels.StaleAttemptException;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Target;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessCheckRequest;
import com.livingdocs.analysis.port.SourceAuthorityPort.CurrentnessVerdict;
import com.livingdocs.analysis.repository.AnalysisWorkerStore;
import com.livingdocs.analysis.repository.AnalysisWorkerStore.Claim;
import com.livingdocs.analysis.repository.AnalysisWorkerStore.Disposition;
import com.livingdocs.analysis.service.DriftAnalysisOrchestratorService;
import com.livingdocs.analysis.service.DriftAnalysisOrchestratorService.AnalyzeTargetCommand;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@Slf4j
@ConditionalOnProperty(name = "livingdocs.s03.worker.enabled", havingValue = "true")
public class AnalysisJobWorker {
    private final AnalysisWorkerStore jobs;
    private final C2SnapshotClient sourceClient;
    private final SourceAuthorityPort authority;
    private final DriftAnalysisOrchestratorService analysis;
    private final MeterRegistry metrics;
    private final int leaseSeconds;
    private final int maxAttempts;

    public AnalysisJobWorker(AnalysisWorkerStore jobs, C2SnapshotClient sourceClient,
                             SourceAuthorityPort authority, DriftAnalysisOrchestratorService analysis,
                             MeterRegistry metrics, @Value("${livingdocs.s03.worker.lease-seconds:300}") int leaseSeconds,
                             @Value("${livingdocs.s03.worker.max-attempts:4}") int maxAttempts) {
        if (leaseSeconds < 1 || leaseSeconds > 900 || maxAttempts < 1 || maxAttempts > 20) {
            throw new IllegalArgumentException("S03 worker lease or attempt limit is invalid");
        }
        sourceClient.readWorkloadSecret();
        this.jobs = jobs;
        this.sourceClient = sourceClient;
        this.authority = authority;
        this.analysis = analysis;
        this.metrics = metrics;
        this.leaseSeconds = leaseSeconds;
        this.maxAttempts = maxAttempts;
    }

    @Scheduled(fixedDelayString = "${livingdocs.s03.worker.poll-delay:1000}")
    public void runOnce() {
        jobs.claim(leaseSeconds, maxAttempts).ifPresent(this::execute);
    }

    private void execute(Claim claim) {
        try (var ignored = MDC.putCloseable("correlationId", claim.correlationId().toString())) {
            log.info("S03 worker claimed jobId={} attemptId={} correlationId={}",
                    claim.jobId(), claim.attemptId(), claim.correlationId());
            try {
                analyze(claim);
            } catch (StaleAttemptException stale) {
                metrics.counter("livingdocs.s03.worker.outcomes", "status", "lease_lost").increment();
            } catch (DependencyFailure failure) {
                switch (failure.getOutcome()) {
                    case DENIED -> finish(claim, Disposition.FAILED, "SOURCE_SCOPE_DENIED");
                    case STALE -> finish(claim, Disposition.STALE, "SOURCE_STALE");
                    default -> finish(claim, Disposition.RETRY, "SOURCE_UNAVAILABLE");
                }
            } catch (RuntimeException failure) {
                // Exception messages from dependencies may contain source or response fragments.
                log.warn("S03 worker failed jobId={} attemptId={} failureType={}",
                        claim.jobId(), claim.attemptId(), failure.getClass().getSimpleName());
                finish(claim, Disposition.RETRY, "WORKER_EXECUTION_FAILED");
            }
        }
    }

    private void analyze(Claim claim) {
        TargetKind kind = TargetKind.valueOf(claim.targetKind());
        var wire = S02TargetRefCodec.toS02Wire(kind, claim.targetRef());
        var target = new Target(claim.tenantId(), claim.workspaceId(), claim.repositoryId(),
                wire.targetKind(), wire.targetRef(), claim.baseSha(), claim.headSha());
        var snapshot = sourceClient.resolve(target);
        if (!Objects.equals(claim.tenantId(), snapshot.getTenantId())
                || !Objects.equals(claim.workspaceId(), snapshot.getWorkspaceId())
                || !Objects.equals(claim.repositoryId(), snapshot.getRepositoryConnectionId())
                || !Objects.equals(wire.targetKind(), snapshot.getTargetKind())
                || !Objects.equals(wire.targetRef(), snapshot.getTargetRef())
                || snapshot.getConfigRevision() == null || snapshot.getConfigRevision().isBlank()) {
            finish(claim, Disposition.RETRY, "SOURCE_SNAPSHOT_INVALID");
            return;
        }
        if (!"PRESENT".equals(snapshot.getTargetState())
                || !Objects.equals(claim.headSha(), snapshot.getResolvedSha())
                || !Objects.equals(claim.authority().targetGeneration(), snapshot.getTargetGeneration())
                || !Objects.equals(claim.authority().providerRepositoryId(), snapshot.getBaseRepositoryId())
                || !Objects.equals(claim.authority().sourceRepositoryId(), snapshot.getSourceRepositoryId())
                || (claim.config() != null && !claim.config().equals(snapshot.getConfigRevision()))) {
            finish(claim, Disposition.STALE, "SOURCE_EVENT_NOT_CURRENT");
            return;
        }
        var expected = claim.authority();
        if (kind == TargetKind.PULL_REQUEST) {
            if (!Objects.equals(expected.prBaseSha(), snapshot.getBaseSha())
                    || !Objects.equals(expected.prBaseRef(), snapshot.getBaseRef())) {
                finish(claim, Disposition.STALE, "PR_BASE_CHANGED");
                return;
            }
            if (snapshot.getMergeBaseSha() == null || !snapshot.getMergeBaseSha().matches("(?!0{40})[0-9a-f]{40}")) {
                finish(claim, Disposition.RETRY, "PR_MERGE_BASE_UNVERIFIED");
                return;
            }
            expected = expected.withMergeBase(snapshot.getMergeBaseSha());
        }
        String config = snapshot.getConfigRevision();
        if (!jobs.pinConfig(claim, config)) return;

        if (claim.baseSha() == null) {
            var receipt = authority.validateCurrentness(new CurrentnessCheckRequest(claim.tenantId(),
                    claim.workspaceId(), claim.repositoryId(), kind, claim.targetRef(), claim.headSha(), config, expected));
            if (receipt.verdict() == CurrentnessVerdict.CURRENT && receipt.receipt().isPresent()) {
                finish(claim, Disposition.INITIAL, "INITIAL_SNAPSHOT_BASELINE_UNAVAILABLE");
            } else if (receipt.verdict() == CurrentnessVerdict.STALE) {
                finish(claim, Disposition.STALE, "SOURCE_EVENT_NOT_CURRENT");
            } else if (receipt.verdict() == CurrentnessVerdict.DENIED) {
                finish(claim, Disposition.FAILED, "SOURCE_SCOPE_DENIED");
            } else {
                finish(claim, Disposition.RETRY, "SOURCE_AUTHORITY_UNAVAILABLE");
            }
            return;
        }

        var outcome = analysis.executeAnalysis(new AnalyzeTargetCommand(claim.jobId(), "workload:s03",
                claim.tenantId(), claim.workspaceId(), claim.repositoryId(), claim.externalKey(), claim.attemptId(),
                claim.leaseExpiresAt(), kind, claim.targetRef(), Intent.REVISION_COMPARISON,
                Optional.of(claim.baseSha()), claim.headSha(), config, false, List.of(), false,
                Duration.ofSeconds(10), Optional.empty(), Optional.empty(), expected));
        switch (outcome.status()) {
            case APPLIED_CURRENT, IDEMPOTENT_REPLAY ->
                    metrics.counter("livingdocs.s03.worker.outcomes", "status", "completed").increment();
            case SUPPRESSED_STALE -> finish(claim, Disposition.STALE, "SOURCE_EVENT_NOT_CURRENT");
            case DENIED_SCOPE -> finish(claim, Disposition.FAILED, "WORKER_SCOPE_DENIED");
            case FAILED_CONTRACT_VIOLATION -> finish(claim, Disposition.FAILED, "ANALYSIS_CONTRACT_VIOLATION");
            case DEFERRED_UNKNOWN_CURRENTNESS, BLOCKED_DEPENDENCY_UNAVAILABLE ->
                    finish(claim, Disposition.RETRY, "ANALYSIS_DEPENDENCY_UNAVAILABLE");
        }
    }

    private void finish(Claim claim, Disposition disposition, String diagnostic) {
        int retrySeconds = disposition == Disposition.RETRY ? Math.min(60, 1 << Math.min(6, claim.attemptCount())) : 0;
        if (disposition == Disposition.RETRY && claim.attemptCount() >= maxAttempts) {
            disposition = Disposition.FAILED;
            retrySeconds = 0;
        }
        jobs.finish(claim, disposition, diagnostic, retrySeconds);
        metrics.counter("livingdocs.s03.worker.outcomes", "status", disposition.name()).increment();
    }
}
