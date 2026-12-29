package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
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

    @Test void onlyReusedPathsNeedTheShortIdentityAndNoPathIsChanged() {
        var first = recent("手记", "work/project");
        var second = recent("手记", "work/project");
        var elsewhere = recent("手记", "other/project");
        var labels = RecentNames.hints(List.of(first, second, elsewhere));
        for (var item : List.of(first, second)) {
            assertEquals(Path.of("work", "project") + " · " + item.id().value().toString().substring(0, 8),
                    labels.get(item.id()));
            assertEquals(folder.resolve("work/project"), item.directory());
        }
        assertEquals(Path.of("other", "project").toString(), labels.get(elsewhere.id()));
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
