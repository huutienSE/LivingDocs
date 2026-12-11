package com.livingdocs.client;

import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.model.TargetKind;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.config.SourceContentProperties;
import java.util.Locale;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.Comparator;
import java.util.Objects;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CharacterCodingException;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** Đọc đối tượng Git từ kho đã xác thực và kiểm chứng danh tính trong từng phản hồi. */
@Component
@EnableConfigurationProperties(SourceContentProperties.class)
public final class GitHubSourceClient {
    private static final Logger LOG = LoggerFactory.getLogger(GitHubSourceClient.class);
    private static final Pattern ID = Pattern.compile("[1-9][0-9]{0,18}");
    private static final Pattern SHA = Pattern.compile("[0-9a-fA-F]{40}");
    private static final String ZERO_SHA = "0".repeat(40);
    private static final String BRANCH_PREFIX = "refs/heads/";
    private static final String TRACKED_BRANCH = """
            query ReadTrackedBranch($repoNodeId: ID!, $targetRef: String!) {
              node(id: $repoNodeId) {
                __typename
                ... on Repository {
                  fullDatabaseId
                  ref(qualifiedName: $targetRef) {
                    prefix
                    name
                    repository { fullDatabaseId }
                    target {
                      __typename
                      oid
                    }
                  }
                }
              }
            }
            """;
    private static final String PULL_REQUEST = """
            query ReadPullRequestHead($repoNodeId: ID!, $prNumber: Int!) {
              node(id: $repoNodeId) {
                __typename
                ... on Repository {
                  fullDatabaseId
                  pullRequest(number: $prNumber) {
                    state
                    number
                    baseRepository { fullDatabaseId }
                    baseRefName
                    baseRefOid
                    headRepository { fullDatabaseId nameWithOwner }
                    headRefName
                    headRefOid
                    headRef {
                      repository { fullDatabaseId }
                      target {
                        __typename
                        oid
                      }
                    }
                  }
                }
              }
            }
            """;
    private static final String BLOB_METADATA = """
            query InspectPinnedBlob($repoNodeId: ID!, $expression: String!) {
              node(id: $repoNodeId) {
                __typename
                ... on Repository {
                  fullDatabaseId
                  object(expression: $expression) {
                    __typename oid
                    ... on Blob { byteSize isBinary }
                  }
                }
              }
            }
            """;
    private static final String BLOB_BY_OID = """
            query ReadBlobByOid($repoNodeId: ID!, $blobOid: GitObjectID!) {
              node(id: $repoNodeId) {
                __typename
                ... on Repository {
                  fullDatabaseId
                  object(oid: $blobOid) {
                    __typename oid
                    ... on Blob { byteSize isBinary text }
                  }
                }
              }
            }
            """;
    private static final String COMMIT_TREE = """
            query ReadPinnedCommitTree($repoNodeId: ID!, $commitOid: GitObjectID!) {
              node(id: $repoNodeId) {
                __typename
                ... on Repository {
                  fullDatabaseId
                  object(oid: $commitOid) {
                    __typename oid
                    ... on Commit { tree { oid } }
                  }
                }
              }
            }
            """;
    private final GitHubInstallationTokenProvider tokens;
    private final ObjectMapper json;
    private final RestClient client;
    private final int maxBlobBytes;
    private final int maxTreeEntries;
    private final int maxTreeResponseBytes;
    private final int maxPrMetadataResponseBytes;

    @Autowired
    public GitHubSourceClient(GitHubInstallationTokenProvider tokens, ObjectMapper json, SourceContentProperties limits) {
        this(tokens, json, GitHubHttp.clientBuilder(), limits);
    }

    GitHubSourceClient(GitHubInstallationTokenProvider tokens, ObjectMapper json, RestClient.Builder builder) {
        this(tokens, json, builder, new SourceContentProperties());
    }

