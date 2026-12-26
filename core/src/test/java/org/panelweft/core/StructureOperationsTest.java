package org.panelweft.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;

class StructureOperationsTest extends StructureFixture {
    private List<Ref> chapters(Ref book) {
        return success(structures.chapters(query(), book)).stream().map(ChapterEntry::chapter).toList();
    }

    private Ref current(Ref any) {
        return success(assets.summary(query(), any.asset())).current();
    }

    private static ChapterEdit part(Ref base, String title, String body) {
        return new ChapterEdit(local(), base, title, body, null);
    }

    private static NovelEdit revise(Ref base, ChapterEdit... chapters) {
        return new NovelEdit(base, "远岸灯塔", null, List.of(chapters), Set.of(), null, null);
    }

    @Test void firstImportUsesLosslessUtf16RangesAndSupportsASingleChapter() {
        String source = "风🌊\r\n海岸";
        for (var spans : List.of(List.of(new Span(0, 2), new Span(2, 7)), // surrogate
                List.of(new Span(0, 4), new Span(4, 7)), // CRLF
                List.of(new Span(0, 5), new Span(3, 7)),
                List.of(new Span(0, 3), new Span(5, 7)),
                List.of(new Span(0, 3), new Span(3, 8)))) {
            var edit = new NovelEdit(null, "潮", source, List.of(
                    new ChapterEdit(local(), null, "上", "", spans.getFirst()),
                    new ChapterEdit(local(), null, "下", "", spans.getLast())), Set.of(), null, null);
            problem(Code.INVALID_ARGUMENT, structures.saveNovel(submit(), edit));
        }
        var empty = new ChapterEdit(local(), null, "  ", source, new Span(0, source.length()));
        problem(Code.INVALID_ARGUMENT, structures.saveNovel(submit(), new NovelEdit(null, "潮", source,
                List.of(empty), Set.of(), null, null)));
        assertTrue(success(assets.search(first(), new Filter(null, null, Purpose.MANAGE, false))).items().isEmpty());

        var chapter = new ChapterEdit(local(), null, "第一章", source, new Span(0, source.length()));
        var input = new NovelEdit(null, "潮", source, List.of(chapter), Set.of(), null, null);
        var write = submit();
        var saved = success(structures.saveNovel(write, input));
        assertEquals(saved, success(structures.saveNovel(write, input)));
        assertEquals(2, saved.versions().size());
        assertEquals(chapter.local(), saved.versions().getLast().local());
        var first = root(saved);
        var chapterRef = chapters(first).getFirst();
        var revision = new NovelEdit(first, "潮", null, List.of(part(chapterRef, "归港", "")),
                Set.of(), null, null);
        var second = root(success(structures.saveNovel(submit(), revision)));
        reopen();
        var recovered = (NovelContent) success(assets.detail(query(), second)).content();
        assertEquals(source, recovered.source());
        assertEquals("归港", recovered.chapters().getFirst().title());
        assertEquals(new TextContent(source, "", ""), success(assets.detail(query(), chapterRef)).content());
        assertEquals(List.of(chapterRef), chapters(first));
        assertEquals(new TextContent("", "", ""), success(assets.detail(query(), chapters(second).getFirst())).content());
    }

    @Test void changingOneChapterAndReorderingAHistoricalCombinationUseDifferentBases() {
        var initial = success(structures.saveNovel(submit(), book()));
        var book1 = root(initial);
        var upper = initial.versions().get(1).saved();
        var lower = initial.versions().getLast().saved();
        var sameUpper = part(upper, "上", "灯亮\r\n");
        var sameLower = part(lower, "下", "潮落");
        var same = success(structures.saveNovel(submit(), revise(book1, sameUpper, sameLower)));
        assertFalse(same.changed());
        var changed = revise(book1, sameUpper, part(lower, "下", "雨落"));
        var saved = success(structures.saveNovel(submit(), changed));
        assertEquals(2, saved.versions().size());
        var book2 = root(saved);
        var lower2 = saved.versions().getLast().saved();
        assertEquals(List.of(upper, lower2), chapters(book2));
        var stale = problem(Code.VERSION_CONFLICT, structures.saveNovel(submit(), changed));
        assertEquals(List.of(new Change(book1, book2)), stale.differences());
        success(assets.switchTo(plain(), book2, book1));
        assertEquals(lower2, current(lower));
        var ordered = success(structures.saveNovel(submit(), revise(book1, sameLower, sameUpper)));
        assertEquals(1, ordered.versions().size());
        var book3 = root(ordered);
        assertEquals(List.of(lower, upper), chapters(book3));
        assertEquals(lower2, current(lower));

        var last = part(null, "末", "靠岸");
        var local = new NovelEdit(book3, "远岸灯塔", null,
                List.of(part(lower, "下", "风起"), last), Set.of(upper.asset()), null, null);
        var request = submit();
        success(drafts.put(session, request.submitted(), local));
        var conflict = problem(Code.VERSION_CONFLICT, structures.saveNovel(request, local));
        assertEquals(List.of(new Change(lower, lower2)), conflict.differences());
        reopen();
        assertEquals(local, success(drafts.read(query(), request.submitted().draft())).orElseThrow().edit());
        assertEquals(book3, current(book1));
        assertEquals(lower2, current(lower));
        problem(Code.INVALID_ARGUMENT, structures.saveNovel(submit(), revise(book3, part(lower2, "下", "风起"), last)));

        var retry = new NovelEdit(book3, "远岸灯塔", null,
                List.of(part(lower2, "下", "风起"), last), Set.of(upper.asset()), null, null);
        var book4 = success(structures.saveNovel(submit(new DraftMark(request.submitted().draft(), 1)), retry));
        assertEquals(List.of(4L, 3L, 1L), book4.versions().stream().map(Binding::versionNumber).toList());
        assertEquals(List.of(book4.versions().get(1).saved(), book4.versions().getLast().saved()), chapters(root(book4)));
        assertTrue(success(assets.summary(query(), upper.asset())).active());
        var restored = root(success(assets.restore(plain(), root(book4), book1, 0L)));
        assertEquals(List.of(upper, lower), chapters(restored));
        assertEquals(book4.versions().get(1).saved(), current(lower));
        success(assets.switchTo(plain(), current(lower), lower));
        var chapter = root(success(assets.restore(plain(), lower, lower2, 0L)));
        assertEquals(chapter, current(lower2));
        assertEquals(restored, current(book1));
        assertEquals(List.of(upper, lower2), chapters(book2));
        reopen();
    }

