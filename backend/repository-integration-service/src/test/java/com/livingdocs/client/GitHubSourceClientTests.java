package com.livingdocs.client;

import java.util.List;
import com.livingdocs.config.SourceContentProperties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeout;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import com.livingdocs.client.GitHubInstallationTokenProvider.RepositoryAccess;
import com.livingdocs.exception.SourceApiException;
import java.net.SocketTimeoutException;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseActions;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

class GitHubSourceClientTests {
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void realHttpWaitIsLimitedByTheRemainingRequestBudget(boolean stallsBody) throws Exception {
        var http = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        var handlers = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
        http.setExecutor(handlers);
        http.createContext("/graphql", exchange -> {
            try {
                if (!stallsBody) {
                    Thread.sleep(1500);
                }
                exchange.sendResponseHeaders(200, 2);
                exchange.getResponseBody().write('{');
                exchange.getResponseBody().flush();
                if (stallsBody) {
                    Thread.sleep(1500);
                }
                exchange.getResponseBody().write('}');
            } catch (Exception ignored) {
            } finally {
                exchange.close();
            }
        });
        http.start();
        RestClient.Builder realBuilder = GitHubHttp.clientBuilder()
                .baseUrl("http://127.0.0.1:" + http.getAddress().getPort());
        // Constructor của client cố định host GitHub. Dùng cùng transport qua RestClient để đo timeout thực.
        RestClient real = realBuilder.build();
        try (var deadline = new com.livingdocs.model.SourceRequestDeadline(
                java.time.Duration.ofMillis(200), System::nanoTime)) {
            deadline.bind();
            assertTimeout(java.time.Duration.ofSeconds(1), () ->
                    assertThrows(org.springframework.web.client.ResourceAccessException.class,
                            () -> real.post().uri("/graphql").exchange((request, response) ->
                                    GitHubHttp.readBody(response, JsonMapper.builder().build()))));
        } finally {
            http.stop(0);
            handlers.shutdownNow();
        }
    }
    private static final long REPO = 9007199254740993L;
    private static final long FORK = 9007199254740995L;
    private static final String NODE_ID = "R_github_fixture";
    private static final String REF = "refs/heads/Release/v1";
    private static final String SHA = "a".repeat(40);
    private static final String MERGE_SHA = "b".repeat(40);
    private static final String SECRET = "test_installation_token";

    private final GitHubInstallationTokenProvider tokens = mock(GitHubInstallationTokenProvider.class);
    private final RepositoryAccess access = mock(RepositoryAccess.class);
    private MockRestServiceServer server;
    private GitHubSourceClient github;

    @BeforeEach
    void setUp() {
        when(access.getRepositoryId()).thenReturn(REPO);
        when(access.getNodeId()).thenReturn(NODE_ID);
        doAnswer(invocation -> {
            invocation.getArgument(0, HttpHeaders.class).setBearerAuth(SECRET);
            return null;
        }).when(access).authenticate(any(HttpHeaders.class));
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        github = new GitHubSourceClient(tokens, JsonMapper.builder().build(), builder);
    }

    @AfterEach
    void verifyRequests() {
        server.verify();
    }

    @Test
    void readsExactBranchAndNormalizesShaWithoutLosingRepositoryIdPrecision() {
        graphql().andExpect(jsonPath("$.variables.targetRef").value(REF))
                .andRespond(withSuccess(response("\"ref\":" + branch("Release/v1", REPO,
                        commit("A".repeat(40)))), MediaType.APPLICATION_JSON));

        var result = github.readBranch(access, REF).orElseThrow();
        assertEquals(REPO, result.getQueriedRepositoryId());
        assertEquals(REPO, result.getSourceRepositoryId());
        assertEquals(SHA, result.getSha());
    }

