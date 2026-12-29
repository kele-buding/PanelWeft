package org.panelweft.app;

import java.util.*;
import java.util.function.Function;
import org.panelweft.api.*;

/** Presentation only. The two snapshots and the effective multiset difference come from one compare read. */
final class VersionDiff {
    private VersionDiff() {}

    record Row(String field, String left, String right, String state) {
        boolean changed() { return !state.isEmpty(); }
    }

    record Highlight(int start, int end) {}

    /** Common edges are counted in code points so changed supplementary characters stay intact. */
    static Highlight highlight(String value, String other) {
        if (other == null) return new Highlight(0, value.length());
        int p = 0;
        while (p < value.length() && p < other.length() && value.codePointAt(p) == other.codePointAt(p))
            p += Character.charCount(value.codePointAt(p));
        int a = value.length(), b = other.length();
        while (a > p && b > p && value.codePointBefore(a) == other.codePointBefore(b)) {
            int n = Character.charCount(value.codePointBefore(a));
            a -= n;
            b -= n;
        }
        return new Highlight(p, a);
    }

    record Line(String value, int number) {
        String body() {
            int n = value.length();
            if (n > 0 && value.charAt(n - 1) == '\n') n--;
            if (n > 0 && value.charAt(n - 1) == '\r') n--;
            return value.substring(0, n);
        }
    }

    /** Keep line terminators for comparison. Split unusually long paragraphs into bounded display runs. */
    static List<Line> lines(String value) {
        var result = new ArrayList<Line>();
        int start = 0, number = 1, length = 0;
        for (int i = 0; i < value.length();) {
            int code = value.codePointAt(i);
            i += Character.charCount(code);
            if (code == '\r' && i < value.length() && value.charAt(i) == '\n') i++;
            boolean newline = code == '\r' || code == '\n';
            if (newline || ++length == 256 || i == value.length()) {
                result.add(new Line(value.substring(start, i), number));
                if (newline) number++;
                start = i;
                length = 0;
            }
        }
        return result;
    }

    private static Map<String, Integer> unique(List<Line> lines, int start, int end) {
        var index = new HashMap<String, Integer>();
        for (int i = start; i < end; i++) index.merge(lines.get(i).body(), i, (a, b) -> -1);
        return index;
    }

    /** Heckel-style unique-line anchors, monotonically increasing. Deliberately no quadratic LCS table. */
    static List<Row> text(String field, String before, String after) {
        var rows = new ArrayList<Row>();
        var left = lines(before);
        var right = lines(after);
        int i = 0, j = 0, endL = left.size(), endR = right.size();
        while (i < endL && j < endR && left.get(i).value().equals(right.get(j).value()))
            rows.add(line(field, left.get(i++), right.get(j++)));
        while (i < endL && j < endR && left.get(endL - 1).value().equals(right.get(endR - 1).value())) {
            endL--;
            endR--;
        }
        // For very large or repetitive blocks pair rows in order between the common edges.
        if (endL - i < 100_000 && endR - j < 100_000) {
            var a = unique(left, i, endL);
            var b = unique(right, j, endR);
            for (int k = i; k < endL; k++) {
                String value = left.get(k).body();
                int match = b.getOrDefault(value, -1);
                if (a.get(value) != k || match < j) continue;
                block(rows, field, left, i, k, right, j, match);
                rows.add(line(field, left.get(k), right.get(match)));
                i = k + 1;
                j = match + 1;
            }
        }
        block(rows, field, left, i, endL, right, j, endR);
        while (endL < left.size()) rows.add(line(field, left.get(endL++), right.get(endR++)));
        return rows;
    }

    // One-row lookahead keeps a small edit aligned when it immediately follows a deletion or insertion.
    private static void block(List<Row> out, String field, List<Line> a, int i, int endA,
                              List<Line> b, int j, int endB) {
        while (i < endA && j < endB) {
            int extra = (endA - i) - (endB - j);
            if (extra > 0 && shared(a.get(i + 1), b.get(j)) > shared(a.get(i), b.get(j)))
                out.add(line(field, a.get(i++), null));
            else if (extra < 0 && shared(a.get(i), b.get(j + 1)) > shared(a.get(i), b.get(j)))
                out.add(line(field, null, b.get(j++)));
            else out.add(line(field, a.get(i++), b.get(j++)));
        }
        while (i < endA) out.add(line(field, a.get(i++), null));
        while (j < endB) out.add(line(field, null, b.get(j++)));
    }

    private static int shared(Line a, Line b) {
        var range = highlight(a.value(), b.value());
        return a.value().length() - (range.end() - range.start());
    }

    private static Row line(String field, Line left, Line right) {
        String numbers = left == null ? "– / " + right.number() : right == null ? left.number() + " / –"
                : left.number() == right.number() ? "" + left.number() : left.number() + " / " + right.number();
        return row(field + " " + numbers, left == null ? null : left.value(), right == null ? null : right.value());
    }

    private static Row row(String field, String a, String b) {
        return new Row(field, a, b, Objects.equals(a, b) ? "" : a == null ? "新增" : b == null ? "删除" : "修改");
    }

