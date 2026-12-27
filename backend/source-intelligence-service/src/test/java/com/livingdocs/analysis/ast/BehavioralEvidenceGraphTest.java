package com.livingdocs.analysis.ast;

import static org.junit.jupiter.api.Assertions.*;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.SnapshotRef;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class BehavioralEvidenceGraphTest {
    private Present source(String name, String text) {
        return new Present(new SnapshotRef("repo", "a".repeat(40)), new SourceInput("src/" + name + ".java", text));
    }

    @Test void verifiesUniqueControllerContractQueryAndRecord() {
        var sources = List.of(
            source("CartApi", """
                @RestController class CartApi {
                    private CartService service;
                    @GetMapping("/items") Envelope<Cart> load(@RequestParam int store, @AuthenticationPrincipal User user) {
                        var cart = service.read(store, user.id());
                        return new Envelope<>(cart);
                    }
                }
                """),
            source("CartService", "interface CartService { Cart read(int store, int owner); }"),
            source("Cart", "record Cart(int id, String title, List<Item> lines) {}"),
            source("CartRepo", """
                interface CartRepo extends JpaRepository<Entry, Integer> {
                    Optional<Entry> findFirstByOwnerAndStoreAndKindAndClosedIsNullOrderByCreatedDesc(int owner, int store, Kind kind);
                }
                """),
            source("CartImpl", """
                class CartImpl implements CartService {
                    private CartRepo repo;
                    public Cart read(int store, int owner) {
                        return repo.findFirstByOwnerAndStoreAndKindAndClosedIsNullOrderByCreatedDesc(owner, store, Kind.ORDER)
                            .map(item -> new Cart(item.id(), item.title(), item.lines())).orElse(null);
                    }
                }
                """));
        var fields = Set.of("id", "title", "lines");
        var proof = JavaBehavioralFacts.verify(sources, "/items", fields).orElseThrow();
        assertEquals("src/CartRepo.java", proof.query().path());
        assertTrue(JavaBehavioralFacts.verify(sources, "/other", fields).isEmpty());
        assertTrue(JavaBehavioralFacts.verify(sources, "/items", Set.of("absent")).isEmpty());
        assertTrue(JavaBehavioralFacts.verify(sources.subList(0, 4), "/items", fields).isEmpty());
        var duplicate = new java.util.ArrayList<>(sources);
        duplicate.add(sources.getFirst());
        assertTrue(JavaBehavioralFacts.verify(duplicate, "/items", fields).isEmpty());
    }
}
