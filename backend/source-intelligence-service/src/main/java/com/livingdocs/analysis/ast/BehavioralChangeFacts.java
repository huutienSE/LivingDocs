package com.livingdocs.analysis.ast;

import com.livingdocs.analysis.model.AnalysisPersistenceModels.JavaScriptFactLocator;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.SourceSide;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Identifies a bounded change in how a proven repository call is reached from React. */
public final class BehavioralChangeFacts {

    private BehavioralChangeFacts() {}

    public record Invocation(JavaScriptFactLocator location, String owner, JavaScriptFactLocator declaration) {}
    public record Entry(JavaScriptFactLocator location, String callable, boolean effect) {}
    public record Snapshot(List<Entry> entries, List<Invocation> calls) {}
    public record Change(String path, String symbol, SourceSide before, SourceSide after,
                         List<BehavioralEvidenceGraph.Observation> observations) {
        public Change(String path, String symbol, SourceSide before, SourceSide after) {
            this(path, symbol, before, after, List.of());
        }
    }

    public static List<Change> compare(Snapshot before, Snapshot after) {
        Map<String, Invocation> oldEffects = reached(before, true);
        Map<String, Invocation> newEffects = reached(after, true);
        Map<String, Invocation> newHandlers = reached(after, false);
        var changes = new ArrayList<Change>();
        for (var old : oldEffects.entrySet()) {
            var next = newHandlers.get(old.getKey());
            if (next == null || newEffects.containsKey(old.getKey())
                    || before.calls().stream().filter(c -> c.declaration().equals(old.getValue().declaration())).count() != 1
                    || after.calls().stream().filter(c -> c.declaration().equals(next.declaration())).count() != 1) continue;
            var left = old.getValue();
            if (!left.location().path().equals(next.location().path())) continue;
            changes.add(new Change(left.location().path(), left.declaration().symbol(),
                    source(left.location(), "REACT_EFFECT"), source(next.location(), "JSX_CALLBACK")));
        }
        return List.copyOf(changes);
    }

    private static SourceSide source(JavaScriptFactLocator location, String value) {
        return new SourceSide(location.sha(), value, location.startLine(), location.endLine());
    }

    private static Map<String, Invocation> reached(Snapshot snapshot, boolean effect) {
        var result = new LinkedHashMap<String, Invocation>();
        for (Entry entry : snapshot.entries()) {
            if (entry.effect() == effect) {
                visit(snapshot.calls(), entry.location().path(), entry.callable(), 0, new HashSet<>(), result);
            }
        }
        return result;
    }

    private static void visit(List<Invocation> calls, String path, String owner, int depth,
                              Set<String> visited, Map<String, Invocation> result) {
        if (depth >= 8 || !visited.add(owner)) return;
        for (Invocation call : calls) {
            if (!owner.equals(call.owner()) || !path.equals(call.location().path())) continue;
            var declaration = call.declaration();
            if (path.equals(declaration.path())) {
                visit(calls, path, declaration.symbol(), depth + 1, visited, result);
            } else {
                result.putIfAbsent(declaration.path() + "#" + declaration.symbol(), call);
            }
        }
    }
}
