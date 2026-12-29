package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.ProjectId;
import org.panelweft.app.ProjectRuntime.Recent;
import static org.junit.jupiter.api.Assertions.*;

class RecentNamesTest {
    @TempDir Path folder;

    private Recent recent(String name, String path) {
        return new Recent(new ProjectId(UUID.randomUUID()), folder.resolve(path), name, null, null);
    }

    @Test void onlyRepeatedNamesUseTheShortestUnambiguousDirectorySuffix() {
        var unique = recent("新项目", "books");
        var left = recent("同名", "east/review/book");
        var right = recent("同名", "west/review/book");
        var other = recent("同名", "north/plan/book");
        var single = recent("同名", "north/review");
        var rows = List.of(left, unique, single, right, other);
        var labels = RecentNames.hints(rows);
        assertFalse(labels.containsKey(unique.id()));
        assertEquals(Path.of("east", "review", "book").toString(), labels.get(left.id()));
        assertEquals(Path.of("west", "review", "book").toString(), labels.get(right.id()));
        assertEquals(Path.of("plan", "book").toString(), labels.get(other.id()));
        assertEquals("review", labels.get(single.id()));
        assertEquals(labels, RecentNames.hints(rows.reversed()));
    }

    @Test void onlyReusedPathsNeedRecordNumbersAndNoPathOrIdentityIsExposedByTheNumber() {
        var first = recent("手记", "work/project");
        var second = recent("手记", "work/project");
        var elsewhere = recent("手记", "other/project");
        var rows = List.of(first, second, elsewhere);
        var labels = RecentNames.hints(rows);
        var suffix = Path.of("work", "project");
        assertEquals(Set.of(suffix + " · 记录 1", suffix + " · 记录 2"),
                Set.of(labels.get(first.id()), labels.get(second.id())));
        assertEquals(labels, RecentNames.hints(rows.reversed()));
        for (var item : List.of(first, second)) {
            assertFalse(labels.get(item.id()).contains(item.id().value().toString().substring(0, 8)));
            assertEquals(folder.resolve("work/project"), item.directory());
        }
        assertEquals(Path.of("other", "project").toString(), labels.get(elsewhere.id()));
    }

    @Test void matchingLeafUsesShortestUsefulParentButDoesNotCollideWithOtherLabels() {
        var first = recent("潮汐邮局", "east/PanelWeft/潮汐邮局");
        var copy = recent("潮汐邮局", "east/PanelWeft/潮汐邮局 (2)");
        var west = recent("潮汐邮局", "west/PanelWeft/潮汐邮局");
        var labels = RecentNames.hints(List.of(first, copy));
        assertEquals("PanelWeft", labels.get(first.id()));
        assertEquals("潮汐邮局 (2)", labels.get(copy.id()));
        labels = RecentNames.hints(List.of(first, copy, west));
        assertEquals(Path.of("east", "PanelWeft").toString(), labels.get(first.id()));
        assertEquals(Path.of("west", "PanelWeft").toString(), labels.get(west.id()));
        assertEquals("潮汐邮局 (2)", labels.get(copy.id()));
        var parent = recent("潮汐邮局", "east/PanelWeft");
        labels = RecentNames.hints(List.of(first, parent));
        assertEquals("PanelWeft", labels.get(parent.id()));
        assertEquals(Path.of("PanelWeft", "潮汐邮局").toString(), labels.get(first.id()));
    }

    @Test void platformNamesAndRecoveryActionsDescribeTheirActualTarget() {
        assertEquals("在 Finder 中显示", RecentNames.revealLabel("Mac OS X"));
        assertEquals("在文件资源管理器中显示", RecentNames.revealLabel("Windows 11"));
        assertEquals("在文件管理器中显示", RecentNames.revealLabel("Linux"));
        var row = recent("手记", "work");
        assertFalse(row.relocate());
        assertFalse(new Recent(row.id(), folder, row.name(), null, Recent.READ_ONLY).relocate());
        assertTrue(new Recent(row.id(), folder, row.name(), null, Recent.MISSING).relocate());
    }
}
