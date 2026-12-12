package com.livingdocs.document.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SuccessCode {
    STAFF_REVIEW_RECORDED("STAFF_REVIEW_RECORDED", "Staff review decision recorded"),
    DOCUMENT_REVALIDATED("DOCUMENT_REVALIDATED", "Document checkpoint restored"),
    DOCUMENT_REVALIDATION_BLOCKED("DOCUMENT_REVALIDATION_BLOCKED", "Source changes require document revision"),
    DOCUMENT_PUBLISHED("DOCUMENT_PUBLISHED", "Document version published"),
    DOCUMENT_SUBMITTED("DOCUMENT_SUBMITTED", "Document submitted for Staff Review"),
    REVIEW_QUEUE_LOADED("REVIEW_QUEUE_LOADED", "Staff review queue loaded"),
    REVIEW_CONTEXT_LOADED("REVIEW_CONTEXT_LOADED", "Staff review context loaded"),
    REVIEW_HISTORY_LOADED("REVIEW_HISTORY_LOADED", "Review history loaded"),
    REVIEW_COMMENTS_LOADED("REVIEW_COMMENTS_LOADED", "Review comments loaded"),
    REVIEW_COMMENT_CREATED("REVIEW_COMMENT_CREATED", "Review comment created"),
    DOCUMENT_VERSIONS_LOADED("DOCUMENT_VERSIONS_LOADED", "Document versions loaded"),
    DOCUMENT_VERSION_LOADED("DOCUMENT_VERSION_LOADED", "Document version loaded"),
    DOCUMENT_EVIDENCE_LOADED("DOCUMENT_EVIDENCE_LOADED", "Document evidence loaded"),
    DOCUMENT_LOADED("DOCUMENT_LOADED", "Document loaded"),
    WORKSPACE_DOCUMENTS_LOADED("WORKSPACE_DOCUMENTS_LOADED", "Workspace documents loaded"),
    DOCUMENT_SOURCE_LINKS_LOADED("DOCUMENT_SOURCE_LINKS_LOADED", "Document source links loaded"),
    DOCUMENT_SOURCE_LINKS_UPDATED("DOCUMENT_SOURCE_LINKS_UPDATED", "Document source links updated"),
    DOCUMENT_CONTEXT_LOADED("DOCUMENT_CONTEXT_LOADED", "Published document context loaded"),
    DOCUMENT_SOURCE_LINKS_MATCHED("DOCUMENT_SOURCE_LINKS_MATCHED", "Document source links matched"),
    COLLECTIONS_LOADED("COLLECTIONS_LOADED", "Collections loaded"),
    COLLECTION_CREATED("COLLECTION_CREATED", "Collection created"),
    TEMPLATES_LOADED("TEMPLATES_LOADED", "Templates loaded"),
    TEMPLATE_CREATED("TEMPLATE_CREATED", "Template created"),
    TEMPLATE_LOADED("TEMPLATE_LOADED", "Template loaded"),
    TEMPLATE_UPDATED("TEMPLATE_UPDATED", "Template updated"),
    DOCUMENT_CREATED("DOCUMENT_CREATED", "Document created"),
    DOCUMENT_DRAFT_CREATED("DOCUMENT_DRAFT_CREATED", "Document draft created"),
    CANDIDATE_MATERIALIZED("CANDIDATE_MATERIALIZED", "Controlled Draft materialized"),
    CANDIDATE_LOADED("CANDIDATE_LOADED", "Candidate receipt loaded"),
    DOCUMENT_DRAFT_CONTENT_UPDATED("DOCUMENT_DRAFT_CONTENT_UPDATED", "Document draft content updated"),
    DOCUMENT_DRAFT_CONTENT_UNCHANGED("DOCUMENT_DRAFT_CONTENT_UNCHANGED", "Document draft content unchanged"),
    STAFF_MINOR_EDITED("STAFF_MINOR_EDITED", "Staff correction recorded"),
    APPROVAL_QUEUE_LOADED("APPROVAL_QUEUE_LOADED", "Manager approval queue loaded"),
    APPROVAL_CONTEXT_LOADED("APPROVAL_CONTEXT_LOADED", "Manager approval context loaded"),
    MANAGER_DECISION_RECORDED("MANAGER_DECISION_RECORDED", "Manager decision recorded"),
    APPROVAL_HISTORY_LOADED("APPROVAL_HISTORY_LOADED", "Approval history loaded");

    private final String wireCode;
    private final String defaultMessage;
}
