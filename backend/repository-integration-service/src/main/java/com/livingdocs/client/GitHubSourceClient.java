package com.livingdocs.client;

import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.model.TargetKind;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.config.SourceContentProperties;
import java.time.Instant;
import java.time.format.DateTimeParseException;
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
    private static final int MAX_DIFF_FILES = 50;
    private static final int MAX_HEADLINE_CHARS = 240;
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

    public PullRequestListPage listPullRequests(RepositoryAccess access, String state, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_DIFF_FILES || !List.of("open", "closed", "all").contains(state)) {
            throw unavailable();
        }
        int limit = Math.min(maxPrMetadataResponseBytes, 2 * 1024 * 1024);
        var response = restGet(access, "/repositories/{repoId}/pulls?state={state}&sort=updated&direction=desc&per_page={size}&page={page}",
                Map.of("repoId", access.getRepositoryId(), "state", state, "size", size, "page", page + 1),
                false, limit).orElseThrow(GitHubSourceClient::unavailable);
        if (!response.body().isArray()) {
            throw unavailable();
        }
        List<PullRequestSummary> items = new ArrayList<>();
        for (JsonNode pr : response.body()) {
            items.add(parsePullRequestSummary(access, pr));
        }
        boolean hasMore = hasNextPage(response.headers()) || items.size() == size;
        return new PullRequestListPage(List.copyOf(items), hasMore);
    }

    public Optional<PullRequestDetail> readPullRequestDetail(RepositoryAccess access, int prNumber, boolean includeFiles) {
        if (prNumber <= 0) {
            throw unavailable();
        }
        int limit = Math.min(maxPrMetadataResponseBytes, 2 * 1024 * 1024);
        var prOpt = restGet(access, "/repositories/{repoId}/pulls/{prNumber}",
                Map.of("repoId", access.getRepositoryId(), "prNumber", prNumber), true, limit);
        if (prOpt.isEmpty()) {
            return Optional.empty();
        }
        JsonNode pr = prOpt.get().body();
        if (!pr.isObject() || pr.path("number").asInt(-1) != prNumber) {
            throw unavailable();
        }
        PullRequestSummary summary = parsePullRequestSummary(access, pr);
        int additions = Math.max(0, pr.path("additions").asInt(0));
        int deletions = Math.max(0, pr.path("deletions").asInt(0));
        int changedFiles = Math.max(0, pr.path("changed_files").asInt(0));
        List<DiffFile> files = List.of();
        boolean filesTruncated = false;
        if (includeFiles) {
            var filesResp = restGet(access, "/repositories/{repoId}/pulls/{prNumber}/files?per_page={size}&page=1",
                    Map.of("repoId", access.getRepositoryId(), "prNumber", prNumber, "size", MAX_DIFF_FILES),
                    false, limit).orElseThrow(GitHubSourceClient::unavailable);
            if (!filesResp.body().isArray()) {
                throw unavailable();
            }
            files = parseDiffFiles(filesResp.body());
            filesTruncated = hasNextPage(filesResp.headers()) || changedFiles > files.size();
        }
        return Optional.of(new PullRequestDetail(
                summary.number(), summary.title(), summary.state(), summary.headRef(), summary.headSha(),
                summary.baseRef(), summary.baseSha(), summary.authorLogin(), summary.updatedAt(), summary.draft(),
                additions, deletions, changedFiles, filesTruncated, files));
    }

    public CommitListPage listCommits(RepositoryAccess access, String ref, int page, int size) {
        if (page < 0 || size < 1 || size > MAX_DIFF_FILES) {
            throw unavailable();
        }
        int limit = Math.min(maxPrMetadataResponseBytes, 2 * 1024 * 1024);
        String uri = (ref == null || ref.isBlank())
                ? "/repositories/{repoId}/commits?per_page={size}&page={page}"
                : "/repositories/{repoId}/commits?sha={ref}&per_page={size}&page={page}";
        Map<String, Object> vars = (ref == null || ref.isBlank())
                ? Map.of("repoId", access.getRepositoryId(), "size", size, "page", page + 1)
                : Map.of("repoId", access.getRepositoryId(), "ref", ref, "size", size, "page", page + 1);
        var response = restGet(access, uri, vars, true, limit);
        if (response.isEmpty()) {
            return new CommitListPage(List.of(), false);
        }
        if (!response.get().body().isArray()) {
            throw unavailable();
        }
        List<CommitSummary> items = new ArrayList<>();
        for (JsonNode item : response.get().body()) {
            items.add(parseCommitSummary(item));
        }
        boolean hasMore = hasNextPage(response.get().headers()) || items.size() == size;
        return new CommitListPage(List.copyOf(items), hasMore);
    }

    public Optional<CommitDetail> readCommitDetail(RepositoryAccess access, String commitSha, boolean includeFiles) {
        String normalized = normalizeSha(commitSha);
        int limit = Math.min(maxPrMetadataResponseBytes, 2 * 1024 * 1024);
        var response = restGet(access, "/repositories/{repoId}/commits/{sha}",
                Map.of("repoId", access.getRepositoryId(), "sha", normalized), true, limit);
        if (response.isEmpty()) {
            return Optional.empty();
        }
        JsonNode body = response.get().body();
        if (!body.isObject()) {
            throw unavailable();
        }
        CommitSummary summary = parseCommitSummary(body);
        if (!normalized.equals(summary.sha())) {
            throw unavailable();
        }
        JsonNode stats = body.path("stats");
        int additions = Math.max(0, stats.path("additions").asInt(0));
        int deletions = Math.max(0, stats.path("deletions").asInt(0));
        JsonNode filesNode = body.path("files");
        int totalFiles = filesNode.isArray() ? filesNode.size() : 0;
        List<DiffFile> files = (includeFiles && filesNode.isArray()) ? parseDiffFiles(filesNode) : List.of();
        boolean filesTruncated = includeFiles && totalFiles > files.size();
        return Optional.of(new CommitDetail(
                summary.sha(), summary.shortSha(), summary.messageHeadline(),
                summary.authorName(), summary.authorLogin(), summary.committedAt(), summary.parentShas(),
                additions, deletions, totalFiles, filesTruncated, files));
    }

    private Optional<RestPayload> restGet(RepositoryAccess access, String uriTemplate, Map<String, ?> uriVars,
                                          boolean allowNotFound, int maxResponseBytes) {
        SourceRequestDeadline.check();
        try {
            return client.get().uri(uriTemplate, uriVars).headers(access::authenticate)
                    .exchange((outgoing, incoming) -> {
                        int status = incoming.getStatusCode().value();
                        if (allowNotFound && (status == 404 || status == 422)) {
                            return Optional.empty();
                        }
                        if (status != 200) {
                            boolean limited = (status == 403 || status == 429)
                                    && reportRateLimit(incoming.getHeaders(), status == 429);
                            if (status == 401 || (status == 403 && !limited)) {
                                tokens.discardAccess(access);
                            }
                            throw unavailable();
                        }
                        JsonNode body = GitHubHttp.readBody(incoming, json, maxResponseBytes);
                        return Optional.of(new RestPayload(body, incoming.getHeaders()));
                    });
        } catch (RestClientException | JacksonException failure) {
            throw unavailable();
        }
    }

    private PullRequestSummary parsePullRequestSummary(RepositoryAccess access, JsonNode pr) {
        int number = pr.path("number").asInt(-1);
        if (number <= 0) {
            throw unavailable();
        }
        JsonNode baseRepoId = pr.path("base").path("repo").path("id");
        if (!baseRepoId.isMissingNode() && !baseRepoId.isNull()) {
            if (!baseRepoId.isIntegralNumber() || !baseRepoId.canConvertToLong()
                    || baseRepoId.asLong() != access.getRepositoryId()) {
                throw unavailable();
            }
        }
        String rawState = text(pr.path("state"));
        String state = "closed".equalsIgnoreCase(rawState) && pr.path("merged_at").isString()
                ? "MERGED"
                : rawState.toUpperCase(Locale.ROOT);
        if (!List.of("OPEN", "CLOSED", "MERGED").contains(state)) {
            throw unavailable();
        }
        String headRef = qualifyBranchRef(text(pr.path("head").path("ref")));
        String headSha = normalizeSha(text(pr.path("head").path("sha")));
        String baseRef = qualifyBranchRef(text(pr.path("base").path("ref")));
        String baseSha = normalizeSha(text(pr.path("base").path("sha")));
        return new PullRequestSummary(
                number,
                truncateChars(text(pr.path("title")), MAX_HEADLINE_CHARS),
                state,
                headRef,
                headSha,
                baseRef,
                baseSha,
                nullableText(pr.path("user").path("login")),
                parseInstant(pr.path("updated_at")),
                pr.path("draft").asBoolean(false));
    }

    private CommitSummary parseCommitSummary(JsonNode item) {
        String sha = normalizeSha(text(item.path("sha")));
        JsonNode commitNode = item.path("commit");
        String message = text(commitNode.path("message"));
        int newline = message.indexOf('\n');
        String headline = truncateChars((newline >= 0 ? message.substring(0, newline) : message).strip(), MAX_HEADLINE_CHARS);
        String authorName = nullableText(commitNode.path("author").path("name"));
        String authorLogin = nullableText(item.path("author").path("login"));
        Instant committedAt = parseInstant(commitNode.path("committer").path("date"));
        if (committedAt == null) {
            committedAt = parseInstant(commitNode.path("author").path("date"));
        }
        List<String> parents = new ArrayList<>();
        JsonNode parentArray = item.path("parents");
        if (parentArray.isArray()) {
            for (JsonNode parent : parentArray) {
                parents.add(normalizeSha(text(parent.path("sha"))));
            }
        }
        return new CommitSummary(sha, sha.substring(0, 7), headline, authorName, authorLogin, committedAt, List.copyOf(parents));
    }

    private List<DiffFile> parseDiffFiles(JsonNode filesNode) {
        List<DiffFile> result = new ArrayList<>();
        int count = 0;
        for (JsonNode file : filesNode) {
            if (count >= MAX_DIFF_FILES) {
                break;
            }
            String path = text(file.path("filename"));
            if (!validPath(path)) {
                throw unavailable();
            }
            String status = text(file.path("status"));
            if (!List.of("added", "removed", "modified", "renamed", "copied", "changed").contains(status)) {
                throw unavailable();
            }
            String previousPath = nullableText(file.path("previous_filename"));
            if (previousPath != null && !validPath(previousPath)) {
                throw unavailable();
            }
            String rawBlob = nullableText(file.path("sha"));
            String blobSha = (rawBlob != null && SHA.matcher(rawBlob).matches() && !ZERO_SHA.equals(rawBlob))
                    ? rawBlob.toLowerCase(Locale.ROOT)
                    : null;
            int additions = Math.max(0, file.path("additions").asInt(0));
            int deletions = Math.max(0, file.path("deletions").asInt(0));
            String rawPatch = file.path("patch").isString() ? file.path("patch").asString() : null;
            String patch = rawPatch;
            boolean patchTruncated = false;
            if (rawPatch != null) {
                byte[] utf8 = rawPatch.getBytes(StandardCharsets.UTF_8);
                if (utf8.length > maxBlobBytes) {
                    patch = truncateUtf8(rawPatch, maxBlobBytes);
                    patchTruncated = true;
                }
            }
            result.add(new DiffFile(path, previousPath, status, additions, deletions, blobSha, patch, patchTruncated));
            count++;
        }
        return List.copyOf(result);
    }

    private static boolean hasNextPage(HttpHeaders headers) {
        List<String> links = headers.get("Link");
        if (links == null) {
            return false;
        }
        for (String header : links) {
            if (header != null && header.contains("rel=\"next\"")) {
                return true;
            }
        }
        return false;
    }

    private static String qualifyBranchRef(String name) {
        if (name == null || name.isBlank()) {
            throw unavailable();
        }
        return name.startsWith("refs/") ? name : BRANCH_PREFIX + name;
    }

    private static String nullableText(JsonNode node) {
        if (!node.isString()) {
            return null;
        }
        String value = node.asString();
        return value.isBlank() ? null : value;
    }

    private static Instant parseInstant(JsonNode node) {
        if (!node.isString() || node.asString().isBlank()) {
            return null;
        }
        try {
            return Instant.parse(node.asString());
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }

    private static String truncateChars(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars);
    }

    private static String truncateUtf8(String text, int maxBytes) {
        int end = Math.min(text.length(), maxBytes);
        while (end > 0 && text.substring(0, end).getBytes(StandardCharsets.UTF_8).length > maxBytes) {
            end = Math.max(0, end - Math.max(1, (end - maxBytes / 4) / 2 + 1));
        }
        while (end > 0 && Character.isHighSurrogate(text.charAt(end - 1))) {
            end--;
        }
        return text.substring(0, end);
    }

    private record RestPayload(JsonNode body, HttpHeaders headers) {}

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
    public record DiffFile(String path, String previousPath, String status, int additions, int deletions,
                           String blobSha, String patch, boolean patchTruncated) {}
    public record PullRequestSummary(int number, String title, String state, String headRef, String headSha,
                                     String baseRef, String baseSha, String authorLogin, Instant updatedAt,
                                     boolean draft) {}
    public record PullRequestListPage(List<PullRequestSummary> items, boolean hasMore) {}
    public record PullRequestDetail(int number, String title, String state, String headRef, String headSha,
                                    String baseRef, String baseSha, String authorLogin, Instant updatedAt,
                                    boolean draft, int additions, int deletions, int changedFiles,
                                    boolean filesTruncated, List<DiffFile> files) {}
    public record CommitSummary(String sha, String shortSha, String messageHeadline, String authorName,
                                String authorLogin, Instant committedAt, List<String> parentShas) {}
    public record CommitListPage(List<CommitSummary> items, boolean hasMore) {}
    public record CommitDetail(String sha, String shortSha, String messageHeadline, String authorName,
                               String authorLogin, Instant committedAt, List<String> parentShas,
                               int additions, int deletions, int totalFiles, boolean filesTruncated,
                               List<DiffFile> files) {}
}
