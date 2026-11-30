package com.livingdocs.document.exception;

public final class PermissionRevokedException extends ReviewException {
    public PermissionRevokedException() {
        super(ReviewErrorCode.PERMISSION_REVOKED, "Current approval permission is no longer granted.");
    }
}
