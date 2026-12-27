package com.livingdocs.document.service.impl;

import com.livingdocs.document.client.DocumentDraftSourceResolver.Scope;
import com.livingdocs.document.client.DocumentSourcePathInspector;
import com.livingdocs.document.dto.request.DocumentCandidateRequest;
import com.livingdocs.document.dto.request.DocumentCandidateRequest.*;
import com.livingdocs.document.exception.DocumentCandidateException;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.model.DraftSourceTargetKind;
import java.util.*;
import java.util.function.Function;
import java.util.regex.Pattern;

/** Only a mapped before/after trigger may authorize an edit. Other observations prove that same flow. */
final class BehavioralCandidateValidator {
    private BehavioralCandidateValidator() {}

    private static final List<String> VALUES = List.of("JSX_CALLBACK", "EFFECT_GET_DEFAULT_BASE",
            "CONDITIONAL_REUSE_OR_CREATE", "RESTORE_FIELDS_AND_KEYED_ITEMS", "FIRST_MISSING_KEY",
            "NO_GAP_LAST_ITEM", "PRINCIPAL_PARAMETER_NULL_FILTER_DESC_FIRST", "RETURN_RECORD_OR_NULL");
    private static final List<String> SUPPORT_TYPES = List.of("", "ssj", "ss", "j", "s", "s", "jjj", "j");
    private static final Pattern TEST = Pattern.compile("(?i)(^|/)(tests?|__tests__|specs?|__specs__)/"
            + "|(Tests?|Spec)\\.java$|\\.(test|spec)\\.jsx?$");
    private static final Pattern BOLD = Pattern.compile("\\*\\*[^*\\n]+\\*\\*");
    private static final Pattern UNSAFE = Pattern.compile("(?iU)[\\p{C}\\p{Zl}\\p{Zp}<>\\[\\]{}#_|~\u0060\\\\:;=\\d]"
            + "|www\\.|\\b(admin|password|token|permissions?|delete|scores?|grading|quyền|xóa|xoá|mật khẩu|"
            + "thanh toán|điểm|tự động nộp|bắt buộc|không thể|không tiếp tục|không khôi phục|never|cannot|does not)\\b");

    static Set<String> inspect(DocumentCandidateRequest request, DocumentSourcePathInspector inspector, String correlation) {
        Patch patch = request.patch();
        if (patch.behavioralEdits() == null) {
            for (var c : patch.claims()) {
                require(!c.evidenceId().startsWith("behavior:") && c.sourceSha() == null && c.symbol() == null
                        && c.startLine() == null && c.endLine() == null && c.supports() == null);
            }
            return Set.of();
        }
        var source = request.source();
        require(source.comparisonSha().equals(source.publishedSourceSha())
                && !source.headSha().equals(source.comparisonSha())
                && request.evidence().promptVersion().equals("s05-execution-chain-v2"));
        var paths = validateGraph(patch.claims(), source.headSha());
        var scope = new Scope(request.tenantId(), request.workspaceId(), request.repositoryConnectionId());
        return DocumentSourcePathInspector.verifyPaths(inspector, scope, DraftSourceTargetKind.TRACKED_BRANCH,
                source.targetRef(), source.headSha(), List.copyOf(paths), correlation).keySet();
    }

    static Set<String> validateGraph(List<Claim> facts, String head) {
        require(facts.size() == VALUES.size());
        Set<String> paths = new LinkedHashSet<>(), ids = new HashSet<>();
        for (int i = 0; i < facts.size(); i++) {
            var c = facts.get(i);
            require(c.evidenceId().matches("behavior:[0-9a-f]{64}") && ids.add(c.evidenceId())
                    && c.observedValue().equals(VALUES.get(i)) && head.equals(c.sourceSha())
                    && (i == 0 ? "REACT_EFFECT" : "NOT_ASSERTED").equals(c.oldValue())
                    && c.startLine() != null && c.endLine() != null && c.supports() != null
                    && c.supports().size() == SUPPORT_TYPES.get(i).length());
            checkLocator(c.sourcePath(), c.symbol(), c.startLine(), c.endLine(), i >= 6);
            paths.add(c.sourcePath());
            for (int j = 0; j < c.supports().size(); j++) {
                var loc = c.supports().get(j);
                require(head.equals(loc.sha()));
                checkLocator(loc.path(), loc.symbol(), loc.startLine(), loc.endLine(),
                        SUPPORT_TYPES.get(i).charAt(j) == 'j');
                paths.add(loc.path());
            }
        }
        var trigger = facts.getFirst();
        var lookup = facts.get(1);
        var creator = facts.get(2).supports().get(1);
        require(lookup.sourcePath().equals(trigger.sourcePath())
                && facts.get(3).sourcePath().equals(trigger.sourcePath())
                && facts.get(5).sourcePath().equals(trigger.sourcePath())
                && creator.path().equals(trigger.sourcePath()) && creator.startLine() <= trigger.startLine()
                && creator.endLine() >= trigger.endLine() && lookup.symbol().equals(lookup.supports().getFirst().symbol())
                && !trigger.symbol().equals(lookup.symbol())
                && lookup.supports().get(2).equals(facts.get(6).supports().getFirst())
                && facts.get(3).supports().equals(facts.get(7).supports()));
        connects(facts.get(4).supports().getFirst(), facts.get(3));
        connects(facts.get(5).supports().getFirst(), facts.get(4));
        connects(facts.get(6).supports().get(2), facts.get(7));
        return paths;
    }

    private static void checkLocator(String path, String symbol, int start, int end, boolean java) {
        require(path.matches("(?:[A-Za-z0-9_@-][A-Za-z0-9_@.-]*/)*[A-Za-z0-9_-][A-Za-z0-9_.-]*")
                && !TEST.matcher(path).find() && (java ? path.endsWith(".java") : path.matches(".*\\.jsx?"))
                && symbol != null && symbol.matches("[A-Za-z_$][A-Za-z0-9_$.]{0,255}") && start > 0 && end >= start);
    }