    GitHubSourceClient(GitHubInstallationTokenProvider tokens, ObjectMapper json, RestClient.Builder builder, SourceContentProperties limits) {
        maxBlobBytes = limits.getMaxBlobBytes();
        maxTreeEntries = limits.getMaxTreeEntries();
        maxTreeResponseBytes = limits.getMaxTreeResponseBytes();
        maxPrMetadataResponseBytes = limits.getMaxPrMetadataResponseBytes();
        if (maxBlobBytes < 1 || maxTreeEntries < 1 || maxTreeResponseBytes < 1 || maxTreeResponseBytes == Integer.MAX_VALUE
                || maxPrMetadataResponseBytes < 1 || maxPrMetadataResponseBytes == Integer.MAX_VALUE)
            throw new IllegalArgumentException("Positive bounded source content limits required");
        this.tokens = tokens;
        this.json = json;
        this.client = builder.baseUrl(GitHubHttp.BASE_URL)
                .defaultHeader(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .defaultHeader(HttpHeaders.USER_AGENT, "LivingDocs-S02")
                .build();
    }

    public Optional<CommitObservation> readBranch(RepositoryAccess access, String ref) {
        if (!TargetKind.BRANCH.isValidRef(ref)) {
            throw unavailable();
        }
        JsonNode branch = readRepository(access, TRACKED_BRANCH, Map.of(
                "repoNodeId", access.getNodeId(), "targetRef", ref)).path("ref");
        if (branch.isNull()) {
            return Optional.empty();
        }
        if (!BRANCH_PREFIX.equals(text(branch.path("prefix")))
                || !ref.equals(BRANCH_PREFIX + text(branch.path("name")))
                || repositoryId(branch.path("repository")) != access.getRepositoryId()) {
            throw unavailable();
        }
        return Optional.of(readCommit(branch.path("target"), access.getRepositoryId(), access.getRepositoryId()));
    }

    public Optional<CommitObservation> readPullRequest(RepositoryAccess access, int number) {
        return readPullRequest(access, number, false);
    }
    public String readPullRequestLifecycleState(RepositoryAccess access,int number) {
        if (number<=0) throw unavailable();
        JsonNode pr=readRepository(access,PULL_REQUEST,Map.of("repoNodeId",access.getNodeId(),"prNumber",number)).path("pullRequest");
        if (!pr.path("number").isIntegralNumber() || pr.path("number").asInt()!=number
                || repositoryId(pr.path("baseRepository"))!=access.getRepositoryId()) throw unavailable();
        String state=text(pr.path("state"));
        if (!List.of("OPEN","CLOSED","MERGED").contains(state)) throw unavailable();
        return state;
    }
    public Optional<CommitObservation> readOpenPullRequest(RepositoryAccess access, int number) {
        return readPullRequest(access, number, true);
    }
    private Optional<CommitObservation> readPullRequest(RepositoryAccess access, int number, boolean requireOpen) {
        if (number <= 0) {
            throw unavailable();
        }
        JsonNode pullRequest = readRepository(access, PULL_REQUEST, Map.of(
                "repoNodeId", access.getNodeId(), "prNumber", number)).path("pullRequest");
        if (pullRequest.isNull()) {
            return Optional.empty();
        }
        String state = text(pullRequest.path("state"));
        JsonNode actualNumber = pullRequest.path("number");
        if (!actualNumber.isIntegralNumber() || !actualNumber.canConvertToInt() || actualNumber.asInt() != number
                || repositoryId(pullRequest.path("baseRepository")) != access.getRepositoryId()) {
            throw unavailable();
        }
        if (!List.of("OPEN","CLOSED","MERGED").contains(state)) throw unavailable();
        if (!"OPEN".equals(state)) return Optional.empty();
        long sourceId = repositoryId(pullRequest.path("headRepository"));
        JsonNode head = pullRequest.path("headRef");
        if (repositoryId(head.path("repository")) != sourceId) {
            throw unavailable();
        }
        String baseRef = BRANCH_PREFIX + text(pullRequest.path("baseRefName"));
        if (!TargetKind.BRANCH.isValidRef(baseRef)) {
            throw unavailable();
        }
        String baseSha = normalizeSha(text(pullRequest.path("baseRefOid")));
        String headFullName = text(pullRequest.path("headRepository").path("nameWithOwner"));
        CommitObservation commit = readCommit(head.path("target"), access.getRepositoryId(), sourceId);
        if (!commit.getSha().equals(normalizeSha(text(pullRequest.path("headRefOid"))))) {
            throw unavailable();
        }
        String headRef = BRANCH_PREFIX + text(pullRequest.path("headRefName"));
        if (!TargetKind.BRANCH.isValidRef(headRef)) throw unavailable();
        String mergeBase = readMergeBase(access, baseSha, commit.getSha());
        return Optional.of(new CommitObservation(commit.getQueriedRepositoryId(), sourceId, commit.getSha(),
                baseRef, baseSha, headRef, mergeBase, headFullName.isBlank() ? null : headFullName));
    }

    public BlobMetadata inspectBlob(RepositoryAccess access, String commitSha, String path) {
        if (!validPath(path)) throw unavailable();
        JsonNode blob = readRepository(access, BLOB_METADATA, Map.of("repoNodeId", access.getNodeId(),
                "expression", normalizeSha(commitSha) + ":" + path)).path("object");
        if (blob.isNull()) return new BlobMetadata(null, null, "MISSING");
        return metadata(blob);
    }

    public ExactBlob readBlobBySha(RepositoryAccess access, String blobSha, String path) {
        String expected = normalizeSha(blobSha);
        if (!validPath(path)) throw unavailable();
        JsonNode blob = readRepository(access, BLOB_BY_OID, Map.of("repoNodeId", access.getNodeId(),
                "blobOid", expected)).path("object");
        if (blob.isNull()) return new ExactBlob(path, expected, null, 0, "MISSING");
        BlobMetadata info = metadata(blob);
        if (!expected.equals(info.getBlobSha())) throw unavailable();
        if (!"AVAILABLE".equals(info.getAvailability())) {
            return new ExactBlob(path, expected, null, info.getByteSize(), info.getAvailability());
        }
        String content = blob.path("text").isString() ? blob.path("text").asString() : null;
        if (content == null) return new ExactBlob(path, expected, null, info.getByteSize(), "TRUNCATED");
        try {
            ByteBuffer bytes = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).encode(CharBuffer.wrap(content));
            if (bytes.remaining() != info.getByteSize()) return new ExactBlob(path, expected, null, info.getByteSize(), "TRUNCATED");
        } catch (CharacterCodingException invalid) {
            return new ExactBlob(path, expected, null, info.getByteSize(), "UNAVAILABLE");
        }
        return new ExactBlob(path, expected, content, info.getByteSize(), "AVAILABLE");
    }

