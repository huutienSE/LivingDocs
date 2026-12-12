package com.livingdocs.security;

import com.livingdocs.model.SourceScope;
import java.util.List;
import java.util.UUID;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component("sourceServiceIdentity")
public final class S01SourceServiceIdentityMapper implements SourceServiceIdentityMapper {
    @Override
    public SourceServiceAuthentication authenticate(Jwt jwt) {
        String workload = jwt.getSubject();
        Object operation = jwt.getClaims().get("operation");
        String path;
        if ("workload:s01".equals(workload) && "repository-binding:verify".equals(operation)) {
            path = "/internal/v1/repository-bindings/verify";
        } else if (("workload:s03".equals(workload) || "workload:s04".equals(workload))
                && "source:resolve".equals(operation)) {
            path = "/internal/v1/source/resolve";
        } else if (("workload:s03".equals(workload) || "workload:s04".equals(workload))
                && "source:validate".equals(operation)) {
            path = "/internal/v1/source/validate";
        } else if ("workload:s04".equals(workload) && "source:candidate-validate".equals(operation)) {
            path = "/internal/v1/source/validate";
        } else if (("workload:s03".equals(workload) || "workload:s04".equals(workload))
                && "source:content".equals(operation)) {
            path = "/internal/v1/source/content";
        } else {
            throw invalidIdentity();
        }
        if (!"POST".equals(jwt.getClaims().get("http_method"))
                || !path.equals(jwt.getClaims().get("http_path"))
                || jwt.hasClaim("action") || jwt.hasClaim("actor_token_sha256")) {
            throw invalidIdentity();
        }

        Long bindingRevision = "repository-binding:verify".equals(operation) ? null : positiveBindingRevision(jwt);
        var scope = new SourceScope(uuidClaim(jwt, "tenant_id"), uuidClaim(jwt, "workspace_id"), jwt.getExpiresAt(), bindingRevision);
        return new SourceServiceAuthentication(workload, scope, uuidClaim(jwt, "repository_connection_id"),
                List.of(new SimpleGrantedAuthority((String) operation)));
    }

    private static UUID uuidClaim(Jwt jwt, String claim) {
        if (!(jwt.getClaims().get(claim) instanceof String value) || value.length() != 36) {
            throw invalidIdentity();
        }
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value) && !id.equals(new UUID(0, 0))) {
                return id;
            }
        } catch (IllegalArgumentException invalid) {
            throw invalidIdentity();
        }
        throw invalidIdentity();
    }

    private static long positiveBindingRevision(Jwt jwt) {
        Object value = jwt.getClaims().get("binding_revision");
        if (!(value instanceof Integer || value instanceof Long)) throw invalidIdentity();
        long revision = ((Number) value).longValue();
        if (revision < 1) throw invalidIdentity();
        return revision;
    }

    private static BadCredentialsException invalidIdentity() {
        return new BadCredentialsException("Invalid S01 source service identity");
    }
}
