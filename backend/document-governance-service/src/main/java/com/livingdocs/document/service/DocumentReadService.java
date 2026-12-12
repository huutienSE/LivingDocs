package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.DocumentVersionDetailsView;
import com.livingdocs.document.dto.response.DocumentVersionPage;
import com.livingdocs.document.dto.request.DocumentVersionsQuery;
import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.dto.response.DocumentEvidenceView;
import com.livingdocs.document.dto.response.DocumentSummaryList;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface DocumentReadService {
    DocumentVersionDetailsView version(UUID versionId, S01AccessContext actor);
    DocumentEvidenceView evidence(UUID versionId, S01AccessContext actor, DocumentVersionsQuery query);
    DocumentVersionPage versions(UUID documentId, S01AccessContext actor,
            DocumentVersionsQuery query);
    DocumentDetailsView document(UUID documentId, S01AccessContext actor);
    DocumentSummaryList workspaceDocuments(UUID workspaceId, S01AccessContext actor,
            DocumentVersionsQuery query);
}