    @Test
    void readsForkHeadShaForTheExactPullRequest() {
        when(access.getFullName()).thenReturn("example/repo");
        graphql().andExpect(jsonPath("$.variables.prNumber").value(42))
                .andRespond(withSuccess(response("\"pullRequest\":" + pullRequest(42, REPO, FORK, FORK, SHA,
                        commit(SHA))), MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repos/example/repo/compare/" + MERGE_SHA + "..." + SHA))
                .andRespond(withSuccess("{\"base_commit\":{\"sha\":\"" + MERGE_SHA
                        + "\"},\"merge_base_commit\":{\"sha\":\"" + "c".repeat(40) + "\"},\"files\":[]}", MediaType.APPLICATION_JSON));

        var result = github.readPullRequest(access, 42).orElseThrow();
        assertEquals(REPO, result.getQueriedRepositoryId());
        assertEquals(FORK, result.getSourceRepositoryId());
        assertEquals(SHA, result.getSha());
        assertEquals("refs/heads/main", result.getBaseRef());
        assertEquals(MERGE_SHA, result.getBaseSha());
        assertEquals("c".repeat(40), result.getMergeBaseSha());
        assertEquals("refs/heads/topic", result.getHeadRef());
    }

    @Test
    void largePrComparisonMetadataStillPinsDistinctBaseHeadAndMergeBase() {
        expectPullRequestComparison(prComparison(MERGE_SHA, "c".repeat(40), 300000));
        var result = github.readPullRequest(access, 42).orElseThrow();
        assertEquals(REPO, result.getQueriedRepositoryId());
        assertEquals(FORK, result.getSourceRepositoryId());
        assertEquals(MERGE_SHA, result.getBaseSha());
        assertEquals(SHA, result.getSha());
        assertEquals("c".repeat(40), result.getMergeBaseSha());
    }

    @Test
    void resolvingPrFactsDoesNotCertifyOrRequireTheSeparateManifest() {
        expectPullRequestComparison("{\"base_commit\":{\"sha\":\"" + MERGE_SHA
                + "\"},\"merge_base_commit\":{\"sha\":\"" + "c".repeat(40) + "\"}}");
        var result = github.readPullRequest(access, 42).orElseThrow();
        assertEquals(MERGE_SHA, result.getBaseSha());
        assertEquals("c".repeat(40), result.getMergeBaseSha());
    }

    @ParameterizedTest
    @ValueSource(strings = {"wrong-base", "missing-merge-base", "oversized"})
    void largePrMetadataMustRemainVerifiedAndBounded(String scenario) {
        expectPullRequestComparison(prComparison(scenario.equals("wrong-base") ? SHA : MERGE_SHA,
                scenario.equals("missing-merge-base") ? "0".repeat(40) : "c".repeat(40),
                scenario.equals("oversized") ? 7000000 : 300000));
        var failure = assertThrows(SourceApiException.class, () -> github.readPullRequest(access, 42));
        assertTrue(failure.isSourceUnavailable());
        assertEquals(scenario.equals("oversized") ? SourceApiException.UnavailableReason.GITHUB_RESPONSE_TOO_LARGE
                : SourceApiException.UnavailableReason.GITHUB_SOURCE_UNVERIFIED, failure.getUnavailableReason());
    }

    @ParameterizedTest
    @ValueSource(ints = {1024, 400000})
    void configuredPrMetadataLimitControlsTheActualProviderRead(int maximum) {
        var limits = new SourceContentProperties();
        limits.setMaxPrMetadataResponseBytes(maximum);
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        github = new GitHubSourceClient(tokens, JsonMapper.builder().build(), builder, limits);
        expectPullRequestComparison(prComparison(MERGE_SHA, "c".repeat(40), 300000));
        if (maximum == 1024) {
            var failure = assertThrows(SourceApiException.class, () -> github.readPullRequest(access, 42));
            assertEquals(SourceApiException.UnavailableReason.GITHUB_RESPONSE_TOO_LARGE, failure.getUnavailableReason());
        } else assertEquals("c".repeat(40), github.readPullRequest(access, 42).orElseThrow().getMergeBaseSha());
    }

    private void expectPullRequestComparison(String comparison) {
        when(access.getFullName()).thenReturn("example/repo");
        graphql().andExpect(jsonPath("$.variables.prNumber").value(42))
                .andRespond(withSuccess(response("\"pullRequest\":" + pullRequest(42, REPO, FORK, FORK, SHA,
                        commit(SHA))), MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repos/example/repo/compare/" + MERGE_SHA + "..." + SHA))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SECRET))
                .andRespond(withSuccess(comparison, MediaType.APPLICATION_JSON));
    }

    private static String prComparison(String base, String mergeBase, int patchBytes) {
        return "{\"base_commit\":{\"sha\":\"" + base + "\"},\"merge_base_commit\":{\"sha\":\"" + mergeBase
                + "\"},\"files\":[{\"filename\":\"docs/large.md\",\"status\":\"modified\",\"patch\":\""
                + "x".repeat(patchBytes) + "\"}]}";
    }

    @Test
    void pinnedPathInspectionReturnsTheBlobIdentityWithoutReadingLatest() {
        graphql().andExpect(jsonPath("$.variables.expression").value(SHA + ":src/A.java"))
                .andRespond(withSuccess(response("\"object\":{\"__typename\":\"Blob\",\"oid\":\""
                        + MERGE_SHA + "\",\"byteSize\":5,\"isBinary\":false,\"text\":\"hello\"}"),
                        MediaType.APPLICATION_JSON));
        var blob = github.inspectBlob(access, SHA, "src/A.java");
        assertEquals("AVAILABLE", blob.getAvailability());
        assertEquals(MERGE_SHA, blob.getBlobSha());
        assertThrows(SourceApiException.class, () -> github.inspectBlob(access, SHA, "../private"));
    }

    @Test
    void compareRetainsRenameWithExactPinnedShas() {
        when(access.getFullName()).thenReturn("example/repo");
        server.expect(requestTo("https://api.github.com/repos/example/repo/compare/" + SHA + "..." + MERGE_SHA))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"base_commit\":{\"sha\":\"" + SHA
                        + "\"},\"merge_base_commit\":{\"sha\":\"" + SHA
                        + "\"},\"files\":[{\"filename\":\"src/New.java\",\"previous_filename\":\"src/Old.java\",\"status\":\"renamed\"}]}"
                        , MediaType.APPLICATION_JSON));
        var comparison = github.compare(access, SHA, MERGE_SHA);
        assertTrue(comparison.complete());
        assertEquals("src/Old.java", comparison.files().getFirst().previousPath());
    }

    @Test
    void divergentComparisonUsesBothPinnedTreesIncludingBaseOnlyChanges() {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false,
                treeEntry("base-only.md", "blob", "100644", "1".repeat(40)),
                treeEntry("changed.md", "blob", "100644", "2".repeat(40)),
                treeEntry("unchanged.md", "blob", "100644", "3".repeat(40)));
        expectTree("e".repeat(40), false,
                treeEntry("head-only.md", "blob", "100644", "4".repeat(40)),
                treeEntry("changed.md", "blob", "100755", "2".repeat(40)),
                treeEntry("unchanged.md", "blob", "100644", "3".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertFalse(result.complete(), "All paths are known, but the unrelated added/removed objects cannot prove rename metadata");
        assertEquals("c".repeat(40), result.mergeBaseSha());
        assertEquals(List.of("base-only.md:removed", "changed.md:modified", "head-only.md:added"),
                result.files().stream().map(file -> file.path() + ":" + file.status()).toList());
    }

    @Test
    void comparisonBeyondTheProviderFileCapIncludesEveryPinnedTreeChange() {
        String capped = java.util.stream.IntStream.range(0, 300)
                .mapToObj(i -> "{\"filename\":\"F" + i + "\",\"status\":\"added\"}")
                .collect(java.util.stream.Collectors.joining(",", "[", "]"));
        expectComparison(SHA, capped);
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false);
        expectTree("e".repeat(40), false, java.util.stream.IntStream.range(0, 301)
                .mapToObj(i -> treeEntry("F" + i, "blob", "100644", "1".repeat(40))).toArray(String[]::new));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertTrue(result.complete());
        assertEquals(301, result.files().size());
        assertTrue(result.files().stream().anyMatch(file -> file.path().equals("F300")));
    }

    @Test
    void exactTreeWalkSkipsUnchangedSubtreesAndRetainsRenamePaths() {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false,
                treeEntry("unchanged", "tree", "040000", "1".repeat(40)),
                treeEntry("docs", "tree", "040000", "2".repeat(40)));
        expectTree("e".repeat(40), false,
                treeEntry("unchanged", "tree", "040000", "1".repeat(40)),
                treeEntry("docs", "tree", "040000", "3".repeat(40)));
        expectTree("2".repeat(40), false, treeEntry("old.md", "blob", "100644", "4".repeat(40)));
        expectTree("3".repeat(40), false, treeEntry("new.md", "blob", "100644", "4".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertTrue(result.complete());
        assertEquals(1, result.files().size());
        assertEquals("renamed", result.files().getFirst().status());
        assertEquals("docs/old.md", result.files().getFirst().previousPath());
        assertEquals("docs/new.md", result.files().getFirst().path());
    }

    @Test
    void exactTreeRenameAllowsExecutableModeToChangeWithoutLosingObjectIdentity() {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false, treeEntry("old.sh", "blob", "100644", "1".repeat(40)));
        expectTree("e".repeat(40), false, treeEntry("new.sh", "blob", "100755", "1".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertTrue(result.complete());
        assertEquals(1, result.files().size());
        assertEquals("renamed", result.files().getFirst().status());
        assertEquals("old.sh", result.files().getFirst().previousPath());
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"100644,120000", "100755,120000", "120000,100644", "120000,100755"})
    void equalBlobBytesDoNotInventARenameBetweenRegularFilesAndSymlinks(String oldMode, String newMode) {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false, treeEntry("old", "blob", oldMode, "1".repeat(40)));
        expectTree("e".repeat(40), false, treeEntry("new", "blob", newMode, "1".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertFalse(result.complete());
        assertEquals(List.of("new:added", "old:removed"),
                result.files().stream().map(file -> file.path() + ":" + file.status()).toList());
    }

    @Test
    void unverifiedRenameWithChangedContentRemainsPartialWithBothPaths() {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false, treeEntry("old.md", "blob", "100644", "1".repeat(40)));
        expectTree("e".repeat(40), false, treeEntry("new.md", "blob", "100644", "2".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertFalse(result.complete());
        assertEquals(List.of("new.md:added", "old.md:removed"),
                result.files().stream().map(file -> file.path() + ":" + file.status()).toList());
    }

    @Test
    void oversizedCompareBodyDoesNotPreventAnExactTreeManifest() {
        when(access.getFullName()).thenReturn("example/repo");
        server.expect(requestTo("https://api.github.com/repos/example/repo/compare/" + SHA + "..." + MERGE_SHA))
                .andRespond(withSuccess("{\"patchPayload\":\"" + "x".repeat(300000) + "\"}", MediaType.APPLICATION_JSON));
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false);
        expectTree("e".repeat(40), false, treeEntry("new.md", "blob", "100644", "1".repeat(40)));
        var result = github.compare(access, SHA, MERGE_SHA);
        assertTrue(result.complete());
        assertEquals("new.md", result.files().getFirst().path());
        assertNull(result.mergeBaseSha(), "Tree comparison must not invent unavailable merge-base metadata");
    }

    @Test
    void divergentTreeDiffWithOnlyADeletionCanBeComplete() {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        expectTree("d".repeat(40), false, treeEntry("base-only.md", "blob", "100644", "1".repeat(40)));
        expectTree("e".repeat(40), false);
        var result = github.compare(access, SHA, MERGE_SHA);
        assertTrue(result.complete());
        assertEquals("removed", result.files().getFirst().status());
    }

    @ParameterizedTest
    @ValueSource(strings = {"truncated", "wrong-tree", "duplicate-path", "wrong-mode", "unsafe-path"})
    void incompleteOrUnverifiedTreesCannotProveACompleteManifest(String scenario) {
        expectComparison("c".repeat(40), "[]");
        expectCommitTree(SHA, "d".repeat(40));
        expectCommitTree(MERGE_SHA, "e".repeat(40));
        String entry = treeEntry(scenario.equals("unsafe-path") ? "../secret" : "doc.md", "blob",
                scenario.equals("wrong-mode") ? "040000" : "100644", "1".repeat(40));
        String entries = scenario.equals("duplicate-path") ? entry + "," + entry : entry;
        server.expect(requestTo("https://api.github.com/repos/example/repo/git/trees/" + "d".repeat(40)))
                .andRespond(withSuccess("{\"sha\":\"" + (scenario.equals("wrong-tree") ? "f" : "d").repeat(40)
                        + "\",\"truncated\":" + scenario.equals("truncated") + ",\"tree\":[" + entries + "]}", MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class, () -> github.compare(access, SHA, MERGE_SHA));
    }

    @ParameterizedTest
    @ValueSource(strings = {"BINARY", "TOO_LARGE", "MISSING"})
    void exactBlobHasExplicitUnavailableContentOutcomes(String outcome) {
        String blob = outcome.equals("MISSING") ? "null" : "{\"__typename\":\"Blob\",\"oid\":\"" + SHA
                + "\",\"byteSize\":" + (outcome.equals("TOO_LARGE") ? 70000 : 8)
                + ",\"isBinary\":" + outcome.equals("BINARY") + ",\"text\":null}";
        graphql().andRespond(withSuccess(response("\"object\":" + blob), MediaType.APPLICATION_JSON));
        var result = github.readBlobBySha(access, SHA, "docs/a.md");
        assertEquals(outcome, result.getAvailability());
        assertNull(result.getContent());
    }

    @ParameterizedTest
    @ValueSource(ints = {401, 403, 404, 429, 500})
    void inaccessibleExactBlobIsUnavailableWithoutLeakingProviderResponse(int status) {
        graphql().andRespond(withStatus(HttpStatus.valueOf(status)).body(SECRET));
        var failure = assertThrows(SourceApiException.class, () -> github.readBlobBySha(access, SHA, "docs/a.md"));
        assertTrue(failure.isSourceUnavailable());
        assertFalse(failure.getMessage().contains(SECRET));
        assertNull(failure.getCause());
    }

    private void expectComparison(String mergeBase, String files) {
        when(access.getFullName()).thenReturn("example/repo");
        server.expect(requestTo("https://api.github.com/repos/example/repo/compare/" + SHA + "..." + MERGE_SHA))
                .andRespond(withSuccess("{\"base_commit\":{\"sha\":\"" + SHA
                        + "\"},\"merge_base_commit\":{\"sha\":\"" + mergeBase + "\"},\"files\":" + files + "}", MediaType.APPLICATION_JSON));
    }

    private void expectCommitTree(String commit, String tree) {
        graphql().andExpect(jsonPath("$.variables.commitOid").value(commit))
                .andRespond(withSuccess(response("\"object\":{\"__typename\":\"Commit\",\"oid\":\"" + commit
                        + "\",\"tree\":{\"oid\":\"" + tree + "\"}}"), MediaType.APPLICATION_JSON));
    }

    private void expectTree(String tree, boolean truncated, String... entries) {
        server.expect(requestTo("https://api.github.com/repos/example/repo/git/trees/" + tree))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SECRET))
                .andRespond(withSuccess("{\"sha\":\"" + tree + "\",\"truncated\":" + truncated
                        + ",\"tree\":[" + String.join(",", entries) + "]}", MediaType.APPLICATION_JSON));
    }

    private static String treeEntry(String path, String type, String mode, String sha) {
        return "{\"path\":\"" + path + "\",\"type\":\"" + type + "\",\"mode\":\"" + mode + "\",\"sha\":\"" + sha + "\"}";
    }

    @Test
    void returnsAbsenceForAnExplicitNullRefOnlyOnTheVerifiedRepository() {
        graphql().andRespond(withSuccess(response("\"ref\":null"), MediaType.APPLICATION_JSON));
        assertTrue(github.readBranch(access, REF).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"FORBIDDEN", "UNAUTHORIZED", "RATE_LIMITED"})
    void handlesGraphqlPermissionAndRateErrorsEvenWithHttp200(String errorType) {
        String body = "{\"errors\":[{\"type\":\"" + errorType + "\",\"path\":[\"node\",\"ref\"]}],"
                + response("\"ref\":null").substring(1);
        graphql().andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class, () -> github.readBranch(access, REF));
        if ("RATE_LIMITED".equals(errorType)) {
            verifyNoInteractions(tokens);
        } else {
            verify(tokens).discardAccess(access);
        }
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unverifiedBranches")
    void rejectsUnverifiedBranchResponses(String scenario, String body) {
        graphql().andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class, () -> github.readBranch(access, REF));
    }

    static Stream<Arguments> unverifiedBranches() {
        return Stream.of(
                Arguments.of("GitHub trả tên nhánh khớp một phần", response("\"ref\":" + branch("v1", REPO, commit(SHA)))),
                Arguments.of("Nhánh khác hoa thường", response("\"ref\":" + branch("release/v1", REPO, commit(SHA)))),
                Arguments.of("Nhánh thuộc kho khác", response("\"ref\":" + branch("Release/v1", FORK, commit(SHA)))),
                Arguments.of("Kho ngoài phạm vi", response("\"ref\":null").replaceFirst(Long.toString(REPO), Long.toString(FORK))),
                Arguments.of("Thiếu trường ref", response("\"unrelated\":null")),
                Arguments.of("Không phải commit", response("\"ref\":" + branch("Release/v1", REPO,
                        commit(SHA).replace("\"Commit\"", "\"Tag\"")))),
                Arguments.of("SHA toàn số không", response("\"ref\":" + branch("Release/v1", REPO, commit("0".repeat(40))))),
                Arguments.of("SHA kiểu số JSON", response("\"ref\":" + branch("Release/v1", REPO,
                        commit("1".repeat(40)).replace("\"" + "1".repeat(40) + "\"", "1".repeat(40))))),
                Arguments.of("Thiếu SHA", response("\"ref\":" + branch("Release/v1", REPO, "{\"__typename\":\"Commit\"}"))),
                Arguments.of("JSON hỏng", "{broken"),
                Arguments.of("Phản hồi vượt giới hạn", " ".repeat(256 * 1024 + 1)));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("unverifiedPullRequests")
    void rejectsUnverifiedPullRequests(String scenario, String pullRequest) {
        graphql().andRespond(withSuccess(response("\"pullRequest\":" + pullRequest), MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class, () -> github.readPullRequest(access, 42));
    }

    static Stream<Arguments> unverifiedPullRequests() {
        return Stream.of(
                Arguments.of("Sai số PR", pullRequest(43, REPO, FORK, FORK, SHA, commit(SHA))),
                Arguments.of("Sai kho gốc", pullRequest(42, FORK, FORK, FORK, SHA, commit(SHA))),
                Arguments.of("Nhánh nguồn thuộc kho khác", pullRequest(42, REPO, FORK, REPO, SHA, commit(SHA))),
                Arguments.of("Hai SHA đầu PR khác nhau", pullRequest(42, REPO, FORK, FORK, SHA, commit(MERGE_SHA))),
                Arguments.of("Nhánh nguồn không đọc được", pullRequest(42, REPO, FORK, FORK, SHA, "null")),
                Arguments.of("Thiếu pinned base SHA", pullRequest(42, REPO, FORK, FORK, SHA, commit(SHA))
                        .replace("\"baseRefOid\":\"" + MERGE_SHA + "\",", "")));
    }

    @ParameterizedTest
    @ValueSource(ints = {302, 401, 403, 404, 429, 500})
    void httpErrorsFailClosedAndHideProviderDetails(int status) {
        graphql().andRespond(withStatus(HttpStatus.valueOf(status)).body(SECRET));
        var failure = assertThrows(SourceApiException.class, () -> github.readBranch(access, REF));
        assertFalse(failure.getMessage().contains(SECRET));
        assertNull(failure.getCause());
        if (status == 401 || status == 403) {
            verify(tokens).discardAccess(access);
        }
    }

    @Test
    void timeoutFailsClosedAndHidesProviderDetails() {
        graphql().andRespond(withException(new SocketTimeoutException(SECRET)));
        var failure = assertThrows(SourceApiException.class, () -> github.readBranch(access, REF));
        assertFalse(failure.getMessage().contains(SECRET));
        assertNull(failure.getCause());
    }

    private ResponseActions graphql() {
        return server.expect(requestTo("https://api.github.com/graphql")).andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SECRET))
                .andExpect(jsonPath("$.variables.repoNodeId").value(NODE_ID));
    }

    @Test
    void exactBlobOidMustMatchAndTruncatedTextIsExplicit() {
        graphql().andExpect(jsonPath("$.variables.blobOid").value(SHA))
                .andRespond(withSuccess(response("\"object\":{\"__typename\":\"Blob\",\"oid\":\"" + SHA
                        + "\",\"byteSize\":8,\"isBinary\":false,\"text\":\"short\"}"), MediaType.APPLICATION_JSON));
        var blob = github.readBlobBySha(access, SHA, "src/A.java");
        assertEquals("TRUNCATED", blob.getAvailability());
        assertNull(blob.getContent());
    }

    @Test
    void exactBlobDoesNotAcceptAnotherOid() {
        graphql().andRespond(withSuccess(response("\"object\":{\"__typename\":\"Blob\",\"oid\":\"" + MERGE_SHA
                + "\",\"byteSize\":5,\"isBinary\":false,\"text\":\"hello\"}"), MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class, () -> github.readBlobBySha(access, SHA, "src/A.java"));
    }

    private static String response(String field) {
        return """
                {"data":{"node":{"__typename":"Repository","fullDatabaseId":"%d",%s}}}
                """.formatted(REPO, field);
    }

    private static String branch(String name, long repository, String target) {
        return """
                {"prefix":"refs/heads/","name":"%s","repository":{"fullDatabaseId":%d},"target":%s}
                """.formatted(name, repository, target);
    }

    @Test void closedPullRequestRequiresVerifiedIdentityBeforeAbsence() {
        graphql().andRespond(withSuccess(response("\"pullRequest\":"+pullRequest(42,REPO,FORK,FORK,SHA,commit(SHA)).replace("OPEN","CLOSED")),MediaType.APPLICATION_JSON));
        assertTrue(github.readPullRequest(access,42).isEmpty());
    }

    @Test void wrongClosedPrAndUnknownStateCannotBecomeAuthoritativeAbsence() {
        graphql().andRespond(withSuccess(response("\"pullRequest\":"+pullRequest(43,REPO,FORK,FORK,SHA,commit(SHA)).replace("OPEN","CLOSED")),MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class,()->github.readPullRequest(access,42));
    }
    @Test void missingStateFailsClosed() {
        graphql().andRespond(withSuccess(response("\"pullRequest\":"+pullRequest(42,REPO,FORK,FORK,SHA,commit(SHA)).replace("\"state\":\"OPEN\",","")),MediaType.APPLICATION_JSON));
        assertThrows(SourceApiException.class,()->github.readPullRequest(access,42));
    }

    private static String pullRequest(int number, long base, long head, long headRef, String headSha, String target) {
        return """
                {"state":"OPEN","number":%d,"baseRepository":{"fullDatabaseId":%d},
                 "baseRefName":"main","baseRefOid":"%s","headRepository":{"fullDatabaseId":%d},
                 "headRefName":"topic","headRefOid":"%s","headRef":{"repository":{"fullDatabaseId":%d},"target":%s},
                 "mergeCommit":{"oid":"%s"}}
                """.formatted(number, base, MERGE_SHA, head, headSha, headRef, target, MERGE_SHA);
    }

    private static String commit(String sha) {
        return "{\"__typename\":\"Commit\",\"oid\":\"" + sha + "\"}";
    }

    @Test
    void listsPullRequestsWithMergedStateDetectionAndLinkPagination() {
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/pulls?state=all&sort=updated&direction=desc&per_page=20&page=1"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + SECRET))
                .andRespond(withSuccess("""
                        [
                          {
                            "number": 12,
                            "title": "Add capture endpoint",
                            "state": "closed",
                            "merged_at": "2026-12-10T10:00:00Z",
                            "draft": false,
                            "updated_at": "2026-12-10T10:05:00Z",
                            "user": {"login": "alice"},
                            "head": {"ref": "feat/capture", "sha": "%s"},
                            "base": {"ref": "main", "sha": "%s", "repo": {"id": %d}}
                          }
                        ]
                        """.formatted(SHA, MERGE_SHA, REPO), MediaType.APPLICATION_JSON)
                        .header("Link", "<https://api.github.com/repositories/" + REPO + "/pulls?page=2>; rel=\"next\""));

        var page = github.listPullRequests(access, "all", 0, 20);
        assertTrue(page.hasMore());
        assertEquals(1, page.items().size());
        assertEquals(12, page.items().getFirst().number());
        assertEquals("MERGED", page.items().getFirst().state());
        assertEquals("refs/heads/feat/capture", page.items().getFirst().headRef());
        assertEquals(SHA, page.items().getFirst().headSha());
        assertEquals("refs/heads/main", page.items().getFirst().baseRef());
        assertEquals("alice", page.items().getFirst().authorLogin());
    }

    @Test
    void readsPullRequestDetailWithFilesAndReturnsEmptyOnNotFound() {
        String blob = "c".repeat(40);
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/pulls/42"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "number": 42,
                          "title": "Refund API v2",
                          "state": "open",
                          "draft": false,
                          "updated_at": "2026-12-11T09:00:00Z",
                          "additions": 10,
                          "deletions": 2,
                          "changed_files": 1,
                          "user": {"login": "bob"},
                          "head": {"ref": "feat/refund", "sha": "%s"},
                          "base": {"ref": "main", "sha": "%s", "repo": {"id": %d}}
                        }
                        """.formatted(SHA, MERGE_SHA, REPO), MediaType.APPLICATION_JSON));
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/pulls/42/files?per_page=50&page=1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {
                            "filename": "src/Refund.java",
                            "status": "modified",
                            "additions": 10,
                            "deletions": 2,
                            "sha": "%s",
                            "patch": "@@ -1,2 +1,10 @@\\n+class Refund {}"
                          }
                        ]
                        """.formatted(blob), MediaType.APPLICATION_JSON));

        var detail = github.readPullRequestDetail(access, 42, true).orElseThrow();
        assertEquals(42, detail.number());
        assertEquals(1, detail.files().size());
        assertFalse(detail.filesTruncated());
        assertEquals("src/Refund.java", detail.files().getFirst().path());
        assertEquals(blob, detail.files().getFirst().blobSha());
        assertFalse(detail.files().getFirst().patchTruncated());

        server.reset();
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/pulls/404"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertTrue(github.readPullRequestDetail(access, 404, true).isEmpty());
    }

    @Test
    void listsCommitsAndReadsCommitDetailWithPatch() {
        String parent = "d".repeat(40);
        String blob = "e".repeat(40);
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/commits?sha=main&per_page=20&page=1"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        [
                          {
                            "sha": "%s",
                            "commit": {
                              "message": "feat: support refund headers\\n\\nExtra details",
                              "author": {"name": "Alice", "date": "2026-12-11T08:00:00Z"},
                              "committer": {"date": "2026-12-11T08:05:00Z"}
                            },
                            "author": {"login": "alice"},
                            "parents": [{"sha": "%s"}]
                          }
                        ]
                        """.formatted(SHA, parent), MediaType.APPLICATION_JSON));

        var list = github.listCommits(access, "main", 0, 20);
        assertEquals(1, list.items().size());
        assertFalse(list.hasMore());
        assertEquals("feat: support refund headers", list.items().getFirst().messageHeadline());
        assertEquals(List.of(parent), list.items().getFirst().parentShas());

        server.reset();
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/commits/" + SHA))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {
                          "sha": "%s",
                          "commit": {
                            "message": "feat: support refund headers",
                            "author": {"name": "Alice"},
                            "committer": {"date": "2026-12-11T08:05:00Z"}
                          },
                          "author": {"login": "alice"},
                          "parents": [{"sha": "%s"}],
                          "stats": {"additions": 5, "deletions": 1},
                          "files": [
                            {
                              "filename": "src/Refund.java",
                              "status": "modified",
                              "additions": 5,
                              "deletions": 1,
                              "sha": "%s",
                              "patch": "@@ -1 +1,5 @@\\n+void refund() {}"
                            }
                          ]
                        }
                        """.formatted(SHA, parent, blob), MediaType.APPLICATION_JSON));

        var detail = github.readCommitDetail(access, SHA, true).orElseThrow();
        assertEquals(5, detail.additions());
        assertEquals(1, detail.deletions());
        assertEquals(1, detail.files().size());
        assertEquals("src/Refund.java", detail.files().getFirst().path());

        server.reset();
        server.expect(requestTo("https://api.github.com/repositories/" + REPO + "/commits/" + MERGE_SHA))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        assertTrue(github.readCommitDetail(access, MERGE_SHA, true).isEmpty());
    }
}
