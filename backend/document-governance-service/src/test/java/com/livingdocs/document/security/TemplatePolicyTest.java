package com.livingdocs.document.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.model.S01AccessContext.Grant;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TemplatePolicyTest {
    private static final UUID TENANT = UUID.randomUUID();
    private static final UUID WORKSPACE_A = UUID.randomUUID();
    private static final UUID WORKSPACE_B = UUID.randomUUID();

    @Test
    void readRequiresWorkspaceViewAndDocumentReadInSameGrant() {
        var valid = actor(List.of(new Grant(WORKSPACE_A, Set.of("DEVELOPER"),
                Set.of("WORKSPACE_VIEW", "DOCUMENT_READ"), Set.of())));
        assertThat(TemplatePolicy.canReadWorkspace(valid, WORKSPACE_A)).isTrue();
        assertThat(TemplatePolicy.canReadWorkspace(valid, WORKSPACE_B)).isFalse();
        assertThat(TemplatePolicy.canReadTemplate(valid, "WORKSPACE", WORKSPACE_A)).isTrue();
        assertThat(TemplatePolicy.canReadTemplate(valid, "WORKSPACE", WORKSPACE_B)).isFalse();
        assertThat(TemplatePolicy.canReadTemplate(valid, "TENANT", TENANT)).isTrue();
        assertThat(TemplatePolicy.canReadTemplate(valid, "TENANT", UUID.randomUUID())).isFalse();

        // Split across two grants must not satisfy same-grant rule
        var splitAcrossWorkspaces = actor(List.of(
                new Grant(WORKSPACE_A, Set.of("DEVELOPER"), Set.of("WORKSPACE_VIEW"), Set.of()),
                new Grant(WORKSPACE_B, Set.of("DEVELOPER"), Set.of("DOCUMENT_READ"), Set.of())));
        assertThat(TemplatePolicy.canReadWorkspace(splitAcrossWorkspaces, WORKSPACE_A)).isFalse();
        assertThat(TemplatePolicy.canReadTemplate(splitAcrossWorkspaces, "TENANT", TENANT)).isFalse();
    }

    @Test
    void manageRequiresTechnicalLeadAndWorkspaceViewInSameGrantAndDeniesTenantEdits() {
        var lead = actor(List.of(new Grant(WORKSPACE_A, Set.of("TECHNICAL_LEAD"),
                Set.of("WORKSPACE_VIEW", "DOCUMENT_READ"), Set.of())));
        assertThat(TemplatePolicy.canManageWorkspace(lead, WORKSPACE_A)).isTrue();
        assertThat(TemplatePolicy.canManageWorkspace(lead, WORKSPACE_B)).isFalse();
        assertThat(TemplatePolicy.canEditTemplate(lead, "WORKSPACE", WORKSPACE_A)).isTrue();
        assertThat(TemplatePolicy.canEditTemplate(lead, "WORKSPACE", WORKSPACE_B)).isFalse();
        assertThat(TemplatePolicy.canEditTemplate(lead, "TENANT", TENANT)).isFalse();

        var developer = actor(List.of(new Grant(WORKSPACE_A, Set.of("DEVELOPER"),
                Set.of("WORKSPACE_VIEW", "DOCUMENT_READ"), Set.of())));
        assertThat(TemplatePolicy.canManageWorkspace(developer, WORKSPACE_A)).isFalse();
        assertThat(TemplatePolicy.canEditTemplate(developer, "WORKSPACE", WORKSPACE_A)).isFalse();

        var splitLead = actor(List.of(
                new Grant(WORKSPACE_A, Set.of("DEVELOPER"), Set.of("WORKSPACE_VIEW"), Set.of()),
                new Grant(WORKSPACE_B, Set.of("TECHNICAL_LEAD"), Set.of("DOCUMENT_READ"), Set.of())));
        assertThat(TemplatePolicy.canManageWorkspace(splitLead, WORKSPACE_A)).isFalse();
    }

    private static S01AccessContext actor(List<Grant> grants) {
        return new S01AccessContext(UUID.randomUUID(), TENANT, 1L, Instant.now(), grants);
    }
}
