package com.livingdocs.service.impl;

import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.model.RepositoryConnectionAccessLevel;
import com.livingdocs.model.RepositoryConnectionDetailQuery;
import com.livingdocs.model.RepositoryConnectionDetailRecord;
import com.livingdocs.model.RepositoryConnectionDetailResult;
import com.livingdocs.model.RepositoryConnectionError;
import com.livingdocs.model.RepositoryConnectionListQuery;
import com.livingdocs.model.RepositoryConnectionListResult;
import com.livingdocs.model.RepositoryConnectionReadAuthorization;
import com.livingdocs.model.RepositoryConnectionStatus;
import com.livingdocs.model.S01AccessSnapshot;
import com.livingdocs.repository.RepositoryConnectionDetailStore;
import com.livingdocs.repository.RepositoryConnectionListStore;
import com.livingdocs.service.RepositoryConnectionQueryService;
import com.livingdocs.service.S01RepositoryConnectionReadAuthority;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Orchestrates API-048 read flow without holding any DB connection during remote S01 calls:
 * 1) Authorize Workspace read & resolve scope via S01 API-038,
 * 2) Short-circuit empty Consumer repositoryIds safely,
 * 3) Query PostgreSQL snapshot store (RLS + exact COUNT + bounded statement_timeout),
 * 4) Record bounded-cardinality Micrometer metrics.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.NOT_SUPPORTED)
public class RepositoryConnectionQueryServiceImpl implements RepositoryConnectionQueryService {

    private final S01RepositoryConnectionReadAuthority readAuthority;
    private final RepositoryConnectionListStore listStore;
    private final RepositoryConnectionDetailStore detailStore;
    private final ObjectProvider<MeterRegistry> meterRegistryProvider;

    /**
     * Executes API-048 read listing end-to-end:
     * 1) [Reused: S01RepositoryConnectionReadAuthority.authorizeRead] Resolve fresh S01 read scope outside DB TX,
     * 2) Short-circuit Consumer with empty repositoryIds to empty page (totalElements = 0),
     * 3) [Reused: RepositoryConnectionListStore.findPage] Run exact COUNT + PAGE in REPEATABLE READ snapshot.
     */
    @Override
    public RepositoryConnectionListResult list(RepositoryConnectionListQuery query) {
        Objects.requireNonNull(query, "query");
        String actorKind = "UNKNOWN";
        String outcome = "ERROR";
        try {
            long s01Start = System.nanoTime();
            String s01Outcome = "ERROR";
            RepositoryConnectionReadAuthorization authz;
            try {
                // [Reused: S01RepositoryConnectionReadAuthority.authorizeRead] Fresh S01 API-038 scope resolution
                authz = readAuthority.authorizeRead(
                        query.getActor(), query.getWorkspaceId(), query.getCorrelationId());
                s01Outcome = "OK";
            } catch (RepositoryConnectionException ex) {
                s01Outcome = ex.getError().name();
                throw ex;
            } finally {
                recordTimer("api048.s01.duration", s01Outcome, System.nanoTime() - s01Start);
            }
            actorKind = authz.getAccessLevel().name();

            if (authz.getAccessLevel() == RepositoryConnectionAccessLevel.CONSUMER
                    && authz.getAuthorizedRepositoryIds().isEmpty()) {
                outcome = "SUCCESS_EMPTY_SCOPE";
                recordPageSize(query);
                return new RepositoryConnectionListResult(
                        RepositoryConnectionAccessLevel.CONSUMER,
                        List.of(),
                        query.getPage(),
                        query.getSize(),
                        0L);
            }

            // [Reused: RepositoryConnectionListStore.findPage] Exact COUNT(*) + fixed-sort PAGE under RLS
            RepositoryConnectionListResult result = listStore.findPage(
                    authz.getTenantId(),
                    authz.getWorkspaceId(),
                    authz.getAccessLevel(),
                    authz.getAuthorizedRepositoryIds(),
                    query.getPage(),
                    query.getSize());
            outcome = "SUCCESS";
            recordPageSize(query);
            return result;
        } catch (RepositoryConnectionException ex) {
            outcome = ex.getError().name();
            throw ex;
        } finally {
            recordRequestOutcome(outcome, actorKind);
        }
    }

    @Override
    public RepositoryConnectionDetailResult getDetail(RepositoryConnectionDetailQuery query) {
        Objects.requireNonNull(query, "query");
        if (query.getRepositoryConnectionId() == null) {
            throw new RepositoryConnectionException(RepositoryConnectionError.INVALID_REQUEST);
        }
        String actorKind = "UNKNOWN";
        String outcome = "ERROR";
        try {
            S01AccessSnapshot snapshot;
            try {
                // [Reused: S01RepositoryConnectionReadAuthority.readSnapshot] Fresh S01 API-038 call outside DB TX
                snapshot = readAuthority.readSnapshot(query.getActor(), query.getCorrelationId());
            } catch (RepositoryConnectionException ex) {
                if (ex.getError() == RepositoryConnectionError.WORKSPACE_NOT_FOUND) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
                }
                throw ex;
            }

            RepositoryConnectionDetailRecord record = detailStore.findById(
                            snapshot.getTenantId(), query.getRepositoryConnectionId())
                    .orElseThrow(() -> new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND));

            RepositoryConnectionReadAuthorization authz;
            try {
                authz = readAuthority.authorizeWorkspaceFromSnapshot(
                        snapshot, query.getActor(), record.getWorkspaceId());
            } catch (RepositoryConnectionException ex) {
                if (ex.getError() == RepositoryConnectionError.WORKSPACE_NOT_FOUND) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
                }
                throw ex;
            }
            actorKind = authz.getAccessLevel().name();

            if (authz.getAccessLevel() == RepositoryConnectionAccessLevel.CONSUMER) {
                if (!authz.getAuthorizedRepositoryIds().contains(record.getRepositoryConnectionId())
                        || !RepositoryConnectionStatus.isConsumerUsable(record.getStatus())) {
                    throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_NOT_FOUND);
                }
            } else if (!RepositoryConnectionStatus.isAdminVisible(record.getStatus())) {
                throw new RepositoryConnectionException(RepositoryConnectionError.REPOSITORY_PERSISTENCE_UNAVAILABLE);
            }

            outcome = "SUCCESS";
            return new RepositoryConnectionDetailResult(authz.getAccessLevel(), record);
        } catch (RepositoryConnectionException ex) {
            outcome = ex.getError().name();
            throw ex;
        } finally {
            MeterRegistry registry = meterRegistryProvider.getIfAvailable();
            if (registry != null) {
                registry.counter("api049.requests", "outcome", outcome, "actor_kind", actorKind).increment();
            }
        }
    }

    private void recordRequestOutcome(String outcome, String actorKind) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.counter("api048.requests", "outcome", outcome, "actor_kind", actorKind).increment();
        }
    }

    private void recordTimer(String name, String outcome, long nanos) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.timer(name, "outcome", outcome).record(Math.max(0L, nanos), TimeUnit.NANOSECONDS);
        }
    }

    private void recordPageSize(RepositoryConnectionListQuery query) {
        MeterRegistry registry = meterRegistryProvider.getIfAvailable();
        if (registry != null) {
            registry.summary("api048.page.size", "default_size", Boolean.toString(query.isDefaultSizeUsed()))
                    .record(query.getSize());
        }
    }
}
