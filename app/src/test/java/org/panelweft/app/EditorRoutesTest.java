package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.panelweft.api.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class EditorRoutesTest {
    private final Session session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final AssetId asset = new AssetId(randomUUID());
    private final Ref v1 = new Ref(asset, new VersionId(randomUUID()));
    private final Ref v2 = new Ref(asset, new VersionId(randomUUID()));

    private static Location live(Session scope, AssetId id, DraftId draft) {
        return new Location(View.EDIT, scope, id, null, null, draft, null, null, null, null, null, null);
    }

    @ParameterizedTest
    @EnumSource(value = Kind.class, names = {"CHARACTER", "SCENE", "PROP", "NOVEL"})
    void currentAndExactShareOneVerifiedWritableBase(Kind kind) {
        var unresolved = live(session, asset, null);
        var direct = EvidenceViews.at(View.EDIT, session, v2);
        assertFalse(ViewRegistry.sameTab(unresolved, direct), "Do not guess a current version");
        var live = EditorRoutes.resolve(unresolved, kind, v2);
        assertEquals(EditorRoutes.resolve(direct, kind, v2), live);
        assertTrue(EditorRoutes.matchesVersion(direct, v2, false, live));
        assertTrue(EditorRoutes.matchesVersion(unresolved, v2, false, live), "After first binding");
        assertFalse(EditorRoutes.matchesVersion(unresolved, null, false, live));
        assertFalse(EditorRoutes.matchesVersion(unresolved, v1, false, live));
        assertFalse(EditorRoutes.matchesVersion(direct, v2, true, live), "Pinned version became current again");
        var previous = EditorRoutes.resolve(EvidenceViews.at(View.EDIT, session, v1), kind, v2);
        assertTrue(previous.historical());
        assertFalse(EditorRoutes.matchesVersion(direct, v2, false, previous));
        assertFalse(EditorRoutes.matchesVersion(previous.location(), v1, false, previous), "Dirty older base");
        assertTrue(EditorRoutes.matchesVersion(previous.location(), v1, true, previous));
        assertFalse(EditorRoutes.matchesVersion(direct, v2, true, previous));
    }

    @Test void plansDraftsAndSessionsStayIndependent() {
        var direct = EvidenceViews.at(View.EDIT, session, v2);
        var target = EditorRoutes.resolve(direct, Kind.NOVEL, v2);
        var first = live(session, asset, new DraftId(randomUUID()));
        var second = live(session, asset, new DraftId(randomUUID()));
        assertFalse(ViewRegistry.sameTab(first, second));
        assertFalse(EditorRoutes.matchesVersion(first, v2, false, target));
        var plan = new Location(View.EDIT, session, asset, v2, null, null, null, null,
                null, null, randomUUID(), randomUUID());
        assertFalse(EditorRoutes.matchesVersion(plan, v2, false, target));
        for (var other : List.of(new Session(session.project(), new SessionId(randomUUID())),
                new Session(new ProjectId(randomUUID()), session.id()))) {
            assertFalse(EditorRoutes.matchesVersion(live(other, asset, null), v2, false, target));
        }
    }

    @Test void oneManagerPerSessionAndReadOnlySnapshotForUnsupportedEditors() {
        var manager = EvidenceViews.at(View.LIBRARY, session, null);
        var exact = EvidenceViews.at(View.EDIT, session, v1);
        for (var kind : List.of(Kind.FRAME, Kind.IMAGE)) {
            var preview = EditorRoutes.resolve(exact, kind, v1).location();
            assertEquals(v1, preview.exact());
            assertTrue(ViewRegistry.sameTab(manager, preview));
            assertEquals(View.HISTORY, EditorRoutes.resolve(exact, kind, v2).location().view());
        }
        for (var kind : List.of(Kind.CHAPTER, Kind.PAGE)) {
            assertEquals(EvidenceViews.at(View.HISTORY, session, v1), EditorRoutes.resolve(exact, kind, v1).location());
        }
        for (var kind : List.of(Kind.SCRIPT, Kind.SHOT)) {
            assertEquals(View.EDIT, EditorRoutes.resolve(exact, kind, v1).location().view(),
                    "A's D5~D6 editors own SCRIPT/SHOT routes");
        }
        var other = new Session(session.project(), new SessionId(randomUUID()));
        assertFalse(ViewRegistry.sameTab(manager, EvidenceViews.at(View.LIBRARY, other, v1)));
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    @Test void switchingTheRealCurrentPointerRevalidatesEveryEntry(@TempDir Path root) {
        try (var runtime = new ProjectRuntime(root.resolve("local"), List.of())) {
            var story = SampleProject.seed(runtime, root.resolve("sample"), false);
            var id = story.role().asset();
            var current = live(story.session(), id, null);
            var pinned = EvidenceViews.at(View.EDIT, story.session(), story.role());
            var saved = ok(EditorRoutes.resolve(runtime, current));
            assertNotEquals(story.role(), saved.location().exact());
            assertTrue(ok(EditorRoutes.resolve(runtime, pinned)).historical());
            var write = new Write(story.session(), new OperationId(randomUUID()), null, null, null);
            ok(runtime.versions().switchTo(write, saved.location().exact(), story.role()));
            assertEquals(pinned, ok(EditorRoutes.resolve(runtime, current)).location());
            assertFalse(ok(EditorRoutes.resolve(runtime, pinned)).historical());
            assertTrue(ok(EditorRoutes.resolve(runtime, saved.location())).historical());
            var base = ok(runtime.queries().detail(new Query(story.session(), randomUUID()), story.role()));
            var mark = new DraftMark(new DraftId(randomUUID()), 3);
            ok(runtime.drafts().put(story.session(), mark, new AssetEdit(base.kind(), story.role(), base.linkRevision(),
                    base.name(), base.content(), base.effective(), null, null, null)));
            assertNull(RouteChecks.check(runtime, live(story.session(), id, mark.draft())).toCompletableFuture().join());
            assertEquals(Code.STATE_CONFLICT, RouteChecks.check(runtime,
                    live(story.session(), story.frame().asset(), mark.draft())).toCompletableFuture().join());
        }
    }
}