    private BlobMetadata metadata(JsonNode blob) {
        if (!"Blob".equals(text(blob.path("__typename"))) || !blob.path("byteSize").isIntegralNumber()
                || !blob.path("byteSize").canConvertToLong() || blob.path("byteSize").asLong() < 0
                || !blob.path("isBinary").isBoolean()) throw unavailable();
        long size = blob.path("byteSize").asLong();
        String availability = blob.path("isBinary").asBoolean() ? "BINARY" : size > maxBlobBytes ? "TOO_LARGE" : "AVAILABLE";
        return new BlobMetadata(normalizeSha(text(blob.path("oid"))), size, availability);
    }

    /** Compare is sufficient only for an uncapped ancestor diff; otherwise walk the two pinned trees. */
    public Comparison compare(RepositoryAccess access, String baseSha, String headSha) {
        Comparison preview;
        try {
            preview = readComparison(access, baseSha, headSha);
        } catch (SourceApiException failure) {
            if (failure.getUnavailableReason() != UnavailableReason.GITHUB_RESPONSE_TOO_LARGE) throw failure;
            // The caller pins base/head independently. Unknown merge-base metadata is never fabricated.
            preview = new Comparison(normalizeSha(baseSha), normalizeSha(headSha), null, false, List.of());
        }
        if (preview.complete() && preview.baseSha().equals(preview.mergeBaseSha())) return preview;
        return compareTrees(access, preview);
    }

    /** A bounded manifest preview; larger or divergent comparisons use exact trees. */
    private Comparison readComparison(RepositoryAccess access, String baseSha, String headSha) {
        String base = normalizeSha(baseSha), head = normalizeSha(headSha);
        JsonNode body = comparisonBody(access, base, head, GitHubHttp.MAX_RESPONSE_BYTES);
        String mergeBase = normalizeSha(text(body.path("merge_base_commit").path("sha")));
        JsonNode files = body.path("files");
        if (!files.isArray() || files.size() > 300) throw unavailable();
        List<ChangedFile> changed = new ArrayList<>();
        for (JsonNode file : files) {
            String path = text(file.path("filename"));
            String status = text(file.path("status"));
            String previous = "renamed".equals(status) ? text(file.path("previous_filename")) : null;
            if (!validPath(path) || (previous != null && !validPath(previous))
                    || !List.of("added", "removed", "modified", "renamed", "copied", "changed")
                    .contains(status)) throw unavailable();
            changed.add(new ChangedFile(path, previous, status));
        }
        return new Comparison(base, head, mergeBase, files.size() < 300, List.copyOf(changed));
    }

