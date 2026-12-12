package com.livingdocs.service.impl;
import com.livingdocs.webhook.*;
import com.livingdocs.webhook.WebhookFoundation.Proposal;

import com.livingdocs.client.*;
import com.livingdocs.exception.RepositoryConnectionException;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.exception.SourceApiException.UnavailableReason;
import com.livingdocs.repository.*;
import com.livingdocs.model.*;
import java.time.*;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import tools.jackson.databind.JsonNode;

/** Post-HMAC proposal builder. Failure of one binding fails the delivery preparation; nothing is committed. */
@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.NOT_SUPPORTED)
public class WebhookFoundationImpl implements WebhookFoundation {
    private final WebhookBindingDirectory directory;
    private final TrackedBranchStore connections;
    private final EffectiveTriggerPolicyStore policies;
    private final GitHubInstallationTokenProvider tokens;
    private final GitHubSourceClient github;
    private final JpaConnectionLookup lookup;
    private final WebhookClassifier classifier;
    private final SourceRequestExecutor requests;

    @Override
    public List<Proposal> prepare(VerifiedWebhookParser.VerifiedPayload payload) {
        java.util.function.Supplier<List<Proposal>> operation=()->{
            payload.deadline().remainingNanos();
            var proposals=prepareBounded(payload);
            SourceRequestDeadline.check();
            return proposals;
        };
        if(SourceRequestDeadline.current()==payload.deadline()) return operation.get();
        return requests.execute(payload.deadline(),operation);
    }

