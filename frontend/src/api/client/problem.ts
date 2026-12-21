import axios from "axios";

export interface ApiProblem {
  status: number;
  code: string;
  title?: string;
  detail?: string;
  correlationId?: string;
  retryAfterSeconds?: number;
}

/**
 * Typed error representing normalized RFC 9457 problem+json or Gateway fallback errors.
 */
export class ApiProblemError extends Error {
  readonly status: number;
  readonly code: string;
  readonly title?: string;
  readonly detail?: string;
  readonly correlationId?: string;
  readonly retryAfterSeconds?: number;

  constructor(problem: ApiProblem) {
    super(describeError(problem));
    this.name = "ApiProblemError";
    this.status = problem.status;
    this.code = problem.code;
    this.title = problem.title;
    this.detail = problem.detail;
    this.correlationId = problem.correlationId;
    this.retryAfterSeconds = problem.retryAfterSeconds;
  }
}

interface RawProblemBody {
  status?: unknown;
  code?: unknown;
  title?: unknown;
  detail?: unknown;
  correlationId?: unknown;
}

function asString(value: unknown): string | undefined {
  return typeof value === "string" && value.trim().length > 0 ? value : undefined;
}

function parseRetryAfter(headerValue: unknown): number | undefined {
  if (typeof headerValue !== "string") {
    return undefined;
  }
  const parsed = Number.parseInt(headerValue, 10);
  return Number.isFinite(parsed) && parsed >= 0 ? parsed : undefined;
}

function defaultCodeForStatus(status: number): string {
  switch (status) {
    case 400:
      return "INVALID_REQUEST";
    case 401:
      return "UNAUTHORIZED";
    case 403:
      return "FORBIDDEN";
    case 404:
      return "NOT_FOUND";
    case 409:
      return "CONFLICT";
    case 412:
      return "PRECONDITION_FAILED";
    case 428:
      return "PRECONDITION_REQUIRED";
    case 429:
      return "RATE_LIMITED";
    case 503:
      return "SERVICE_UNAVAILABLE";
    default:
      return status >= 500 ? "INTERNAL_ERROR" : "REQUEST_FAILED";
  }
}

/**
 * Normalizes any Axios/network/HTTP failure into an ApiProblemError, including
 * Gateway 401 responses that omit a full RFC 9457 problem+json payload.
 */
export function toApiProblem(error: unknown): ApiProblemError {
  if (error instanceof ApiProblemError) {
    return error;
  }

  if (axios.isAxiosError(error)) {
    const response = error.response;
    if (!response) {
      return new ApiProblemError({
        status: 0,
        code: "NETWORK_ERROR",
        detail: "Unable to reach the server. Check your connection and try again.",
      });
    }

    const status = response.status;
    const raw =
      response.data && typeof response.data === "object"
        ? (response.data as RawProblemBody)
        : undefined;

    const retryAfterSeconds = parseRetryAfter(
      response.headers?.["retry-after"] ?? response.headers?.["Retry-After"],
    );

    return new ApiProblemError({
      status: typeof raw?.status === "number" ? raw.status : status,
      code: asString(raw?.code) ?? defaultCodeForStatus(status),
      title: asString(raw?.title),
      detail: asString(raw?.detail),
      correlationId: asString(raw?.correlationId),
      retryAfterSeconds,
    });
  }

  if (error instanceof Error) {
    return new ApiProblemError({
      status: 0,
      code: "UNEXPECTED_ERROR",
      detail: error.message,
    });
  }

  return new ApiProblemError({
    status: 0,
    code: "UNEXPECTED_ERROR",
  });
}

