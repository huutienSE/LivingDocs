package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.StaffMinorEditRequest;
import com.livingdocs.document.dto.response.ReviewResponse;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface StaffMinorEditService {
    ReviewResponse edit(UUID versionId,StaffMinorEditRequest request,long expectedRevision,S01AccessContext actor,
                        String userAccessToken,String correlationId);
}