    private List<Proposal> prepareBounded(VerifiedWebhookParser.VerifiedPayload payload) {
        JsonNode body=payload.body();
        boolean push=payload.event().equals("push");
        boolean created=push && bool(body,"created"), deleted=push && bool(body,"deleted");
        var intent=classifier.classify(payload.event(),body.path("action").asString(""),created,deleted);
        String action=body.path("action").asString("");
        boolean prLifecycle=payload.event().equals("pull_request") && Set.of("closed","edited").contains(action);
        if (intent==null && !deleted && !prLifecycle) return List.of();
        List<Proposal> result=new ArrayList<>();
        for (var binding:directory.lookup(payload.installation(),payload.repository())) {
            SourceRequestDeadline.check();
            final TrackedBranchStore.Snapshot connection;
            try {
                connection=connections.read(binding.tenant(),binding.repository());
            } catch (RepositoryConnectionException missing) {
                if (missing.getError() == RepositoryConnectionError.REPOSITORY_NOT_FOUND) continue;
                throw missing;
            }
            if (!connection.workspaceId().equals(binding.workspace()) || !connection.externalRepoId().equals(payload.repository())
                    || !connection.installationRef().equals(payload.installation()) || connection.bindingRevision()<=0)
                throw new IllegalStateException("Binding changed");
            var scope=new SourceScope(binding.tenant(),binding.workspace());
            var access=tokens.openRepository(scope,connection.installationRef(),connection.externalRepoId(),
                    connection.credentialRef(),connection.configRevision());
            String ref, head=null, base=null, baseRef=null, sourceRepository=connection.externalRepoId();
            String headFullName=null, headRef=null, mergeBaseSha=null;
            TargetKind kind;
            long expectedVersion;
            boolean force=false, invalidate=deleted;
            if (push) {
                kind=TargetKind.BRANCH;ref=body.path("ref").asString("");
                if (!TargetKind.BRANCH.isValidRef(ref)) throw new IllegalArgumentException("Invalid branch ref");
                if (!connection.trackedBranches().contains(ref)) continue;
                String after=sha(body.path("after").asString(""),deleted);
                String before=sha(body.path("before").asString(""),created);
                if (created && deleted || created && !before.equals("0".repeat(40)) || deleted && !after.equals("0".repeat(40)))
                    throw new IllegalArgumentException("Invalid branch lifecycle");
                expectedVersion=observationVersion(scope,binding.repository(),kind,ref,connection.configRevision());
                var current=github.readBranch(access,ref);
                if (deleted ? current.isPresent() : current.isEmpty() || !current.get().getSha().equals(after)) continue;
                if (!deleted) {head=after;base=created?null:before;force=bool(body,"forced");}
                if (!deleted && Objects.equals(base,head)) continue;
            } else {
                kind=TargetKind.PR;
                String number=VerifiedWebhookParser.id(body.path("number"));
                if (!kind.isValidRef(number)) throw new IllegalArgumentException("Invalid PR number");
                ref=number;
                JsonNode pr=body.path("pull_request");
                if (!number.equals(VerifiedWebhookParser.id(pr.path("number")))
                        || !payload.repository().equals(VerifiedWebhookParser.id(pr.path("base").path("repo").path("id"))))
                    throw new IllegalArgumentException("PR identity mismatch");
                expectedVersion=observationVersion(scope,binding.repository(),kind,ref,connection.configRevision());
                if (action.equals("closed")) {
                    String state=github.readPullRequestLifecycleState(access,Integer.parseInt(number));
                    if (state.equals("OPEN")) continue;
                    invalidate=true;
                } else {
                var current=github.readOpenPullRequest(access,Integer.parseInt(number));
                if (current.isEmpty()) continue;
                var observed=current.get();
                head=sha(pr.path("head").path("sha").asString(""),false);
                base=sha(pr.path("base").path("sha").asString(""),false);
                baseRef="refs/heads/"+pr.path("base").path("ref").asString("");
                sourceRepository=VerifiedWebhookParser.id(pr.path("head").path("repo").path("id"));
                headFullName=observed.getHeadRepositoryFullName();
                headRef=observed.getHeadRef();
                mergeBaseSha=observed.getMergeBaseSha();
                if (!head.equals(observed.getSha()) || !base.equals(observed.getBaseSha()) || !baseRef.equals(observed.getBaseRef())
                        || !sourceRepository.equals(Long.toString(observed.getSourceRepositoryId()))) continue;
                if (!connection.trackedBranches().contains(baseRef)) {
                    if (!prLifecycle) continue;
                    invalidate=true;head=null;base=null;baseRef=null;
                }
                }
            }
            var policy=policies.read(binding.tenant(),binding.workspace(),binding.repository());
            // Push evidence does not identify direct-commit versus merge. Both permissions are required.
            if (push && !deleted && !(policy.commitAutomation() && policy.mergeAutomation())) continue;
            var target=lookup.findTarget(scope,binding.repository(),kind,ref).orElseThrow(()->new IllegalStateException("Binding unavailable"));
            if (!target.isAllowed() || !connection.configRevision().equals(target.getConnection().configRevision()))
                throw new IllegalStateException("Configuration changed");
            String repoFullName = access != null ? access.getFullName() : null;
            if (access != null && !invalidate && (repoFullName == null || repoFullName.isBlank())) {
                throw SourceApiException.unavailable(UnavailableReason.GITHUB_ACCESS_UNVERIFIED);
            }
            if (access != null && !invalidate && kind == TargetKind.PR && (headFullName == null || headFullName.isBlank())) {
                throw SourceApiException.unavailable(UnavailableReason.GITHUB_SOURCE_UNVERIFIED);
            }
            RepositoryIdentity repoIdentity = repoFullName != null && !repoFullName.isBlank()
                    ? RepositoryIdentity.fromFullName(connection.externalRepoId(), repoFullName) : null;
            RepositoryIdentity headRepoIdentity = (!invalidate && kind == TargetKind.PR && headFullName != null && !headFullName.isBlank())
                    ? RepositoryIdentity.fromFullName(sourceRepository, headFullName) : null;
            result.add(new Proposal(binding,kind,ref,invalidate?null:intent,base,head,baseRef,sourceRepository,force,invalidate,
                    connection.configRevision(),connection.bindingRevision(),policy.revision(),expectedVersion,Instant.now().plusSeconds(5),
                    connection.githubConnectionId(),repoIdentity,headRepoIdentity,headRef,mergeBaseSha));
        }
        return List.copyOf(result);
    }
    private long observationVersion(SourceScope scope,UUID repository,TargetKind kind,String ref,String config) {
        var target=lookup.findTarget(scope,repository,kind,ref).orElseThrow(()->new IllegalStateException("Binding unavailable"));
        if (!target.isAllowed() || !config.equals(target.getConnection().configRevision())) throw new IllegalStateException("Configuration changed");
        return target.getObservationVersion();
    }
    private static boolean bool(JsonNode node,String name) {
        if (!node.path(name).isBoolean()) throw new IllegalArgumentException("Invalid lifecycle flag");
        return node.path(name).asBoolean();
    }
    private static String sha(String value,boolean allowZero) {
        if (!value.matches("[0-9a-f]{40}") || !allowZero && value.equals("0".repeat(40))) throw new IllegalArgumentException("Invalid source SHA");
        return value;
    }
}
