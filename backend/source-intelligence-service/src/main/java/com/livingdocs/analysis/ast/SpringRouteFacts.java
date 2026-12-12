package com.livingdocs.analysis.ast;

import com.livingdocs.analysis.ast.JavaParseResult.SymbolKey;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.SourceSide;
import com.livingdocs.analysis.port.SourceAuthorityPort.SnapshotPair;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.MethodDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import com.github.javaparser.ast.expr.Expression;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/** Projects only unambiguous, literal Spring routes from the verified before/after JavaParser inputs. */
public final class SpringRouteFacts {
    private static final Pattern JAVA_PATH = Pattern.compile("[A-Za-z0-9_/-]+(?:\\.[A-Za-z0-9_/-]+)*\\.java");
    private static final Pattern ROUTE = Pattern.compile("/[a-z][a-z0-9/-]{0,119}");
    private static final Pattern FORBIDDEN = Pattern.compile(
            "(?i)(^|[/_.-])(secret|secrets|password|credential|credentials|token|tokens|private|config|configuration|security|auth|test)([/_.-]|$)");
    private static final String SPRING = "org.springframework.web.bind.annotation.";
    private static final Map<String, String> METHODS = Map.of(
            "GetMapping", "GET", "PostMapping", "POST", "PutMapping", "PUT",
            "PatchMapping", "PATCH", "DeleteMapping", "DELETE");

    private SpringRouteFacts() {}

    public record Change(String method, SourceSide before, SourceSide after) {}

    public static Optional<Change> changedRoute(SnapshotPair pair, String path, SymbolKey symbol) {
        if (!(pair.beforeSide().orElse(null) instanceof Present before)
                || !(pair.afterOrTargetSide() instanceof Present after)
                || !path.equals(before.path()) || !path.equals(after.path())
                || path.length() > 256 || !JAVA_PATH.matcher(path).matches() || FORBIDDEN.matcher(path).find()) {
            return Optional.empty();
        }
        var oldRoute = project(before, symbol);
        var newRoute = project(after, symbol);
        if (oldRoute.isEmpty() || newRoute.isEmpty()
                || !oldRoute.get().method().equals(newRoute.get().method())
                || oldRoute.get().side().value().equals(newRoute.get().side().value())) return Optional.empty();
        return Optional.of(new Change(oldRoute.get().method(), oldRoute.get().side(), newRoute.get().side()));
    }

    private record Route(String method, SourceSide side) {}

    private static Optional<Route> project(Present side, SymbolKey key) {
        var result = new JavaSourceParser().parseAndProject(side.source(), (input, unit, parsed, lines) -> {
            var matching = parsed.entities().stream().filter(entity -> entity.key().equals(key)).toList();
            if (matching.size() != 1) return Optional.<Route>empty();
            var sourceRange = matching.getFirst().declarationRange();
            var methods = unit.findAll(MethodDeclaration.class).stream()
                    .filter(method -> method.getNameAsString().equals(key.name()))
                    .filter(method -> method.getRange().filter(r -> r.begin.line == sourceRange.startLine()
                            && r.begin.column == sourceRange.startColumn()).isPresent()).toList();
            if (methods.size() != 1) return Optional.<Route>empty();
            return route(unit, methods.getFirst(), side.snapshot().sha());
        });
        return result.projection().flatMap(value -> value);
    }

    private static Optional<Route> route(CompilationUnit unit, MethodDeclaration method, String sha) {
        // A class-prefix, composed or ambiguous route needs a separate deterministic projection.
        if (!(method.getParentNode().orElse(null) instanceof TypeDeclaration<?> owner)
                || !(owner.getParentNode().orElse(null) instanceof CompilationUnit)
                || owner.getAnnotations().stream().anyMatch(annotation ->
                        annotation.getName().getIdentifier().endsWith("Mapping"))
                || !owner.getAnnotations().stream().anyMatch(annotation ->
                        exactSpringAnnotation(unit, annotation, "RestController"))) return Optional.empty();
        var mappings = method.getAnnotations().stream()
                .filter(annotation -> annotation.getName().getIdentifier().endsWith("Mapping")).toList();
        if (mappings.size() != 1) return Optional.empty();
        var annotation = mappings.getFirst();
        String name = annotation.getName().getIdentifier();
        if (!METHODS.containsKey(name) || !exactSpringAnnotation(unit, annotation, name)) return Optional.empty();

        Expression value;
        if (annotation.isSingleMemberAnnotationExpr()) {
            value = annotation.asSingleMemberAnnotationExpr().getMemberValue();
        } else if (annotation.isNormalAnnotationExpr() && annotation.asNormalAnnotationExpr().getPairs().size() == 1) {
            var field = annotation.asNormalAnnotationExpr().getPairs().get(0);
            if (!field.getNameAsString().matches("value|path")) return Optional.empty();
            value = field.getValue();
        } else return Optional.empty();
        if (!value.isStringLiteralExpr()) return Optional.empty();
        String path = value.asStringLiteralExpr().asString();
        if (!ROUTE.matcher(path).matches() || FORBIDDEN.matcher(path).find()) return Optional.empty();
        return annotation.getRange().map(r -> new Route(METHODS.get(name),
                new SourceSide(sha, path, r.begin.line, r.end.line)));
    }

    private static boolean exactSpringAnnotation(CompilationUnit unit, AnnotationExpr annotation, String name) {
        String actual = annotation.getNameAsString();
        return actual.equals(SPRING + name) || (actual.equals(name) && unit.getImports().stream()
                .anyMatch(i -> !i.isStatic() && !i.isAsterisk() && i.getNameAsString().equals(SPRING + name)));
    }
}
