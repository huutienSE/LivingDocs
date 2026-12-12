package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.ApprovalAssignmentRequest;
import com.livingdocs.document.dto.response.ApprovalAssignmentView;
import com.livingdocs.document.security.ActorContext;
import java.util.UUID;

public interface ApprovalAssignmentService {
    ApprovalAssignmentView assign(UUID versionId, ApprovalAssignmentRequest request, ActorContext actor,
                                  String userAccessToken, String correlationId);
}
