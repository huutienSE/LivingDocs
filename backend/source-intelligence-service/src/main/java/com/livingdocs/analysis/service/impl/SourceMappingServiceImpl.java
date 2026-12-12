package com.livingdocs.analysis.service.impl;

import com.livingdocs.analysis.client.C2HttpModels.*;
import com.livingdocs.analysis.client.C2SnapshotClient;
import com.livingdocs.analysis.model.C2Models.*;
import com.livingdocs.analysis.service.SourceMappingService;
import java.nio.CharBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/** Combines authority evidence only; it neither creates jobs nor writes analysis results. */
@Service @RequiredArgsConstructor @ConditionalOnProperty(name="livingdocs.c2.enabled",havingValue="true")
public class SourceMappingServiceImpl implements SourceMappingService {
    private final C2SnapshotClient authority;

    @Override public Assessment inspect(Target target) {
        Snapshot snapshot=null;
        try {
            validateTarget(target);
            snapshot=authority.resolve(target);
            validateSnapshot(target,snapshot);
            Set<String> paths=new LinkedHashSet<>(), files=new HashSet<>();
            Integer expectedTotal=null;
            boolean finished=false;
            for(int page=0;page<authority.maxPages();page++) {
                ContentPage manifest=authority.manifest(target,snapshot,page);
                validateContent(target,snapshot,manifest,page);
                require(manifest.getTotalFiles()!=null&&manifest.getTotalFiles()>=0&&manifest.getHasMore()!=null
                        &&manifest.getFiles()!=null&&manifest.getFiles().size()<=100);
                if(expectedTotal==null)expectedTotal=manifest.getTotalFiles();
                require(expectedTotal.equals(manifest.getTotalFiles()));
                for(ManifestFile file:manifest.getFiles()) {
                    require(file!=null&&path(file.getPath())&&files.add(file.getPath())
                            &&List.of("added","removed","modified","renamed","copied","changed").contains(file.getStatus()));
                    if("renamed".equals(file.getStatus()))require(path(file.getPreviousPath()));
                    boolean before=!"added".equals(file.getStatus()), after=!"removed".equals(file.getStatus());
                    if(before)available(file.getBaseBlob());
                    if(after)available(file.getHeadBlob());
                    ContentPage content=authority.file(target,snapshot,file);
                    validateContent(target,snapshot,content,0);
                    if(before)blob(content.getBefore(),file.getBaseBlob(),"renamed".equals(file.getStatus())?file.getPreviousPath():file.getPath());
                    if(after)blob(content.getAfter(),file.getHeadBlob(),file.getPath());
                    paths.add(file.getPath());
                    if(file.getPreviousPath()!=null)paths.add(file.getPreviousPath());
                }
                require(files.size()<=expectedTotal);
                if(!manifest.getHasMore()) {require(files.size()==expectedTotal);finished=true;break;}
            }
            require(finished);
            List<String> keys=new ArrayList<>(paths);
            List<MappingMatch> matches=new ArrayList<>();
            Set<UUID> linkIds=new HashSet<>(), matchedVersions=new HashSet<>();
            MappingPage coverage=null;
            // Even an empty source manifest must prove S04 version coverage.
            for(int offset=0;offset<Math.max(1,keys.size());offset+=100) {
                List<String> batch=keys.subList(Math.min(offset,keys.size()),Math.min(offset+100,keys.size()));
                boolean complete=false;
                for(int page=0;page<authority.maxPages();page++) {
                    MappingPage result=authority.mapping(target,batch,page);
                    validateMapping(target,result,page);
                    if(coverage==null)coverage=result;else sameMapping(coverage,result);
                    for(MappingMatch match:result.getMatches()) {
                        require(match!=null&&match.getSourceLinkId()!=null&&match.getDocumentId()!=null
                                &&match.getDocumentVersionId()!=null&&batch.contains(match.getSourcePath())
                                &&"ACTIVE".equals(match.getDocumentStatus())
                                &&List.of("DRAFT","IN_REVIEW","APPROVED","PUBLISHED","NEEDS_REVALIDATION").contains(match.getVersionState())
                                &&linkIds.add(match.getSourceLinkId()));
                        matchedVersions.add(match.getDocumentVersionId());matches.add(match);
                    }
                    require(matchedVersions.size()<=result.getEvaluatedVersionCount());
                    if(!result.getHasMore()){complete=true;break;}
                }
                require(complete);
            }
            MappingPage last=authority.mapping(target,List.of(),0);
            validateMapping(target,last,0);require(!last.getHasMore()&&last.getMatches().isEmpty());sameMapping(coverage,last);
            Snapshot current=authority.resolve(target);validateSnapshot(target,current);
            if(!sameSnapshot(snapshot,current))throw new DependencyFailure(Outcome.STALE);
            return new Assessment(matches.isEmpty()?Outcome.COMPLETE_EMPTY:Outcome.COMPLETE_MATCHES,
                    target,snapshot,last.getMappingFingerprint(),List.copyOf(matches));
        } catch(DependencyFailure failure) {return new Assessment(failure.getOutcome(),target,snapshot,null,List.of());}
    }

