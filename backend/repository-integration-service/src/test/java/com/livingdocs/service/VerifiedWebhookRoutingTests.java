package com.livingdocs.service;

import com.livingdocs.webhook.*;
import com.livingdocs.repository.*;
import com.livingdocs.client.*;
import com.livingdocs.model.*;
import java.util.*;
import java.nio.charset.StandardCharsets;
import javax.crypto.*;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;
import tools.jackson.databind.json.JsonMapper;

class VerifiedWebhookRoutingTests {
    final com.livingdocs.config.WebhookIngressProperties limits=new com.livingdocs.config.WebhookIngressProperties(null,null,null,null);
    final com.livingdocs.service.impl.SourceRequestExecutor requests=new com.livingdocs.service.impl.SourceRequestExecutor(
            new com.livingdocs.config.SourceRequestProperties(java.time.Duration.ofSeconds(15)),2);
    @org.junit.jupiter.api.AfterEach void closeRequests(){requests.close();}
    final WebhookBindingDirectory directory=mock(WebhookBindingDirectory.class);
    final TrackedBranchStore connections=mock(TrackedBranchStore.class);
    final EffectiveTriggerPolicyStore policies=mock(EffectiveTriggerPolicyStore.class);
    final GitHubInstallationTokenProvider tokens=mock(GitHubInstallationTokenProvider.class);
    final GitHubSourceClient github=mock(GitHubSourceClient.class);
    final JpaConnectionLookup lookup=mock(JpaConnectionLookup.class);
    final WebhookFoundation foundation=new com.livingdocs.service.impl.WebhookFoundationImpl(directory,connections,policies,tokens,github,lookup,new WebhookClassifier(),requests);
    final byte[] secret="test-only-webhook-signing-secret".getBytes(StandardCharsets.UTF_8);
    VerifiedWebhookParser.VerifiedPayload payload(String after,boolean deleted,String delivery) throws Exception {
        byte[] raw=("""
            {"installation":{"id":42},"repository":{"id":51},"tenantId":"spoofed",
             "ref":"refs/heads/main","before":"%s","after":"%s","created":false,"deleted":%s,"forced":true}
            """).formatted("a".repeat(40),after,deleted).getBytes(StandardCharsets.UTF_8);
        var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));
        return new VerifiedWebhookParser(new WebhookSignatureVerifier(limits),new JsonMapper(),limits).parse(raw,
                "sha256="+HexFormat.of().formatHex(mac.doFinal(raw)),"push",delivery,secret);
    }
    WebhookBindingDirectory.Binding seed() {
        var binding=new WebhookBindingDirectory.Binding(UUID.randomUUID(),UUID.randomUUID(),UUID.randomUUID());
        when(connections.read(binding.tenant(),binding.repository())).thenReturn(new TrackedBranchStore.Snapshot(
                binding.tenant(),binding.workspace(),binding.repository(),"main",List.of("refs/heads/main"),"v1:1:2","51","42","fixture.pem",9));
        when(policies.read(binding.tenant(),binding.workspace(),binding.repository())).thenReturn(new EffectiveTriggerPolicy(7,true,false,true,true));
        var target=mock(JpaConnectionLookup.TargetContext.class);
        when(target.isAllowed()).thenReturn(true);
        when(target.getConnection()).thenReturn(new SourceConnection(new SourceScope(binding.tenant(),binding.workspace()),binding.repository(),"v1:1:2",true));
        when(lookup.findTarget(any(),eq(binding.repository()),eq(TargetKind.BRANCH),eq("refs/heads/main"))).thenReturn(Optional.of(target));
        return binding;
    }
    VerifiedWebhookParser.VerifiedPayload prPayload(String action,String baseRef) throws Exception {
        byte[] raw=("""
          {"installation":{"id":42},"repository":{"id":51},"action":"%s","number":42,
           "pull_request":{"number":42,"state":"open","base":{"repo":{"id":51},"ref":"%s","sha":"%s"},
             "head":{"repo":{"id":61},"sha":"%s"}}}
          """).formatted(action,baseRef,"a".repeat(40),"b".repeat(40)).getBytes(StandardCharsets.UTF_8);
        var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(secret,"HmacSHA256"));
        return new VerifiedWebhookParser(new WebhookSignatureVerifier(limits),new JsonMapper(),limits).parse(raw,
                "sha256="+HexFormat.of().formatHex(mac.doFinal(raw)),"pull_request",UUID.randomUUID().toString(),secret);
    }
    WebhookBindingDirectory.Binding seedPr(String baseRef) {
        var binding=seed();when(directory.lookup("42","51")).thenReturn(List.of(binding));
        var target=mock(JpaConnectionLookup.TargetContext.class);when(target.isAllowed()).thenReturn(true);
        when(target.getObservationVersion()).thenReturn(2L,3L);
        when(target.getConnection()).thenReturn(new SourceConnection(new SourceScope(binding.tenant(),binding.workspace()),binding.repository(),"v1:1:2",true));
        when(lookup.findTarget(any(),eq(binding.repository()),eq(TargetKind.PR),eq("42"))).thenReturn(Optional.of(target));
        var commit=mock(GitHubSourceClient.CommitObservation.class);
        when(commit.getSha()).thenReturn("b".repeat(40));when(commit.getBaseSha()).thenReturn("a".repeat(40));
        when(commit.getBaseRef()).thenReturn("refs/heads/"+baseRef);when(commit.getSourceRepositoryId()).thenReturn(61L);
        when(github.readOpenPullRequest(any(),eq(42))).thenReturn(Optional.of(commit));
        return binding;
    }
    @Test void forkPreviewUsesExactBaseTipAndCapturesVersionBeforeNetwork() throws Exception {
        seedPr("main");
        var proposal=foundation.prepare(prPayload("opened","main")).getFirst();
        assertEquals("refs/pull/42/head",proposal.canonicalRef());assertEquals("PR_VERIFICATION",proposal.intent().processingMode());
        assertEquals("a".repeat(40),proposal.baseSha());assertEquals("61",proposal.sourceRepositoryId());
        assertEquals(2,proposal.expectedObservationVersion());
    }
    @Test void closedPrAndRetargetToUntrackedBaseOnlyInvalidateLifecycle() throws Exception {
        seedPr("dev");
        var edited=foundation.prepare(prPayload("edited","dev")).getFirst();
        assertTrue(edited.deleted());assertNull(edited.intent());
        when(github.readPullRequestLifecycleState(any(),eq(42))).thenReturn("CLOSED");
        var closed=foundation.prepare(prPayload("closed","main")).getFirst();
        assertTrue(closed.deleted());assertNull(closed.intent());
        when(github.readPullRequestLifecycleState(any(),eq(42))).thenReturn("OPEN");
        assertTrue(foundation.prepare(prPayload("closed","main")).isEmpty());
    }

    @Test void signedPushFansOutOnlyToTrustedBindingsAndDeliveryIsNotOccurrence() throws Exception {
        var one=seed();var two=seed();when(directory.lookup("42","51")).thenReturn(List.of(one,two));
        var commit=mock(GitHubSourceClient.CommitObservation.class);when(commit.getSha()).thenReturn("b".repeat(40));
        when(github.readBranch(any(),eq("refs/heads/main"))).thenReturn(Optional.of(commit));
        var result=foundation.prepare(payload("b".repeat(40),false,UUID.randomUUID().toString()));
        assertEquals(2,result.size());assertEquals(one,result.getFirst().binding());
        assertEquals("a".repeat(40),result.getFirst().baseSha());assertTrue(result.getFirst().forcePush());
        assertEquals("PUSH_BEFORE_AFTER",result.getFirst().intent().comparisonKind());
        var retry=foundation.prepare(payload("b".repeat(40),false,UUID.randomUUID().toString()));
        assertEquals(result.getFirst().expectedObservationVersion(),retry.getFirst().expectedObservationVersion());
    }
    @Test void stalePushCannotRollBackSourceAndDeletedBranchIsLifecycleOnly() throws Exception {
        var binding=seed();when(directory.lookup("42","51")).thenReturn(List.of(binding));
        var commit=mock(GitHubSourceClient.CommitObservation.class);when(commit.getSha()).thenReturn("c".repeat(40));
        when(github.readBranch(any(),any())).thenReturn(Optional.of(commit));
        assertTrue(foundation.prepare(payload("b".repeat(40),false,UUID.randomUUID().toString())).isEmpty());
        when(github.readBranch(any(),any())).thenReturn(Optional.empty());
        var deletion=foundation.prepare(payload("0".repeat(40),true,UUID.randomUUID().toString())).getFirst();
        assertTrue(deletion.deleted());assertNull(deletion.intent());assertNull(deletion.headSha());
        verify(connections,never()).replace(any(),any(),any(),any(),any(),any());
    }
    @Test void partialFanoutFailureDoesNotReturnACompletedDelivery() throws Exception {
        var one=seed();var two=seed();when(directory.lookup("42","51")).thenReturn(List.of(one,two));
        var commit=mock(GitHubSourceClient.CommitObservation.class);when(commit.getSha()).thenReturn("b".repeat(40));
        when(github.readBranch(any(),any())).thenReturn(Optional.of(commit));
        when(connections.read(two.tenant(),two.repository())).thenThrow(new IllegalStateException("revoked"));
        assertThrows(IllegalStateException.class,()->foundation.prepare(payload("b".repeat(40),false,UUID.randomUUID().toString())));
    }
}
