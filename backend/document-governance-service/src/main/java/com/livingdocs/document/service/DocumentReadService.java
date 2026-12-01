package com.livingdocs.document.service;

import com.livingdocs.document.dto.response.DocumentDetailsView;
import com.livingdocs.document.model.S01AccessContext;
import java.util.UUID;

public interface DocumentReadService {
    DocumentDetailsView document(UUID documentId, S01AccessContext actor);
}
