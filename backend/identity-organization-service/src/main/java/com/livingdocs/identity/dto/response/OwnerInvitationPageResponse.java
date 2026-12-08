package com.livingdocs.identity.dto.response;

import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public class OwnerInvitationPageResponse {
    private final List<OwnerInvitationResponse> items;
    private final long totalCount;
    private final int page;
    private final int size;
}