    /** Snapshot facts are verified independently of changed-file coverage, under their own configured byte bound. */
    private String readMergeBase(RepositoryAccess access, String baseSha, String headSha) {
        String base = normalizeSha(baseSha), head = normalizeSha(headSha);
        JsonNode body = comparisonBody(access, base, head, maxPrMetadataResponseBytes);
        return normalizeSha(text(body.path("merge_base_commit").path("sha")));
    }

    private JsonNode comparisonBody(RepositoryAccess access, String base, String head, int maxResponseBytes) {
        String[] name = access.getFullName().split("/", -1);
        if (name.length != 2) throw unavailable();
        JsonNode body;
        try {
            body = client.get().uri("/repos/{owner}/{repo}/compare/{basehead}",
                    name[0], name[1], base + "..." + head).headers(access::authenticate)
                    .exchange((outgoing, incoming) -> {
                        if (incoming.getStatusCode().value() != 200) throw unavailable();
                        return GitHubHttp.readBody(incoming, json, maxResponseBytes);
                    });
        } catch (RestClientException | JacksonException failure) { throw unavailable(); }
        if (body == null || !body.isObject()
                || !base.equals(normalizeSha(text(body.path("base_commit").path("sha"))))) throw unavailable();
        return body;
    }

    private Comparison compareTrees(RepositoryAccess access, Comparison preview) {
        String before = commitTree(access, preview.baseSha()), after = commitTree(access, preview.headSha());
        var pending = new ArrayDeque<TreePair>();
        pending.add(new TreePair("", before, after));
        var removed = new TreeMap<String, TreeEntry>();
        var added = new TreeMap<String, TreeEntry>();
        var changed = new ArrayList<ChangedFile>();
        var budget = new TreeBudget(maxTreeEntries);
        while (!pending.isEmpty()) {
            SourceRequestDeadline.check();
            TreePair pair = pending.removeFirst();
            if (Objects.equals(pair.getBefore(), pair.getAfter())) continue;
            var oldEntries = pair.getBefore() == null ? Map.<String, TreeEntry>of() : readTree(access, pair.getBefore(), budget);
            var newEntries = pair.getAfter() == null ? Map.<String, TreeEntry>of() : readTree(access, pair.getAfter(), budget);
            var names = new TreeSet<>(oldEntries.keySet());
            names.addAll(newEntries.keySet());
            for (String name : names) {
                SourceRequestDeadline.check();
                String path = pair.getPrefix() + name;
                if (!validPath(path)) throw unavailable();
                TreeEntry old = oldEntries.get(name), next = newEntries.get(name);
                if (Objects.equals(old, next)) continue;
                if (tree(old) && tree(next)) {
                    pending.addLast(new TreePair(path + "/", old.getSha(), next.getSha()));
                } else if (tree(old) || tree(next)) {
                    if (tree(old)) pending.addLast(new TreePair(path + "/", old.getSha(), null));
                    else if (old != null) removed.put(path, old);
                    if (tree(next)) pending.addLast(new TreePair(path + "/", null, next.getSha()));
                    else if (next != null) added.put(path, next);
                } else if (old == null) added.put(path, next);
                else if (next == null) removed.put(path, old);
                else changed.add(new ChangedFile(path, null, "modified"));
            }
        }
        // Keep provider rename evidence only when both paths are real removals/additions in these exact trees.
        for (ChangedFile hint : preview.files()) {
            if ("renamed".equals(hint.status()) && removed.containsKey(hint.previousPath()) && added.containsKey(hint.path())) {
                changed.add(hint); removed.remove(hint.previousPath()); added.remove(hint.path());
            }
        }
        // A unique unchanged Git object provides deterministic rename evidence beyond Compare's file cap.
        var oldByObject = pathsByObject(removed);
        var newByObject = pathsByObject(added);
        oldByObject.forEach((object, oldPaths) -> {
            var newPaths = newByObject.get(object);
            if (oldPaths.size() == 1 && newPaths != null && newPaths.size() == 1) {
                String oldPath = oldPaths.getFirst(), newPath = newPaths.getFirst();
                changed.add(new ChangedFile(newPath, oldPath, "renamed"));
                removed.remove(oldPath); added.remove(newPath);
            }
        });
        removed.keySet().forEach(path -> changed.add(new ChangedFile(path, null, "removed")));
        added.keySet().forEach(path -> changed.add(new ChangedFile(path, null, "added")));
        changed.sort(Comparator.comparing(ChangedFile::path));
        // Different old/new objects may be a rename with edits. Keep both paths, but do not certify unverified metadata.
        boolean complete = removed.isEmpty() || added.isEmpty();
        return new Comparison(preview.baseSha(), preview.headSha(), preview.mergeBaseSha(), complete, List.copyOf(changed));
    }

