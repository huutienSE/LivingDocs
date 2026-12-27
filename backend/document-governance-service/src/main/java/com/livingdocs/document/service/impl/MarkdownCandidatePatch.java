package com.livingdocs.document.service.impl;

import com.livingdocs.document.dto.request.DocumentCandidateRequest.Patch;
import com.livingdocs.document.exception.ReviewErrorCode;
import com.livingdocs.document.exception.DocumentCandidateException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/** Matches the S05 section/chunk boundary and replaces only a verified whole section. */
final class MarkdownCandidatePatch {
    private static final Pattern HEADING = Pattern.compile("(#{1,6})[ \\t]+([^\\r\\n]+)");
    private static final Pattern LINE = Pattern.compile("[^\\r\\n]*(?:\\r\\n|\\r|\\n|$)");
    private static final int MAX_CHUNK = 2048;

    private MarkdownCandidatePatch() {}

    static String apply(String document, Patch patch) {
        List<Section> sections = sections(document);
        int ordinal = 0;
        Section selected = null;
        for (Section section : sections) {
            String body = document.substring(section.start(), section.end());
            if (section.path().equals(patch.sectionPath())) {
                if (selected != null || ordinal != patch.chunkOrdinal() || bytes(body) > MAX_CHUNK
                        || !sha256(body).equals(patch.baseSectionSha256())) throw invalid();
                selected = section;
            }
            ordinal += chunks(body);
        }
        if (selected == null) throw invalid();
        String old = document.substring(selected.start(), selected.end());
        if (patch.behavioralEdits() != null) {
            String verified = BehavioralCandidateValidator.rebuild(old, patch);
            if (bytes(verified) > MAX_CHUNK || !firstLine(verified).equals(firstLine(old))
                    || !verified.equals(patch.replacementMarkdown())) throw invalid();
            return document.substring(0, selected.start()) + verified + document.substring(selected.end());
        }
        var edits = new ArrayList<Edit>();
        for (var claim : patch.claims()) {
            String quote = claim.documentQuote();
            int at = old.indexOf(quote);
            int value = quote.indexOf(claim.oldValue());
            if (at < 0 || old.indexOf(quote, at + 1) >= 0 || value < 0
                    || quote.indexOf(claim.oldValue(), value + 1) >= 0
                    || quote.contains(claim.observedValue()) || claim.oldValue().equals(claim.observedValue())) throw invalid();
            int from = at + value;
            edits.add(new Edit(from, from + claim.oldValue().length(), claim.observedValue()));
        }
        edits.sort(java.util.Comparator.comparingInt(Edit::from));
        var rebuilt = new StringBuilder();
        int cursor = 0;
        for (var edit : edits) {
            if (edit.from() < cursor) throw invalid();
            rebuilt.append(old, cursor, edit.from()).append(edit.value());
            cursor = edit.to();
        }
        String expected = rebuilt.append(old.substring(cursor)).toString();
        String replacement = patch.replacementMarkdown();
        if (bytes(expected) > MAX_CHUNK || !stripLf(expected).equals(stripLf(replacement))
                || !firstLine(expected).equals(firstLine(old))) throw invalid();
        return document.substring(0, selected.start()) + expected + document.substring(selected.end());
    }

    private record Edit(int from, int to, String value) {}

    static String uniqueSectionHash(String document, List<String> sectionPath) {
        var matches = sections(document).stream().filter(section -> section.path().equals(sectionPath)).toList();
        if (matches.size() != 1) throw invalid();
        var section = matches.getFirst();
        String content = document.substring(section.start(), section.end());
        if (bytes(content) > MAX_CHUNK) throw invalid();
        return sha256(content);
    }

    private static List<Section> sections(String document) {
        List<Section> sections = new ArrayList<>();
        List<Heading> path = new ArrayList<>();
        int start = 0;
        boolean fenced = false;
        var lines = LINE.matcher(document);
        while (lines.find() && lines.end() > lines.start()) {
            String line = lines.group().replaceFirst("[\\r\\n]+$", "");
            if (line.stripLeading().startsWith("```") || line.stripLeading().startsWith("~~~")) {
                fenced = !fenced;
                continue;
            }
            var heading = HEADING.matcher(line);
            if (!fenced && heading.matches()) {
                if (lines.start() > start) sections.add(new Section(start, lines.start(), names(path)));
                int level = heading.group(1).length();
                path.removeIf(item -> item.level() >= level);
                String name = heading.group(2);
                if (name.codePointCount(0, name.length()) > 160) name = name.substring(0, name.offsetByCodePoints(0, 160));
                path.add(new Heading(level, name));
                start = lines.start();
            }
        }
        if (document.length() > start) sections.add(new Section(start, document.length(), names(path)));
        return sections;
    }

    private static int chunks(String body) {
        int count = 0, used = 0;
        StringBuilder chunk = new StringBuilder();
        var lines = LINE.matcher(body);
        while (lines.find() && lines.end() > lines.start()) {
            String line = lines.group();
            int size = bytes(line);
            if (size <= MAX_CHUNK) {
                if (used + size > MAX_CHUNK) {
                    if (!chunk.toString().isBlank()) count++;
                    chunk.setLength(0);
                    used = 0;
                }
                chunk.append(line);
                used += size;
            } else {
                for (int i = 0; i < line.length();) {
                    int cp = line.codePointAt(i);
                    String value = Character.toString(cp);
                    int length = bytes(value);
                    if (used + length > MAX_CHUNK) {
                        if (!chunk.toString().isBlank()) count++;
                        chunk.setLength(0);
                        used = 0;
                    }
                    chunk.append(value);
                    used += length;
                    i += Character.charCount(cp);
                }
            }
        }
        return count + (chunk.toString().isBlank() ? 0 : 1);
    }

    private static List<String> names(List<Heading> headings) {
        return headings.stream().map(Heading::name).toList();
    }
    private static int bytes(String value) { return value.getBytes(StandardCharsets.UTF_8).length; }
    private static String stripLf(String value) { return value.replaceFirst("\\n+$", ""); }
    private static String firstLine(String value) { return value.lines().findFirst().orElse(""); }
    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }
    private static DocumentCandidateException invalid() {
        return new DocumentCandidateException(ReviewErrorCode.SOURCE_EVIDENCE_INSUFFICIENT, "The exact grounded section could not be verified.");
    }
    private record Heading(int level, String name) {}
    private record Section(int start, int end, List<String> path) {}
}
