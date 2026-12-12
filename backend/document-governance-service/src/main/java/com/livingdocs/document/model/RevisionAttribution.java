package com.livingdocs.document.model;

import com.livingdocs.document.exception.ProvenanceIncompleteException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.Value;
import lombok.AllArgsConstructor;
import lombok.AccessLevel;

/** Logical references to S01/S02/S05 facts supplied by trusted service callers, never inferred from names or email. */
@Value
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public class RevisionAttribution {
    private final ContentOrigin origin;
    private final ContentActorKind actorKind;
    private final String actorRef;
    private final UUID initiatedByIdentityId;
    private final List<UUID> humanContributors;
    private final Map<String, String> evidence;
    private final boolean identityVerified;
    private final boolean automaticCandidate;

    public RevisionAttribution(ContentOrigin origin, ContentActorKind actorKind, String actorRef,
                               UUID initiatedByIdentityId, List<UUID> humanContributors,
                               Map<String, String> evidence, boolean identityVerified) {
        this(origin, actorKind, actorRef, initiatedByIdentityId, humanContributors, evidence, identityVerified, false);
    }

    public static RevisionAttribution automaticCandidate(UUID executionId, Map<String, String> evidence) {
        return new RevisionAttribution(ContentOrigin.AI_GENERATED, ContentActorKind.AI_EXECUTION,
                executionId.toString(), null, List.of(), Map.copyOf(evidence), false, true);
    }

    public static RevisionAttribution human(UUID identity) {
        if (identity == null) throw new ProvenanceIncompleteException();
        return new RevisionAttribution(ContentOrigin.HUMAN_AUTHORED, ContentActorKind.IDENTITY,
                identity.toString(), identity, List.of(identity), Map.of(), true);
    }

    public void validate() {
        require(origin != null && origin != ContentOrigin.UNVERIFIED && actorKind != null
                && actorRef != null && !actorRef.isBlank() && humanContributors != null && evidence != null);
        require(humanContributors.stream().noneMatch(java.util.Objects::isNull));
        if (initiatedByIdentityId != null) require(humanContributors.contains(initiatedByIdentityId));
        switch (origin) {
            case HUMAN_AUTHORED -> require(actorKind == ContentActorKind.IDENTITY && identityVerified
                    && UUID.fromString(actorRef).equals(initiatedByIdentityId));
            case AI_GENERATED -> {
                require(actorKind == ContentActorKind.AI_EXECUTION && (initiatedByIdentityId != null
                        || automaticCandidate && !identityVerified && humanContributors.isEmpty()));
                references("aiExecutionRef", "provider", "model", "modelVersion", "promptVersion", "configVersion");
                require(actorRef.equals(evidence.get("aiExecutionRef")));
            }
            case EXTERNAL_GIT_IMPORT -> {
                require(actorKind == ContentActorKind.EXTERNAL_PRINCIPAL);
                references("sourceChangeRef", "repositoryConnectionId", "commitSha", "sourcePath", "blobSha", "externalActorRef");
                UUID.fromString(evidence.get("repositoryConnectionId"));
                require(evidence.get("commitSha").matches("(?i)(?!0{40}$)[0-9a-f]{40}")
                        && evidence.get("blobSha").matches("(?i)(?!0{40}$)[0-9a-f]{40}")
                        && actorRef.equals(evidence.get("externalActorRef")));
                if (initiatedByIdentityId != null) require(initiatedByIdentityId.toString().equals(evidence.get("importerIdentityId")));
                if (identityVerified) references("identityVerificationRef");
                else require(humanContributors.stream().allMatch(id -> id.equals(initiatedByIdentityId)));
            }
            case SYSTEM_GENERATED -> {
                require(actorKind == ContentActorKind.SYSTEM_OPERATION);
                references("operationRef");
            }
            case UNVERIFIED -> throw new ProvenanceIncompleteException();
        }
    }

    private void references(String... names) {
        for (String name : names) require(evidence.get(name) != null && !evidence.get(name).isBlank());
    }
    private static void require(boolean condition) {
        if (!condition) throw new ProvenanceIncompleteException();
    }
}
