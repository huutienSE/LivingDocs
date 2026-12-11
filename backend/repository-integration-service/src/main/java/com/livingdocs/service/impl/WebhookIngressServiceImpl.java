package com.livingdocs.service.impl;

import com.livingdocs.config.WebhookIngressProperties;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.service.WebhookIngressService;
import com.livingdocs.webhook.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service @RequiredArgsConstructor
@Transactional(propagation=Propagation.NOT_SUPPORTED)
public class WebhookIngressServiceImpl implements WebhookIngressService {
    private final WebhookIngressProperties limits;
    private final VerifiedWebhookParser parser;
    private final WebhookFoundation foundation;
    private final SourceRequestExecutor requests;

    @Override
    public PreparedWebhook prepare(InputStream input,Map<String,List<String>> headers,byte[] secret) {
        Objects.requireNonNull(input);
        SourceRequestDeadline inherited=SourceRequestDeadline.current();
        SourceRequestDeadline deadline=inherited!=null && inherited.remainingNanos()<=limits.getRequestTimeout().toNanos()
                ? inherited : requests.newDeadline(limits.getRequestTimeout());
        // The executor bounds waiting even if a slow stream/dependency ignores interruption.
        return requests.execute(deadline,()->{
            try(input) {
                var framed=boundedHeaders(headers);
                byte[] raw=input.readNBytes(limits.getMaxBodyBytes()+1);
                SourceRequestDeadline.check();
                if(raw.length>limits.getMaxBodyBytes()) throw new IllegalArgumentException("Webhook body exceeds configured limit");
                var verified=parser.parse(raw,framed.get("X-Hub-Signature-256"),framed.get("X-GitHub-Event"),framed.get("X-GitHub-Delivery"),secret);
                var proposals=foundation.prepare(verified);
                SourceRequestDeadline.check();
                return new PreparedWebhook(proposals,deadline,verified.delivery(),verified.event());
            } catch(IOException failed) {throw new IllegalArgumentException("Webhook body could not be read");}
        });
    }
    private Map<String,String> boundedHeaders(Map<String,List<String>> headers) {
        if(headers==null || headers.size()>limits.getMaxHeaderCount()) throw new IllegalArgumentException("Invalid webhook headers");
        var framed=new TreeMap<String,String>(String.CASE_INSENSITIVE_ORDER);
        long bytes=0,count=0;
        for(var entry:headers.entrySet()) {
            String name=entry.getKey();List<String> values=entry.getValue();
            if(name==null || name.length()>128 || !name.matches("[!#$%&'*+.^_`|~0-9A-Za-z-]+") || values==null || values.isEmpty()
                    || framed.containsKey(name)) throw new IllegalArgumentException("Invalid or duplicate webhook header");
            count+=values.size();
            if(count>limits.getMaxHeaderCount()) throw new IllegalArgumentException("Too many webhook headers");
            for(String value:values) {
                if(value==null || value.length()>limits.getMaxHeaderBytes() || value.indexOf('\r')>=0 || value.indexOf('\n')>=0 || value.indexOf('\0')>=0)
                    throw new IllegalArgumentException("Invalid webhook header value");
                bytes+=name.length()+value.getBytes(StandardCharsets.UTF_8).length;
                if(bytes>limits.getMaxHeaderBytes()) throw new IllegalArgumentException("Webhook headers exceed configured limit");
            }
            boolean required=Set.of("x-hub-signature-256","x-github-event","x-github-delivery").contains(name.toLowerCase(Locale.ROOT));
            if(required && values.size()!=1) throw new IllegalArgumentException("Duplicate webhook authority header");
            framed.put(name,values.getFirst());
        }
        return framed;
    }
}
