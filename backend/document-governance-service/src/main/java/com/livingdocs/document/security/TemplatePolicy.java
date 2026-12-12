package com.livingdocs.document.security;

import com.livingdocs.document.model.S01AccessContext;
import java.util.List;
import java.util.UUID;

/** Same-grant authorization policy for Documentation Templates (Q1/Q2 decisions). */
public final class TemplatePolicy {
    private static final List<String> READ_PERMISSIONS = List.of("WORKSPACE_VIEW", "DOCUMENT_READ");

    private TemplatePolicy() {}

    public static boolean canReadWorkspace(S01AccessContext actor, UUID workspaceId) {
        if (actor == null || workspaceId == null) return false;
        return actor.grants().stream().anyMatch(g -> workspaceId.equals(g.workspaceId())
                && g.permissions().containsAll(READ_PERMISSIONS));
    }

    public static boolean canReadTemplate(S01AccessContext actor, String scopeType, UUID scopeRef) {
        if (actor == null || scopeType == null || scopeRef == null) return false;
        if ("TENANT".equals(scopeType)) {
            return scopeRef.equals(actor.tenantId())
                    && actor.grants().stream().anyMatch(g -> g.permissions().containsAll(READ_PERMISSIONS));
        }
        if ("WORKSPACE".equals(scopeType)) {
            return canReadWorkspace(actor, scopeRef);
        }
        return false;
    }

    public static boolean canManageWorkspace(S01AccessContext actor, UUID workspaceId) {
        if (actor == null || workspaceId == null) return false;
        return actor.grants().stream().anyMatch(g -> workspaceId.equals(g.workspaceId())
                && g.roles().contains("TECHNICAL_LEAD")
                && g.permissions().contains("WORKSPACE_VIEW"));
    }

    public static boolean canEditTemplate(S01AccessContext actor, String scopeType, UUID scopeRef) {
        return "WORKSPACE".equals(scopeType) && canManageWorkspace(actor, scopeRef);
    }
}
