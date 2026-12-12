package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.dto.response.DocumentCandidateResponse;
import com.livingdocs.document.model.DocumentCandidateOperation.Scope;
import java.util.UUID;

public interface DocumentCandidateService {
    DocumentCandidateResponse materialize(Scope scope, DocumentCandidateRequest request, String key, String correlationId);
    DocumentCandidateResponse lookup(Scope scope, UUID operationId, String correlationId);
}