    private String commitTree(RepositoryAccess access, String commit) {
        JsonNode object = readRepository(access, COMMIT_TREE,
                Map.of("repoNodeId", access.getNodeId(), "commitOid", commit)).path("object");
        if (!"Commit".equals(text(object.path("__typename"))) || !commit.equals(normalizeSha(text(object.path("oid")))))
            throw unavailable();
        return normalizeSha(text(object.path("tree").path("oid")));
    }

    private Map<String, TreeEntry> readTree(RepositoryAccess access, String tree, TreeBudget budget) {
        SourceRequestDeadline.check();
        String[] name = access.getFullName().split("/", -1);
        JsonNode body;
        try {
            body = client.get().uri("/repos/{owner}/{repo}/git/trees/{sha}", name[0], name[1], tree)
                    .headers(access::authenticate).exchange((outgoing, incoming) -> {
                        int status = incoming.getStatusCode().value();
                        if (status != 200) {
                            boolean limited = (status == 403 || status == 429) && reportRateLimit(incoming.getHeaders(), status == 429);
                            if (status == 401 || status == 403 && !limited) tokens.discardAccess(access);
                            throw unavailable();
                        }
                        return GitHubHttp.readBody(incoming, json, maxTreeResponseBytes);
                    });
        } catch (RestClientException | JacksonException failure) { throw unavailable(); }
        if (body == null || !tree.equals(normalizeSha(text(body.path("sha"))))
                || !body.path("truncated").isBoolean() || body.path("truncated").asBoolean()
                || !body.path("tree").isArray()) throw unavailable();
        JsonNode entries = body.path("tree");
        budget.consume(entries.size());
        var result = new TreeMap<String, TreeEntry>();
        for (JsonNode entry : entries) {
            String path = text(entry.path("path")), type = text(entry.path("type")), mode = text(entry.path("mode"));
            boolean validMode = switch (type) {
                case "tree" -> "040000".equals(mode);
                case "blob" -> List.of("100644", "100755", "120000").contains(mode);
                case "commit" -> "160000".equals(mode);
                default -> false;
            };
            if (!validMode || !validPath(path) || path.contains("/")
                    || result.putIfAbsent(path, new TreeEntry(type, mode, normalizeSha(text(entry.path("sha"))))) != null)
                throw unavailable();
        }
        return result;
    }

    private static boolean tree(TreeEntry entry) { return entry != null && "tree".equals(entry.getType()); }

    private static Map<ObjectIdentity, List<String>> pathsByObject(Map<String, TreeEntry> entries) {
        var result = new HashMap<ObjectIdentity, List<String>>();
        entries.forEach((path, object) -> result.computeIfAbsent(new ObjectIdentity(object.getType(),
                "100755".equals(object.getMode()) ? "100644" : object.getMode(), object.getSha()),
                ignored -> new ArrayList<>()).add(path));
        return result;
    }

    @lombok.Value
    private static class TreeEntry { private final String type; private final String mode; private final String sha; }
    @lombok.Value
    private static class ObjectIdentity { private final String type; private final String modeKind; private final String sha; }
    @lombok.Value
    private static class TreePair { private final String prefix; private final String before; private final String after; }
    private static class TreeBudget {
        private int remaining;
        private TreeBudget(int maximum) { remaining = maximum; }
        private void consume(int count) { if (count > remaining) throw unavailable(); remaining -= count; }
    }

