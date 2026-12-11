package com.livingdocs.identity.dto.response;

import lombok.*;

@Getter
@AllArgsConstructor
public class OAuthReauthenticationResponse {
    private final String proof;
    private final long expiresIn;
}
