package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.dto.response.SuccessResponse;
import com.livingdocs.document.model.ManagerDecisionCommand;
import com.livingdocs.document.security.ActorContext;
import java.util.UUID;

/** Manager final approval (API-124) and its history read (API-125). */
public interface DocumentApprovalService {

    SuccessResponse<ReviewResponse> decide(UUID versionId, ManagerDecisionCommand command, long expectedRevision,
                                           String key, ActorContext actor, String userAccessToken,
                                           String correlationId);

    ApprovalHistoryView history(UUID versionId, int page, int size, ActorContext actor);
}
