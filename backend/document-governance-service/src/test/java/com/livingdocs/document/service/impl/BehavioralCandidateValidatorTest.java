package com.livingdocs.document.service.impl;

import static org.junit.jupiter.api.Assertions.*;
import com.livingdocs.document.dto.request.DocumentCandidateRequest.*;
import com.livingdocs.document.exception.DocumentCandidateException;
import java.util.*;
import org.junit.jupiter.api.Test;

class BehavioralCandidateValidatorTest {
    private static final String HEAD = "b".repeat(40);
    private static final String OPEN = "On page load the app creates a new basket.";
    private static final String RESTORE = "It does not restore saved items.";
    private static final String ID = "On return the app uses a new ID.";
    private static final String OLD = "# Baskets\n\n" + OPEN + " Keep this. " + RESTORE + " " + ID + "\n";
    private static final List<String> TYPES = List.of("JSX_CALLBACK", "EFFECT_GET_DEFAULT_BASE",
            "CONDITIONAL_REUSE_OR_CREATE", "RESTORE_FIELDS_AND_KEYED_ITEMS", "FIRST_MISSING_KEY",
            "NO_GAP_LAST_ITEM", "PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", "RETURN_RECORD_OR_NULL");
    private static String id(int n) { return "behavior:" + Integer.toString(n).repeat(64); }
    private static Locator loc(String path, String name) { return new Locator(path, name, HEAD, 1, 2); }

    private static List<Claim> facts(String newPath) {
        var control = loc("Button.jsx", "Button");
        var endpoint = loc("Cart.java", "get");
        var response = loc("Basket.java", "Basket");
        var service = loc("Service.java", "load");
        var sites = List.of(loc("App.jsx", "create"), loc("App.jsx", "get"), loc(newPath, "Chooser"),
                loc("App.jsx", "restore"), loc("select.js", "missing"), loc("App.jsx", "last"),
                loc("Store.java", "lookup"), service);
        List<List<Locator>> links = List.of(List.of(), List.of(loc("client.js", "get"), loc("api.js", "http"), endpoint),
                List.of(control, sites.get(0)), List.of(response), List.of(sites.get(3)), List.of(sites.get(4)),
                List.of(endpoint, loc("Contract.java", "load"), service), List.of(response));
        List<String> quotes = List.of(OPEN, OPEN, ID, ID, RESTORE, RESTORE, OPEN, OPEN);
        var claims = new ArrayList<Claim>();
        for (int i = 0; i < sites.size(); i++) {
            var site = sites.get(i);
            claims.add(new Claim(id(i), site.path(), quotes.get(i), i == 0 ? "REACT_EFFECT" : "NOT_ASSERTED",
                    TYPES.get(i), null, HEAD, site.symbol(), 1, 2, links.get(i)));
        }
        return claims;
    }

