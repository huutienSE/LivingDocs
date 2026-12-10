package com.livingdocs.identity.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
@Schema(requiredProperties = {"items", "nextCursor"})
public final class PlatformCursorPage<T> {
    private final List<T> items;

    @Schema(nullable = true)
    private final String nextCursor;
}
