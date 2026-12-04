package com.livingdocs.document;
import com.livingdocs.document.dto.request.StaffMinorEditRequest;
import com.livingdocs.document.model.*;
import com.livingdocs.document.exception.StaffEditException;
import java.util.*;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.assertj.core.api.Assertions.*;
class StaffMinorEditPolicyTest {
    private final StaffMinorEditPolicy policy=new StaffMinorEditPolicy();
    static StaffMinorEditRequest.Correction correction(int start,int end,String before,String after){
        var j=new JsonMapper();return new StaffMinorEditRequest.Correction(j.valueToTree(start),j.valueToTree(end),j.valueToTree(before),j.valueToTree(after));
    }
    static StaffMinorEditRequest request(String source,String before,String after){
        var j=new JsonMapper();return j.readValue(j.writeValueAsString(Map.of("baseContentRevisionNo",1,"reason","Correct typo",
                "corrections",List.of(Map.of("startOffset",source.indexOf(before),"endOffset",source.indexOf(before)+before.length(),"expectedText",before,"replacementText",after)))),StaffMinorEditRequest.class);
    }
    @Test void correctsUniqueProseWithoutReserializingMarkupOrLineEndings(){
        for(String source:List.of("# Guide\n\nUsers signn in with email.\n\nOther paragraph.\n","# Guide\r\n\r\nUsers signn in with email.\r\n\r\nOther paragraph.\r\n"))
            assertThat(policy.apply(source,ContentFormat.MARKDOWN,request(source,"signn","sign").getCorrections())).isEqualTo(source.replace("signn","sign"));
    }
    @Test void rejectsCodeHeadingsListsLinksHtmlMarkupTablesAndFrontMatter(){
        for(String source:List.of("# signn\n\nOther paragraph.","```java\nsignn\n```\n","    signn\n","- signn\n","[signn](https://example.test)","<div>signn</div>","**signn**","| signn | header |\n| --- | --- |","---\nname: signn\n---\n\nBody.","Text {{signn}} remains."))
            assertThatThrownBy(()->policy.apply(source,ContentFormat.MARKDOWN,request(source,"signn","sign").getCorrections())).as(source).isInstanceOf(StaffEditException.class);
    }
    @Test void rejectsAmbiguousMismatchedOverlappingAndNoOpCorrections(){
        String s="Users signn in. Other signn remains.";
        assertThatThrownBy(()->policy.apply(s,ContentFormat.TEXT,request(s,"signn","sign").getCorrections())).isInstanceOf(StaffEditException.class);
        String base="Users signn in with email.";int at=base.indexOf("signn");
        for(var list:List.of(List.of(correction(at,at+5,"other","sign")),List.of(correction(at,at+5,"signn","signn")),List.of(correction(at,at+5,"signn","sign"),correction(at,at+5,"signn","sign"))))
            assertThatThrownBy(()->policy.apply(base,ContentFormat.TEXT,list)).isInstanceOf(StaffEditException.class);
    }
    @Test void rejectsNewMarkupLineBreaksAndWholeCandidateReplacement(){
        String source="Users signn in with email.";
        for(String replacement:List.of("# Heading","```code```","a\nb","<b>x</b>","{{value}}","[link]","x\u0000y"))
            assertThatThrownBy(()->policy.apply(source,ContentFormat.MARKDOWN,request(source,"signn",replacement).getCorrections())).isInstanceOf(StaffEditException.class);
        assertThatThrownBy(()->policy.apply(source,ContentFormat.TEXT,request(source,source,"Completely different body.").getCorrections())).isInstanceOf(StaffEditException.class);
    }
    @Test void utf16CoordinatesRespectSupplementaryCharactersAndRejectSplitSurrogate(){
        String source="Hello 😀 signn in.";
        assertThat(policy.apply(source,ContentFormat.TEXT,request(source,"signn","sign").getCorrections())).isEqualTo("Hello 😀 sign in.");
        int at=source.indexOf("😀");
        assertThatThrownBy(()->policy.apply(source,ContentFormat.TEXT,List.of(correction(at,at+1,source.substring(at,at+1),"x")))).isInstanceOf(StaffEditException.class);
        assertThat(policy.apply(source,ContentFormat.TEXT,request(source,"😀","🙂").getCorrections())).isEqualTo("Hello 🙂 signn in.");
        for(String invalid:List.of("\uD800","\uDC00"))
            assertThatThrownBy(()->policy.apply(source,ContentFormat.TEXT,request(source,"signn",invalid).getCorrections())).isInstanceOf(StaffEditException.class);
    }
    @Test void appliesNonOverlappingCorrectionsAgainstOriginalOffsets(){
        String s="Users signn in with emial.";var a=request(s,"signn","sign").getCorrections().getFirst();var b=request(s,"emial","email").getCorrections().getFirst();
        assertThat(policy.apply(s,ContentFormat.TEXT,List.of(b,a))).isEqualTo("Users sign in with email.");
    }
    @Test void rejectsCollectiveWholeBodyReplacementAndNewBlockStructure(){
        String source="one two";
        assertThatThrownBy(()->policy.apply(source,ContentFormat.TEXT,List.of(correction(0,3,"one","alpha"),correction(4,7,"two","beta")))).isInstanceOf(StaffEditException.class);
        String blocks="signn\n\nOther paragraph.";
        assertThatThrownBy(()->policy.apply(blocks,ContentFormat.MARKDOWN,request(blocks,"signn","---").getCorrections())).isInstanceOf(StaffEditException.class);
    }
}
