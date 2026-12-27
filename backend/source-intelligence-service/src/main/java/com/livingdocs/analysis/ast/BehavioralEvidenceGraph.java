package com.livingdocs.analysis.ast;

import com.livingdocs.analysis.ast.BehavioralChangeFacts.Change;
import com.livingdocs.analysis.diff.StructuralDiffInput.Present;
import com.livingdocs.analysis.model.ControlledDraftWorkflow.*;
import com.livingdocs.analysis.util.AnalysisHashing;
import java.util.*;
import tools.jackson.databind.JsonNode;

/** A typed and ordered proof for one entry point, never a union of unrelated changed files. */
public final class BehavioralEvidenceGraph {
    private BehavioralEvidenceGraph() {}
    public record Observation(String value, Locator at, List<Locator> supports) {
        public Fact fact(String identity) {
            String id = AnalysisHashing.sha256LengthPrefixed(List.of(identity, value, at.toString(), supports.toString()));
            return new Fact("behavior:" + id, at.path(), at.symbol(), "BEHAVIOR", null,
                    new SourceSide(at.sha(), value, at.startLine(), at.endLine()), supports);
        }
    }

    public static Optional<Change> link(Change trigger, JsonNode flow, Map<String, String> files,
                                       List<Present> javaSources, Set<String> verified) {
        if (!flow.isObject() || !flow.path("route").asString("").matches("/[a-zA-Z0-9/-]{1,150}")) return Optional.empty();
        Map<String, Locator> refs = new HashMap<>();
        for (String key : List.of("lookup", "endpoint", "action", "control", "client", "hydration", "selection", "fallback", "creator")) {
            JsonNode n = flow.path(key);
            String path = n.path("path").asString("");
            String symbol = n.path("symbol").asString("");
            String sha = n.path("sha").asString("");
            String source = files.get(path);
            int first = n.path("startLine").asInt(0), last = n.path("endLine").asInt(0);
            if (source == null || !sha.equals(trigger.after().sha()) || !verified.contains(path)
                    || !symbol.matches("[a-zA-Z_$][a-zA-Z0-9_$.]{0,127}") || first < 1 || last < first
                    || last > source.lines().count()) return Optional.empty();
            refs.put(key, new Locator(path, symbol, sha, first, last));
        }
        Locator creator = refs.get("creator"), lookup = refs.get("lookup");
        if (!creator.path().equals(trigger.path()) || !lookup.path().equals(trigger.path())
                || trigger.after().startLine() < creator.startLine() || trigger.after().endLine() > creator.endLine()
                || !lookup.symbol().equals(refs.get("endpoint").symbol()) || lookup.symbol().equals(trigger.symbol())
                || !flow.path("fields").isArray() || flow.path("fields").size() > 12) return Optional.empty();
        Set<String> fields = new HashSet<>();
        flow.path("fields").forEach(field -> fields.add(field.asString("")));
        fields.add(flow.path("collection").asString(""));
        if (fields.size() < 3 || fields.contains("")) return Optional.empty();
        return JavaBehavioralFacts.verify(javaSources, flow.path("route").asString(), fields).map(server ->
                new Change(trigger.path(), trigger.symbol(), trigger.before(), trigger.after(), List.of(
                        new Observation("EFFECT_GET_DEFAULT_BASE", lookup, List.of(refs.get("endpoint"), refs.get("client"), server.endpoint())),
                        new Observation("CONDITIONAL_REUSE_OR_CREATE", refs.get("action"), List.of(refs.get("control"), creator)),
                        new Observation("RESTORE_FIELDS_AND_KEYED_ITEMS", refs.get("hydration"), List.of(server.response())),
                        new Observation("FIRST_MISSING_KEY", refs.get("selection"), List.of(refs.get("hydration"))),
                        new Observation("NO_GAP_LAST_ITEM", refs.get("fallback"), List.of(refs.get("selection"))),
                        new Observation("PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", server.query(), List.of(server.endpoint(), server.contract(), server.implementation())),
                        new Observation("RETURN_RECORD_OR_NULL", server.implementation(), List.of(server.response())))));
    }
}
