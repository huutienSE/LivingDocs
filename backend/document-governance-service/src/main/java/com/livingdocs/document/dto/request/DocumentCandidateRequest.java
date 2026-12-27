package com.livingdocs.document.dto.request;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Internal C4 input. Only a scoped S03 workload may submit structured execution evidence. */
public record DocumentCandidateRequest(
        @NotNull UUID operationId,
        @NotNull UUID tenantId,
        @NotNull UUID workspaceId,
        @NotNull UUID repositoryConnectionId,
        @NotNull UUID jobId,
        @NotBlank @Size(max = 128) String attemptId,
        @NotNull UUID executionId,
        @NotBlank @Size(max = 128) String candidateId,
        @NotNull UUID documentId,
        @NotNull UUID publishedVersionId,
        @NotNull UUID contentRevisionId,
        @NotBlank @Pattern(regexp = HASH) String contentHash,
        @NotNull UUID bindingId,
        @NotBlank @Size(max = 128) String claimId,
        @NotNull Instant deadlineAt,
        @NotNull @Valid Source source,
        @NotNull @Valid Evidence evidence,
        @NotNull @Valid Patch patch) {

    public static final String SHA = "(?!0{40}$)[0-9a-f]{40}";
    public static final String HASH = "[0-9a-f]{64}";
    public static final String SCORE_MIN = "0.0";
    public static final String SCORE_MAX = "1.0";

    public record Source(
            @NotBlank @Pattern(regexp = "OFFICIAL_PROCESSING") String processingMode,
            @NotBlank @Pattern(regexp = "TRACKED_BRANCH") String targetKind,
            @NotBlank @Pattern(regexp = "refs/heads/.{1,244}") String targetRef,
            @NotBlank @Pattern(regexp = SHA) String headSha,
            @NotBlank @Pattern(regexp = SHA) String comparisonSha,
            @NotBlank @Pattern(regexp = SHA) String publishedSourceSha,
            @NotBlank @Pattern(regexp = "v1:[1-9][0-9]*:[1-9][0-9]*") String configRevision,
            @Positive long bindingRevision,
            @Positive long policyRevision,
            @Positive long targetGeneration,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,31}") String providerRepositoryId,
            @NotBlank @Pattern(regexp = "[1-9][0-9]{0,31}") String sourceRepositoryId) {}

    public record Evidence(
            @NotBlank @Pattern(regexp = "BEHAVIOR_MISMATCH") String verdict,
            @NotBlank @Pattern(regexp = "ld-dec-020-v1") String confidencePolicyVersion,
            @NotBlank @Pattern(regexp = "HIGH|MEDIUM") String band,
            @NotNull @DecimalMin(SCORE_MIN) @DecimalMax(SCORE_MAX) BigDecimal score,
            @NotNull @DecimalMin(SCORE_MIN) @DecimalMax(SCORE_MAX) BigDecimal groundingMatch,
            @NotNull @DecimalMin(SCORE_MIN) @DecimalMax(SCORE_MAX) BigDecimal semanticSimilarity,
            @NotNull @DecimalMin(SCORE_MIN) @DecimalMax(SCORE_MAX) BigDecimal modelSelfScore,
            @NotBlank @Pattern(regexp = "OLLAMA_LOCAL") String provider,
            @NotBlank @Pattern(regexp = "qwen2\\.5-coder:7b-instruct") String model,
            @NotBlank @Pattern(regexp = "sha256:" + HASH) String modelVersion,
            @NotBlank @Size(max = 128) String promptVersion,
            @NotBlank @Size(max = 128) String schemaVersion,
            @NotBlank @Size(max = 128) String indexVersion) {}

    public record Patch(
            @NotEmpty @Size(max = 6) List<@NotBlank @Size(max = 160) String> sectionPath,
            @NotNull UUID chunkId,
            @Min(0) @Max(255) int chunkOrdinal,
            @NotBlank @Pattern(regexp = HASH) String baseSectionSha256,
            @NotBlank @Size(max = 2048) String replacementMarkdown,
            @NotEmpty @Size(max = 8) List<@Valid @NotNull Claim> claims,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            @Size(min = 1, max = 8) List<@Valid @NotNull BehavioralEdit> behavioralEdits) {
        public Patch(List<String> path, UUID chunk, int ordinal, String hash, String markdown, List<Claim> claims) {
            this(path, chunk, ordinal, hash, markdown, claims, null);
        }
    }

    public record BehavioralEdit(
            @NotBlank @Size(max = 400) String documentQuote,
            @NotBlank @Size(max = 400) String replacement,
            @NotEmpty @Size(max = 8) List<@NotBlank @Size(max = 128) String> evidenceIds) {}

    public record Locator(@NotBlank @Size(max = 256) String path, @NotBlank @Size(max = 256) String symbol,
                          @NotBlank @Pattern(regexp = SHA) String sha,
                          @Min(1) int startLine, @Min(1) int endLine) {}

    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)

    public record Claim(
            @NotBlank @Size(max = 128) String evidenceId,
            @NotBlank @Size(max = 256) String sourcePath,
            @NotBlank @Size(max = 800) String documentQuote,
            @NotBlank @Size(max = 400) String oldValue,
            @NotBlank @Size(max = 400) String observedValue,
            @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
            UUID sourceBindingId,
            @Pattern(regexp = SHA) String sourceSha, @Size(max = 256) String symbol,
            @Min(1) Integer startLine, @Min(1) Integer endLine,
            @Size(max = 3) List<@Valid @NotNull Locator> supports) {
        public Claim(String id, String path, String quote, String old, String value, UUID binding) {
            this(id, path, quote, old, value, binding, null, null, null, null, null);
        }
        public Claim(String evidenceId, String sourcePath, String documentQuote, String oldValue, String observedValue) {
            this(evidenceId, sourcePath, documentQuote, oldValue, observedValue, null);
        }
    }
}
