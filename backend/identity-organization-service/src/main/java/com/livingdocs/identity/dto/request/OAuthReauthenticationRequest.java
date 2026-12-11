package com.livingdocs.identity.dto.request;

import jakarta.validation.constraints.*;

import lombok.*;

@Getter
@Setter
public class OAuthReauthenticationRequest {
    @NotBlank
    @Size(max = 1024)
    private String password;
}
