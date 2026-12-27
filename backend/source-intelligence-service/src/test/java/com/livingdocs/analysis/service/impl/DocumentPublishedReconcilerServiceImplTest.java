package com.livingdocs.analysis.service.impl;

import static org.junit.jupiter.api.Assertions.*;
import com.livingdocs.analysis.repository.ControlledDraftWorkRepository.BehavioralReceipt;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class DocumentPublishedReconcilerServiceImplTest {
    @Test void requiresExactCorrectedSectionAndUniqueEvidence() {
        var json = new JsonMapper();
        var claims = json.createArrayNode();
        var proof = json.createObjectNode().put("sectionHash",
                "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        var ids = proof.putArray("evidenceIds");
        for (int i = 0; i < 8; i++) {
            claims.addObject().put("evidenceId", "e" + i);
            ids.add("e" + i);
        }
        var receipt = new BehavioralReceipt(UUID.randomUUID(), UUID.randomUUID(), "head", claims, "abc");
        assertTrue(DocumentPublishedReconcilerServiceImpl.matchesProof(receipt, proof));
        assertFalse(DocumentPublishedReconcilerServiceImpl.matchesProof(receipt, proof.deepCopy().put("sectionHash", "0".repeat(64))));
        ids.remove(7);
        assertFalse(DocumentPublishedReconcilerServiceImpl.matchesProof(receipt, proof));
        ids.add("e0");
        assertFalse(DocumentPublishedReconcilerServiceImpl.matchesProof(receipt, proof));
    }
}
