package com.livingdocs.identity.service.impl;

import com.livingdocs.identity.dto.request.PlatformAdminAssignmentRequest;
import com.livingdocs.identity.dto.request.PlatformIdentityStatusRequest;
import com.livingdocs.identity.dto.request.PlatformTenantStatusRequest;
import com.livingdocs.identity.dto.response.PlatformAdminAuditEventView;
import com.livingdocs.identity.dto.response.PlatformCursorPage;
import com.livingdocs.identity.dto.response.PlatformIdentityView;
import com.livingdocs.identity.dto.response.PlatformOverviewView;
import com.livingdocs.identity.dto.response.PlatformTenantView;
import com.livingdocs.identity.exception.AuthorityException;
import com.livingdocs.identity.repository.PlatformAdministrationRepository;
import com.livingdocs.identity.security.TenantContext;
import com.livingdocs.identity.service.PlatformAdministrationService;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class PlatformAdministrationServiceImpl implements PlatformAdministrationService {
    private final TenantContext context;
    private final PlatformAdministrationRepository repository;

    @Override
    public PlatformOverviewView overview(Actor actor) {
        return execute(() -> context.readForIdentity(actor.identityId(), () -> repository.overview(actor.authnVersion())));
    }

    @Override
    public PlatformCursorPage<PlatformTenantView.Summary> tenants(Actor actor, PlatformTenantStatusRequest.Status status,
            String prefix, String cursor, int size) {
        Cursor position = Cursor.decode(cursor, false);
        int limit = checkedLimit(size);
        return execute(() -> context.readForIdentity(actor.identityId(), () -> page(
                repository.tenants(actor.authnVersion(), name(status), filter(prefix, 100),
                        position.time(), position.id(), limit), size,
                row -> new Cursor(row.getCreatedAt(), row.getTenantId(), 0, null))));
    }

    @Override
    public PlatformTenantView tenant(Actor actor, UUID id) {
        return execute(() -> context.readForIdentity(actor.identityId(), () -> repository.tenant(actor.authnVersion(), id)
                .orElseThrow(() -> new AdministrationFailure(Reason.NOT_FOUND))));
    }

    @Override
    public PlatformTenantView.StatusResult setTenantStatus(Actor actor, UUID id, PlatformTenantStatusRequest request,
            String correlation) {
        return execute(() -> context.writeForIdentity(actor.identityId(), () ->
                repository.tenantStatus(actor.authnVersion(), id, request, reason(request.getReason()), correlation)));
    }

    @Override
    public PlatformCursorPage<PlatformIdentityView.Summary> identities(Actor actor, PlatformIdentityView.Status status,
            String email, String cursor, int size) {
        Cursor position = Cursor.decode(cursor, false);
        int limit = checkedLimit(size);
        return execute(() -> context.readForIdentity(actor.identityId(), () -> page(
                repository.identities(actor.authnVersion(), name(status), filter(email, 320),
                        position.time(), position.id(), limit), size,
                row -> new Cursor(row.getCreatedAt(), row.getIdentityId(), 0, null))));
    }

    @Override
    public PlatformIdentityView identity(Actor actor, UUID id) {
        return execute(() -> context.readForIdentity(actor.identityId(), () -> repository.identity(actor.authnVersion(), id)
                .orElseThrow(() -> new AdministrationFailure(Reason.NOT_FOUND))));
    }

    @Override
    public PlatformIdentityView.StatusResult setIdentityStatus(Actor actor, UUID id, PlatformIdentityStatusRequest request,
            String correlation) {
        return execute(() -> context.writeForIdentity(actor.identityId(), () ->
                repository.identityStatus(actor.authnVersion(), id, request, reason(request.getReason()), correlation)));
    }

    @Override
    public PlatformIdentityView.AssignmentResult setPlatformAdmin(Actor actor, UUID id, PlatformAdminAssignmentRequest request,
            String correlation) {
        return execute(() -> context.writeForIdentity(actor.identityId(), () ->
                repository.adminAssignment(actor.authnVersion(), id, request, reason(request.getReason()), correlation)));
    }

    @Override
    public PlatformCursorPage<PlatformAdminAuditEventView> audit(Actor actor, AuditQuery query) {
        Cursor position = Cursor.decode(query.cursor(), true);
        Instant to = query.to() != null ? query.to() : position.windowEnd() != null ? position.windowEnd() : Instant.now();
        Instant from = query.from() == null ? to.minus(Duration.ofDays(30)) : query.from();
        if (!from.isBefore(to) || Duration.between(from, to).compareTo(Duration.ofDays(90)) > 0
                || (position.windowEnd() != null && !to.equals(position.windowEnd()))) {
            throw new IllegalArgumentException("Invalid audit window");
        }
        String action = filter(query.action(), 64);
        var normalized = new AuditQuery(action, query.actorIdentityId(), query.targetKind(), query.targetId(),
                query.from(), query.to(), query.cursor(), query.size());
        int limit = checkedLimit(query.size());
        return execute(() -> context.readForIdentity(actor.identityId(), () -> page(
                repository.audit(actor.authnVersion(), normalized, from, to, position.time(),
                        position.id() == null ? null : position.source(), position.id(), limit),
                query.size(), row -> new Cursor(row.getOccurredAt(), row.getAuditId(),
                        row.getSource().ordinal() + 1, to))));
    }

    private static String name(Enum<?> value) {
        return value == null ? null : value.name();
    }

    private static String filter(String value, int maximum) {
        if (value == null) return null;
        String trimmed = value.strip();
        if (trimmed.isEmpty() || trimmed.length() > maximum) throw new IllegalArgumentException("Invalid filter");
        return trimmed;
    }

    private static String reason(String value) {
        String normalized = value.strip();
        if (normalized.length() < 8 || normalized.length() > 500) throw new IllegalArgumentException("Invalid reason");
        return normalized;
    }

    private static int checkedLimit(int size) {
        if (size < 1 || size > 100) throw new IllegalArgumentException("Page size must be 1–100");
        return size + 1;
    }

    private static <T> PlatformCursorPage<T> page(List<T> rows, int size, Function<T, Cursor> next) {
        if (rows.size() <= size) return new PlatformCursorPage<>(rows, null);
        return new PlatformCursorPage<>(List.copyOf(rows.subList(0, size)), next.apply(rows.get(size - 1)).encode());
    }

    private static <T> T execute(Supplier<T> action) {
        try {
            return action.get();
        } catch (DataAccessException ex) {
            if (ex.getMostSpecificCause() instanceof SQLException sql && sql.getSQLState() != null) {
                throw switch (sql.getSQLState()) {
                    case "22023" -> new IllegalArgumentException("Invalid administration parameters");
                    case "P1941" -> new AuthorityException("PLATFORM_PERMISSION_REQUIRED");
                    case "P1942" -> new AdministrationFailure(Reason.NOT_FOUND);
                    case "P1943" -> new AdministrationFailure(Reason.STALE);
                    case "P1944" -> new AdministrationFailure(Reason.LAST_OWNER);
                    case "P1945" -> new AdministrationFailure(Reason.LAST_ADMIN);
                    case "P1946" -> new AdministrationFailure(Reason.SELF_ACTION);
                    case "P1947" -> new AdministrationFailure(Reason.INELIGIBLE);
                    case "P1948" -> new AdministrationFailure(Reason.REVOKE_FIRST);
                    case "P1949" -> new AdministrationFailure(Reason.TOKEN_REVOKED);
                    default -> new AdministrationFailure(Reason.UNAVAILABLE);
                };
            }
            throw new AdministrationFailure(Reason.UNAVAILABLE);
        }
    }

    private record Cursor(Instant time, UUID id, int source, Instant windowEnd) {
        private String encode() {
            String payload = time + "|" + id + "|" + source + "|" + (windowEnd == null ? "" : windowEnd);
            return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        }

        private static Cursor decode(String token, boolean audit) {
            if (token == null) return new Cursor(null, null, 0, null);
            if (token.length() > 256) throw new IllegalArgumentException("Invalid cursor");
            try {
                String[] parts = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8).split("\\|", -1);
                if (parts.length != 4) throw new IllegalArgumentException("Invalid cursor");
                int source = Integer.parseInt(parts[2]);
                if (audit ? source < 1 || source > 2 : source != 0 || !parts[3].isEmpty()) {
                    throw new IllegalArgumentException("Invalid cursor");
                }
                return new Cursor(Instant.parse(parts[0]), UUID.fromString(parts[1]), source,
                        audit ? Instant.parse(parts[3]) : null);
            } catch (java.time.DateTimeException | IllegalArgumentException ex) {
                throw new IllegalArgumentException("Invalid cursor");
            }
        }
    }
}