    @Test void anInterruptionAfterSeveralMembersLeavesNeitherABookNorAnOrder() {
        var novel = book();
        var write = submit();
        success(drafts.put(session, write.submitted(), novel));
        failAt("book");
        problem(Code.PERSISTENCE_ERROR, structures.saveNovel(write, novel));
        failAt("order");
        var shots = new ShotOrder(0, List.of(shot("甲", null), shot("乙", null)), List.of(), null);
        problem(Code.PERSISTENCE_ERROR, structures.saveShots(submit(), shots));
        failAt(null);
        reopen();
        assertEquals(new Order(OrderKind.SHOTS, 0, List.of()), success(structures.order(query(), OrderKind.SHOTS)));
        assertTrue(success(assets.search(first(), new Filter(null, null, Purpose.MANAGE, false))).items().isEmpty());
        assertEquals(novel, success(drafts.read(query(), write.submitted().draft())).orElseThrow().edit());
        assertEquals(3, success(structures.saveNovel(submit(write.submitted()), novel)).versions().size());
        assertEquals(2, success(structures.saveShots(submit(), shots)).versions().size());
    }

    @Test void filteredOrderProtectsExactScriptVersionAndUnselectedPositions() {
        var script1 = root(success(assets.save(submit(), text(Kind.SCRIPT, null, "收网", "晨光"))));
        var script2 = root(success(assets.save(submit(), text(Kind.SCRIPT, script1, "收网", "暮色"))));
        var order = new ShotOrder(0, List.of(shot("甲", script1), shot("乙", script2),
                shot("丙", script1), shot("丁", null)), List.of(), null);
        var first = success(structures.saveShots(submit(), order));
        var members = first.versions().stream().map(b -> new ShotMember(b.local(), b.saved(), null, null)).toList();
        var a = members.get(0);
        var b = members.get(1);
        var c = members.get(2);
        var d = members.get(3);
        long initial = first.structureRevision();
        problem(Code.STRUCTURE_CONFLICT, structures.saveShots(submit(),
                new ShotOrder(initial, List.of(b, a, c, d), List.of(), script1)));
        problem(Code.STRUCTURE_CONFLICT, structures.saveShots(submit(),
                new ShotOrder(initial, List.of(a, b, a, d), List.of(), null)));
        var reorder = new ShotOrder(initial, List.of(c, b, a, d), List.of(), script1);
        var result = success(structures.saveShots(submit(), reorder));
        assertTrue(result.versions().isEmpty());
        assertEquals(initial + 1, result.structureRevision());
        reopen();
        var ids = reorder.members().stream().map(m -> m.base().asset()).toList();
        assertEquals(ids, success(structures.order(query(), OrderKind.SHOTS)).members());
        var stale = new ShotOrder(result.structureRevision(), members, List.of(), script1);
        var correction = success(dependencies.correct(plain(), a.base(), 0,
                List.of(new Link(script2, Use.SCRIPT, "脚本", null, null, null)), "核对实际采用的脚本"));
        assertEquals(result.structureRevision() + 1, correction.structureRevision());
        problem(Code.STRUCTURE_CONFLICT, structures.saveShots(submit(), stale));
        assertEquals(ids, success(structures.order(query(), OrderKind.SHOTS)).members());
        for (var id : ids) assertEquals(1, success(assets.summary(query(), id)).versionCount());
        reopen();
    }

    @Test void repeatedPageOrderingDoesNotInventARevisionOrAcceptForeignMembers() {
        var pages = success(structures.order(query(), OrderKind.PAGES));
        assertFalse(success(structures.reorderPages(submit(), new PageOrder(pages.revision(), List.of()))).changed());
        problem(Code.STRUCTURE_CONFLICT, structures.reorderPages(submit(), new PageOrder(1, List.of())));
        problem(Code.STRUCTURE_CONFLICT, structures.reorderPages(submit(),
                new PageOrder(0, List.of(new AssetId(UUID.randomUUID())))));
    }
}
