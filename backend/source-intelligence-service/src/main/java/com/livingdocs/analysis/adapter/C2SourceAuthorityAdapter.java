package com.livingdocs.analysis.adapter;

import com.livingdocs.analysis.adapter.S02TargetRefCodec.CanonicalTarget;
import com.livingdocs.analysis.adapter.S02TargetRefCodec.S02WireTarget;
import com.livingdocs.analysis.ast.SourceInput;
import com.livingdocs.analysis.client.C2HttpModels.Blob;
import com.livingdocs.analysis.client.C2HttpModels.BlobMetadata;
import com.livingdocs.analysis.client.C2HttpModels.ContentPage;
import com.livingdocs.analysis.client.C2HttpModels.ManifestFile;
import com.livingdocs.analysis.client.C2HttpModels.Snapshot;
import com.livingdocs.analysis.client.C2HttpModels.ValidationReceiptDto;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.diff.StructuralDiff.SidePresence;
import com.livingdocs.analysis.diff.StructuralDiff.SideRole;
import com.livingdocs.analysis.diff.StructuralDiff.SnapshotProvenance;
import com.livingdocs.analysis.diff.StructuralDiffInput.Absent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Intent;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.Side;
import com.livingdocs.analysis.diff.StructuralDiffInput.SnapshotRef;
import com.livingdocs.analysis.diff.StructuralDiffInput.Unavailable;
import com.livingdocs.analysis.evidence.SourceEvidenceMapper.SnapshotProof;
import com.livingdocs.analysis.impact.ImpactClassifier.ScopeManifestRef;
import com.livingdocs.analysis.impact.ImpactClassifier.TargetKind;
import com.livingdocs.analysis.model.C2Models.DependencyFailure;
import com.livingdocs.analysis.model.C2Models.Outcome;
import com.livingdocs.analysis.model.C2Models.Target;
import com.livingdocs.analysis.port.SourceAuthorityPort;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Live {@link SourceAuthorityPort} backed by S02 (API-069 / API-070 / API-071) via {@link C2SnapshotClient}.
 * Translates S03/S02 target kinds/refs (Lệch #1) and fails closed on unpinned, partial, or stale observations.
 */
@Component
@ConditionalOnProperty(name = "livingdocs.c2.enabled", havingValue = "true")
public class C2SourceAuthorityAdapter implements SourceAuthorityPort {

	private static final Set<String> SUPPORTED_FILE_STATUSES = Set.of(
			"added", "removed", "modified", "renamed", "copied", "changed");

	private final C2SnapshotClient c2Client;
	private final Clock clock;

	@Autowired
	public C2SourceAuthorityAdapter(C2SnapshotClient c2Client) {
		this(c2Client, Clock.systemUTC());
	}

	public C2SourceAuthorityAdapter(C2SnapshotClient c2Client, Clock clock) {
		this.c2Client = Objects.requireNonNull(c2Client, "c2Client");
		this.clock = Objects.requireNonNull(clock, "clock");
	}

	@Override
	public CurrentnessCheckResult validateCurrentness(CurrentnessCheckRequest request) {
		Objects.requireNonNull(request, "request");
		S02WireTarget wireTarget;
		try {
			wireTarget = S02TargetRefCodec.toS02Wire(request.targetKind(), request.targetRef());
		} catch (IllegalArgumentException invalid) {
			return new CurrentnessCheckResult(CurrentnessVerdict.DENIED, Optional.empty(), Optional.of("INVALID_TARGET_REF"));
		}

		Target target = new Target(
				request.tenantId(),
				request.workspaceId(),
				request.repositoryConnectionId(),
				wireTarget.targetKind(),
				wireTarget.targetRef(),
				null,
				request.targetSha());
		try {
			ValidationReceiptDto dto = request.eventAuthority() == null
                    ? c2Client.validate(target, request.targetSha(), request.configRevision())
                    : c2Client.validate(target, request.targetSha(), request.configRevision(), request.eventAuthority());
			return mapValidationReceipt(request, dto);
		} catch (DependencyFailure failure) {
			return mapValidationFailure(failure);
		}
	}

	@Override
	public ResolvedSnapshotsResult resolveSnapshots(SnapshotResolutionRequest request) {
		Objects.requireNonNull(request, "request");
		S02WireTarget wireTarget;
		try {
			wireTarget = S02TargetRefCodec.toS02Wire(request.targetKind(), request.targetRef());
		} catch (IllegalArgumentException invalid) {
			return new ResolvedSnapshotsResult(
					ResolutionStatus.DENIED, Optional.empty(), List.of(), List.of(), List.of(),
					Optional.of("INVALID_TARGET_REF"));
		}

		if (request.intent() == Intent.REVISION_COMPARISON && request.comparisonBeforeSha().isEmpty()) {
			return new ResolvedSnapshotsResult(
					ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
					Optional.of("MISSING_COMPARISON_BEFORE_SHA"));
		}

		Target target = new Target(
				request.tenantId(),
				request.workspaceId(),
				request.repositoryConnectionId(),
				wireTarget.targetKind(),
				wireTarget.targetRef(),
				request.comparisonBeforeSha().orElse(null),
				request.authoritativeTargetSha());
		try {
			Snapshot snapshot = c2Client.resolve(target);
			String snapshotProblem = validateResolvedSnapshot(request, snapshot);
			if (snapshotProblem != null) {
				return new ResolvedSnapshotsResult(
						ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
						Optional.of(snapshotProblem));
			}

			String repoStr = request.repositoryConnectionId().toString();
			String afterSha = request.authoritativeTargetSha();
			SnapshotRef afterRef = new SnapshotRef(repoStr, afterSha);
			Optional<String> comparisonSha = request.eventAuthority() != null
                    && request.targetKind() == TargetKind.PULL_REQUEST
                    ? Optional.of(request.eventAuthority().prMergeBaseSha()) : request.comparisonBeforeSha();
            Optional<SnapshotRef> beforeRefOpt = comparisonSha.map(sha -> new SnapshotRef(repoStr, sha));

			List<SnapshotPair> pairs = new ArrayList<>();
			List<SnapshotProof> proofs = new ArrayList<>();
			Set<String> seenFiles = new HashSet<>();
			Integer expectedTotal = null;
			boolean manifestComplete = true;
			boolean finishedAllPages = false;

			for (int page = 0; page < c2Client.maxPages(); page++) {
				ContentPage manifest = c2Client.manifest(target, snapshot, page);
				if (!isValidContentPage(request, snapshot, manifest, page)) {
					return new ResolvedSnapshotsResult(
							ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
							Optional.of("S02_MANIFEST_CONTRACT_MISMATCH"));
				}
				manifestComplete &= "COMPLETE".equals(manifest.getCompleteness());
				if (expectedTotal == null) {
					expectedTotal = manifest.getTotalFiles();
				} else if (!expectedTotal.equals(manifest.getTotalFiles())) {
					return new ResolvedSnapshotsResult(
							ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
							Optional.of("S02_MANIFEST_TOTAL_DRIFT"));
				}

				for (ManifestFile file : manifest.getFiles()) {
					if (!isValidManifestFile(file) || !seenFiles.add(file.getPath())) {
						return new ResolvedSnapshotsResult(
								ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
								Optional.of("S02_MANIFEST_FILE_INVALID"));
					}
					PairOutcome built = buildPairForFile(request, target, snapshot, file, beforeRefOpt, afterRef);
					manifestComplete &= built.complete();
					pairs.add(built.pair());
					proofs.addAll(built.proofs());
				}

				if (seenFiles.size() > expectedTotal) {
					return new ResolvedSnapshotsResult(
							ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
							Optional.of("S02_MANIFEST_COUNT_EXCEEDED"));
				}
				if (!Boolean.TRUE.equals(manifest.getHasMore())) {
					if (seenFiles.size() == expectedTotal) {
						finishedAllPages = true;
					}
					break;
				}
			}

			if (!finishedAllPages) {
				return new ResolvedSnapshotsResult(
						ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
						Optional.of("S02_MANIFEST_INCOMPLETE_PAGINATION"));
			}

			// Re-resolve after reading all blobs so mid-flight changes cannot slip through.
			Snapshot endSnapshot = c2Client.resolve(target);
			if (!sameSnapshot(snapshot, endSnapshot)) {
				return new ResolvedSnapshotsResult(
						ResolutionStatus.UNAVAILABLE, Optional.empty(), List.of(), List.of(), List.of(),
						Optional.of("S02_SNAPSHOT_CHANGED_DURING_READ"));
			}

			Optional<ScopeManifestRef> scopeManifest;
			if (!manifestComplete && pairs.isEmpty()) {
				// Signal EMPTY_UNVERIFIED to M6.2 orchestrator when S02 reported partial completeness.
				scopeManifest = Optional.empty();
			} else {
				int reportedEligibleCount = manifestComplete
						? pairs.size()
						: Math.max(expectedTotal != null ? expectedTotal : 0, pairs.size() + 1);
				scopeManifest = Optional.of(new ScopeManifestRef(
						snapshot.getSnapshotFingerprint(),
						repoStr,
						request.targetKind(),
						request.targetRef(),
						request.intent(),
						comparisonSha,
						afterSha,
						reportedEligibleCount));
			}

			return new ResolvedSnapshotsResult(
					ResolutionStatus.RESOLVED,
					scopeManifest,
					pairs,
					proofs,
					List.of(),
					Optional.empty());
		} catch (DependencyFailure failure) {
			ResolutionStatus status = failure.getOutcome() == Outcome.DENIED
					? ResolutionStatus.DENIED
					: ResolutionStatus.UNAVAILABLE;
			return new ResolvedSnapshotsResult(
					status, Optional.empty(), List.of(), List.of(), List.of(),
					Optional.of(failure.getReasonCode() != null ? failure.getReasonCode() : "S02_" + failure.getOutcome().name()));
		}
	}

	private CurrentnessCheckResult mapValidationReceipt(CurrentnessCheckRequest request, ValidationReceiptDto dto) {
		if (dto == null
				|| !"PASS".equals(dto.getValidationStatus())
				|| !"CURRENT".equals(dto.getReason())
				|| dto.getValidationId() == null
				|| !Objects.equals(request.tenantId(), dto.getTenantId())
				|| !Objects.equals(request.workspaceId(), dto.getWorkspaceId())
				|| !Objects.equals(request.repositoryConnectionId(), dto.getRepositoryConnectionId())
				|| !request.targetSha().equals(dto.getValidatedHeadSha())
				|| !request.configRevision().equals(dto.getConfigRevision())
				|| dto.getCheckedAt() == null
				|| dto.getExpiresAt() == null
				|| !dto.getExpiresAt().isAfter(clock.instant())) {
			return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
					Optional.of("INVALID_VALIDATION_RECEIPT"));
		}
		CanonicalTarget canonical;
		try {
			canonical = S02TargetRefCodec.fromS02Wire(dto.getTargetKind(), dto.getTargetRef());
		} catch (IllegalArgumentException invalid) {
			return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
					Optional.of("INVALID_RECEIPT_TARGET"));
		}
		if (canonical.targetKind() != request.targetKind() || !canonical.targetRef().equals(request.targetRef())) {
			return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
					Optional.of("RECEIPT_TARGET_MISMATCH"));
		}
		long sourceRevision;
		try {
			sourceRevision = Long.parseLong(dto.getSourceRevision());
			if (sourceRevision < 0) {
				return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
						Optional.of("INVALID_SOURCE_REVISION"));
			}
		} catch (RuntimeException badRevision) {
			return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
					Optional.of("INVALID_SOURCE_REVISION"));
		}

        if (request.eventAuthority() != null && (!Boolean.TRUE.equals(dto.getEventAuthorityVerified())
                || sourceRevision != request.eventAuthority().targetGeneration())) {
            return new CurrentnessCheckResult(CurrentnessVerdict.UNKNOWN, Optional.empty(),
                    Optional.of("EVENT_AUTHORITY_PROOF_INVALID"));
        }
		ValidationReceipt receipt = new ValidationReceipt(
				dto.getValidationId(),
				dto.getTenantId(),
				dto.getRepositoryConnectionId(),
				canonical.targetKind(),
				canonical.targetRef(),
				dto.getValidatedHeadSha(),
				dto.getConfigRevision(),
				sourceRevision,
				Optional.empty(),
				dto.getCheckedAt(),
				dto.getExpiresAt());
		return new CurrentnessCheckResult(CurrentnessVerdict.CURRENT, Optional.of(receipt), Optional.empty());
	}

	private static CurrentnessCheckResult mapValidationFailure(DependencyFailure failure) {
		String reason = failure.getReasonCode();
		if (failure.getOutcome() == Outcome.DENIED || "UNKNOWN_CONNECTION".equals(reason)) {
			return new CurrentnessCheckResult(
					CurrentnessVerdict.DENIED, Optional.empty(),
					Optional.of(reason != null ? reason : "SOURCE_VALIDATION_DENIED"));
		}
		if (failure.getOutcome() == Outcome.STALE) {
			return new CurrentnessCheckResult(
					CurrentnessVerdict.STALE, Optional.empty(),
					Optional.of(reason != null ? reason : "SOURCE_STALE"));
		}
		return new CurrentnessCheckResult(
				CurrentnessVerdict.UNKNOWN, Optional.empty(),
				Optional.of(reason != null ? reason : "SOURCE_VALIDATION_UNAVAILABLE"));
	}

	private String validateResolvedSnapshot(SnapshotResolutionRequest request, Snapshot snapshot) {
		if (snapshot == null
				|| !Objects.equals(request.tenantId(), snapshot.getTenantId())
				|| !Objects.equals(request.workspaceId(), snapshot.getWorkspaceId())
				|| !Objects.equals(request.repositoryConnectionId(), snapshot.getRepositoryConnectionId())
				|| !"PRESENT".equals(snapshot.getTargetState())
				|| !request.authoritativeTargetSha().equalsIgnoreCase(Objects.toString(snapshot.getResolvedSha(), ""))
				|| !request.configRevision().equals(snapshot.getConfigRevision())
				|| !isHex64(snapshot.getSnapshotFingerprint())) {
			return "S02_SNAPSHOT_CONTRACT_MISMATCH";
		}
		CanonicalTarget canonical;
		try {
			canonical = S02TargetRefCodec.fromS02Wire(snapshot.getTargetKind(), snapshot.getTargetRef());
		} catch (IllegalArgumentException invalid) {
			return "S02_SNAPSHOT_TARGET_INVALID";
		}
		if (canonical.targetKind() != request.targetKind() || !canonical.targetRef().equals(request.targetRef())) {
			return "S02_SNAPSHOT_TARGET_MISMATCH";
		}
        if (request.eventAuthority() != null
                && (!Objects.equals(request.eventAuthority().targetGeneration(), snapshot.getTargetGeneration())
                    || !Objects.equals(request.eventAuthority().providerRepositoryId(), snapshot.getBaseRepositoryId())
                    || !Objects.equals(request.eventAuthority().sourceRepositoryId(), snapshot.getSourceRepositoryId())
                    || (request.targetKind() == TargetKind.PULL_REQUEST
                        && !Objects.equals(request.eventAuthority().prMergeBaseSha(), snapshot.getMergeBaseSha())))) {
            return "S02_EVENT_SNAPSHOT_MISMATCH";
        }
		if (request.targetKind() == TargetKind.PULL_REQUEST && request.comparisonBeforeSha().isPresent()) {
			// C1 pins the PR base tip and its independently verified merge base. For a direct
			// comparison S02 serves bytes from the merge base, so it must equal the bound SHA.
			String expected = request.eventAuthority() == null ? snapshot.getMergeBaseSha() : snapshot.getBaseSha();
			if (!request.comparisonBeforeSha().get().equals(expected)) {
				return "S02_PR_BASE_SHA_MISMATCH";
			}
		}
		return null;
	}

	@Override
	public List<SnapshotProof> resolveDependencies(SnapshotResolutionRequest request, String anchor, List<String> paths) {
		if (request.intent() != Intent.REVISION_COMPARISON || request.eventAuthority() == null
				|| paths.isEmpty() || paths.size() > 4 || new java.util.HashSet<>(paths).size() != paths.size()) {
			return List.of();
		}
		try {
			var wire = S02TargetRefCodec.toS02Wire(request.targetKind(), request.targetRef());
			var target = new Target(request.tenantId(), request.workspaceId(), request.repositoryConnectionId(),
					wire.targetKind(), wire.targetRef(), request.comparisonBeforeSha().orElseThrow(),
					request.authoritativeTargetSha());
			Snapshot snapshot = c2Client.resolve(target);
			if (validateResolvedSnapshot(request, snapshot) != null) return List.of();
			String repo = request.repositoryConnectionId().toString();
			String base = request.targetKind() == TargetKind.PULL_REQUEST
					? request.eventAuthority().prMergeBaseSha() : request.comparisonBeforeSha().orElseThrow();
			var proof = new ArrayList<SnapshotProof>();
			for (String path : paths) {
				var page = c2Client.dependency(target, snapshot, anchor, path);
				if (!isValidContentPage(request, snapshot, page, 0) || !"COMPLETE".equals(page.getCompleteness())
						|| !page.getFiles().isEmpty()) return List.of();
				var before = dependencyProof(path, new SnapshotRef(repo, base), SideRole.BEFORE, page.getBefore());
				var after = dependencyProof(path, new SnapshotRef(repo, request.authoritativeTargetSha()),
						SideRole.AFTER, page.getAfter());
				if (before == null || after == null) return List.of();
				proof.add(before);
				proof.add(after);
			}
			return List.copyOf(proof);
		} catch (DependencyFailure failure) {
			if (failure.getOutcome() == Outcome.DENIED || failure.getOutcome() == Outcome.STALE) throw failure;
			return List.of();
		}
	}

	private static SnapshotProof dependencyProof(String path, SnapshotRef ref, SideRole role, Blob blob) {
		if (blob == null || !path.equals(blob.getPath())) return null;
		if ("MISSING".equals(blob.getAvailability()) && blob.getContent() == null && blob.getBlobSha() == null) {
			return new SnapshotProof(role, new SnapshotProvenance(ref, path, SidePresence.ABSENT,
					Optional.of("DEPENDENCY_NOT_FOUND"), Optional.empty()), Optional.empty());
		}
		if (!isValidDecodedBlob(blob, blob, path) || blob.getByteSize() > 128 * 1024) return null;
		return new SnapshotProof(role, new SnapshotProvenance(ref, path, SidePresence.PRESENT, Optional.empty(),
				Optional.empty()), Optional.of(blob.getContent()));
	}

	private boolean isValidContentPage(
			SnapshotResolutionRequest request,
			Snapshot snapshot,
			ContentPage page,
			int expectedPage) {
		if (page == null
				|| !Objects.equals(request.repositoryConnectionId(), page.getRepositoryConnectionId())
				|| !Objects.equals(expectedPage, page.getPage())
				|| !Objects.equals(snapshot.getSnapshotFingerprint(), page.getSnapshotFingerprint())
				|| !Objects.equals(snapshot.getConfigRevision(), page.getConfigRevision())
				|| (request.intent() == Intent.REVISION_COMPARISON && request.eventAuthority() == null
					&& (!Objects.equals(request.comparisonBeforeSha().orElse(null),
							request.targetKind() == TargetKind.PULL_REQUEST ? page.getMergeBaseSha() : page.getBaseSha())
						|| (request.targetKind() == TargetKind.PULL_REQUEST && !Objects.equals(snapshot.getBaseSha(), page.getBaseSha()))))
                || (request.eventAuthority() != null
                    && (!Objects.equals(snapshot.getTargetGeneration(), page.getTargetGeneration())
                        || !Objects.equals(request.eventAuthority().sourceRepositoryId(), page.getSourceRepositoryId())
                        || !Objects.equals(request.comparisonBeforeSha().orElse(null), page.getBaseSha())
                        || (request.targetKind() == TargetKind.PULL_REQUEST
                            && !Objects.equals(request.eventAuthority().prMergeBaseSha(), page.getMergeBaseSha()))))
				|| !request.authoritativeTargetSha().equalsIgnoreCase(Objects.toString(page.getHeadSha(), ""))
				|| page.getTotalFiles() == null
				|| page.getTotalFiles() < 0
				|| page.getFiles() == null
				|| page.getFiles().size() > 100
				|| (!"COMPLETE".equals(page.getCompleteness()) && !"PARTIAL".equals(page.getCompleteness()))) {
			return false;
		}
		try {
			CanonicalTarget canonical = S02TargetRefCodec.fromS02Wire(page.getTargetKind(), page.getTargetRef());
			return canonical.targetKind() == request.targetKind() && canonical.targetRef().equals(request.targetRef());
		} catch (IllegalArgumentException invalid) {
			return false;
		}
	}

	private static boolean isValidManifestFile(ManifestFile file) {
		if (file == null
				|| !isValidRelativePath(file.getPath())
				|| !SUPPORTED_FILE_STATUSES.contains(file.getStatus())) {
			return false;
		}
		return !"renamed".equals(file.getStatus()) || isValidRelativePath(file.getPreviousPath());
	}

	private record PairOutcome(SnapshotPair pair, List<SnapshotProof> proofs, boolean complete) {
	}

	private PairOutcome buildPairForFile(
			SnapshotResolutionRequest request,
			Target target,
			Snapshot snapshot,
			ManifestFile file,
			Optional<SnapshotRef> beforeRefOpt,
			SnapshotRef afterRef) {
		String afterPath = file.getPath();
		String beforePath = "renamed".equals(file.getStatus()) ? file.getPreviousPath() : afterPath;
		boolean needBefore = request.intent() == Intent.REVISION_COMPARISON && !"added".equals(file.getStatus());
		boolean needAfter = !"removed".equals(file.getStatus());

		boolean beforeMetaOk = !needBefore || isAvailableBlobMeta(file.getBaseBlob());
		boolean afterMetaOk = !needAfter || isAvailableBlobMeta(file.getHeadBlob());

		ContentPage fileContent = null;
		boolean contentFetchFailed = false;
		if ((needBefore || needAfter) && beforeMetaOk && afterMetaOk) {
			try {
				ManifestFile fetchSpec = prepareFetchSpec(file, request.intent() == Intent.INITIAL_ASSESSMENT);
				fileContent = c2Client.file(target, snapshot, fetchSpec);
				if (fileContent == null
						|| !Objects.equals(snapshot.getSnapshotFingerprint(), fileContent.getSnapshotFingerprint())) {
					contentFetchFailed = true;
					fileContent = null;
				}
			} catch (DependencyFailure failure) {
				if (failure.getOutcome() == Outcome.DENIED || failure.getOutcome() == Outcome.STALE) {
					throw failure;
				}
				contentFetchFailed = true;
			}
		}

		List<SnapshotProof> proofs = new ArrayList<>(2);
		boolean complete = !contentFetchFailed && beforeMetaOk && afterMetaOk;

		Optional<Side> beforeSide = Optional.empty();
		if (request.intent() == Intent.REVISION_COMPARISON) {
			SnapshotRef beforeRef = beforeRefOpt.orElseThrow();
			if ("added".equals(file.getStatus())) {
				Side absent = new Absent(beforeRef, beforePath, "ADDED_IN_TARGET_REVISION");
				beforeSide = Optional.of(absent);
				proofs.add(new SnapshotProof(
						SideRole.BEFORE,
						new SnapshotProvenance(beforeRef, beforePath, SidePresence.ABSENT,
								Optional.of("ADDED_IN_TARGET_REVISION"), Optional.empty()),
						Optional.empty()));
			} else if (beforeMetaOk && fileContent != null && isValidDecodedBlob(fileContent.getBefore(), file.getBaseBlob(), beforePath)) {
				String decoded = fileContent.getBefore().getContent();
				beforeSide = Optional.of(new Present(beforeRef, new SourceInput(beforePath, decoded)));
				proofs.add(new SnapshotProof(
						SideRole.BEFORE,
						new SnapshotProvenance(beforeRef, beforePath, SidePresence.PRESENT,
								Optional.empty(), Optional.empty()),
						Optional.of(decoded)));
			} else {
				complete = false;
				String diag = !beforeMetaOk ? "S02_BEFORE_BLOB_UNAVAILABLE" : "S02_BEFORE_CONTENT_INVALID";
				beforeSide = Optional.of(new Unavailable(beforeRef, beforePath, diag));
				proofs.add(new SnapshotProof(
						SideRole.BEFORE,
						new SnapshotProvenance(beforeRef, beforePath, SidePresence.UNAVAILABLE,
								Optional.empty(), Optional.of(diag)),
						Optional.empty()));
			}
		}

		SideRole afterRole = request.intent() == Intent.INITIAL_ASSESSMENT ? SideRole.TARGET : SideRole.AFTER;
		Side afterSide;
		if ("removed".equals(file.getStatus())) {
			afterSide = new Absent(afterRef, afterPath, "REMOVED_IN_TARGET_REVISION");
			proofs.add(new SnapshotProof(
					afterRole,
					new SnapshotProvenance(afterRef, afterPath, SidePresence.ABSENT,
							Optional.of("REMOVED_IN_TARGET_REVISION"), Optional.empty()),
					Optional.empty()));
		} else if (afterMetaOk && fileContent != null && isValidDecodedBlob(fileContent.getAfter(), file.getHeadBlob(), afterPath)) {
			String decoded = fileContent.getAfter().getContent();
			afterSide = new Present(afterRef, new SourceInput(afterPath, decoded));
			proofs.add(new SnapshotProof(
					afterRole,
					new SnapshotProvenance(afterRef, afterPath, SidePresence.PRESENT,
							Optional.empty(), Optional.empty()),
					Optional.of(decoded)));
		} else {
			complete = false;
			String diag = !afterMetaOk ? "S02_AFTER_BLOB_UNAVAILABLE" : "S02_AFTER_CONTENT_INVALID";
			afterSide = new Unavailable(afterRef, afterPath, diag);
			proofs.add(new SnapshotProof(
					afterRole,
					new SnapshotProvenance(afterRef, afterPath, SidePresence.UNAVAILABLE,
							Optional.empty(), Optional.of(diag)),
					Optional.empty()));
		}

		Optional<FileAssociationSpec> association = (request.intent() == Intent.REVISION_COMPARISON
				&& "renamed".equals(file.getStatus()))
				? Optional.of(new FileAssociationSpec(beforeRefOpt.orElseThrow(), beforePath, afterRef, afterPath))
				: Optional.empty();

		return new PairOutcome(new SnapshotPair(beforeSide, afterSide, association), List.copyOf(proofs), complete);
	}

	private static ManifestFile prepareFetchSpec(ManifestFile file, boolean initialAssessment) {
		if (!initialAssessment) {
			return file;
		}
		// Force C2SnapshotClient.file(...) to request only the target/head side for INITIAL_ASSESSMENT.
		ManifestFile copy = new ManifestFile();
		copy.setPath(file.getPath());
		copy.setPreviousPath(null);
		copy.setStatus("added");
		copy.setBaseBlob(null);
		copy.setHeadBlob(file.getHeadBlob());
		return copy;
	}

	private static boolean isAvailableBlobMeta(BlobMetadata meta) {
		return meta != null
				&& "AVAILABLE".equals(meta.getAvailability())
				&& isSha40(meta.getBlobSha())
				&& meta.getByteSize() != null
				&& meta.getByteSize() >= 0;
	}

	private static boolean isValidDecodedBlob(Blob blob, BlobMetadata expectedMeta, String expectedPath) {
		if (!isAvailableBlobMeta(blob)
				|| !expectedMeta.getBlobSha().equals(blob.getBlobSha())
				|| !expectedPath.equals(blob.getPath())
				|| !expectedMeta.getByteSize().equals(blob.getByteSize())
				|| blob.getContent() == null) {
			return false;
		}
		try {
			ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
					.onMalformedInput(CodingErrorAction.REPORT)
					.onUnmappableCharacter(CodingErrorAction.REPORT)
					.encode(CharBuffer.wrap(blob.getContent()));
			return encoded.remaining() == blob.getByteSize();
		} catch (CharacterCodingException invalidUtf8) {
			return false;
		}
	}

	private static boolean sameSnapshot(Snapshot a, Snapshot b) {
		return b != null
				&& Objects.equals(a.getSnapshotFingerprint(), b.getSnapshotFingerprint())
				&& Objects.equals(a.getResolvedSha(), b.getResolvedSha())
				&& Objects.equals(a.getConfigRevision(), b.getConfigRevision())
				&& Objects.equals(a.getSourceRevision(), b.getSourceRevision())
				&& Objects.equals(a.getTargetGeneration(), b.getTargetGeneration())
				&& Objects.equals(a.getBaseSha(), b.getBaseSha())
				&& Objects.equals(a.getMergeBaseSha(), b.getMergeBaseSha());
	}

	private static boolean isValidRelativePath(String value) {
		return value != null
				&& !value.isBlank()
				&& !value.startsWith("/")
				&& value.indexOf('\\') < 0
				&& value.indexOf('\0') < 0
				&& Arrays.stream(value.split("/", -1))
						.noneMatch(part -> part.isEmpty() || ".".equals(part) || "..".equals(part));
	}

	private static boolean isSha40(String value) {
		return value != null && value.matches("(?!0{40}$)[0-9a-f]{40}");
	}

	private static boolean isHex64(String value) {
		return value != null && value.matches("[0-9a-f]{64}");
	}
}
