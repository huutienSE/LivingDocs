package com.livingdocs.service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.livingdocs.webhook.*;

class WebhookFoundationTests {
    @Test void javaCanonicalIdentityMatchesFrozenPythonVectorAndSeparatesRecurrence() {
        UUID tenant=UUID.fromString("22222222-2222-4222-8222-222222222222"),
                workspace=UUID.fromString("33333333-3333-4333-8333-333333333333"),
                repository=UUID.fromString("44444444-4444-4444-8444-444444444444");
        assertEquals("ae0a7ea70c3e9e067cf34faf048f2945abb647bab86c3984a266ed27d40f797b",
                C1Identity.fingerprint(tenant,workspace,repository,"OFFICIAL_PROCESSING","TRACKED_BRANCH","refs/heads/main","PUSH_BEFORE_AFTER","a".repeat(40),"b".repeat(40)));
        assertEquals("v1:15719200805fc04bb229bfec543eeb177195f51a83576343501ad1cd4099942a",
                C1Identity.partition(tenant,workspace,repository,"TRACKED_BRANCH","refs/heads/main"));
        assertNotEquals(C1Identity.occurrence(tenant,workspace,repository,"OFFICIAL_PROCESSING","TRACKED_BRANCH","refs/heads/main","PUSH_BEFORE_AFTER","a".repeat(40),"b".repeat(40),1),
                C1Identity.occurrence(tenant,workspace,repository,"OFFICIAL_PROCESSING","TRACKED_BRANCH","refs/heads/main","PUSH_BEFORE_AFTER","a".repeat(40),"b".repeat(40),3));
    }
    static final byte[] SECRET = "test-only-webhook-secret".getBytes(StandardCharsets.UTF_8);
    String sign(byte[] body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }
    @Test void verifiesExactRawBytesBeforeParsing() throws Exception {
        byte[] body = "{\"installation\":{\"id\":42},\"repository\":{\"id\":51}}".getBytes(StandardCharsets.UTF_8);
        var verifier = new WebhookSignatureVerifier(new com.livingdocs.config.WebhookIngressProperties(null,null,null,null));
        verifier.verify(body, sign(body), SECRET);
        assertThrows(IllegalArgumentException.class, () -> verifier.verify((new String(body, StandardCharsets.UTF_8)+" ").getBytes(StandardCharsets.UTF_8), sign(body), SECRET));
        for (String invalid : List.of("", "sha1=abc", "sha256="+"0".repeat(64)))
            assertThrows(IllegalArgumentException.class, () -> verifier.verify(body, invalid, SECRET));
        assertThrows(IllegalArgumentException.class, () -> verifier.verify(new byte[1048577], sign(body), SECRET));
    }
    @Test void policyPrecedencePreservesMandatoryVerificationAndGuardrail() {
        var baseline = Map.<String,Object>of("prVerification","MANDATORY", "prAutomation",false,"commitAutomation",false,"mergeAutomation",false,
                "guardrails", Map.of("commitAutomation",false));
        var policy = EffectiveTriggerPolicy.resolve(7, baseline, Map.of("prAutomation", true), Map.of("commitAutomation",true));
        assertTrue(policy.prVerification()); assertTrue(policy.prAutomation()); assertFalse(policy.commitAutomation());
        assertEquals(7, policy.revision());
        assertThrows(IllegalArgumentException.class, () -> EffectiveTriggerPolicy.resolve(0, baseline, Map.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> EffectiveTriggerPolicy.resolve(1, Map.of(), Map.of(), Map.of()));
    }
    @Test void classificationKeepsPreviewSeparateAndPushAmbiguousUnlessBothFlagsAllow() {
        var classifier = new WebhookClassifier();
        assertEquals("PR_BASE_HEAD", classifier.classify("pull_request", "opened", false, false).comparisonKind());
        assertEquals("PR_VERIFICATION", classifier.classify("pull_request", "synchronize", false, false).processingMode());
        assertNull(classifier.classify("pull_request", "closed", false, false));
        assertNull(classifier.classify("pull_request", "edited", false, false));
        assertEquals("INITIAL_ASSESSMENT", classifier.classify("push", "", true, false).comparisonKind());
        assertEquals("PUSH_BEFORE_AFTER", classifier.classify("push", "", false, false).comparisonKind());
        assertNull(classifier.classify("push", "", false, true));
        assertNull(classifier.classify("ping", "", false, false));
    }
}
