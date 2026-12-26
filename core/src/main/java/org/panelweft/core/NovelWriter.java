package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.Results.fail;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** An edit is based on one frozen book combination. Each chapter also has its own current pointer. */
final class NovelWriter {
    private NovelWriter() {}

    private record Member(ChapterEdit edit, boolean append) {}

    static Result<Receipt> save(Operation op, Write write, NovelEdit edit) {
        if (write.submitted() == null || edit.name().isBlank() || !validSource(edit)) {
            return fail(Code.INVALID_ARGUMENT);
        }
        var previous = List.<ChapterEntry>of();
        Detail book = null;
        if (edit.base() != null) {
            var result = AssetRepository.detail(edit.base());
            if (result.value() == null) return fail(result.problem().code());
            book = result.value();
            if (book.kind() != Kind.NOVEL) return fail(Code.INVALID_ARGUMENT);
            if (!book.info().current().equals(edit.base())) {
                return VersionWriter.conflict(edit.base(), book.info().current());
            }
            previous = ((NovelContent) book.content()).chapters();
        }

        var remaining = new HashMap<AssetId, Ref>();
        for (var item : previous) remaining.put(item.chapter().asset(), item.chapter());
        var locals = new HashSet<DraftId>();
        locals.add(write.submitted().draft());
        var members = new ArrayList<Member>();
        var names = new StructureOperations.Names();
        names.add(Kind.NOVEL, edit.name(), edit.base());
        for (var member : edit.chapters()) {
            if (member.title().isBlank() || !locals.add(member.local())) return fail(Code.INVALID_ARGUMENT);
            Ref base = member.base();
            if (base == null) {
                names.add(Kind.CHAPTER, member.title(), null);
                members.add(new Member(member, true));
                continue;
            }

            Ref locked = remaining.remove(base.asset());
            if (locked == null) return fail(Code.ILLEGAL_REFERENCE);
            var chapter = AssetRepository.detail(base).value();
            if (chapter == null || chapter.kind() != Kind.CHAPTER) return fail(Code.ILLEGAL_REFERENCE);
            boolean same = chapter.name().equals(member.title().strip())
                    && ((TextContent) chapter.content()).text().equals(member.body());
            // A pure reorder may reuse a historical chapter. Any edit or substitution must start from C.
            if (!(same && locked.equals(base)) && !base.equals(chapter.info().current())) {
                return VersionWriter.conflict(base, chapter.info().current());
            }
            if (!same) names.add(Kind.CHAPTER, member.title(), base);
            members.add(new Member(member, !same));
        }
        if (!remaining.keySet().equals(edit.removed())) return fail(Code.INVALID_ARGUMENT);
        var check = names.check(op, write);
        if (check.isPresent()) return check.get();
        var draft = write.submitted().draft();
        if (book != null && book.name().equals(edit.name().strip()) && previous.size() == members.size()
                && unchanged(previous, members)) {
            var binding = new Binding(draft, edit.base(), book.info().versionNumber());
            return StructureOperations.saved(op, List.of(binding), null, false);
        }
        return append(op, draft, edit, members);
    }

    private static boolean unchanged(List<ChapterEntry> old, List<Member> next) {
        for (int i = 0; i < old.size(); i++) {
            if (next.get(i).append() || !old.get(i).chapter().equals(next.get(i).edit().base())) return false;
        }
        return true;
    }

    private static boolean validSource(NovelEdit edit) {
        String source = edit.source();
        if (source == null) return edit.chapters().stream().noneMatch(c -> c.original() != null);
        if (source.isEmpty() || source.charAt(0) == '\ufeff' || edit.chapters().isEmpty()) return false;
        int offset = 0;
        for (var chapter : edit.chapters()) {
            var span = chapter.original();
            if (chapter.base() != null || span == null || span.start() != offset || span.end() > source.length()) {
                return false;
            }
            offset = span.end();
            if (offset > 0 && offset < source.length()) {
                char a = source.charAt(offset - 1);
                char b = source.charAt(offset);
                if ((a == '\r' && b == '\n') || Character.isSurrogatePair(a, b)) return false;
            }
        }
        return offset == source.length();
    }

    private static Result<Receipt> append(Operation op, DraftId draft, NovelEdit edit, List<Member> members) {
        Origin origin = edit.base() == null ? Origin.IMPORTED : Origin.MANUAL;
        long revision = VersionWriter.advance();
        var entries = new ArrayList<ChapterEntry>();
        var bindings = new ArrayList<Binding>();
        for (var member : members) {
            var c = member.edit();
            Ref exact = c.base();
            if (member.append()) {
                var part = new AssetEdit(Kind.CHAPTER, exact, exact == null ? null : 0L, c.title(),
                        new TextContent(c.body(), "", ""), List.of(), null, edit.sourceNote(), edit.changeNote());
                var binding = VersionWriter.appendMember(op, c.local(), part, origin, revision);
                bindings.add(binding);
                exact = binding.saved();
            }
            entries.add(new ChapterEntry(exact, c.title().strip()));
        }

        var novel = new AssetEdit(Kind.NOVEL, edit.base(), edit.base() == null ? null : 0L, edit.name(),
                new NovelContent("", entries), List.of(), null, edit.sourceNote(), edit.changeNote());
        var root = VersionWriter.appendMember(op, draft, novel, origin, revision);
        bindings.addFirst(root);
        if (edit.base() == null) {
            sql().update("INSERT INTO novel_source(novel_id,source) VALUES(?,?)",
                    root.saved().asset().value().toString(), edit.source());
        }
        for (int i = 0; i < entries.size(); i++) {
            var ref = entries.get(i).chapter();
            var span = members.get(i).edit().original();
            sql().update("""
                    INSERT INTO chapter_member(novel_version,ordinal,chapter_asset,chapter_version,span_start,span_end)
                    VALUES(?,?,?,?,?,?)""", root.saved().version().value().toString(), i,
                    ref.asset().value().toString(), ref.version().value().toString(),
                    span == null ? null : span.start(), span == null ? null : span.end());
        }
        return StructureOperations.saved(op, bindings, null, true);
    }
}
