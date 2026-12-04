package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.ReviewHistoryQuery;
import com.livingdocs.document.dto.response.ReviewHistoryView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface ReviewHistoryService {
    ReviewHistoryView list(UUID versionId, S01AccessContext actor, ReviewHistoryQuery query);
}
