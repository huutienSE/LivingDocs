package com.livingdocs.document.client;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.exception.DocumentDraftException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** S04 port for API-071 INSPECT_PATHS verification of manual draft and source-link file paths. */
public interface DocumentSourcePathInspector {
    boolean isConfigured();

    List<InspectedPath> inspect(
            Scope scope,
            DraftSourceTargetKind targetKind,
            String targetRef,
            String headSha,
            List<String> paths,
            String correlationId);

    static Map<String, InspectedPath> verifyPaths(
            DocumentSourcePathInspector inspector,
            Scope scope,
            DraftSourceTargetKind targetKind,
            String targetRef,
            String headSha,
            List<String> requestedPaths,
            String correlationId) {
        if (!inspector.isConfigured()) {
            throw DocumentDraftException.sourceUnavailable();
        }
        List<String> uniquePaths = requestedPaths.stream().distinct().toList();
        List<InspectedPath> inspected = inspector.inspect(scope, targetKind, targetRef, headSha, uniquePaths, correlationId);
        Map<String, InspectedPath> byPath = new HashMap<>();
        for (InspectedPath entry : inspected) {
            if (entry != null && entry.path() != null) {
                byPath.putIfAbsent(entry.path(), entry);
            }
        }
        for (String path : uniquePaths) {
            InspectedPath found = byPath.get(path);
            if (found == null || !"AVAILABLE".equals(found.availability()) || found.blobSha() == null) {
                throw new DocumentDraftException(ReviewErrorCode.SOURCE_PATH_NOT_FOUND,
                        "Source path is missing or unreadable at the resolved commit: " + path);
            }
        }
        return Map.copyOf(byPath);
    }

    static String fileEvidenceRef(
            UUID repositoryConnectionId,
            String commitSha,
            String path,
            String blobSha,
            String symbol) {
        String base = "urn:livingdocs:s04:repository-connection:" + repositoryConnectionId
                + ":commit:" + commitSha
                + ":path:" + URLEncoder.encode(path, StandardCharsets.UTF_8)
                + ":blob:" + blobSha;
        return (symbol == null || symbol.isBlank())
                ? base
                : base + ":symbol:" + URLEncoder.encode(symbol, StandardCharsets.UTF_8);
    }

    record InspectedPath(String path, String availability, String blobSha, Long byteSize) {}
}
