package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.request.TemplateCreateRequest;
import com.livingdocs.document.dto.request.TemplatePatchRequest;
import com.livingdocs.document.dto.response.TemplateListPage;
import com.livingdocs.document.dto.response.TemplateView;
import com.livingdocs.document.entity.DocumentTemplateEntity;
import com.livingdocs.document.entity.DocumentTemplateVersionEntity;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.ReviewRequestException;
import com.livingdocs.document.exception.TemplateException;
import com.livingdocs.document.mapper.TemplateMapper;
import com.livingdocs.document.model.S01AccessContext;
import com.livingdocs.document.repository.DocumentTemplateJpaRepository;
import com.livingdocs.document.repository.DocumentTemplateVersionJpaRepository;
import com.livingdocs.document.repository.DocumentVersionRepository;
import com.livingdocs.document.repository.TemplateAuditRepository;
import com.livingdocs.document.security.TemplatePolicy;
import com.livingdocs.document.service.TemplateService;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Orchestrates Documentation Template read and write flows (API-138..141) with S01 fail-closed
 * authorization, PostgreSQL tenant RLS, and append-only template version history.
 */
@Service
public class TemplateServiceImpl implements TemplateService {
    private final TransactionTemplate reads;
    private final TransactionTemplate writes;
    private final DocumentVersionRepository tenantContext;
    private final DocumentTemplateJpaRepository templates;
    private final DocumentTemplateVersionJpaRepository versions;
    private final TemplateAuditRepository audits;
    private final TemplateMapper mapper;
    private final JsonMapper json;

