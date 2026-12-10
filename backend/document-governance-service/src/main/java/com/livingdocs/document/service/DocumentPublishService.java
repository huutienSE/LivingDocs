package com.livingdocs.document.service;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

public interface DocumentPublishService {
    Outcome publish(UUID versionId, long expectedRevision, String key, Jwt jwt, String correlation);

    record Outcome(int status, Long revision, String body) {}
}
