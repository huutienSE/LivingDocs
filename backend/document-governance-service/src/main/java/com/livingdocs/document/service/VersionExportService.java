package com.livingdocs.document.service;

import com.livingdocs.document.dto.request.VersionExportRequest;
import com.livingdocs.document.dto.response.VersionExportPage;
import com.livingdocs.document.dto.response.VersionExportView;
import com.livingdocs.document.security.ActorContext;
import java.util.UUID;

public interface VersionExportService {
    VersionExportView requestExport(UUID versionId, VersionExportRequest request, String idempotencyKey,
                                    ActorContext actor, String userAccessToken, String correlationId);

    VersionExportPage history(UUID versionId, int page, int size, ActorContext actor);
}
