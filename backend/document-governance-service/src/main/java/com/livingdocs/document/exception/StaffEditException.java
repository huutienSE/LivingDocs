package com.livingdocs.document.exception;

/** Typed failures for bounded corrections and immutable editor-history enforcement. */
public final class StaffEditException extends ReviewException {
    private StaffEditException(ReviewErrorCode code, String message) { super(code, message); }
    public static StaffEditException scope() { return new StaffEditException(ReviewErrorCode.EDIT_SCOPE_INVALID, "Correction must target unique, unchanged prose inside the allowed snapshot scope."); }
    public static StaffEditException snapshot() { return new StaffEditException(ReviewErrorCode.EDIT_SNAPSHOT_UNAVAILABLE, "A readable canonical content snapshot and format are required."); }
    public static StaffEditException changed() { return new StaffEditException(ReviewErrorCode.EDIT_BASE_CHANGED, "Content, template or source binding changed. Reload before editing."); }
    public static StaffEditException source() { return new StaffEditException(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT, "Complete persisted repository source binding is required. No source validation was performed."); }
    public static StaffEditException selfApproval() { return new StaffEditException(ReviewErrorCode.SELF_APPROVAL_FORBIDDEN, "An Identity that edited this version cannot Final Approve it."); }
}
