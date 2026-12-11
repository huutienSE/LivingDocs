package com.livingdocs.client;

import com.livingdocs.config.GitHubAuthorizationProperties;
import com.livingdocs.exception.GitHubAuthorizationException;
import com.livingdocs.model.GitHubAuthorizationError;
import com.livingdocs.model.GitHubUserAuthorization;
import com.livingdocs.model.GitHubAuthorizationDiscovery;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Pinned GitHub origins only; no automatic redirects, retries, token refresh or provider-body logging. */
@Component
public class GitHubAuthorizationClient implements AutoCloseable {
    private final GitHubAuthorizationProperties properties;
    private final GitHubAuthorizationIo io;
    private final JsonMapper json;
    private final HttpClient transport;
    private final RestClient http;
    private final Duration callTimeout;

    public GitHubAuthorizationClient(GitHubAuthorizationProperties properties, GitHubAuthorizationIo io, JsonMapper json) {
        this.properties = properties; this.io = io; this.json = json;
        Duration connectTimeout = clampTimeout(properties.getConnectTimeout(), Duration.ofSeconds(2));
        this.callTimeout = clampTimeout(properties.getCallTimeout(), Duration.ofSeconds(2));
        transport = HttpClient.newBuilder().connectTimeout(connectTimeout).followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(transport); factory.setReadTimeout(this.callTimeout);
        http = RestClient.builder().requestFactory(factory).defaultHeader("User-Agent", "LivingDocs-S02")
                .defaultHeader("X-GitHub-Api-Version", "2026-03-10").build();
    }

    private static Duration clampTimeout(Duration value, Duration fallback) {
        if (value == null || value.isZero() || value.isNegative()) return fallback;
        if (value.compareTo(Duration.ofMillis(100)) < 0) return Duration.ofMillis(100);
        if (value.compareTo(Duration.ofSeconds(6)) > 0) return Duration.ofSeconds(6);
        return value;
    }

    public GitHubUserAuthorization exchange(String code, String verifier, String correlation) {
        return exchange(properties.getClientId(), code, verifier, correlation);
    }

