package com.livingdocs.analysis.ast;

import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.*;
import com.github.javaparser.ast.expr.*;
import com.github.javaparser.ast.stmt.ReturnStmt;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.Locator;
import java.util.*;

/** Positive Spring conventions only. No reflective loading or method execution. */
public final class JavaBehavioralFacts {
    private JavaBehavioralFacts() {}
    public record Lookup(Locator endpoint, Locator contract, Locator implementation, Locator query, Locator response) {}
    private record Unit(String path, String sha, TypeDeclaration<?> type) {
        Locator at(Node node, String symbol) {
            var range = node.getRange().orElseThrow();
            return new Locator(path, symbol, sha, range.begin.line, range.end.line);
        }
        String fieldType(MethodCallExpr call) {
            var receiver = call.getScope().filter(Expression::isNameExpr).map(e -> e.asNameExpr().getNameAsString());
            return receiver.flatMap(type::getFieldByName).filter(f -> f.getVariables().size() == 1)
                    .map(f -> f.getVariable(0).getTypeAsString()).orElse("");
        }
    }

    public static Optional<Lookup> verify(List<Present> sources, String route, Set<String> fields) {
        Map<String, Unit> types = new HashMap<>();
        for (var side : sources) {
            var result = new JavaSourceParser().parseAndProject(side.source(), (input, unit, parsed, lines) ->
                    unit.getTypes().stream().map(t -> new Unit(side.path(), side.snapshot().sha(), t)).toList());
            if (result.projection().isEmpty()) return Optional.empty();
            for (var u : result.projection().get()) {
                if (types.putIfAbsent(u.type.getNameAsString(), u) != null) return Optional.empty();
            }
        }
        List<Lookup> matches = new ArrayList<>();
        for (var controller : types.values()) {
            if (!controller.type.isAnnotationPresent("RestController") || controller.type.isAnnotationPresent("RequestMapping")) continue;
            for (var method : controller.type.getMethods()) {
                var mapping = method.getAnnotationByName("GetMapping").filter(AnnotationExpr::isSingleMemberAnnotationExpr)
                        .map(a -> a.asSingleMemberAnnotationExpr().getMemberValue());
                if (mapping.isEmpty() || !mapping.get().isStringLiteralExpr()
                        || !route.equals(mapping.get().asStringLiteralExpr().asString())) continue;
                var principal = method.getParameters().stream().filter(p -> p.isAnnotationPresent("AuthenticationPrincipal")).toList();
                var parameter = method.getParameters().stream().filter(p -> p.isAnnotationPresent("RequestParam")).toList();
                if (principal.size() != 1 || parameter.size() != 1) continue;
                for (var call : method.findAll(MethodCallExpr.class)) {
                    if (call.getArguments().size() != 2 || !call.getArgument(0).equals(new NameExpr(parameter.getFirst().getNameAsString()))
                            || !call.getArgument(1).isMethodCallExpr()
                            || !call.getArgument(1).asMethodCallExpr().getScope().filter(e ->
                            e.equals(new NameExpr(principal.getFirst().getNameAsString()))).isPresent()) continue;
                    var contract = types.get(controller.fieldType(call));
                    if (contract == null || !(contract.type instanceof ClassOrInterfaceDeclaration iface) || !iface.isInterface()) continue;
                    String name = call.getNameAsString();
                    var declarations = iface.getMethodsByName(name);
                    if (declarations.size() != 1) continue;
                    var declaration = declarations.getFirst();
                    var dto = types.get(declaration.getTypeAsString());
                    if (dto == null || !(dto.type instanceof RecordDeclaration record)
                            || !record.getParameters().stream().map(Parameter::getNameAsString).toList().containsAll(fields)) continue;
                    for (var impl : types.values()) {
                        if (!(impl.type instanceof ClassOrInterfaceDeclaration cls)
                                || cls.getImplementedTypes().stream().noneMatch(t -> t.getNameAsString().equals(iface.getNameAsString()))
                                || cls.getMethodsByName(name).size() != 1) continue;
                        var body = cls.getMethodsByName(name).getFirst();
                        if (!body.getSignature().equals(declaration.getSignature()) || !body.getType().equals(declaration.getType())
                                || body.getParameters().size() != 2 || body.getBody().isEmpty()
                                || body.getBody().get().getStatements().size() != 1
                                || !(body.getBody().get().getStatement(0) instanceof ReturnStmt ret)
                                || !(ret.getExpression().orElse(null) instanceof MethodCallExpr end)
                                || !"orElse".equals(end.getNameAsString()) || end.getArguments().size() != 1
                                || !end.getArgument(0).isNullLiteralExpr()
                                || !(end.getScope().orElse(null) instanceof MethodCallExpr map)
                                || !"map".equals(map.getNameAsString()) || map.getArguments().size() != 1
                                || !map.getArgument(0).isLambdaExpr()
                                || !(map.getScope().orElse(null) instanceof MethodCallExpr find)) continue;
                        var repo = types.get(impl.fieldType(find));
                        String query = find.getNameAsString();
                        if (repo == null || !(repo.type instanceof ClassOrInterfaceDeclaration repoType)
                                || !repoType.isInterface() || repoType.getExtendedTypes().stream().noneMatch(t ->
                                Set.of("JpaRepository", "CrudRepository").contains(t.getNameAsString()))
                                || !query.matches("find(First|Top)By[A-Za-z0-9_]+And[A-Za-z0-9_]+And[A-Za-z0-9_]+And[A-Za-z0-9_]+IsNullOrderBy[A-Za-z0-9_]+Desc")
                                || repoType.getMethodsByName(query).size() != 1 || find.getArguments().size() != 3
                                || !find.getArgument(0).equals(new NameExpr(body.getParameter(1).getNameAsString()))
                                || !find.getArgument(1).equals(new NameExpr(body.getParameter(0).getNameAsString()))
                                || !find.getArgument(2).isFieldAccessExpr()) continue;
                        var queryMethod = repoType.getMethodsByName(query).getFirst();
                        if (!queryMethod.getAnnotations().isEmpty() || queryMethod.getBody().isPresent()
                                || queryMethod.getParameters().size() != 3) continue;
                        var creations = map.findAll(ObjectCreationExpr.class).stream()
                                .filter(e -> e.getTypeAsString().equals(record.getNameAsString())
                                        && e.getArguments().size() == record.getParameters().size()).toList();
                        if (creations.size() != 1) continue;
                        matches.add(new Lookup(controller.at(method, method.getNameAsString()), contract.at(declaration, name),
                                impl.at(body, name), repo.at(queryMethod, query), dto.at(record, record.getNameAsString())));
                    }
                }
            }
        }
        return matches.size() == 1 ? Optional.of(matches.getFirst()) : Optional.empty();
    }
}
