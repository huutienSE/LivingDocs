package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.request.DocumentContextRequest;
import com.livingdocs.document.dto.response.DocumentContextView;
import com.livingdocs.document.dto.response.DocumentContextView.Eligibility;
import com.livingdocs.document.dto.response.DocumentContextView.Item;
import com.livingdocs.document.exception.DocumentReadException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.model.ContentFormat;
import com.livingdocs.document.model.ContentHash;
import com.livingdocs.document.repository.DocumentContextRepository;
import com.livingdocs.document.repository.DocumentContextRepository.Snapshot;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.service.DocumentContextService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class DocumentContextServiceImpl implements DocumentContextService {
    private final DocumentContextRepository context;
    private final DocumentVersionRepository versions;

    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public DocumentContextView read(DocumentContextRequest request) {
        boolean withText = request.getView() == DocumentContextRequest.View.CONTENT;
        var ids = request.getDocumentIds();
        if ((withText && ids.size() != 1) || withText != (request.getDocumentVersionId() != null)
                || new HashSet<>(ids).size() != ids.size()) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid document context selection.");
        }
        var scope = request.getScope();
        versions.setTenant(scope.getTenantId());
        versions.setQueryTimeout(2000);
        return new DocumentContextView(ids.stream().map(id -> {
            Snapshot snapshot = context.read(scope.getTenantId(), scope.getWorkspaceId(),
                    scope.getRepositoryConnectionId(), id, withText).orElseThrow(() ->
                    new DocumentReadException(ReviewErrorCode.DOCUMENT_NOT_FOUND, "Document not found."));
            if (withText && !request.getDocumentVersionId().equals(snapshot.versionId())) {
                throw new DocumentReadException(ReviewErrorCode.SOURCE_CHANGED_REVALIDATION_REQUIRED, "Published snapshot changed.");
            }
            return view(id, snapshot, withText);
        }).toList());
    }

    private Item view(UUID document, Snapshot snapshot, boolean withText) {
        if (!"ACTIVE".equals(snapshot.documentState()) || !"PUBLISHED".equals(snapshot.versionState())) {
            return unavailable(document, snapshot, "NO_ELIGIBLE_PUBLISHED_VERSION");
        }
        if (!snapshot.verified() || snapshot.contentRevisionId() == null || snapshot.hash() == null
                || !snapshot.hash().matches("[0-9a-f]{64}") || !ContentHash.ALGORITHM.equals(snapshot.algorithm())
                || !("MARKDOWN".equals(snapshot.format()) || "TEXT".equals(snapshot.format()))
                || snapshot.sourceSha() == null || !snapshot.sourceSha().matches("(?!0{40})[0-9a-f]{40}")
                || snapshot.targetKind() == null || snapshot.targetRef() == null || snapshot.configRevision() == null
                || snapshot.contentBytes() == null || snapshot.contentBytes() == 0) {
            return unavailable(document, snapshot, "PUBLISHED_PROVENANCE_UNAVAILABLE");
        }
        if (snapshot.contentBytes() > 262144) {
            return unavailable(document, snapshot, "DOCUMENT_CONTENT_LIMIT_EXCEEDED");
        }
        if (withText && (snapshot.content() == null || !snapshot.hash().equals(
                ContentHash.digest(ContentFormat.valueOf(snapshot.format()), snapshot.content())))) {
            return unavailable(document, snapshot, "PUBLISHED_CONTENT_HASH_MISMATCH");
        }
        String fingerprint = ContentHash.digest(ContentFormat.TEXT, document + "\n" + snapshot.versionId() + "\n"
                + snapshot.revision() + "\n" + snapshot.contentRevisionId() + "\n" + snapshot.hash());
        return new Item(document, Eligibility.INDEXABLE, snapshot.versionId(), snapshot.versionNo(), snapshot.revision(),
                snapshot.contentRevisionId(), snapshot.hash(), snapshot.algorithm(), snapshot.sourceSha(),
                snapshot.targetKind(), snapshot.targetRef(), snapshot.configRevision(), snapshot.format(), fingerprint,
                snapshot.content(), null);
    }

    private Item unavailable(UUID document, Snapshot snapshot, String reason) {
        return new Item(document, Eligibility.NOT_INDEXABLE, snapshot.versionId(), snapshot.versionNo(), snapshot.revision(),
                null, null, null, null, null, null, null, null, null, null, reason);
    }
}
