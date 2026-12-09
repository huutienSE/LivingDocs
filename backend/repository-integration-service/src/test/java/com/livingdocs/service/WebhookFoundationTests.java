package com.livingdocs.service;

import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import com.livingdocs.webhook.*;

class WebhookFoundationTests {
    static final byte[] SECRET = "test-only-webhook-secret".getBytes(StandardCharsets.UTF_8);
    String sign(byte[] body) throws Exception {
        var mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(SECRET, "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body));
    }
    @Test void verifiesExactRawBytesBeforeParsing() throws Exception {
        byte[] body = "{\"installation\":{\"id\":42},\"repository\":{\"id\":51}}".getBytes(StandardCharsets.UTF_8);
        var verifier = new WebhookSignatureVerifier();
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
