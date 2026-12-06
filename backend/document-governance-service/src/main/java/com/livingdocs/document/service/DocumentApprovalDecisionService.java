package com.livingdocs.document.service;

import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.model.ManagerDecisionResult;
import com.livingdocs.document.security.ActorContext;
import java.util.UUID;

/** API-124 Manager final approval, return and reject transitions. */
public interface DocumentApprovalDecisionService {
    ManagerDecisionResult decide(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                 String idempotencyKey, ActorContext actor, String userAccessToken,
                                 String correlationId);
}