    static Set<Ref> related(Detail detail) {
        var refs = new HashSet<Ref>();
        if (detail.info().restoredFrom() != null) refs.add(detail.info().restoredFrom());
        if (detail.content() instanceof NovelContent novel) novel.chapters().forEach(c -> refs.add(c.chapter()));
        if (detail.content() instanceof PageLayout page) page.slots().forEach(s -> refs.add(s.frame()));
        var links = new ArrayList<>(detail.original());
        links.addAll(detail.effective());
        for (var correction : detail.corrections()) {
            links.addAll(correction.before());
            links.addAll(correction.after());
        }
        if (detail.generation() != null) {
            var source = detail.generation();
            refs.add(source.shot());
            refs.add(source.originalFrame());
            links.addAll(source.inputs());
        }
        for (var link : links) {
            refs.add(link.input());
            if (link.sourceNovel() != null) refs.add(link.sourceNovel());
        }
        refs.remove(null);
        return refs;
    }

    static String target(Link link, Function<Ref, String> name) {
        return name.apply(link.input()) + (link.note() == null ? "" : " · " + link.note())
                + (link.sourceNovel() == null ? "" : " · " + name.apply(link.sourceNovel())
                + " 第 " + (link.chapterIndex() + 1) + " 章");
    }

    private record Key(Use use, String position) {}
    private static Map<Key, List<Link>> group(List<Link> links) {
        var groups = new LinkedHashMap<Key, List<Link>>();
        for (var link : links) groups.computeIfAbsent(new Key(link.use(), link.position()),
                k -> new ArrayList<>()).add(link);
        return groups;
    }

    static List<Row> links(List<Link> removed, List<Link> added, Function<Ref, String> name) {
        var result = new ArrayList<Row>();
        var old = group(removed);
        var next = group(added);
        var keys = new LinkedHashSet<>(old.keySet());
        keys.addAll(next.keySet());
        for (var key : keys) {
            var a = old.getOrDefault(key, List.of());
            var b = next.getOrDefault(key, List.of());
            var field = EvidenceTab.usage(key.use()) + " · " + EvidenceViews.position(key.position());
            if (a.size() == 1 && b.size() == 1) {
                var before = a.getFirst();
                var after = b.getFirst();
                result.add(new Row(field, target(before, name), target(after, name),
                        replacement(before.input(), after.input())));
            } else {
                for (var link : a) result.add(row(field, target(link, name), null));
                for (var link : b) result.add(row(field, null, target(link, name)));
            }
        }
        return result;
    }

    private static String replacement(Ref left, Ref right) {
        if (left == null) return "新增";
        if (right == null) return "删除";
        if (left.equals(right)) return "修改";
        return left.asset().equals(right.asset()) ? "换版" : "替换";
    }

    private static Map<Position, Ref> slots(PageLayout page) {
        var positions = new EnumMap<Position, Ref>(Position.class);
        for (var slot : page.slots()) positions.put(slot.position(), slot.frame());
        return positions;
    }

    static String layout(PageLayout page) { return page.layout() == Layout.SINGLE ? "单格" : "上下双格"; }

    static List<Row> page(PageLayout before, PageLayout after, Function<Ref, String> name) {
        var rows = new ArrayList<Row>();
        rows.add(row("版式", layout(before), layout(after)));
        var a = slots(before);
        var b = slots(after);
        for (var position : Position.values()) {
            var x = a.get(position);
            var y = b.get(position);
            if (x == null && y == null) continue;
            rows.add(new Row(EvidenceViews.position(position.name()), x == null ? null : name.apply(x),
                    y == null ? null : name.apply(y), Objects.equals(x, y) ? "" : replacement(x, y)));
        }
        return rows;
    }

    static List<Row> content(Diff diff, Function<Ref, String> name) {
        var rows = new ArrayList<Row>();
        var left = diff.left();
        var right = diff.right();
        if (left.content() instanceof PageLayout a && right.content() instanceof PageLayout b) {
            rows.addAll(page(a, b, name));
        } else if (left.content() instanceof TextContent a && right.content() instanceof TextContent b) {
            rows.addAll(text("正文", a.text(), b.text()));
            rows.addAll(text("动作", a.action(), b.action()));
            rows.addAll(text("对白", a.dialogue(), b.dialogue()));
        } else if (left.content() instanceof NovelContent a && right.content() instanceof NovelContent b) {
            for (int i = 0; i < Math.max(a.chapters().size(), b.chapters().size()); i++) {
                var x = i < a.chapters().size() ? a.chapters().get(i).chapter() : null;
                var y = i < b.chapters().size() ? b.chapters().get(i).chapter() : null;
                rows.add(new Row("第 " + (i + 1) + " 章", x == null ? null : name.apply(x),
                        y == null ? null : name.apply(y), Objects.equals(x, y) ? "" : replacement(x, y)));
            }
            rows.addAll(text("原文", a.source(), b.source()));
        } else if (left.content() instanceof ImageContent a && right.content() instanceof ImageContent b) {
            rows.add(row("原件", a.resource().value().toString(), b.resource().value().toString()));
        }
        rows.add(row("名称", left.name(), right.name()));
        rows.add(row("来源备注", left.info().sourceNote(), right.info().sourceNote()));
        rows.add(row("变更说明", left.info().changeNote(), right.info().changeNote()));
        return rows;
    }
}
