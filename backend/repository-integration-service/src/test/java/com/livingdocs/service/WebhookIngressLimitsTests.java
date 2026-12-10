package com.livingdocs.service;

import com.livingdocs.config.SourceRequestProperties;
import com.livingdocs.config.WebhookIngressProperties;
import com.livingdocs.exception.SourceApiException;
import com.livingdocs.model.SourceRequestDeadline;
import com.livingdocs.service.impl.SourceRequestExecutor;
import com.livingdocs.service.impl.WebhookIngressServiceImpl;
import com.livingdocs.webhook.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WebhookIngressLimitsTests {
    private static final byte[] SECRET="test-only-ingress-secret".getBytes(StandardCharsets.UTF_8);
    private final WebhookFoundation foundation=mock(WebhookFoundation.class);

    private WebhookIngressService service(WebhookIngressProperties limits,SourceRequestExecutor requests) {
        return new WebhookIngressServiceImpl(limits,new VerifiedWebhookParser(new WebhookSignatureVerifier(limits),new JsonMapper(),limits),foundation,requests);
    }
    private Map<String,List<String>> headers(byte[] body,String event) throws Exception {
        var mac=Mac.getInstance("HmacSHA256");mac.init(new SecretKeySpec(SECRET,"HmacSHA256"));
        return Map.of("X-Hub-Signature-256",List.of("sha256="+HexFormat.of().formatHex(mac.doFinal(body))),
                "X-GitHub-Event",List.of(event),"X-GitHub-Delivery",List.of(UUID.randomUUID().toString()));
    }
    private byte[] fixture(String event) throws IOException {
        try(var in=getClass().getResourceAsStream("/webhook/"+event+".json")) {return Objects.requireNonNull(in).readAllBytes();}
    }
    @Test void configuredBoundsBindAndCannotExceedEightSecondBudget() {
        new ApplicationContextRunner().withUserConfiguration(LimitsConfiguration.class)
                .withPropertyValues("livingdocs.webhook.max-body-bytes=4096","livingdocs.webhook.request-timeout=500ms")
                .run(context->{
                    assertNull(context.getStartupFailure());
                    assertEquals(4096,context.getBean(WebhookIngressProperties.class).getMaxBodyBytes());
                    assertEquals(Duration.ofMillis(500),context.getBean(WebhookIngressProperties.class).getRequestTimeout());
                });
        var defaults=new WebhookIngressProperties(null,null,null,null);
        assertEquals(262144,defaults.getMaxBodyBytes());assertEquals(Duration.ofSeconds(8),defaults.getRequestTimeout());
        assertThrows(IllegalArgumentException.class,()->new WebhookIngressProperties(0,null,null,null));
        assertThrows(IllegalArgumentException.class,()->new WebhookIngressProperties(null,null,null,Duration.ofSeconds(9)));
    }
    @Configuration(proxyBeanMethods=false) @EnableConfigurationProperties(WebhookIngressProperties.class)
    static class LimitsConfiguration {}

    @Test void realPayloadShapesFitDefaultAndConfiguredExactBoundaryIsEnforced() throws Exception {
        var limits=new WebhookIngressProperties(null,null,null,null);
        try(var requests=new SourceRequestExecutor(new SourceRequestProperties(Duration.ofSeconds(15)),2)) {
            for(String event:List.of("push","pull_request")) {
                byte[] raw=fixture(event);
                when(foundation.prepare(any())).thenReturn(List.of());
                assertTrue(service(limits,requests).prepare(new ByteArrayInputStream(raw),headers(raw,event),SECRET).proposals().isEmpty());
                assertTrue(raw.length<limits.getMaxBodyBytes());
            }
            byte[] raw=fixture("push");
            var exact=new WebhookIngressProperties(raw.length,null,null,null);
            service(exact,requests).prepare(new ByteArrayInputStream(raw),headers(raw,"push"),SECRET);
            byte[] over=Arrays.copyOf(raw,raw.length+1);
            assertThrows(IllegalArgumentException.class,()->service(exact,requests).prepare(new ByteArrayInputStream(over),headers(over,"push"),SECRET));
        }
    }
    @Test void duplicateAndOversizedHeadersFailBeforeRouting() throws Exception {
        var limits=new WebhookIngressProperties(null,4,512,null);byte[] raw=fixture("push");
        try(var requests=new SourceRequestExecutor(new SourceRequestProperties(Duration.ofSeconds(15)),2)) {
            var duplicate=new HashMap<>(headers(raw,"push"));duplicate.put("x-github-event",List.of("push"));
            assertThrows(IllegalArgumentException.class,()->service(limits,requests).prepare(new ByteArrayInputStream(raw),duplicate,SECRET));
            var oversized=new HashMap<>(headers(raw,"push"));oversized.put("X-Extra",List.of("x".repeat(512)));
            assertThrows(IllegalArgumentException.class,()->service(limits,requests).prepare(new ByteArrayInputStream(raw),oversized,SECRET));
            verifyNoInteractions(foundation);
        }
    }
    @Test void slowBodyCannotConsumeMoreThanTotalBudgetOrRouteAfterTimeout() throws Exception {
        var release=new CountDownLatch(1);var ended=new CountDownLatch(1);
        byte[] raw=fixture("push");
        InputStream stalled=new InputStream() {
            @Override public int read() {
                try {while(release.getCount()>0) {try {release.await();} catch(InterruptedException ignored) {}} return -1;}
                finally {ended.countDown();}
            }
        };
        var limits=new WebhookIngressProperties(null,null,null,Duration.ofMillis(100));
        try(var requests=new SourceRequestExecutor(new SourceRequestProperties(Duration.ofSeconds(15)),1)) {
            try {
                assertTimeoutPreemptively(Duration.ofSeconds(2),()->assertThrows(SourceApiException.class,
                        ()->service(limits,requests).prepare(stalled,headers(raw,"push"),SECRET)));
                verifyNoInteractions(foundation);
            } finally {release.countDown();}
            assertTrue(ended.await(2,TimeUnit.SECONDS));
        }
    }
    @Test void bodyParsingAndPreparationSpendOneClockWithoutBudgetRestart() throws Exception {
        var nanos=new AtomicLong();byte[] raw=fixture("push");
        var limits=new WebhookIngressProperties(null,null,null,Duration.ofMillis(100));
        InputStream body=new FilterInputStream(new ByteArrayInputStream(raw)) {
            boolean first=true;
            @Override public synchronized int read(byte[] bytes,int off,int len) throws IOException {
                if(first){nanos.addAndGet(Duration.ofMillis(40).toNanos());first=false;}
                return in.read(bytes,off,len);
            }
        };
        when(foundation.prepare(any())).thenAnswer(call->{
            assertEquals(60L,SourceRequestDeadline.remainingMillis());
            nanos.addAndGet(Duration.ofMillis(70).toNanos());return List.of();
        });
        try(var requests=new SourceRequestExecutor(new SourceRequestProperties(Duration.ofSeconds(15)),2,nanos::get)) {
            assertThrows(SourceApiException.class,()->service(limits,requests).prepare(body,headers(raw,"push"),SECRET));
            assertNull(SourceRequestDeadline.current());
        }
    }
}