    private static void connects(Locator loc, Claim c) {
        require(loc.path().equals(c.sourcePath()) && loc.symbol().equals(c.symbol())
                && loc.startLine() == c.startLine() && loc.endLine() == c.endLine());
    }

    static void requireMappings(DocumentCandidateRequest request, Set<String> verified,
                                Function<String, List<UUID>> bindings) {
        var facts = request.patch().claims();
        require(verified.containsAll(validateGraph(facts, request.source().headSha())));
        String anchor = facts.getFirst().sourcePath();
        Map<String, List<UUID>> cache = new HashMap<>();
        for (var fact : facts) {
            var ids = cache.computeIfAbsent(fact.sourcePath(), bindings);
            require(ids.size() <= 1);
            if (anchor.equals(fact.sourcePath())) require(ids.equals(List.of(request.bindingId())));
            if (fact.sourceBindingId() != null) require(ids.equals(List.of(fact.sourceBindingId())));
        }
    }

    static String rebuild(String old, Patch patch) {
        var facts = patch.claims();
        require(facts.size() == VALUES.size() && !old.contains("~~~") && !old.contains("\u0060\u0060\u0060"));
        var edits = new TreeMap<Integer, BehavioralEdit>();
        var citations = new HashMap<String, String>();
        for (var edit : patch.behavioralEdits()) {
            String quote = edit.documentQuote(), replacement = edit.replacement();
            int at = old.indexOf(quote);
            require(at >= 0 && old.indexOf(quote, at + 1) < 0 && quote.endsWith(".")
                    && (at == 0 || old.charAt(at - 1) == '\n' || old.substring(0, at).matches("(?s).*[.!?] +"))
                    && (at + quote.length() == old.length() || Character.isWhitespace(old.charAt(at + quote.length())))
                    && !quote.contains("\n") && !quote.contains("\r") && edits.put(at, edit) == null);
            require(replacement.equals(replacement.strip()) && !replacement.contains(quote)
                    && !UNSAFE.matcher(replacement).find()
                    && BOLD.matcher(quote).results().map(m -> m.group()).toList()
                    .equals(BOLD.matcher(replacement).results().map(m -> m.group()).toList())
                    && !BOLD.matcher(replacement).replaceAll("").contains("*"));
            var refs = evidenceFor(quote, replacement);
            require(edit.evidenceIds().equals(refs.stream().map(i -> facts.get(i).evidenceId()).toList()));
        }
        StringBuilder result = new StringBuilder();
        int cursor = 0;
        for (var entry : edits.entrySet()) {
            int offset = entry.getKey();
            var edit = entry.getValue();
            require(offset >= cursor);
            result.append(old, cursor, offset).append(edit.replacement());
            cursor = offset + edit.documentQuote().length();
            edit.evidenceIds().forEach(id -> citations.put(id, edit.documentQuote()));
        }
        require(citations.size() == facts.size());
        for (var fact : facts) require(fact.documentQuote().equals(citations.get(fact.evidenceId())));
        return result.append(old.substring(cursor)).toString();
    }

    private static boolean has(String text, String words) {
        return Pattern.compile("(?iU)\\b(?:" + words + ")\\b").matcher(text).find();
    }

    private static List<Integer> evidenceFor(String old, String text) {
        require(!has(old, "nếu|trừ|không phải|có thể|đôi khi|unless|maybe|if|except"));
        if (has(old, "mở|tải lại|opens?|load|loads|mount") && has(old, "tạo|khởi tạo|creates?|starts?")
                && has(old, "mới|new") && !has(old, "chưa|không|never|not")) {
            require(has(text, "kiểm tra|tra cứu|tìm|checks?|looks? up|finds?|searches?")
                    && has(text, "đang dở|chưa hoàn thành|chưa kết thúc|đang diễn ra|unfinished|in progress|existing")
                    && has(text, "tiếp tục|resume|reuse") && has(text, "hoặc|hay|lựa chọn|or|choose")
                    && has(text, "tạo|create") && has(text, "mới|new")
                    && !has(text, "không tìm|chưa tìm|tự động tạo|automatically creates?"));
            return List.of(0, 1, 2, 6, 7);
        }
        if (has(old, "chưa|không|does not|cannot|never") && has(old, "tìm|tra cứu|phục hồi|khôi phục|restore|find|look up")) {
            require(has(text, "khôi phục|phục hồi|nạp lại|dùng lại|restores?|loads?|reuses?")
                    && has(text, "đã lưu|đã trả lời|đã nộp|saved|stored|previous")
                    && has(text, "đầu tiên|first") && has(text, "chưa trả lời|chưa được trả lời|chưa có|missing|unanswered")
                    && has(text, "cuối|last") && has(text, "nếu|khi|hoặc|else|otherwise|if|or"));
            return List.of(3, 4, 5);
        }
        require(has(old, "quay lại|trở lại|on return|returning") && has(old, "mã|identifier|id")
                && has(old, "mới|new") && !has(old, "không|chưa|not|never")
                && has(text, "mã|id|identifier") && has(text, "tiếp tục|resume|resuming|reuse|resumed")
                && has(text, "cũ|đã chọn|hiện có|đang dở|dùng lại|giữ nguyên|hiện tại|trước đó|existing|same|original")
                && !has(text, "mới|new"));
        return List.of(2, 3);
    }

    private static void require(boolean valid) {
        if (!valid) throw new DocumentCandidateException(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT,
                "Behavioral evidence does not match the pinned flow and Published section.");
    }
}
