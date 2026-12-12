package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.DocumentSourceLinksRequest;
import com.livingdocs.document.dto.request.SourceLinkLookupRequest;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.Link;
import com.livingdocs.document.repository.DocumentSourceLinkRepository.MatchedLink;
import java.util.List;
import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentSourceLinkService {
    List<Link> replace(UUID documentId, DocumentSourceLinksRequest request, Jwt actor, String correlationId);
    List<Link> list(UUID documentId, Jwt actor, String correlationId);
    LookupResult lookup(SourceLinkLookupRequest request);

    record LookupResult(String status, UUID repositoryConnectionId, int page, int size, boolean hasMore,
                        long evaluatedVersionCount, long incompleteVersionCount, String mappingFingerprint,
                        List<MatchedLink> matches) {}
}
