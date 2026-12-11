package com.livingdocs.webhook;

import java.nio.file.*;
import java.io.IOException;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;
import com.livingdocs.config.WebhookIngressProperties;
import com.livingdocs.model.SourceRequestDeadline;

/** Internal seam only. No HTTP acknowledgement, receipt, generation or outbox side effects. */
@Component @RequiredArgsConstructor
public class VerifiedWebhookParser {
    private final WebhookSignatureVerifier signatures;
    private final JsonMapper json;
    private final WebhookIngressProperties limits;
    public VerifiedPayload parse(byte[] raw, String signature, String event, String delivery, byte[] secret) {
        SourceRequestDeadline deadline=SourceRequestDeadline.current();
        if(deadline==null || deadline.remainingNanos()>limits.getRequestTimeout().toNanos())
            deadline=new SourceRequestDeadline(limits.getRequestTimeout(),System::nanoTime);
        return parse(raw,signature,event,delivery,secret,deadline);
    }
    private VerifiedPayload parse(byte[] raw,String signature,String event,String delivery,byte[] secret,SourceRequestDeadline deadline) {
        deadline.remainingNanos();
        signatures.verify(raw,signature,secret);
        if (event==null || !event.matches("[a-z_]{1,64}") || delivery==null || delivery.length()>64)
            throw new IllegalArgumentException("Invalid webhook headers");
        final String normalizedDelivery;
        try {
            UUID parsed = UUID.fromString(delivery);
            if (!parsed.toString().equalsIgnoreCase(delivery)) throw new IllegalArgumentException();
            normalizedDelivery = parsed.toString();
        } catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid delivery ID"); }
        JsonNode body=json.readTree(raw);
        if (body==null || !body.isObject()) throw new IllegalArgumentException("Invalid webhook payload");
        String installation=id(body.path("installation").path("id")), repository=id(body.path("repository").path("id"));
        if ((event.equals("push") && (!body.path("ref").isString() || body.has("pull_request")))
                || (event.equals("pull_request") && (!body.path("pull_request").isObject() || !body.path("action").isString())))
            throw new IllegalArgumentException("Event and payload disagree");
        deadline.remainingNanos();
        return new VerifiedPayload(event,normalizedDelivery,installation,repository,body,deadline);
    }
    public VerifiedPayload parseWithSecretFile(byte[] raw, String signature, String event, String delivery, Path secretFile) {
        SourceRequestDeadline deadline=SourceRequestDeadline.current();
        if(deadline==null || deadline.remainingNanos()>limits.getRequestTimeout().toNanos())
            deadline=new SourceRequestDeadline(limits.getRequestTimeout(),System::nanoTime);
        deadline.remainingNanos();
        byte[] secret;
        try (var input=Files.newInputStream(secretFile)) {
            secret=input.readNBytes(4097);
            if (secret.length>4096) throw new IllegalStateException("Invalid webhook secret configuration");
        } catch (IOException failure) { throw new IllegalStateException("Webhook secret unavailable"); }
        try { return parse(raw,signature,event,delivery,secret,deadline); }
        finally { java.util.Arrays.fill(secret,(byte)0); }
    }
    public static String id(JsonNode node) {
        if (!node.isIntegralNumber() || !node.canConvertToLong() || node.asLong()<=0)
            throw new IllegalArgumentException("Invalid provider identity");
        return Long.toString(node.asLong());
    }
    public static final class VerifiedPayload {
        private final String event, delivery, installation, repository;
        private final JsonNode body;
        private final SourceRequestDeadline deadline;
        private VerifiedPayload(String event,String delivery,String installation,String repository,JsonNode body,SourceRequestDeadline deadline) {
            this.event=event;this.delivery=delivery;this.installation=installation;this.repository=repository;this.body=body.deepCopy();
            this.deadline=deadline;
        }
        public String event() { return event; } public String delivery() { return delivery; }
        public String installation() { return installation; } public String repository() { return repository; }
        public JsonNode body() { return body.deepCopy(); }
        public SourceRequestDeadline deadline() {return deadline;}
    }
}
