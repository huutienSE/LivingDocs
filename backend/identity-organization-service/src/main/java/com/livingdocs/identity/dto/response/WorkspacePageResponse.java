package com.livingdocs.identity.dto.response;

import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class WorkspacePageResponse {
    private final List<WorkspaceResponse> items;
    private final int page;
    private final int size;
    private final long totalElements;
}