    @Test void onlyVerifiedPathsWithUniquePublishedAnchorMayParticipate() {
        var request = org.mockito.Mockito.mock(com.livingdocs.document.dto.request.DocumentCandidateRequest.class);
        var binding = UUID.randomUUID();
        var source = new Source("OFFICIAL_PROCESSING", "TRACKED_BRANCH", "refs/heads/main", HEAD,
                "a".repeat(40), "a".repeat(40), "v1:1:1", 1, 1, 1, "1", "1");
        var patch = new Patch(List.of("Baskets"), UUID.randomUUID(), 0, "a".repeat(64), "text",
                facts("Chooser.jsx"), List.of(new BehavioralEdit(OPEN, "replacement", List.of(id(0)))));
        org.mockito.Mockito.when(request.source()).thenReturn(source);
        org.mockito.Mockito.when(request.patch()).thenReturn(patch);
        org.mockito.Mockito.when(request.bindingId()).thenReturn(binding);
        var paths = BehavioralCandidateValidator.validateGraph(patch.claims(), HEAD);
        java.util.function.Function<String,List<UUID>> bindings =
                path -> path.equals("App.jsx") ? List.of(binding) : List.of();
        assertDoesNotThrow(() -> BehavioralCandidateValidator.requireMappings(request, paths, bindings));
        assertThrows(DocumentCandidateException.class,
                () -> BehavioralCandidateValidator.requireMappings(request, paths, path -> List.of()));
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.requireMappings(
                request, paths, path -> List.of(binding, UUID.randomUUID())));
        paths.remove("Chooser.jsx");
        assertThrows(DocumentCandidateException.class,
                () -> BehavioralCandidateValidator.requireMappings(request, paths, bindings));
    }

    @Test void requiresPinnedProductionGraph() {
        var claims = facts("Chooser.jsx");
        assertTrue(BehavioralCandidateValidator.validateGraph(claims, HEAD).contains("Chooser.jsx"));
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.validateGraph(claims, "a".repeat(40)));
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.validateGraph(facts("test/UI.jsx"), HEAD));
        Collections.swap(claims, 2, 4);
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.validateGraph(claims, HEAD));
    }

    @Test void verifiesVietnameseWordBoundariesAndSavedSelection() {
        String restore = "Ứng dụng chưa khôi phục danh sách.";
        var claims = facts("Chooser.jsx");
        for (int i : List.of(4, 5)) {
            var c = claims.get(i);
            claims.set(i, new Claim(c.evidenceId(), c.sourcePath(), restore, c.oldValue(), c.observedValue(),
                    null, HEAD, c.symbol(), 1, 2, c.supports()));
        }
        String change = "Khôi phục các mục đã lưu rồi chọn mục đầu tiên chưa có dữ liệu. Nếu đã đủ, hiển thị mục cuối.";
        var edits = List.of(new BehavioralEdit(OPEN, "Finds an unfinished basket to resume or create a new one.",
                        List.of(id(0), id(1), id(2), id(6), id(7))),
                new BehavioralEdit(restore, change, List.of(id(3), id(4), id(5))),
                new BehavioralEdit(ID, "Resuming uses the existing ID.", List.of(id(2), id(3))));
        var patch = new Patch(List.of("Baskets"), UUID.randomUUID(), 0, "a".repeat(64), "unused", claims, edits);
        assertTrue(BehavioralCandidateValidator.rebuild(OLD.replace(RESTORE, restore), patch).contains(change));
    }

    @Test void replaysOnlyCitedProseInPinnedSection() {
        var edits = new ArrayList<>(List.of(
                new BehavioralEdit(OPEN, "On load, the app checks for an unfinished basket to resume or create a new one.",
                        List.of(id(0), id(1), id(2), id(6), id(7))),
                new BehavioralEdit(RESTORE, "It restores stored items and selects the first missing item or the last if complete.",
                        List.of(id(3), id(4), id(5))),
                new BehavioralEdit(ID, "On return, resuming uses the existing ID.", List.of(id(2), id(3)))));
        String updated = OLD;
        for (var edit : edits) updated = updated.replace(edit.documentQuote(), edit.replacement());
        var path = List.of("Baskets");
        String hash = MarkdownCandidatePatch.uniqueSectionHash(OLD, path);
        var patch = new Patch(path, UUID.randomUUID(), 0, hash, updated, facts("Chooser.jsx"), edits);
        assertEquals(updated, MarkdownCandidatePatch.apply(OLD, patch));
        var altered = new Patch(path, patch.chunkId(), 0, hash, updated.replace("Keep this.", "Removed."), patch.claims(), edits);
        assertThrows(DocumentCandidateException.class, () -> MarkdownCandidatePatch.apply(OLD, altered));
        assertThrows(DocumentCandidateException.class, () -> MarkdownCandidatePatch.apply(OLD + "changed", patch));
        edits.removeLast();
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.rebuild(OLD, patch));
        edits.add(new BehavioralEdit(ID, "Resuming uses the existing ID. Admin access.", List.of(id(2), id(3))));
        assertThrows(DocumentCandidateException.class, () -> BehavioralCandidateValidator.rebuild(OLD, patch));
    }
}
