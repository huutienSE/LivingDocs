package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.ApprovalHistoryQuery;
import com.livingdocs.document.dto.response.ApprovalHistoryView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

/** API-125 read-only approval decision history within DOCUMENT_SCOPE. */
public interface ApprovalHistoryService {
    ApprovalHistoryView list(UUID versionId, S01AccessContext actor, ApprovalHistoryQuery query);
}
