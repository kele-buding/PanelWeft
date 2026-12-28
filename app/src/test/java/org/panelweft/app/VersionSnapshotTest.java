package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.app.EvidenceProbe.ok;

class VersionSnapshotTest {
    @TempDir Path base;

    private static Query query(Session session) { return new Query(session, UUID.randomUUID()); }

    @Test void originalEffectiveAndHistoricalPanelsAreSeparateAndReadOnlyAcrossReopen() {
        try (var runtime = new ProjectRuntime(base.resolve("索引"), List.of())) {
            var project = base.resolve("潮汐邮局");
            var demo = DemoProject.seed(runtime, project);
            var session = demo.session();
            var frame = ok(VersionSnapshot.load(runtime, query(session), demo.frame()));
            assertTrue(frame.detail().original().isEmpty());
            assertEquals(2, frame.detail().effective().size());
            assertTrue(frame.fields().contains(new VersionSnapshot.Field("原始引用", "无")));
            assertTrue(frame.fields().stream().anyMatch(row -> row.label().equals("核实引用")
                    && row.value().contains("林遥 V1")));
            assertTrue(frame.fields().stream().anyMatch(row -> row.label().equals("更正记录")
                    && row.value().contains("按画稿登记取材位置")));
            var page = ok(VersionSnapshot.load(runtime, query(session), demo.page()));
            assertTrue(page.fields().contains(new VersionSnapshot.Field("上格", "甲 · 远眺 V1")));
            assertTrue(page.fields().contains(new VersionSnapshot.Field("下格", "丁 · 投递 V1")));
            var old = demo.role();
            var current = ok(runtime.queries().summary(query(session), old.asset())).current();
            var diff = ok(runtime.versions().compare(query(session), old, current));
            var glyph = VersionDiff.content(diff, ignored -> fail("Unexpected link")).getFirst();
            assertTrue(glyph.left().contains("圆形袖章"));
            assertTrue(glyph.right().contains("菱形袖章"));
            assertTrue(ok(runtime.pending(runtime.session())).isEmpty());
            ok(runtime.close(session));
            var reopened = ok(runtime.open(null, session.project(), project)).session();
            assertEquals(Code.SESSION_INVALID, VersionSnapshot.load(runtime, query(session), old)
                    .toCompletableFuture().join().problem().code());
            assertEquals(frame, ok(VersionSnapshot.load(runtime, query(reopened), demo.frame())));
            assertEquals(page, ok(VersionSnapshot.load(runtime, query(reopened), demo.page())));
            assertEquals(2, ok(runtime.queries().summary(query(reopened), old.asset())).versionCount());
        }
    }
}