    public GitHubUserAuthorization exchange(String clientId, String code, String verifier, String correlation) {
        var form = new LinkedMultiValueMap<String, String>();
        form.add("client_id", clientId); form.add("client_secret", clientSecret());
        form.add("code", code); form.add("code_verifier", verifier); form.add("redirect_uri", properties.getCallbackUri());
        JsonNode token = read(http.post().uri(origin(false).resolve("/login/oauth/access_token"))
                .header("Accept", "application/json").header("X-Correlation-ID", correlation)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED).body(form), false);
        String error = token.path("error").asString("");
        if (!error.isEmpty()) {
            if (error.equals("bad_verification_code")) throw failure(GitHubAuthorizationError.GITHUB_REAUTHORIZATION_REQUIRED);
            if (java.util.Set.of("incorrect_client_credentials", "redirect_uri_mismatch").contains(error))
                throw failure(GitHubAuthorizationError.GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE);
            throw unavailable();
        }
        String accessToken = token.path("access_token").asString("");
        if (!accessToken.matches("ghu_[A-Za-z0-9_]{8,255}") || !"bearer".equals(token.path("token_type").asString(""))
                || !token.path("scope").isString() || !token.path("scope").asString().isEmpty()
                || !token.path("expires_in").isIntegralNumber()) throw unavailable();
        long seconds;
        try { seconds = Long.parseLong(token.path("expires_in").toString()); }
        catch (RuntimeException malformed) { throw unavailable(); }
        if (seconds <= 0 || seconds > 28800) throw unavailable();
        Instant expiry = Instant.now().plusSeconds(seconds).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        JsonNode user = read(http.get().uri(origin(true).resolve("/user"))
                .header("Accept", "application/vnd.github+json").header("X-Correlation-ID", correlation)
                .headers(h -> h.setBearerAuth(accessToken)), true);
        String userId = positiveId(user.path("id"));
        if (!user.path("login").isString() || user.path("login").asString().isBlank()
                || user.path("login").asString().length() > 100) throw unavailable();
        return new GitHubUserAuthorization(accessToken, userId, expiry);
    }

    private JsonNode read(RestClient.RequestHeadersSpec<?> request, boolean userToken) {
        return response(request, userToken).body;
    }

    private Response response(RestClient.RequestHeadersSpec<?> request, boolean userToken) {
        return io.call(callTimeout, GitHubAuthorizationError.GITHUB_AUTHORIZATION_UNAVAILABLE, () -> {
            try {
                return request.exchange((out, in) -> {
                    int status = in.getStatusCode().value();
                    if (status == 401 && userToken) throw failure(GitHubAuthorizationError.GITHUB_REAUTHORIZATION_REQUIRED);
                    if (status != 200) throw unavailable();
                    var type = in.getHeaders().getContentType();
                    if (type == null || !"application".equals(type.getType())
                            || !("json".equals(type.getSubtype()) || type.getSubtype().endsWith("+json"))) throw unavailable();
                    byte[] bytes = in.getBody().readNBytes(1024 * 1024 + 1);
                    if (bytes.length > 1024 * 1024) throw unavailable();
                    JsonNode result = json.readTree(bytes);
                    if (result == null || !result.isObject()) throw unavailable();
                    var links = in.getHeaders().get("Link");
                    String link = links == null ? null : String.join(",", links);
                    if (link != null && link.length() > 2048) throw unavailable();
                    return new Response(result, link);
                });
            } catch (GitHubAuthorizationException expected) { throw expected; }
            catch (RuntimeException failed) { throw unavailable(); }
        });
    }

    public GitHubAuthorizationDiscovery.Page<GitHubAuthorizationDiscovery.Installation> installations(String token, int page, String correlation) {
        return installations(token, properties.getAppId(), page, correlation);
    }

    public GitHubAuthorizationDiscovery.Page<GitHubAuthorizationDiscovery.Installation> installations(String token, String expectedApp, int page, String correlation) {
        String path = "/user/installations";
        Response response = userPage(path, token, page, correlation);
        JsonNode items = pageItems(response.body, "installations");
        var result = new java.util.ArrayList<GitHubAuthorizationDiscovery.Installation>();
        var seen = new java.util.HashSet<String>();
        try {
            for (JsonNode item : items) {
                String id = positiveId(item.path("id"));
                if (!seen.add(id) || !expectedApp.equals(positiveId(item.path("app_id")))) throw unavailable();
                String accountId = positiveId(item.path("account").path("id"));
                String login = text(item.path("account").path("login"), 100);
                String selection = item.path("repository_selection").asString("");
                if (!java.util.Set.of("all", "selected").contains(selection)) throw unavailable();
                JsonNode suspended = item.path("suspended_at");
                if (!suspended.isNull()) Instant.parse(text(suspended, 100));
                result.add(new GitHubAuthorizationDiscovery.Installation(id, accountId, login, selection, !suspended.isNull()));
            }
            return new GitHubAuthorizationDiscovery.Page<>(result, page, hasNext(response, path, page));
        } catch (GitHubAuthorizationException expected) { throw expected; }
        catch (RuntimeException malformed) { throw unavailable(); }
    }

    public GitHubAuthorizationDiscovery.Page<GitHubAuthorizationDiscovery.Repository> repositories(String token, String installation, int page, String correlation) {
        validateInstallationId(installation);
        String path = "/user/installations/" + installation + "/repositories";
        Response response = userPage(path, token, page, correlation);
        JsonNode items = pageItems(response.body, "repositories");
        var result = new java.util.ArrayList<GitHubAuthorizationDiscovery.Repository>();
        var seen = new java.util.HashSet<String>();
        for (JsonNode item : items) {
            String id = positiveId(item.path("id"));
            String name = text(item.path("full_name"), 300);
            if (!seen.add(id) || name.length() < 3 || name.split("/", -1).length != 2
                    || name.startsWith("/") || name.endsWith("/")) throw unavailable();
            JsonNode pull = item.path("permissions").path("pull");
            if (!pull.isBoolean()) throw unavailable();
            if (pull.asBoolean()) result.add(new GitHubAuthorizationDiscovery.Repository(id, name, true));
        }
        return new GitHubAuthorizationDiscovery.Page<>(result, page, hasNext(response, path, page));
    }

    private Response userPage(String path, String token, int page, String correlation) {
        if (page <= 0) throw failure(GitHubAuthorizationError.INVALID_REQUEST);
        return response(http.get().uri(origin(true).resolve(path + "?per_page=100&page=" + page))
                .headers(h -> h.setBearerAuth(token)).header("Accept", "application/vnd.github+json")
                .header("X-Correlation-ID", correlation), true);
    }

    public static void validateInstallationId(String installation) {
        try {
            if (installation == null || !installation.matches("[1-9][0-9]{0,18}") || Long.parseLong(installation) <= 0)
                throw new IllegalArgumentException();
        } catch (RuntimeException malformed) { throw failure(GitHubAuthorizationError.INVALID_REQUEST); }
    }

    private static JsonNode pageItems(JsonNode body, String field) {
        try {
            JsonNode items = body.path(field);
            if (!items.isArray() || items.size() > 100 || !body.path("total_count").isIntegralNumber()
                    || Long.parseLong(body.path("total_count").toString()) < items.size()) throw unavailable();
            return items;
        } catch (RuntimeException malformed) { throw unavailable(); }
    }

    public com.livingdocs.model.GitHubAppProfile application(String appJwt, String correlation) {
        JsonNode body = appRead("/app", appJwt, correlation);
        String slug = text(body.path("slug"), 100), clientId = text(body.path("client_id"), 128);
        if (!slug.matches("[a-z0-9][a-z0-9-]{0,99}") || !clientId.matches("[A-Za-z0-9_.-]{6,128}")) throw unavailable();
        var events = new java.util.HashSet<String>();
        if (!body.path("events").isArray() || body.path("events").size() > 100) throw unavailable();
        for (JsonNode event : body.path("events")) {
            String name = text(event, 64);
            if (!name.matches("[a-z][a-z0-9_]{0,63}") || !events.add(name)) throw unavailable();
        }
        return new com.livingdocs.model.GitHubAppProfile(positiveId(body.path("id")), slug, text(body.path("name"),200),
                clientId, permissions(body.path("permissions")), events);
    }

    public com.livingdocs.model.GitHubInstallationPermissions installation(String appJwt, com.livingdocs.model.GitHubAppProfile app,
            String installationId, String correlation) {
        validateInstallationId(installationId);
        JsonNode body = appRead("/app/installations/" + installationId, appJwt, correlation);
        if (!installationId.equals(positiveId(body.path("id"))) || !app.getAppId().equals(positiveId(body.path("app_id")))
                || !app.getSlug().equals(text(body.path("app_slug"),100))) throw unavailable();
        String selection = text(body.path("repository_selection"),16);
        if (!java.util.Set.of("all","selected").contains(selection)) throw unavailable();
        JsonNode suspended = body.path("suspended_at");
        if (!suspended.isNull()) {
            try { Instant.parse(text(suspended,100)); } catch (RuntimeException malformed) { throw unavailable(); }
        }
        var installation = new GitHubAuthorizationDiscovery.Installation(installationId, positiveId(body.path("account").path("id")),
                text(body.path("account").path("login"),100), selection, !suspended.isNull());
        return new com.livingdocs.model.GitHubInstallationPermissions(installation, permissions(body.path("permissions")));
    }

    private JsonNode appRead(String path, String jwt, String correlation) {
        return read(http.get().uri(origin(true).resolve(path)).headers(h -> h.setBearerAuth(jwt))
                .header("Accept","application/vnd.github+json").header("X-Correlation-ID",correlation),false);
    }

    private static java.util.Map<String,String> permissions(JsonNode node) {
        if (!node.isObject() || node.size() > 128) throw unavailable();
        var result = new java.util.HashMap<String,String>();
        for (var entry : node.properties()) {
            if (!entry.getKey().matches("[a-z][a-z0-9_]{0,63}") || !entry.getValue().isString()
                    || !java.util.Set.of("read","write","admin").contains(entry.getValue().asString())) throw unavailable();
            result.put(entry.getKey(),entry.getValue().asString());
        }
        return java.util.Map.copyOf(result);
    }

    private boolean hasNext(Response response, String path, int page) {
        String links = response.link;
        boolean hasMore = Long.parseLong(response.body.path("total_count").toString()) > (long)page * 100;
        if (links == null || links.isBlank()) { if (hasMore) throw unavailable(); return false; }
        var matcher = java.util.regex.Pattern.compile("<([^>]+)>\\s*;\\s*rel=\"next\"").matcher(links);
        if (!matcher.find()) { if (hasMore) throw unavailable(); return false; }
        try {
            URI next = URI.create(matcher.group(1)), base = origin(true);
            if (!hasMore || matcher.find() || page == Integer.MAX_VALUE || !base.getScheme().equals(next.getScheme())
                    || !base.getHost().equalsIgnoreCase(next.getHost()) || base.getPort() != next.getPort()
                    || next.getUserInfo() != null || next.getFragment() != null || !path.equals(next.getPath())
                    || next.getRawQuery() == null) throw unavailable();
            var parameters = new java.util.HashMap<String, String>();
            for (String pair : next.getRawQuery().split("&")) {
                String[] parts = pair.split("=", -1);
                if (parts.length != 2 || parameters.putIfAbsent(parts[0], parts[1]) != null) throw unavailable();
            }
            if (!parameters.equals(java.util.Map.of("per_page", "100", "page", Integer.toString(page + 1)))) throw unavailable();
            return true;
        } catch (GitHubAuthorizationException expected) { throw expected; }
        catch (RuntimeException malformed) { throw unavailable(); }
    }

    private static String text(JsonNode node, int max) {
        if (!node.isString()) throw unavailable();
        String text = node.asString();
        if (text.isBlank() || text.length() > max || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0) throw unavailable();
        return text;
    }

    private static final class Response {
        private final JsonNode body;
        private final String link;
        private Response(JsonNode body, String link) { this.body = body; this.link = link; }
    }

    private URI origin(boolean api) {
        try {
            URI base = properties.trustedUri(api ? properties.getApiBaseUri() : properties.getOauthBaseUri());
            boolean fixture = properties.isAllowLocalHttp() && "http".equals(base.getScheme())
                    && java.util.Set.of("127.0.0.1", "localhost").contains(base.getHost());
            if ((!fixture && !base.toString().equals(api ? "https://api.github.com" : "https://github.com"))
                    || !(base.getPath().isEmpty() || "/".equals(base.getPath()))) throw new IllegalArgumentException();
            return base;
        } catch (RuntimeException failed) { throw failure(GitHubAuthorizationError.GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE); }
    }

    private String clientSecret() {
        try {
            if (properties.getClientSecretPath().isBlank()) throw new IllegalArgumentException();
            byte[] bytes;
            try (var input = Files.newInputStream(Path.of(properties.getClientSecretPath()))) { bytes = input.readNBytes(257); }
            String value = new String(bytes, StandardCharsets.US_ASCII).strip();
            if (bytes.length > 256 || !value.matches("[A-Za-z0-9_-]{8,255}")) throw new IllegalArgumentException();
            return value;
        } catch (Exception failed) { throw failure(GitHubAuthorizationError.GITHUB_AUTHORIZATION_CONFIG_UNAVAILABLE); }
    }

    private static String positiveId(JsonNode node) {
        try {
            if (!node.isIntegralNumber()) throw unavailable();
            long value = Long.parseLong(node.toString());
            if (value <= 0) throw unavailable();
            return Long.toString(value);
        } catch (RuntimeException malformed) { throw unavailable(); }
    }
    private static GitHubAuthorizationException unavailable() { return failure(GitHubAuthorizationError.GITHUB_AUTHORIZATION_UNAVAILABLE); }
    private static GitHubAuthorizationException failure(GitHubAuthorizationError error) { return new GitHubAuthorizationException(error); }

    /** Proves repository-scoped installation token access and exact immutable ID match for API-047 (D03). */
    public ScopedRepositoryProof verifyScopedRepositoryAccess(String appJwt, String installationId, String githubRepositoryId,
                                                              String correlation, Duration budget, int maxTransientRetries) {
        validateInstallationId(installationId);
        validateInstallationId(githubRepositoryId);
        long repoId = Long.parseLong(githubRepositoryId);
        Duration effectiveBudget = clampTimeout(budget, Duration.ofMillis(2500));
        int retries = Math.max(0, Math.min(3, maxTransientRetries));

        String tokenPayload;
        try {
            tokenPayload = json.writeValueAsString(java.util.Map.of(
                    "repository_ids", java.util.List.of(repoId),
                    "permissions", java.util.Map.of("contents", "read", "pull_requests", "read")));
        } catch (RuntimeException ex) {
            throw new com.livingdocs.exception.RepositoryConnectionException(
                    com.livingdocs.model.RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
        }

        JsonNode tokenBody = executeScopedGitHubCall(
                () -> java.net.http.HttpRequest.newBuilder(origin(true).resolve("/app/installations/" + installationId + "/access_tokens"))
                        .header("Authorization", "Bearer " + appJwt)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2026-03-10")
                        .header("User-Agent", "LivingDocs-S02")
                        .header("Content-Type", "application/json")
                        .header("X-Correlation-ID", correlation)
                        .POST(java.net.http.HttpRequest.BodyPublishers.ofString(tokenPayload, StandardCharsets.UTF_8)),
                201, effectiveBudget, retries, true);

        JsonNode permissions = tokenBody.path("permissions");
        if (!permissions.isObject()
                || !"read".equals(permissions.path("contents").asString(""))
                || !"read".equals(permissions.path("pull_requests").asString(""))
                || permissions.properties().stream().anyMatch(entry ->
                        (!java.util.Set.of("contents", "pull_requests", "metadata").contains(entry.getKey()))
                                || !"read".equals(entry.getValue().asString("")))) {
            throw new com.livingdocs.exception.RepositoryConnectionException(
                    com.livingdocs.model.RepositoryConnectionError.GITHUB_INSUFFICIENT_PERMISSIONS);
        }
        String installationToken = tokenBody.path("token").asString("");
        if (installationToken.isBlank() || !installationToken.matches("[A-Za-z0-9._~+/-]+=*")) {
            throw repoVerificationUnavailable();
        }
        try {
            Instant expiresAt = Instant.parse(tokenBody.path("expires_at").asString(""));
            if (!Instant.now().isBefore(expiresAt)) {
                throw repoVerificationUnavailable();
            }
        } catch (RuntimeException ex) {
            throw repoVerificationUnavailable();
        }

        JsonNode reposBody = executeScopedGitHubCall(
                () -> java.net.http.HttpRequest.newBuilder(origin(true).resolve("/installation/repositories?per_page=2"))
                        .header("Authorization", "Bearer " + installationToken)
                        .header("Accept", "application/vnd.github+json")
                        .header("X-GitHub-Api-Version", "2026-03-10")
                        .header("User-Agent", "LivingDocs-S02")
                        .header("X-Correlation-ID", correlation)
                        .GET(),
                200, effectiveBudget, retries, true);

        JsonNode repos = reposBody.path("repositories");
        if (!reposBody.path("total_count").isIntegralNumber()
                || reposBody.path("total_count").asLong() != 1
                || !repos.isArray()
                || repos.size() != 1) {
            throw repoVerificationUnavailable();
        }
        JsonNode repo = repos.get(0);
        String returnedId;
        try {
            returnedId = positiveId(repo.path("id"));
        } catch (GitHubAuthorizationException ex) {
            throw repoVerificationUnavailable();
        }
        if (!githubRepositoryId.equals(returnedId)) {
            throw new com.livingdocs.exception.RepositoryConnectionException(
                    com.livingdocs.model.RepositoryConnectionError.REPOSITORY_IDENTITY_MISMATCH);
        }
        String fullName;
        try {
            fullName = text(repo.path("full_name"), 300);
        } catch (GitHubAuthorizationException ex) {
            throw repoVerificationUnavailable();
        }
        if (fullName.length() < 3 || fullName.split("/", -1).length != 2
                || fullName.startsWith("/") || fullName.endsWith("/")) {
            throw repoVerificationUnavailable();
        }
        JsonNode defaultBranchNode = repo.path("default_branch");
        String defaultBranch = null;
        if (!defaultBranchNode.isMissingNode() && !defaultBranchNode.isNull()) {
            try {
                defaultBranch = text(defaultBranchNode, 255);
            } catch (GitHubAuthorizationException ex) {
                throw repoVerificationUnavailable();
            }
        }
        return new ScopedRepositoryProof(returnedId, fullName, defaultBranch);
    }

    private JsonNode executeScopedGitHubCall(java.util.function.Supplier<java.net.http.HttpRequest.Builder> requestSupplier,
                                             int expectedStatus, Duration budget, int maxRetries, boolean mapPermissionDenied) {
        for (int attempt = 0; attempt <= maxRetries; attempt++) {
            try {
                com.livingdocs.model.GitHubAuthorizationDeadline.check();
                return io.call(budget, GitHubAuthorizationError.GITHUB_AUTHORIZATION_UNAVAILABLE, () -> {
                    Duration perAttempt = Duration.ofNanos(Math.max(1_000_000L,
                            com.livingdocs.model.GitHubAuthorizationDeadline.bound(budget)));
                    try {
                        var response = transport.send(requestSupplier.get().timeout(perAttempt).build(),
                                java.net.http.HttpResponse.BodyHandlers.ofByteArray());
                        int status = response.statusCode();
                        if (mapPermissionDenied && (status == 403 || status == 422)) {
                            throw new com.livingdocs.exception.RepositoryConnectionException(
                                    com.livingdocs.model.RepositoryConnectionError.GITHUB_INSUFFICIENT_PERMISSIONS);
                        }
                        if (status == 502 || status == 503 || status == 504) {
                            throw new TransientGitHubException();
                        }
                        if (status != expectedStatus) {
                            throw repoVerificationUnavailable();
                        }
                        String contentType = response.headers().firstValue("Content-Type").orElse("").split(";", 2)[0].trim();
                        MediaType parsed = contentType.isEmpty() ? null : MediaType.parseMediaType(contentType);
                        if (parsed == null || !"application".equals(parsed.getType())
                                || !("json".equals(parsed.getSubtype()) || parsed.getSubtype().endsWith("+json"))) {
                            throw repoVerificationUnavailable();
                        }
                        byte[] bytes = response.body();
                        if (bytes == null || bytes.length > 1024 * 1024) {
                            throw repoVerificationUnavailable();
                        }
                        JsonNode node = json.readTree(bytes);
                        if (node == null || !node.isObject()) {
                            throw repoVerificationUnavailable();
                        }
                        return node;
                    } catch (java.io.IOException ex) {
                        throw new TransientGitHubException();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new TransientGitHubException();
                    } catch (tools.jackson.core.JacksonException | IllegalArgumentException ex) {
                        throw repoVerificationUnavailable();
                    }
                });
            } catch (TransientGitHubException transientFailure) {
                if (attempt == maxRetries) {
                    throw repoVerificationUnavailable();
                }
            } catch (GitHubAuthorizationException ex) {
                throw repoVerificationUnavailable();
            }
        }
        throw repoVerificationUnavailable();
    }

    private static com.livingdocs.exception.RepositoryConnectionException repoVerificationUnavailable() {
        return new com.livingdocs.exception.RepositoryConnectionException(
                com.livingdocs.model.RepositoryConnectionError.GITHUB_VERIFICATION_UNAVAILABLE);
    }

    private static final class TransientGitHubException extends RuntimeException {
    }

    @lombok.Getter
    @lombok.RequiredArgsConstructor
    public static final class ScopedRepositoryProof {
        private final String externalRepoId;
        private final String fullName;
        private final String defaultBranch;
    }

    @Override public void close() { transport.shutdownNow(); }
}
