package com.livingdocs.document.model;

import com.livingdocs.document.dto.request.StaffMinorEditRequest.Correction;
import com.livingdocs.document.exception.StaffEditException;
import java.util.*;
import org.commonmark.node.*;
import org.commonmark.parser.*;
import org.springframework.stereotype.Component;

/** Conservative prose corrections, never a semantic classifier or a Markdown renderer. */
@Component
public class StaffMinorEditPolicy {
    private static final int MAX_SNAPSHOT_CHARS=1048576;
    private static final String MARKUP="\\`*_[]<>#|~${}";
    private final Parser parser=Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS_AND_INLINES).build();

    public String apply(String source, ContentFormat format, List<Correction> corrections) {
        if(source==null || format==null)throw StaffEditException.snapshot();
        if(source.length()>MAX_SNAPSHOT_CHARS || source.indexOf('\0')>=0 || corrections==null || corrections.isEmpty() || corrections.size()>20)
            throw StaffEditException.scope();
        var original=parser.parse(source);
        var sorted=new ArrayList<>(corrections);sorted.sort(Comparator.comparingInt(Correction::getStartOffset));
        int previousEnd=-1; int frontMatterEnd=frontMatterEnd(source);
        for(var c:sorted){
            int start=c.getStartOffset(),end=c.getEndOffset();
            if(start<0 || end<=start || end>source.length() || start<previousEnd || start<frontMatterEnd
                    || splitsSurrogate(source,start) || splitsSurrogate(source,end)
                    || !source.substring(start,end).equals(c.getExpectedText())
                    || source.indexOf(c.getExpectedText())!=start || source.lastIndexOf(c.getExpectedText())!=start
                    || c.getExpectedText().equals(c.getReplacementText()) || unsafe(c.getExpectedText()) || unsafe(c.getReplacementText())
                    || !prose(original,source,start,end))throw StaffEditException.scope();
            previousEnd=end;
        }
        // Multiple corrections cannot collectively replace every non-whitespace character either.
        int cursor=0;boolean untouched=false;
        for(var c:sorted){untouched|=!source.substring(cursor,c.getStartOffset()).isBlank();cursor=c.getEndOffset();}
        untouched|=!source.substring(cursor).isBlank();
        if(!untouched)throw StaffEditException.scope();
        var result=new StringBuilder(source);
        for(int i=sorted.size()-1;i>=0;i--){var c=sorted.get(i);result.replace(c.getStartOffset(),c.getEndOffset(),c.getReplacementText());}
        String edited=result.toString();
        if(edited.length()>MAX_SNAPSHOT_CHARS || !signature(original).equals(signature(parser.parse(edited))))throw StaffEditException.scope();
        return edited;
    }

    private boolean prose(Node root,String source,int start,int end){
        for(Node block=root.getFirstChild();block!=null;block=block.getNext()){
            if(!(block instanceof Paragraph))continue;
            boolean pure=true;
            for(Node child=block.getFirstChild();child!=null;child=child.getNext()){
                if(!(child instanceof Text) && !(child instanceof SoftLineBreak))pure=false;
                for(var span:child.getSourceSpans())if(unsafe(source.substring(span.getInputIndex(),span.getInputIndex()+span.getLength())))pure=false;
            }
            if(!pure)continue;
            for(Node child=block.getFirstChild();child!=null;child=child.getNext()){
                if(!(child instanceof Text text))continue;
                for(var span:child.getSourceSpans()){
                    int from=span.getInputIndex(),to=from+span.getLength();
                    if(start>=from && end<=to && source.substring(from,to).equals(text.getLiteral()))return true;
                }
            }
        }
        return false;
    }
    private static boolean unsafe(String s){
        if(s==null || s.isBlank())return true;
        for(int i=0;i<s.length();i++){
            char c=s.charAt(i);
            if(Character.isHighSurrogate(c)){if(i+1>=s.length() || !Character.isLowSurrogate(s.charAt(++i)))return true;}
            else if(Character.isLowSurrogate(c))return true;
        }
        return s.codePoints().anyMatch(c->Character.isISOControl(c) || c==0x2028 || c==0x2029 || MARKUP.indexOf(c)>=0);
    }
    private static boolean splitsSurrogate(String s,int at){return at>0 && at<s.length() && Character.isHighSurrogate(s.charAt(at-1)) && Character.isLowSurrogate(s.charAt(at));}
    private static int frontMatterEnd(String source){
        if(!source.startsWith("---\n") && !source.startsWith("---\r\n"))return 0;
        int p=source.indexOf('\n')+1;
        while(p<source.length()){
            int next=source.indexOf('\n',p);if(next<0)next=source.length();
            String line=source.substring(p,next).strip();
            if(line.equals("---") || line.equals("..."))return next;
            p=next+1;
        }
        return source.length();
    }
    private static String signature(Node n){
        var s=new StringBuilder();
        while(n!=null){
            s.append('(').append(n instanceof Text?"TEXT":n.toString());
            if(n.getFirstChild()!=null){n=n.getFirstChild();continue;}
            s.append(')');
            while(n.getNext()==null && n.getParent()!=null){n=n.getParent();s.append(')');}
            n=n.getNext();
        }
        return s.toString();
    }
}
