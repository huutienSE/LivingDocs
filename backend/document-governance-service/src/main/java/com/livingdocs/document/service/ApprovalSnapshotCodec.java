package com.livingdocs.document.service;

import com.livingdocs.document.model.ManagerDecisionResult;

/** Encodes and decodes persisted API-124 response snapshots for idempotent replay. */
public interface ApprovalSnapshotCodec {
    String encode(ManagerDecisionResult result);

    ManagerDecisionResult decode(String snapshot);
}