    private static boolean validPath(String path) {
        if (path == null || path.isBlank() || path.length() > 1024 || path.startsWith("/")
                || path.indexOf('\\') >= 0 || path.indexOf('\0') >= 0) return false;
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        }
        return true;
    }

    private JsonNode readRepository(RepositoryAccess access, String query, Map<String, ?> variables) {
        JsonNode response;
        try {
            response = client.post().uri("/graphql").headers(access::authenticate)
                    .contentType(MediaType.APPLICATION_JSON).body(Map.of("query", query, "variables", variables))
                    .exchange((outgoing, incoming) -> {
                        int status = incoming.getStatusCode().value();
                        if (status != 200) {
                            boolean rateLimited = (status == 403 || status == 429)
                                    && reportRateLimit(incoming.getHeaders(), status == 429);
                            if (status == 401 || (status == 403 && !rateLimited)) {
                                tokens.discardAccess(access);
                            }
                            throw unavailable();
                        }
                        JsonNode body = GitHubHttp.readBody(incoming, json);
                        if (body == null || !body.isObject()) {
                            throw unavailable();
                        }
                        JsonNode errors = body.path("errors");
                        if (!errors.isMissingNode() && (!errors.isArray() || !errors.isEmpty())) {
                            boolean rateLimited = reportRateLimit(incoming.getHeaders(), hasErrorType(errors, "RATE_LIMITED"));
                            if (!rateLimited && (hasErrorType(errors, "FORBIDDEN") || hasErrorType(errors, "UNAUTHORIZED"))) {
                                tokens.discardAccess(access);
                            }
                            // Truy vấn chỉ chọn trường cần kiểm. Dữ liệu đi kèm lỗi không chứng minh được ref vắng mặt.
                            throw unavailable();
                        }
                        return body;
                    });
        } catch (RestClientException | JacksonException failure) {
            throw unavailable();
        }
        JsonNode repository = response.path("data").path("node");
        if (!"Repository".equals(text(repository.path("__typename")))
                || repositoryId(repository) != access.getRepositoryId()) {
            throw unavailable();
        }
        return repository;
    }

    private static boolean hasErrorType(JsonNode errors, String type) {
        if (errors.isArray()) {
            for (JsonNode error : errors) {
                if (type.equals(text(error.path("type")))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean reportRateLimit(HttpHeaders headers, boolean rateLimitReported) {
        String retryAfter = secondsHeader(headers.getFirst("Retry-After"));
        boolean exhausted = "0".equals(headers.getFirst("X-RateLimit-Remaining"));
        if (rateLimitReported || exhausted || retryAfter != null) {
            String reset = secondsHeader(headers.getFirst("X-RateLimit-Reset"));
            LOG.warn("GitHub rate limit reached, retryAfterSeconds={}, rateLimitResetEpochSeconds={}", retryAfter, reset);
            return true;
        }
        return false;
    }

    private static String secondsHeader(String value) {
        return value != null && value.matches("[0-9]{1,12}") ? value : null;
    }

    private static long repositoryId(JsonNode repository) {
        JsonNode id = repository.path("fullDatabaseId");
        if (id.isIntegralNumber() && id.canConvertToLong() && id.asLong() > 0) {
            return id.asLong();
        }
        if (id.isString() && ID.matcher(id.asString()).matches()) {
            try {
                return Long.parseLong(id.asString());
            } catch (NumberFormatException failure) {
                throw unavailable();
            }
        }
        throw unavailable();
    }

    private static CommitObservation readCommit(JsonNode object, long queriedRepositoryId, long sourceRepositoryId) {
        if (!"Commit".equals(text(object.path("__typename")))) {
            throw unavailable();
        }
        String sha = normalizeSha(text(object.path("oid")));
        return new CommitObservation(queriedRepositoryId, sourceRepositoryId, sha, null, null, null, null, null);
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : "";
    }

    private static String normalizeSha(String sha) {
        if (sha == null || !SHA.matcher(sha).matches() || ZERO_SHA.equals(sha)) {
            throw unavailable();
        }
        return sha.toLowerCase(Locale.ROOT);
    }

    private static SourceApiException unavailable() {
        return SourceApiException.unavailable(UnavailableReason.GITHUB_SOURCE_UNVERIFIED);
    }

    /** Quan sát từ GitHub trước khi PostgreSQL cấp phiên bản nguồn. */
    @Getter
    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class CommitObservation {
        private final long queriedRepositoryId;
        private final long sourceRepositoryId;
        private final String sha;
        private final String baseRef;
        private final String baseSha;
        private final String headRef;
        private final String mergeBaseSha;
        private final String headRepositoryFullName;

        public CommitObservation(long queriedRepositoryId, long sourceRepositoryId, String sha,
                                 String baseRef, String baseSha) {
            this(queriedRepositoryId, sourceRepositoryId, sha, baseRef, baseSha, null, null, null);
        }
    }

    @lombok.Value
    public static class BlobMetadata {
        private final String blobSha;
        private final Long byteSize;
        private final String availability;
    }
    @lombok.Value
    public static class ExactBlob {
        private final String path;
        private final String blobSha;
        private final String content;
        private final long byteSize;
        private final String availability;
    }
    public record ChangedFile(String path, String previousPath, String status) {}
    public record Comparison(String baseSha, String headSha, String mergeBaseSha, boolean complete,
                             List<ChangedFile> files) {}
}
