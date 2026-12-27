package com.livingdocs.analysis.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Service-local projections of the approved S01/S02/S04 wire contracts. */
public final class C2HttpModels {
    private C2HttpModels() {}
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class Envelope<T> { private String code; private String message; private T data; }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class Token { private String accessToken; private String tokenType; private Long expiresIn; }
    @Getter @AllArgsConstructor
    public static class TokenRequest {
        private final String audience; private final String operation; private final String method; private final String path;
        private final UUID tenantId; private final UUID workspaceId; private final UUID repositoryConnectionId;
    }
    @Getter @AllArgsConstructor @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ResolveRequest {
        private final UUID repositoryConnectionId; private final String targetKind; private final String targetRef; private final String explicitSha;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class Snapshot {
        private UUID tenantId; private UUID workspaceId; private UUID repositoryConnectionId;
        private String targetKind; private String targetRef; private String targetState; private String resolvedSha;
        private String configRevision; private String sourceRevision; private Long targetGeneration;
        private String sourceRepositoryId; private String baseRepositoryId; private String baseRef;
        private String baseSha; private String headRef; private String mergeBaseSha; private String snapshotFingerprint;
    }
    @Getter @Setter @NoArgsConstructor @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class ContentRequest {
        private UUID repositoryConnectionId; private String targetKind; private String targetRef;
        private String headSha; private String baseSha; private String configRevision; private Long targetGeneration;
        private String snapshotFingerprint; private String mode; private int page; private int size;
        private String beforePath; private String afterPath; private String beforeBlobSha; private String afterBlobSha;
    }
    @Getter @JsonInclude(JsonInclude.Include.NON_NULL)
    public static class DependencyRequest extends ContentRequest {
        private final List<String> paths;
        private final String dependencyAnchorPath;

        public DependencyRequest(ContentRequest source, String anchor, String path) {
            setRepositoryConnectionId(source.getRepositoryConnectionId());
            setTargetKind(source.getTargetKind());
            setTargetRef(source.getTargetRef());
            setHeadSha(source.getHeadSha());
            setBaseSha(source.getBaseSha());
            setConfigRevision(source.getConfigRevision());
            setTargetGeneration(source.getTargetGeneration());
            setSnapshotFingerprint(source.getSnapshotFingerprint());
            setMode(source.getMode());
            setSize(1);
            paths = List.of(path);
            dependencyAnchorPath = anchor;
        }
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class BlobMetadata { private String blobSha; private Long byteSize; private String availability; }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class Blob extends BlobMetadata { private String path; private String content; }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class ManifestFile {
        private String path; private String previousPath; private String status; private BlobMetadata baseBlob; private BlobMetadata headBlob;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class ContentPage {
        private UUID repositoryConnectionId; private String targetKind; private String targetRef; private String headSha;
        private String baseSha; private String mergeBaseSha; private String sourceRepositoryId; private String configRevision;
        private Long targetGeneration; private String snapshotFingerprint; private String completeness;
        private Integer page; private Integer size; private Integer totalFiles; private Boolean hasMore;
        private List<ManifestFile> files; private Blob before; private Blob after;
    }
    @Getter @AllArgsConstructor
    public static class MappingRequest {
        private final UUID tenantId; private final UUID workspaceId; private final UUID repositoryConnectionId;
        private final List<String> changedPaths; private final int page; private final int size;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class MappingMatch {
        private UUID sourceLinkId; private UUID documentId; private UUID documentVersionId; private String sourcePath;
        private String symbol; private String sectionRef; private String sourceSha; private String versionState; private String documentStatus;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class MappingPage {
        private String status; private UUID repositoryConnectionId; private Integer page; private Integer size; private Boolean hasMore;
        private Long evaluatedVersionCount; private Long incompleteVersionCount; private String mappingFingerprint; private List<MappingMatch> matches;
    }
    @Getter @AllArgsConstructor
    public static class ValidateRequest {
        @Setter @JsonInclude(JsonInclude.Include.NON_NULL)
        private com.livingdocs.analysis.model.RepositoryEventAuthority eventAuthority;
        private final UUID repositoryConnectionId;
        private final String targetKind;
        private final String targetRef;
        private final String boundHeadSha;
        private final String configRevision;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class ValidationReceiptDto {
        private Boolean eventAuthorityVerified;
        private String validationStatus;
        private String reason;
        private UUID validationId;
        private UUID tenantId;
        private UUID workspaceId;
        private UUID repositoryConnectionId;
        private String targetKind;
        private String targetRef;
        private String validatedHeadSha;
        private String configRevision;
        private String sourceRevision;
        private Instant checkedAt;
        private Instant expiresAt;
    }
    @Getter @AllArgsConstructor
    public static class AuthzTokenRequest {
        private final String audience;
        private final String operation;
        private final String method;
        private final String path;
        private final UUID tenantId;
        private final UUID workspaceId;
        private final UUID repositoryConnectionId;
        private final String action;
        private final String actorTokenSha256;
    }
    @Getter @AllArgsConstructor
    public static class AuthzEvaluateRequest {
        private final String action;
        private final UUID tenantId;
        private final UUID workspaceId;
        private final UUID repositoryConnectionId;
    }
    @Getter @Setter @NoArgsConstructor @JsonIgnoreProperties(ignoreUnknown=true)
    public static class AuthzEvaluateResponse {
        private UUID decisionId;
        private String decision;
        private String reasonCode;
        private String action;
        private UUID tenantId;
        private UUID workspaceId;
        private UUID repositoryConnectionId;
        private Long authzRevision;
        private Instant evaluatedAt;
    }
}
