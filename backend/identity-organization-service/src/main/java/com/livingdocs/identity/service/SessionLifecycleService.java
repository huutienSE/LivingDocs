package com.livingdocs.identity.service;

import java.util.UUID;

public interface SessionLifecycleService {
    record BrowserSession(String refreshToken, String csrfToken, long maxAgeSeconds) {}
    record RefreshedSession(UUID identityId, long authnVersion, String refreshToken, long maxAgeSeconds) {}

    UUID requireActive(UUID identityId, String refreshToken, String csrfToken);

    BrowserSession create(UUID identityId, long authnVersion);
    RefreshedSession refresh(String refreshToken, String csrfToken);
    void logout(String refreshToken, String csrfToken);
}
