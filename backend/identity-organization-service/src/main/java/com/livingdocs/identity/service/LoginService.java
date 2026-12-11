package com.livingdocs.identity.service;

import java.util.UUID;

public interface LoginService {

    record AuthenticatedIdentity(UUID identityId, long authnVersion) {}

    AuthenticatedIdentity verifyCredentials(String email, String rawPassword);
}
