package com.livingdocs.identity.dto.request;

import jakarta.validation.constraints.*;

import lombok.*;

@Getter
@Setter
public class OAuthLinkStartRequest {
    @NotBlank
    @Size(max = 1024)
    private String proof;
}
