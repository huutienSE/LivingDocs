package com.livingdocs.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/** Stable RFC 9457 error codes for API-047 matching OpenAPI x-error-codes. */
@Getter
@RequiredArgsConstructor
public enum RepositoryConnectionError {
    WEBHOOK_INGRESS_DISABLED(503, "Webhook durable admission is not enabled"),
    WEBHOOK_SIGNATURE_INVALID(401, "Webhook signature is missing or invalid"),
    WEBHOOK_SECRET_UNAVAILABLE(503, "Webhook secret is not configured or unavailable"),
    WEBHOOK_ADMISSION_UNAVAILABLE(503, "Webhook event cannot currently be persisted"),
    WEBHOOK_DEADLINE_EXCEEDED(503, "Webhook processing exceeded the configured deadline"),
    REPOSITORY_NOT_FOUND(404, "Repository connection was not found"),
    PULL_REQUEST_NOT_FOUND(404, "Pull request was not found"),
    COMMIT_NOT_FOUND(404, "Commit was not found"),
    CONFIG_CHANGED(409, "Configuration revision has changed"),
    BRANCH_NOT_FOUND(422, "Exact branch cannot be verified"),
    INVALID_REQUEST(400, "Request does not match the repository connection contract"),
    UNAUTHENTICATED(401, "User identity is missing or invalid"),
    FORBIDDEN_SCOPE(403, "User does not have permission to connect a repository in this Workspace"),
    GITHUB_INSUFFICIENT_PERMISSIONS(403, "GitHub App installation lacks required repository permissions"),
    WORKSPACE_NOT_FOUND(404, "Workspace was not found in the authorized scope"),
    AUTHORIZATION_CONTEXT_NOT_FOUND(404, "Authorization context was not found in the authorized scope"),
    METHOD_NOT_ALLOWED(405, "The request method is not supported for this endpoint"),
    NOT_ACCEPTABLE(406, "Requested response media type is not supported"),
    AUTHORIZATION_CONTEXT_EXPIRED(409, "Authorization context has expired; start authorization again"),
    AUTHORIZATION_CONTEXT_CONSUMED(409, "Authorization context has already been consumed or closed"),
    AUTHORIZATION_CONTEXT_NOT_READY(409, "User authorization has not completed"),
    AUTHORIZATION_CONFIGURATION_CHANGED(409, "GitHub App configuration changed; start authorization again"),
    GITHUB_REAUTHORIZATION_REQUIRED(409, "GitHub user authorization must be started again"),
    INSTALLATION_SELECTION_CHANGED(409, "Selected installation is no longer on the current user-scoped page"),
    REPOSITORY_SELECTION_CHANGED(409, "Selected repository is no longer accessible on the selected discovery page"),
    GITHUB_INSTALLATION_SUSPENDED(409, "Selected GitHub App installation is suspended"),
    REPOSITORY_IDENTITY_MISMATCH(409, "Provider repository identity does not match the requested repository ID"),
    REPOSITORY_CONNECTION_CONFLICT(409, "Repository is already bound with a conflicting installation or state"),
    PAYLOAD_TOO_LARGE(413, "The request body exceeds the supported size"),
    UNSUPPORTED_MEDIA_TYPE(415, "This endpoint requires application/json"),
    INTERNAL_ERROR(500, "Repository connection request could not be completed"),
    USER_TOKEN_TRUST_UNAVAILABLE(503, "User token trust cannot currently be verified"),
    AUTHORIZATION_SERVICE_UNAVAILABLE(503, "Authorization service cannot currently verify Workspace access"),
    GITHUB_VERIFICATION_UNAVAILABLE(503, "GitHub repository access cannot currently be verified"),
    REPOSITORY_PERSISTENCE_UNAVAILABLE(503, "Repository connection state cannot currently be persisted");

    private final int status;
    private final String detail;

    /** Translates LIV-151 authorization/context errors into API-047 contract codes. */
    public static RepositoryConnectionError fromAuthorizationError(GitHubAuthorizationError error) {
        if (error == null) {
            return INTERNAL_ERROR;
        }
        return switch (error) {
            case INVALID_REQUEST -> INVALID_REQUEST;
            case UNAUTHENTICATED -> UNAUTHENTICATED;
            case FORBIDDEN_SCOPE -> FORBIDDEN_SCOPE;
            case GITHUB_ACCESS_DENIED -> GITHUB_INSUFFICIENT_PERMISSIONS;
            case WORKSPACE_NOT_FOUND -> WORKSPACE_NOT_FOUND;
            case AUTHORIZATION_CONTEXT_NOT_FOUND -> AUTHORIZATION_CONTEXT_NOT_FOUND;
            case METHOD_NOT_ALLOWED -> METHOD_NOT_ALLOWED;
            case NOT_ACCEPTABLE -> NOT_ACCEPTABLE;
            case AUTHORIZATION_CONTEXT_EXPIRED -> AUTHORIZATION_CONTEXT_EXPIRED;
            case AUTHORIZATION_CONTEXT_CONSUMED -> AUTHORIZATION_CONTEXT_CONSUMED;
            case AUTHORIZATION_CONTEXT_NOT_READY -> AUTHORIZATION_CONTEXT_NOT_READY;
            case AUTHORIZATION_CONFIGURATION_CHANGED -> AUTHORIZATION_CONFIGURATION_CHANGED;
            case GITHUB_REAUTHORIZATION_REQUIRED -> GITHUB_REAUTHORIZATION_REQUIRED;
            case INSTALLATION_SELECTION_CHANGED -> INSTALLATION_SELECTION_CHANGED;
            case PAYLOAD_TOO_LARGE -> PAYLOAD_TOO_LARGE;
            case UNSUPPORTED_MEDIA_TYPE -> UNSUPPORTED_MEDIA_TYPE;
            case USER_TOKEN_TRUST_UNAVAILABLE -> USER_TOKEN_TRUST_UNAVAILABLE;
            case GITHUB_AUTHORIZATION_UNAVAILABLE,
                 AUTHORIZATION_CONTEXT_UNAVAILABLE,
                 GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE -> GITHUB_VERIFICATION_UNAVAILABLE;
            case OAUTH_STATE_INVALID -> INVALID_REQUEST;
            case AUTHORIZATION_CONTEXT_LIMIT_REACHED,
                 INTERNAL_ERROR -> INTERNAL_ERROR;
        };
    }
}