    public TemplateServiceImpl(
            PlatformTransactionManager transactionManager,
            DocumentVersionRepository tenantContext,
            DocumentTemplateJpaRepository templates,
            DocumentTemplateVersionJpaRepository versions,
            TemplateAuditRepository audits,
            TemplateMapper mapper,
            JsonMapper json) {
        this.reads = new TransactionTemplate(transactionManager);
        this.reads.setReadOnly(true);
        this.writes = new TransactionTemplate(transactionManager);
        this.tenantContext = tenantContext;
        this.templates = templates;
        this.versions = versions;
        this.audits = audits;
        this.mapper = mapper;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TemplateListPage list(UUID workspaceId, int page, int size, String kind, S01AccessContext actor) {
        if (!TemplatePolicy.canReadWorkspace(actor, workspaceId)) {
            throw new TemplateException(ReviewErrorCode.TEMPLATE_FORBIDDEN,
                    "Workspace template read permission required.");
        }
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE) {
            throw new ReviewRequestException(ReviewErrorCode.INVALID_REQUEST, "Invalid page or size.");
        }
        String normalizedKind = (kind == null || kind.isBlank()) ? null : kind.strip();
        return reads.execute(status -> {
            // [Reused: DocumentVersionRepository.setTenant/setQueryTimeout] Activate PostgreSQL RLS and query timeout.
            tenantContext.setTenant(actor.tenantId());
            tenantContext.setQueryTimeout(5000);
            var result = templates.findActiveLibrary(actor.tenantId(), workspaceId, normalizedKind,
                    PageRequest.of(page, size));
            if (result.isEmpty()) {
                return new TemplateListPage(java.util.List.of(), page, size, result.getTotalElements());
            }
            var ids = result.getContent().stream().map(t -> t.getId()).toList();
            Map<UUID, DocumentTemplateVersionEntity> latestByTemplate = versions
                    .findLatestVersionsForTemplates(actor.tenantId(), ids).stream()
                    .collect(Collectors.toMap(DocumentTemplateVersionEntity::getTemplateId, Function.identity()));
            var items = result.getContent().stream()
                    .map(t -> mapper.toSummary(t, latestByTemplate.get(t.getId())))
                    .toList();
            return new TemplateListPage(items, page, size, result.getTotalElements());
        });
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TemplateView detail(UUID templateId, S01AccessContext actor) {
        return reads.execute(status -> {
            // [Reused: DocumentVersionRepository.setTenant/setQueryTimeout] Activate PostgreSQL RLS and query timeout.
            tenantContext.setTenant(actor.tenantId());
            tenantContext.setQueryTimeout(5000);
            var template = templates.findByTenantIdAndId(actor.tenantId(), templateId)
                    .orElseThrow(() -> new TemplateException(ReviewErrorCode.TEMPLATE_NOT_FOUND,
                            "Template not found."));
            if (!TemplatePolicy.canReadTemplate(actor, template.getScopeType(), template.getScopeRef())) {
                throw new TemplateException(ReviewErrorCode.TEMPLATE_FORBIDDEN,
                        "Template read permission required.");
            }
            var latest = versions.findTopByTenantIdAndTemplateIdOrderByVersionNoDesc(actor.tenantId(), templateId)
                    .orElseThrow(() -> new TemplateException(ReviewErrorCode.TEMPLATE_NOT_FOUND,
                            "Template version not found."));
            return mapper.toView(template, latest);
        });
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TemplateView create(UUID workspaceId, TemplateCreateRequest request, S01AccessContext actor,
            String correlationId) {
        if (!TemplatePolicy.canManageWorkspace(actor, workspaceId)) {
            throw new TemplateException(ReviewErrorCode.TEMPLATE_FORBIDDEN,
                    "Technical Lead role in workspace is required to create templates.");
        }
        UUID templateId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        Instant now = Instant.now();
        String structureRef = (request.getStructureRef() == null || request.getStructureRef().isBlank())
                ? "template://" + templateId + "/v1"
                : request.getStructureRef();
        String sectionsJson = json.writeValueAsString(request.getSections());
        String placeholdersJson = json.writeValueAsString(request.getPlaceholders());
        String rulesJson = json.writeValueAsString(request.getFormattingRules());

        try {
            return writes.execute(status -> {
                // [Reused: DocumentVersionRepository.setTenant/setQueryTimeout] Activate PostgreSQL RLS and timeout.
                tenantContext.setTenant(actor.tenantId());
                tenantContext.setQueryTimeout(5000);
                var template = DocumentTemplateEntity.activeWorkspace(
                        templateId, actor.tenantId(), workspaceId, request.getName(), request.getDocumentType(), now);
                templates.saveAndFlush(template);
                var version = DocumentTemplateVersionEntity.create(
                        versionId, actor.tenantId(), templateId, 1, structureRef,
                        sectionsJson, placeholdersJson, rulesJson, now);
                versions.saveAndFlush(version);
                audits.record(actor.tenantId(), templateId, versionId, "WORKSPACE", workspaceId,
                        actor.identityId(), "TEMPLATE_CREATED", correlationId);
                return mapper.toView(template, version);
            });
        } catch (DataIntegrityViolationException conflict) {
            if (isDuplicateTemplateName(conflict)) {
                throw new TemplateException(ReviewErrorCode.TEMPLATE_NAME_CONFLICT,
                        "An active template with this name already exists in the workspace.");
            }
            throw conflict;
        }
    }

    @Override
    @Transactional(propagation = Propagation.NEVER)
    public TemplateView patch(UUID templateId, int expectedVersionNo, TemplatePatchRequest request,
            S01AccessContext actor, String correlationId) {
        try {
            return writes.execute(status -> {
                // [Reused: DocumentVersionRepository.setTenant/setQueryTimeout] Activate PostgreSQL RLS and timeout.
                tenantContext.setTenant(actor.tenantId());
                tenantContext.setQueryTimeout(5000);
                var template = templates.findByTenantIdAndIdForUpdate(actor.tenantId(), templateId)
                        .orElseThrow(() -> new TemplateException(ReviewErrorCode.TEMPLATE_NOT_FOUND,
                                "Template not found."));
                if (!TemplatePolicy.canEditTemplate(actor, template.getScopeType(), template.getScopeRef())) {
                    throw new TemplateException(ReviewErrorCode.TEMPLATE_FORBIDDEN,
                            "Technical Lead role in workspace is required to edit this template.");
                }
                if ("RETIRED".equals(template.getStatus())) {
                    throw new TemplateException(ReviewErrorCode.TEMPLATE_RETIRED,
                            "Retired templates cannot be modified.");
                }
                var current = versions.findTopByTenantIdAndTemplateIdOrderByVersionNoDesc(actor.tenantId(), templateId)
                        .orElseThrow(() -> new TemplateException(ReviewErrorCode.TEMPLATE_NOT_FOUND,
                                "Template version not found."));
                if (current.getVersionNo() != expectedVersionNo) {
                    throw new TemplateException(ReviewErrorCode.REVISION_CONFLICT,
                            "If-Match ETag does not match the current template version.");
                }
                Instant now = Instant.now();
                template.applyUpdate(request.getName(), request.getDocumentType(), now);
                templates.saveAndFlush(template);

                DocumentTemplateVersionEntity resultVersion = current;
                if (request.hasVersionedContentChange()) {
                    int nextVersionNo = current.getVersionNo() + 1;
                    String structureRef = request.getStructureRef() != null
                            ? request.getStructureRef()
                            : "template://" + templateId + "/v" + nextVersionNo;
                    String sectionsJson = request.getSections() != null
                            ? json.writeValueAsString(request.getSections())
                            : current.getSectionsJson();
                    String placeholdersJson = request.getPlaceholders() != null
                            ? json.writeValueAsString(request.getPlaceholders())
                            : current.getPlaceholdersJson();
                    String rulesJson = request.getFormattingRules() != null
                            ? json.writeValueAsString(request.getFormattingRules())
                            : current.getFormattingRulesJson();
                    resultVersion = DocumentTemplateVersionEntity.create(
                            UUID.randomUUID(), actor.tenantId(), templateId, nextVersionNo, structureRef,
                            sectionsJson, placeholdersJson, rulesJson, now);
                    versions.saveAndFlush(resultVersion);
                }
                audits.record(actor.tenantId(), templateId, resultVersion.getId(),
                        template.getScopeType(), template.getScopeRef(),
                        actor.identityId(), "TEMPLATE_UPDATED", correlationId);
                return mapper.toView(template, resultVersion);
            });
        } catch (DataIntegrityViolationException conflict) {
            if (isDuplicateTemplateName(conflict)) {
                throw new TemplateException(ReviewErrorCode.TEMPLATE_NAME_CONFLICT,
                        "An active template with this name already exists in the workspace.");
            }
            throw conflict;
        }
    }

    private static boolean isDuplicateTemplateName(DataIntegrityViolationException ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException cve
                    && "uq_active_template_scope_name".equalsIgnoreCase(cve.getConstraintName())) {
                return true;
            }
            if (cause instanceof org.postgresql.util.PSQLException psql
                    && psql.getServerErrorMessage() != null
                    && "uq_active_template_scope_name".equalsIgnoreCase(psql.getServerErrorMessage().getConstraint())) {
                return true;
            }
            if (cause.getMessage() != null && cause.getMessage().contains("uq_active_template_scope_name")) {
                return true;
            }
        }
        return false;
    }
}