const USER_ERROR_MESSAGES: Record<string, string> = {
  INVALID_CREDENTIALS: "Incorrect email or password.",
  LOGIN_SECURITY_UNAVAILABLE: "Sign in is temporarily unavailable. Please try again shortly.",
  SESSION_INVALID: "Your session has expired. Sign in again to continue.",
  SESSION_REPLAYED: "Your session has expired. Sign in again to continue.",
  SESSION_CSRF_INVALID: "We could not verify your session. Please try again.",
  SESSION_ORIGIN_DENIED: "Your session could not be verified on this page.",
  SESSION_SECURITY_UNAVAILABLE: "Session service is temporarily unavailable. Please try again.",
  SESSION_RATE_LIMITED: "Too many attempts. Please wait a moment and try again.",
  SESSION_CHANGED: "Your session changed. Please try again.",
  SESSION_RESTORED_RETRY_ACTION: "Your session was restored. Please try your action again.",
  UNAUTHORIZED: "Your session has expired. Sign in again to continue.",
  IDENTITY_ALREADY_EXISTS: "An account with this email already exists.",
  TENANT_OWNER_REQUIRED: "Only an organization owner can perform this action.",
  PLATFORM_PROVISIONING_PERMISSION_REQUIRED: "You no longer have permission to perform this action on organization requests.",
  PROVISIONING_REQUEST_ALREADY_DECIDED: "This request was already decided. Review its latest status.",
  PROVISIONING_REQUEST_VERSION_CONFLICT: "This request changed. Review the latest details before confirming your decision again.",
  PROVISIONING_REQUESTER_INELIGIBLE: "The requester is no longer eligible for approval. You can still reject the pending request.",
  TENANT_MEMBERSHIP_REQUIRED: "Your account is not an active member of this organization.",
  GRANT_SCOPE_DENIED: "You do not have permission to manage repository access here.",
  SELF_VERIFICATION_DENIED: "You cannot verify your own repository access request. Ask another owner.",
  INVITATION_NOT_AVAILABLE: "This invitation is no longer active or has expired.",
  MEMBERSHIP_NOT_AVAILABLE: "This membership record is no longer active.",
  ROLE_SET_CHANGED: "Roles for this member were updated elsewhere. Reload the latest roles and try again.",
  ADMIN_CONFLICT: "This change conflicts with the current organization or membership state. Refresh and try again.",
  GRANT_CONFLICT: "This repository access request conflicts with the current grant or repository status.",
  BINDING_UNAVAILABLE: "Repository verification service is temporarily unavailable. Please try again shortly.",
  REVIEW_FORBIDDEN: "You do not have reviewer permissions in this workspace.",
  FORBIDDEN_SCOPE: "You do not have permission to submit drafts for this document.",
  APPROVAL_FORBIDDEN: "You do not have final approval permissions in this workspace.",
  PUBLISH_FORBIDDEN: "You do not have permission to publish this document version.",
  PUBLISH_BUSY: "Publishing is temporarily busy. Retry shortly.",
  DOCUMENT_CREATION_FORBIDDEN: "You do not have permission to create documents for this repository.",
  COLLECTION_NOT_FOUND: "The selected collection could not be found in this workspace.",
  COLLECTION_NOT_ACTIVE: "The selected collection is inactive and cannot accept new documents.",
  DOCUMENT_NOT_FOUND: "The requested document could not be found.",
  TEMPLATE_NAME_CONFLICT: "An active template with this name already exists.",
  TEMPLATE_VERSION_NOT_FOUND: "The selected template version could not be found.",
  SOURCE_TARGET_NOT_FOUND: "The selected branch or pull request could not be found in this repository.",
  SOURCE_PATH_NOT_FOUND:
    "One or more linked source file paths were not found or cannot be read at the pinned commit.",
  PULL_REQUEST_NOT_FOUND: "The requested pull request could not be found in this repository.",
  COMMIT_NOT_FOUND: "The requested commit could not be found in this repository.",
  SOURCE_MAPPING_STATE_INVALID:
    "Source links can only be updated while the version is in Draft status.",
  DOCUMENT_SOURCE_REQUIRED: "Bind a repository source context before updating or submitting this draft.",
  STALE_SHA: "The target branch or pull request has new commits. Refresh source details and retry.",
  SOURCE_RESOLVE_UNAVAILABLE: "Unable to verify the repository branch or pull request right now. Try again shortly.",
  DOCUMENT_VERSION_NOT_FOUND: "The requested document version could not be found.",
  STATE_TRANSITION_FORBIDDEN: "This action is not allowed for the current item status.",
  REVISION_CONFLICT: "This item changed while you were editing. Refresh and try again.",
  PRECONDITION_FAILED: "This item changed while you were editing. Refresh and try again.",
  PRECONDITION_REQUIRED: "Refresh the latest version before saving changes.",
  INVALID_IF_MATCH: "Refresh the latest version before saving changes.",
  IDEMPOTENCY_CONFLICT: "A matching request is already being processed with different data.",
  REPLAY_SNAPSHOT_UNAVAILABLE: "The previous submission receipt is unavailable. Refresh and verify the current status.",
  SOURCE_CHANGED_REVALIDATION_REQUIRED: "The repository changed since last review. Revalidate before continuing.",
  RETURN_REASON_REQUIRED: "Provide feedback explaining what needs revision before returning this draft.",
  SUBMIT_EVIDENCE_REQUIRED: "Source evidence is required before submitting this draft for review.",
  REVIEW_EVIDENCE_REQUIRED: "Attach or capture source evidence before passing this review.",
  REVIEW_EVIDENCE_INVALID: "One or more selected evidence items are invalid for this version.",
  SOURCE_EVIDENCE_INSUFFICIENT: "Source verification evidence is incomplete for submission or review.",
  EVIDENCE_LIMIT_EXCEEDED: "Too many evidence references were selected. Reduce the selection and try again.",
  DUPLICATE_EVIDENCE: "Each evidence item can only be referenced once.",
  SOURCE_VALIDATION_UNAVAILABLE: "Source verification service is temporarily unavailable. Try again shortly.",
  CONCURRENT_REVIEW: "Another review update occurred at the same time. Refresh and try again.",
  EDIT_SCOPE_INVALID: "Only plain prose paragraphs from the original draft can be edited directly.",
  EDIT_SNAPSHOT_UNAVAILABLE: "Unable to load the current prose snapshot for editing. Refresh and try again.",
  EDIT_BASE_CHANGED: "Draft content changed before your edit was applied. Reload the review context and retry.",
  SELF_APPROVAL_FORBIDDEN: "You cannot approve your own submission. Ask another manager.",
  AUTHORIZATION_UNAVAILABLE: "Access verification is temporarily unavailable. Please try again shortly.",
  AUTHORITY_UNAVAILABLE: "Access service is temporarily unavailable. Please try again shortly.",
  PERSISTENCE_ERROR: "A server error occurred while saving changes. Please try again.",
  UNAUTHENTICATED: "Your session has expired. Sign in again to continue.",
  USER_TOKEN_TRUST_UNAVAILABLE: "Session verification is temporarily unavailable. Please try again shortly.",
  WORKSPACE_NOT_FOUND: "The requested workspace could not be found.",
  AUTHORIZATION_CONTEXT_NOT_FOUND: "This GitHub authorization session could not be found. Start authorization again.",
  AUTHORIZATION_CONTEXT_EXPIRED: "This GitHub authorization session expired. Start authorization again.",
  AUTHORIZATION_CONTEXT_CONSUMED: "This GitHub authorization session was already used or cancelled. Start authorization again.",
  AUTHORIZATION_CONTEXT_NOT_READY: "Complete GitHub authorization in your browser before continuing.",
  AUTHORIZATION_CONFIGURATION_CHANGED: "GitHub integration settings changed. Start authorization again.",
  AUTHORIZATION_CONTEXT_LIMIT_REACHED: "Too many active GitHub authorization sessions. Cancel an older session or wait before trying again.",
  OAUTH_STATE_INVALID: "The GitHub sign-in link is invalid or expired. Start authorization again.",
  GITHUB_REAUTHORIZATION_REQUIRED: "GitHub requires you to authorize again before continuing.",
  GITHUB_ACCESS_DENIED: "GitHub denied access for this authorization.",
  GITHUB_INSUFFICIENT_PERMISSIONS: "The GitHub App installation is missing required repository permissions.",
  INSTALLATION_SELECTION_CHANGED: "The selected GitHub installation is no longer on this page. Refresh installations and try again.",
  REPOSITORY_SELECTION_CHANGED: "The selected repository is no longer available on this page. Refresh repositories and try again.",
  GITHUB_INSTALLATION_SUSPENDED: "The selected GitHub App installation is suspended. Unsuspend it in GitHub and try again.",
  REPOSITORY_IDENTITY_MISMATCH: "The selected repository no longer matches GitHub records. Refresh and try again.",
  REPOSITORY_CONNECTION_CONFLICT: "This repository is already connected with a conflicting installation or status.",
  GITHUB_AUTHORIZATION_UNAVAILABLE: "GitHub authorization is temporarily unavailable. Please try again shortly.",
  AUTHORIZATION_CONTEXT_UNAVAILABLE: "GitHub authorization status is temporarily unavailable. Please try again shortly.",
  GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE: "GitHub repository connection is not configured in this environment.",
  AUTHORIZATION_SERVICE_UNAVAILABLE: "Access verification is temporarily unavailable. Please try again shortly.",
  GITHUB_VERIFICATION_UNAVAILABLE: "Unable to verify repository access with GitHub right now. Please try again shortly.",
  REPOSITORY_PERSISTENCE_UNAVAILABLE: "Repository connection service is temporarily unavailable. Please try again shortly.",
  OAUTH_PROVIDER_UNAVAILABLE: "Unable to verify your account with the sign-in provider right now. Please try again shortly.",
  OAUTH_CONSENT_DENIED: "You cancelled sign-in with your provider.",
  OAUTH_ACCOUNT_CONFLICT: "An account with this email already exists. Sign in with your existing method first.",
  OAUTH_EMAIL_UNVERIFIED: "Your provider account requires a verified primary email address.",
  OAUTH_PROVIDER_SCOPE_MISSING: "Required profile and email permissions were not granted. Please try again.",
  OAUTH_REQUEST_INVALID: "Unable to complete sign-in. The link may have expired or already been used.",
  OAUTH_REAUTH_REQUIRED: "Verify your identity again before linking another sign-in provider.",
  OAUTH_REAUTH_EXPIRED: "Your verification window expired. Re-authenticate to continue.",
  PAYLOAD_TOO_LARGE: "The request is too large to process.",
  RATE_LIMITED: "Too many attempts. Please wait a moment and try again.",
  INVALID_REQUEST: "Please check your input and try again.",
  NETWORK_ERROR: "Unable to connect to the server. Please try again.",
};

