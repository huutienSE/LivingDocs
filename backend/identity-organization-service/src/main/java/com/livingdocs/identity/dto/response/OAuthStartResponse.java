package com.livingdocs.identity.dto.response;

import lombok.*;

@Getter
@AllArgsConstructor
public class OAuthStartResponse {
    private final String authorizationUrl;
    private final long expiresIn;
}
