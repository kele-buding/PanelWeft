package org.panelweft.app;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Position;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.VersionId;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The same registrations used by the graphical launcher, without starting JavaFX in CI. */
class ViewRegistryTest {
    private final ViewRegistry registry = new ViewRegistry();
    private final StartViews pages = new StartViews(null, null);
    private final org.panelweft.ui.ToolPaneProvider tools = new EvidenceViews(null, null).panels().getFirst();

    @Test void jointRegistrationRequiresAllModuleRoutesInAdditionToFiveCoreViews() {
        var evidence = new EvidenceViews(null, null);
        assertEquals(java.util.Set.of(View.TRACE, View.IMPACT, View.PLAN, View.COMPARE, View.HISTORY), evidence.views());
        var error = assertThrows(IllegalArgumentException.class, () -> EvidenceViews.requireAllViews(List.of(evidence, pages)));
        assertTrue(error.getMessage().contains("LIBRARY"));
        assertTrue(error.getMessage().contains("CANDIDATE"));
    }

    @Test void planReusesOneTabAcrossStepFocusButNeverAcrossPlans() {
        var scope = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var id = UUID.randomUUID();
        var a = EvidenceViews.plan(scope, id, UUID.randomUUID());
        var b = EvidenceViews.plan(scope, id, UUID.randomUUID());
        assertTrue(ViewRegistry.sameTab(a, b));
        assertNotEquals(ViewRegistry.identity(a), ViewRegistry.identity(EvidenceViews.plan(scope, UUID.randomUUID(), null)));
    }

    @Test void sameTaskAndCandidateReuseTheReviewOnlyWithinTheVerifiedBinding() {
        var scope = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var task = new org.panelweft.api.TaskId(UUID.randomUUID());
        var plan = UUID.randomUUID();
        var step = UUID.randomUUID();
        for (var view : List.of(View.TASK, View.CANDIDATE)) {
            var candidate = view == View.TASK ? null : new org.panelweft.api.CandidateId(UUID.randomUUID());
            var bound = new Location(view, scope, null, null, null, null, null, null, task, candidate, plan, step);
            var plain = new Location(view, scope, null, null, null, null, null, null, task, candidate, null, null);
            assertTrue(ViewRegistry.sameTab(bound, plain));
            assertTrue(ViewRegistry.sameTab(plain, bound));
            assertFalse(ViewRegistry.sameTab(bound, new Location(view, scope, null, null, null, null,
                    null, null, task, candidate, plan, UUID.randomUUID())));
            assertFalse(ViewRegistry.sameTab(bound, new Location(view, scope, null, null, null, null,
                    null, null, task, candidate, UUID.randomUUID(), step)));
            assertFalse(ViewRegistry.sameTab(bound, new Location(view, scope, null, null, null, null,
                    null, null, task, new org.panelweft.api.CandidateId(UUID.randomUUID()), plan, step)));
        }
    }

    @Test void installsNavigationAndProvidersInOrderExactlyOnce() {
        var entries = new ArrayList<>(StartViews.navigation());
        registry.register(entries, List.of(tools), List.of(pages));
        entries.clear();
        assertEquals(List.of(StartViews.SETTINGS),
                registry.entries().stream().map(entry -> entry.destination(Optional.empty())).toList());
        for (var entry : registry.entries()) {
            assertTrue(entry.visible(Optional.empty()));
            var target = entry.destination(Optional.empty());
            assertSame(pages, registry.provider(target.view()));
            org.junit.jupiter.api.Assertions.assertFalse(registry.panes().getFirst().supports(target));
        }
        var opened = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var overview = StartViews.overview(opened);
        assertTrue(registry.panes().getFirst().supports(overview));
        assertSame(pages, registry.provider(overview.view()));
        assertNotEquals(ViewRegistry.identity(overview), ViewRegistry.identity(StartViews.HOME));
        assertNull(registry.provider(View.GENERATE));
        assertThrows(IllegalStateException.class,
                () -> registry.register(List.of(), List.of(), List.of()));
    }

    @Test void rejectsConflictingRoutesAndKeysWithoutPartialInstallation() {
        var entry = new StartViews.Entry(tools.key(), "重复标识", StartViews.HOME);
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(List.of(entry), List.of(tools), List.of(pages)));
        assertThrows(IllegalArgumentException.class,
                () -> registry.register(StartViews.navigation(), List.of(), List.of(pages, new StartViews(null, null))));
        registry.register(StartViews.navigation(), List.of(tools), List.of(pages));
        assertSame(pages, registry.provider(View.PROJECTS));
    }

    @Test void changingSlotReusesTabButChangingVersionOrSessionDoesNot() {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var version = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        var top = pageKey(session, version, Position.TOP);
        assertEquals(top, pageKey(session, version, Position.BOTTOM));
        var second = new Ref(version.asset(), new VersionId(UUID.randomUUID()));
        assertNotEquals(top, pageKey(session, second, Position.TOP));
        var reopened = new Session(session.project(), new SessionId(UUID.randomUUID()));
        assertNotEquals(top, pageKey(reopened, version, Position.TOP));
    }

    @Test void unsavedEditorsHaveDistinctDraftIdentity() {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        assertNotEquals(editorKey(session), editorKey(session));
    }

    @Test void boundEditorReusesTheAssetRouteAndOriginalDraftWithoutAliasingASecondAsset() {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var draft = editorKey(session);
        var id = new AssetId(UUID.randomUUID());
        var bound = new Location(View.EDIT, session, id, null, null, draft.draft(),
                null, null, null, null, null, null);
        var fromLibrary = new Location(View.EDIT, session, id, null, null, null,
                null, null, null, null, UUID.randomUUID(), UUID.randomUUID());
        assertTrue(ViewRegistry.sameTab(bound, fromLibrary));
        assertTrue(ViewRegistry.sameTab(bound, draft));
        assertNotEquals(ViewRegistry.identity(bound), ViewRegistry.identity(editorKey(session)));
    }

    @Test void comparisonDirectionIsPartOfTheTabIdentity() {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var a = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        var b = new Ref(a.asset(), new VersionId(UUID.randomUUID()));
        var forward = new Location(View.COMPARE, session, null, a, b, null, null, null, null, null, null, null);
        var reverse = new Location(View.COMPARE, session, null, b, a, null, null, null, null, null, null, null);
        assertNotEquals(ViewRegistry.identity(forward), ViewRegistry.identity(reverse));
    }

    private static Location pageKey(Session session, Ref version, Position slot) {
        return ViewRegistry.identity(new Location(View.PAGE, session, null, version, null, null,
                slot, null, null, null, null, null));
    }

    private static Location editorKey(Session session) {
        return ViewRegistry.identity(new Location(View.EDIT, session, null, null, null,
                new DraftId(UUID.randomUUID()), null, null, null, null, null, null));
    }
}
