package com.livingdocs.model;

import lombok.Getter;

/** Domain result for API-049 combining authorized access tier and stored connection record. */
@Getter
public class RepositoryConnectionDetailResult {
    private final RepositoryConnectionAccessLevel accessLevel;
    private final RepositoryConnectionDetailRecord record;

    public RepositoryConnectionDetailResult(
            RepositoryConnectionAccessLevel accessLevel,
            RepositoryConnectionDetailRecord record) {
        this.accessLevel = accessLevel;
        this.record = record;
    }
}