const GRANT_CONFLICT_DETAIL_MESSAGES: Record<string, string> = {
  "Active grant already exists":
    "An active repository access request already exists for this member and repository.",
  "Repository binding is not active":
    "This repository connection is not active yet and cannot be verified.",
  "Binding revision changed; request a new grant":
    "The repository connection changed. Submit a new access request.",
  "Grant changed during binding lookup":
    "This request changed while verifying. Refresh and try again.",
  "Grant cannot be verified":
    "This request can no longer be verified in its current state.",
};

/**
 * Returns true when an API failure indicates a Candidate or Planned endpoint is not yet active.
 */
export function isEndpointNotImplemented(error: unknown): boolean {
  const status = toApiProblem(error).status;
  return status === 404 || status === 405 || status === 501;
}

/**
 * Returns the backend correlation ID from an ApiProblemError when available for diagnostics.
 */
export function getProblemCorrelationId(error: unknown): string | undefined {
  return error instanceof ApiProblemError ? error.correlationId : undefined;
}

/**
 * Translates backend problem payloads into concise, jargon-free product English for UI display.
 */
export function describeError(input: ApiProblem | ApiProblemError | unknown): string {
  const problem =
    input instanceof ApiProblemError
      ? input
      : input && typeof input === "object" && "code" in input && "status" in input
        ? (input as ApiProblem)
        : toApiProblem(input);

  if ((problem.code === "RATE_LIMITED" || problem.code === "SESSION_RATE_LIMITED") &&
      problem.retryAfterSeconds !== undefined) {
    return `Too many attempts. Please wait ${problem.retryAfterSeconds}s and try again.`;
  }

  if (problem.code === "GRANT_CONFLICT" && problem.detail) {
    const specific = GRANT_CONFLICT_DETAIL_MESSAGES[problem.detail];
    if (specific) {
      return specific;
    }
  }

  const mapped = USER_ERROR_MESSAGES[problem.code];
  if (mapped) {
    return mapped;
  }

  if (problem.status === 400) {
    return USER_ERROR_MESSAGES.INVALID_REQUEST;
  }
  if (problem.status === 401) {
    return USER_ERROR_MESSAGES.UNAUTHORIZED;
  }
  if (problem.status === 403) {
    return "You do not have permission to perform this action.";
  }
  if (problem.status === 404) {
    return "The requested resource could not be found.";
  }
  if (problem.status === 409 || problem.status === 412) {
    return USER_ERROR_MESSAGES.REVISION_CONFLICT;
  }
  if (problem.status === 422) {
    return "The request could not be completed with the current content or evidence.";
  }
  if (problem.status === 429) {
    return USER_ERROR_MESSAGES.RATE_LIMITED;
  }
  if (problem.status === 503) {
    return USER_ERROR_MESSAGES.AUTHORIZATION_UNAVAILABLE;
  }
  if (problem.status >= 500) {
    return "Something went wrong on the server. Please try again.";
  }

  return problem.detail ?? "Something went wrong. Please try again.";
}