    @Override public Assessment revalidate(Assessment assessment) {
        if(assessment.getOutcome()!=Outcome.COMPLETE_EMPTY&&assessment.getOutcome()!=Outcome.COMPLETE_MATCHES)return assessment;
        try {
            MappingPage coverage=authority.mapping(assessment.getTarget(),List.of(),0);
            validateMapping(assessment.getTarget(),coverage,0);
            require(!coverage.getHasMore()&&coverage.getMatches().isEmpty()
                    &&assessment.getMappingFingerprint().equals(coverage.getMappingFingerprint()));
            Snapshot current=authority.resolve(assessment.getTarget());validateSnapshot(assessment.getTarget(),current);
            if(!sameSnapshot(assessment.getSnapshot(),current))throw new DependencyFailure(Outcome.STALE);
            return assessment;
        } catch(DependencyFailure failure) {
            return new Assessment(failure.getOutcome(),assessment.getTarget(),assessment.getSnapshot(),null,List.of());
        }
    }

    private static void validateTarget(Target target) {
        require(target!=null&&target.getTenantId()!=null&&target.getWorkspaceId()!=null&&target.getRepositoryConnectionId()!=null
                &&target.getTargetKind()!=null&&List.of("PR","TRACKED_BRANCH").contains(target.getTargetKind())
                &&target.getTargetRef()!=null&&!target.getTargetRef().isBlank()
                &&("PR".equals(target.getTargetKind())||sha(target.getBranchBaseSha()))
                &&(target.getExpectedHeadSha()==null||sha(target.getExpectedHeadSha())));
    }
    private static void validateSnapshot(Target target,Snapshot snapshot) {
        require(snapshot!=null&&target.getTenantId().equals(snapshot.getTenantId())
                &&target.getWorkspaceId().equals(snapshot.getWorkspaceId())&&target.getRepositoryConnectionId().equals(snapshot.getRepositoryConnectionId())
                &&target.getTargetKind().equals(snapshot.getTargetKind())&&target.getTargetRef().equals(snapshot.getTargetRef())
                &&snapshot.getTargetGeneration()!=null&&snapshot.getTargetGeneration()>0
                &&Long.toString(snapshot.getTargetGeneration()).equals(snapshot.getSourceRevision())
                &&fingerprint(snapshot.getSnapshotFingerprint())&&snapshot.getConfigRevision()!=null&&!snapshot.getConfigRevision().isBlank());
        if("ABSENT".equals(snapshot.getTargetState()))throw new DependencyFailure(Outcome.STALE);
        require("PRESENT".equals(snapshot.getTargetState())&&sha(snapshot.getResolvedSha())
                &&snapshot.getSourceRepositoryId()!=null&&snapshot.getBaseRepositoryId()!=null);
        if(target.getExpectedHeadSha()!=null&&!target.getExpectedHeadSha().equalsIgnoreCase(snapshot.getResolvedSha()))throw new DependencyFailure(Outcome.STALE);
        if("PR".equals(target.getTargetKind()))require(sha(snapshot.getBaseSha())&&sha(snapshot.getMergeBaseSha())
                &&snapshot.getBaseRef()!=null&&snapshot.getHeadRef()!=null);
    }
    private static void validateContent(Target target,Snapshot snapshot,ContentPage result,int page) {
        require(result!=null&&"COMPLETE".equals(result.getCompleteness())&&result.getPage()!=null&&result.getPage()==page
                &&Integer.valueOf(100).equals(result.getSize())&&target.getRepositoryConnectionId().equals(result.getRepositoryConnectionId())
                &&target.getTargetRef().equals(result.getTargetRef())
                &&("PR".equals(target.getTargetKind())?"PR":"BRANCH").equals(result.getTargetKind())
                &&snapshot.getResolvedSha().equals(result.getHeadSha())
                &&Objects.equals("PR".equals(target.getTargetKind())?snapshot.getBaseSha():target.getBranchBaseSha(),result.getBaseSha())
                &&Objects.equals(snapshot.getMergeBaseSha(),result.getMergeBaseSha())
                &&snapshot.getSourceRepositoryId().equals(result.getSourceRepositoryId())
                &&snapshot.getConfigRevision().equals(result.getConfigRevision())&&snapshot.getTargetGeneration().equals(result.getTargetGeneration())
                &&snapshot.getSnapshotFingerprint().equals(result.getSnapshotFingerprint()));
    }
    private static void validateMapping(Target target,MappingPage result,int page) {
        require(result!=null&&"COMPLETE".equals(result.getStatus())&&target.getRepositoryConnectionId().equals(result.getRepositoryConnectionId())
                &&Integer.valueOf(page).equals(result.getPage())&&Integer.valueOf(100).equals(result.getSize())&&result.getHasMore()!=null
                &&result.getEvaluatedVersionCount()!=null&&result.getEvaluatedVersionCount()>=0
                &&Long.valueOf(0).equals(result.getIncompleteVersionCount())&&fingerprint(result.getMappingFingerprint())
                &&result.getMatches()!=null&&result.getMatches().size()<=100);
    }
    private static void sameMapping(MappingPage first,MappingPage last) {
        require(first!=null&&first.getMappingFingerprint().equals(last.getMappingFingerprint())
                &&first.getEvaluatedVersionCount().equals(last.getEvaluatedVersionCount()));
    }
    private static boolean sameSnapshot(Snapshot a,Snapshot b) {
        return a.getTargetGeneration().equals(b.getTargetGeneration())&&a.getConfigRevision().equals(b.getConfigRevision())
                &&a.getSnapshotFingerprint().equals(b.getSnapshotFingerprint())&&a.getResolvedSha().equals(b.getResolvedSha())
                &&Objects.equals(a.getBaseSha(),b.getBaseSha())&&Objects.equals(a.getMergeBaseSha(),b.getMergeBaseSha())
                &&Objects.equals(a.getBaseRepositoryId(),b.getBaseRepositoryId())&&Objects.equals(a.getSourceRepositoryId(),b.getSourceRepositoryId())
                &&Objects.equals(a.getBaseRef(),b.getBaseRef())&&Objects.equals(a.getHeadRef(),b.getHeadRef());
    }
    private static void available(BlobMetadata blob) {
        require(blob!=null&&"AVAILABLE".equals(blob.getAvailability())&&sha(blob.getBlobSha())&&blob.getByteSize()!=null&&blob.getByteSize()>=0);
    }
    private static void blob(Blob blob,BlobMetadata expected,String path) {
        available(blob);
        require(blob.getBlobSha().equals(expected.getBlobSha())&&path.equals(blob.getPath())&&blob.getByteSize().equals(expected.getByteSize())&&blob.getContent()!=null);
        try {
            require(StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(blob.getContent())).remaining()==blob.getByteSize());
        } catch(java.nio.charset.CharacterCodingException invalid) {throw new DependencyFailure(Outcome.INCONCLUSIVE);}
    }
    private static boolean path(String value) {
        return value!=null&&!value.isBlank()&&!value.startsWith("/")&&value.indexOf('\\')<0&&value.indexOf('\0')<0
                &&Arrays.stream(value.split("/",-1)).noneMatch(part->part.isEmpty()||part.equals(".")||part.equals(".."));
    }
    private static boolean sha(String value) {return value!=null&&value.matches("(?!0{40}$)[0-9a-f]{40}");}
    private static boolean fingerprint(String value) {return value!=null&&value.matches("[0-9a-f]{64}");}
    private static void require(boolean condition) {if(!condition)throw new DependencyFailure(Outcome.INCONCLUSIVE);}
}
