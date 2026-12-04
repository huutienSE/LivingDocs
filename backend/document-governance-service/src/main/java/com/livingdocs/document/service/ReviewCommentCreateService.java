package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.ReviewCommentCreate;
import com.livingdocs.document.dto.response.ReviewCommentView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface ReviewCommentCreateService {
    ReviewCommentView create(UUID versionId, ReviewCommentCreate request, S01AccessContext actor, String correlationId);
}
