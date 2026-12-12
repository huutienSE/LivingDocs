package com.livingdocs.analysis.ast;

import com.livingdocs.analysis.ast.JavaParseResult.Kind;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.diff.StructuralDiffInput.SnapshotRef;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotPair;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class SpringRouteFactsTest {
    private static final String PATH = "backend/src/main/java/com/englishapp/LivingDocsRouteProbeController.java";
    private static final String BASE = "a".repeat(40);
    private static final String HEAD = "b".repeat(40);
    private static final String ORIGINAL = """
            package com.englishapp;
            import org.springframework.web.bind.annotation.GetMapping;
            import org.springframework.web.bind.annotation.RestController;

            @RestController
            final class LivingDocsRouteProbeController {
                @GetMapping(path = "/livingdocs/probe-v1")
                String probe() { return "ok"; }
                @GetMapping("/livingdocs/unchanged")
                String control() { return "ok"; }
            }
            """;

    @Test void bindsOnlyTheChangedRouteToItsActualJavaParserRangeAndSha() {
        var before = new SourceInput(PATH, ORIGINAL);
        var after = new SourceInput(PATH, ORIGINAL.replace("probe-v1", "probe-v2"));
        var symbols = new JavaSourceParser().parse(before).parsedSource().orElseThrow().entities().stream()
                .filter(entity -> entity.key().kind() == Kind.METHOD).toList();
        var pair = new SnapshotPair(Optional.of(new Present(new SnapshotRef("repo", BASE), before)),
                new Present(new SnapshotRef("repo", HEAD), after), Optional.empty());
        var probe = symbols.stream().filter(entity -> entity.key().name().equals("probe")).findFirst().orElseThrow();
        var control = symbols.stream().filter(entity -> entity.key().name().equals("control")).findFirst().orElseThrow();
        var change = SpringRouteFacts.changedRoute(pair, PATH, probe.key()).orElseThrow();
        assertThat(change.method()).isEqualTo("GET");
        assertThat(change.before().sha()).isEqualTo(BASE);
        assertThat(change.after().sha()).isEqualTo(HEAD);
        assertThat(change.before().value()).isEqualTo("/livingdocs/probe-v1");
        assertThat(change.after().value()).isEqualTo("/livingdocs/probe-v2");
        assertThat(change.after().startLine()).isEqualTo(7);
        assertThat(SpringRouteFacts.changedRoute(pair, PATH, control.key())).isEmpty();
    }

    @Test void ignoresClassPrefixAndNonSpringAnnotation() {
        var before = new SourceInput(PATH, ORIGINAL);
        var key = new JavaSourceParser().parse(before).parsedSource().orElseThrow().entities().stream()
                .filter(entity -> entity.key().name().equals("probe")).findFirst().orElseThrow().key();
        for (String changed : new String[] {
                ORIGINAL.replace("@RestController", "@org.springframework.web.bind.annotation.RequestMapping(\"/prefix\")\n@RestController"),
                ORIGINAL.replace("import org.springframework.web.bind.annotation.GetMapping;", "import example.GetMapping;") }) {
            var after = new SourceInput(PATH, changed.replace("probe-v1", "probe-v2"));
            var pair = new SnapshotPair(Optional.of(new Present(new SnapshotRef("repo", BASE), before)),
                    new Present(new SnapshotRef("repo", HEAD), after), Optional.empty());
            assertThat(SpringRouteFacts.changedRoute(pair, PATH, key)).isEmpty();
        }
    }
}
