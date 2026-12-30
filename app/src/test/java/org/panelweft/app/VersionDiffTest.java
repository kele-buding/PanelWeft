package org.panelweft.app;

import java.util.*;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;

class VersionDiffTest {
    private static Ref version(AssetId id) { return new Ref(id, new VersionId(UUID.randomUUID())); }
    private static Link use(Ref ref, String position) { return new Link(ref, Use.PANEL, position, null, null, null); }

    @Test void middleInsertionAndDeletionKeepUnchangedAnchorsAndUnicodeCharacters() {
        var rows = VersionDiff.text("正文", "信\n潮\n风\n月\n", "邮\n信\n潮\n月\n");
        assertEquals(List.of("新增", "", "", "删除", ""), rows.stream().map(VersionDiff.Row::state).toList());
        var mark = VersionDiff.highlight("前𠮷后", "前𠮾后");
        assertEquals("𠮷", "前𠮷后".substring(mark.start(), mark.end()));
        assertTrue(VersionDiff.text("正文", "甲\n", "甲\r\n").getFirst().changed());
        assertTrue(VersionDiff.text("正文", "", "").isEmpty());
    }

    @Test void isolatedDeletionKeepsAdjacentSmallEditReadable() {
        var rows = VersionDiff.text("正文", "冬装。\n左臂缝圆形袖章。\n投递。\n", "左臂缝菱形袖章。\n投递。\n");
        assertEquals(List.of("删除", "修改", ""), rows.stream().map(VersionDiff.Row::state).toList());
        var mark = VersionDiff.highlight(rows.get(1).left(), rows.get(1).right());
        assertEquals("圆", rows.get(1).left().substring(mark.start(), mark.end()));
    }

    @Test void randomizedRepeatedLinesRoundTripInEitherDirection() {
        var random = new Random(12719);
        var fragments = List.of("同\n", "甲\n", "乙\r\n", "丙\n", "\r", "\n", "末");
        for (int trial = 0; trial < 500; trial++) {
            String before = random.ints(random.nextInt(40), 0, fragments.size()).mapToObj(fragments::get)
                    .collect(Collectors.joining());
            String after = random.ints(random.nextInt(40), 0, fragments.size()).mapToObj(fragments::get)
                    .collect(Collectors.joining());
            checkRoundTrip(before, after);
            checkRoundTrip(after, before);
        }
    }

    private static void checkRoundTrip(String before, String after) {
        var rows = VersionDiff.text("原文", before, after);
        assertEquals(before, rows.stream().map(VersionDiff.Row::left).filter(Objects::nonNull).collect(Collectors.joining()));
        assertEquals(after, rows.stream().map(VersionDiff.Row::right).filter(Objects::nonNull).collect(Collectors.joining()));
        assertEquals(!before.equals(after), rows.stream().anyMatch(VersionDiff.Row::changed));
    }

    @Test void hundredThousandLinesAndUnbrokenLongParagraphUseBoundedRows() {
        var body = "潮汐\n".repeat(100_001);
        var start = System.nanoTime();
        checkRoundTrip("甲\n" + body + "尾", "乙\n" + body + "声");
        System.out.printf(Locale.ROOT, "version diff 100003 lines, including round trip %.2f ms%n",
                (System.nanoTime() - start) / 1e6);
        String longText = "𠮷".repeat(4_096);
        checkRoundTrip(longText, "风" + longText);
        for (var row : VersionDiff.text("正文", longText, longText)) {
            assertTrue(row.left().codePointCount(0, row.left().length()) <= 256);
            assertFalse(Character.isHighSurrogate(row.left().charAt(row.left().length() - 1)));
        }
    }

    @Test void sameSlotNewVersionIsDistinctFromReplacingAnotherAssetOrChangingPositions() {
        var id = new AssetId(UUID.randomUUID());
        var a = version(id);
        var b = version(id);
        var c = version(new AssetId(UUID.randomUUID()));
        var names = Map.of(a, "甲 V1", b, "甲 V2", c, "甲 V1");
        var original = new PageLayout(Layout.STACKED, List.of(new Slot(Position.TOP, a), new Slot(Position.BOTTOM, a)));
        var updated = new PageLayout(Layout.STACKED, List.of(new Slot(Position.TOP, b), new Slot(Position.BOTTOM, c)));
        var rows = VersionDiff.page(original, updated, names::get);
        assertEquals(List.of("", "换版", "替换"), rows.stream().map(VersionDiff.Row::state).toList());
        var single = new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, b)));
        assertEquals(List.of("修改", "新增", "删除", "删除"), VersionDiff.page(original, single, names::get)
                .stream().map(VersionDiff.Row::state).toList());
        var diff = VersionDiff.links(List.of(use(a, "TOP")), List.of(use(b, "TOP")), names::get);
        assertEquals(List.of(new VersionDiff.Row("格位 · 上格", "甲 V1", "甲 V2", "换版")), diff);
        assertEquals(List.of("删除", "新增"), VersionDiff.links(List.of(use(a, "TOP")), List.of(use(a, "BOTTOM")),
                names::get).stream().map(VersionDiff.Row::state).toList());
    }

    @Test void ambiguousReferencePositionKeepsMultiplicityAndDirection() {
        var id = new AssetId(UUID.randomUUID());
        var old = use(version(id), "同一位置");
        var next = use(version(id), "同一位置");
        var rows = VersionDiff.links(List.of(old, old), List.of(next), r -> r.version().value().toString());
        assertEquals(List.of("删除", "删除", "新增"), rows.stream().map(VersionDiff.Row::state).toList());
    }
}
