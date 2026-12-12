package com.livingdocs.dto.request;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Optional request body for API-050 controlled repository disconnection. */
@Getter
@Setter
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = false)
public class RepositoryDisconnectRequest {

    @Schema(nullable = true, minLength = 1, maxLength = 500, description = "Optional human-readable disconnection reason")
    private String reason;
}
