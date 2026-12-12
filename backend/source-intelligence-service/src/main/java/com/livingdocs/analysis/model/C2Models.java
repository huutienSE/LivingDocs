package com.livingdocs.analysis.model;

import com.livingdocs.analysis.client.C2HttpModels.MappingMatch;
import com.livingdocs.analysis.client.C2HttpModels.Snapshot;
import java.util.List;
import java.util.UUID;
import lombok.Value;

public final class C2Models {
    private C2Models() {}
    public enum Outcome { COMPLETE_MATCHES, COMPLETE_EMPTY, INCONCLUSIVE, STALE, DENIED, UNAVAILABLE }

    @Value public static class Target {
        private final UUID tenantId;
        private final UUID workspaceId;
        private final UUID repositoryConnectionId;
        private final String targetKind;
        private final String targetRef;
        private final String branchBaseSha;
        private final String expectedHeadSha;
    }

    @Value public static class Assessment {
        private final Outcome outcome;
        private final Target target;
        private final Snapshot snapshot;
        private final String mappingFingerprint;
        private final List<MappingMatch> matches;
    }

    public static final class DependencyFailure extends RuntimeException {
        private final Outcome outcome;
        private final String reasonCode;

        public DependencyFailure(Outcome outcome) {
            this(outcome, null);
        }

        public DependencyFailure(Outcome outcome, String reasonCode) {
            super("C2 authority could not verify the requested evidence");
            this.outcome = outcome;
            this.reasonCode = reasonCode;
        }

        public Outcome getOutcome() { return outcome; }

        public String getReasonCode() { return reasonCode; }
    }
}
