package com.livingdocs.security;

import org.springframework.security.oauth2.jwt.Jwt;

/** Ánh xạ JWT đã xác minh theo hợp đồng danh tính dịch vụ. */
public interface SourceServiceIdentityMapper {
    SourceServiceAuthentication authenticate(Jwt verifiedJwt);
}
