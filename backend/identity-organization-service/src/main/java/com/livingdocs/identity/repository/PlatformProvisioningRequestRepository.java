package com.livingdocs.identity.repository;

import com.livingdocs.identity.dto.request.PlatformProvisioningDecisionRequest;
import com.livingdocs.identity.dto.response.PlatformProvisioningDecisionView;
import com.livingdocs.identity.dto.response.PlatformProvisioningRequestPage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class PlatformProvisioningRequestRepository {
    private final JdbcTemplate jdbc;

    public PlatformProvisioningRequestPage list(PlatformProvisioningRequestPage.Status status, int page, int size) {
        return jdbc.query("SELECT * FROM identity.list_platform_provisioning_requests(?, ?, ?)",
                (ResultSetExtractor<PlatformProvisioningRequestPage>) rows -> {
                    List<PlatformProvisioningRequestPage.Item> items = new ArrayList<>();
                    long total = 0;
                    while (rows.next()) {
                        total = rows.getLong("total_elements");
                        UUID id = rows.getObject("request_id", UUID.class);
                        if (id == null) continue;
                        items.add(new PlatformProvisioningRequestPage.Item(id,
                                rows.getObject("requester_identity_id", UUID.class),
                                rows.getString("organization_name"), rows.getString("purpose"),
                                PlatformProvisioningRequestPage.Status.valueOf(rows.getString("status")),
                                rows.getTimestamp("created_at").toInstant(), rows.getLong("row_version")));
                    }
                    return new PlatformProvisioningRequestPage(items, page, size, total);
                }, status.name(), (long) page * size, size);
    }

    public PlatformProvisioningDecisionView decide(UUID request, UUID key, PlatformProvisioningDecisionRequest body,
                                                   String correlationId) {
        return jdbc.queryForObject("SELECT * FROM identity.decide_platform_provisioning_request(?, ?, ?, ?, ?, ?)",
                (rs, row) -> new PlatformProvisioningDecisionView(rs.getObject("request_id", UUID.class),
                        PlatformProvisioningDecisionView.Status.valueOf(rs.getString("status")),
                        rs.getLong("row_version"), rs.getTimestamp("decided_at").toInstant()),
                request, key, body.getDecision().name(), body.getReason(), body.getExpectedVersion(), correlationId);
    }
}
