package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentContextRequest;
import com.livingdocs.document.dto.response.DocumentContextView;

public interface DocumentContextService {
    DocumentContextView read(DocumentContextRequest request);
}
