package com.livingdocs.document.service;
import com.livingdocs.document.dto.request.ReviewCommentsQuery;
import com.livingdocs.document.dto.response.ReviewCommentList;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;
public interface ReviewCommentsService {
    ReviewCommentList list(UUID versionId, S01AccessContext actor, ReviewCommentsQuery query);
}
