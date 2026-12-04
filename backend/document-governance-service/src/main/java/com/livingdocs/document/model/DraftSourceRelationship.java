package com.livingdocs.document.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum DraftSourceRelationship {
    CODE_RELATED("MANUAL_DRAFT_CODE_COMMIT"),
    INDEPENDENT("MANUAL_DRAFT_REPOSITORY_CONTEXT");

    private final String evidenceType;
}
