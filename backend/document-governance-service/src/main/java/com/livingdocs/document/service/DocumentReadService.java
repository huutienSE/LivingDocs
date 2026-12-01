package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.DocumentVersionPage;
import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface DocumentReadService {
    DocumentVersionPage versions(UUID documentId, S01AccessContext actor,
            DocumentVersionsQuery query);
    DocumentDetailsView document(UUID documentId, S01AccessContext actor);
}
