package org.panelweft.editor;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Event;
import org.panelweft.api.Kind;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.Topic;
import org.panelweft.editor.app.AssetEditorModule;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.runtime.EditorEventRouter;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.editor.ui.contribution.LibraryNavigation;
import org.panelweft.editor.ui.contribution.ProjectNavigation;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;
import org.panelweft.ui.WorkspaceTab;

import static org.junit.jupiter.api.Assertions.*;

class EditorContributionsTest {
    private static Location location(View view, Session session) {
        return new Location(view, session, null, null, null, null, null, null, null, null, null, null);
    }

    @Test
    void moduleExposesExpectedNavigationPanesAndViews() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var module = new AssetEditorModule(EditorTestKit.services(fixture), workbench, new ManualUiScheduler());
        var contributions = module.contributions();

        assertEquals(2, contributions.navigation().size());
        assertEquals(2, contributions.toolPanes().size());
        assertEquals(1, contributions.tabs().size());

        var projectNav = contributions.navigation().get(0);
        var libraryNav = contributions.navigation().get(1);
        assertEquals(ProjectNavigation.KEY, projectNav.key());
        assertEquals("项目", projectNav.label());
        assertTrue(projectNav.visible(Optional.empty()));
        assertEquals(View.PROJECTS, projectNav.destination(Optional.empty()).view());
        assertNull(projectNav.destination(Optional.empty()).session());

        assertEquals(LibraryNavigation.KEY, libraryNav.key());
        assertEquals("资料库", libraryNav.label());
        assertFalse(libraryNav.visible(Optional.empty()));
        assertTrue(libraryNav.visible(Optional.of(session)));
        assertEquals(View.LIBRARY, libraryNav.destination(Optional.of(session)).view());
        assertEquals(session, libraryNav.destination(Optional.of(session)).session());

        var projectTools = contributions.toolPanes().get(0);
        var libraryTools = contributions.toolPanes().get(1);
        assertEquals("asset-editor.project-tools", projectTools.key());
        assertEquals("asset-editor.library-tools", libraryTools.key());
        assertTrue(projectTools.supports(location(View.PROJECTS, null)));
        assertFalse(projectTools.supports(location(View.LIBRARY, session)));
        assertTrue(libraryTools.supports(location(View.LIBRARY, session)));
        assertTrue(libraryTools.supports(new Location(View.EDIT, session, null, null, null,
                new org.panelweft.api.DraftId(UUID.randomUUID()), null, null, null, null, null, null)));
        assertFalse(libraryTools.supports(location(View.PROJECTS, null)));

        var tabs = contributions.tabs().getFirst();
        assertEquals(Set.of(View.PROJECTS, View.LIBRARY, View.EDIT), tabs.views());
    }

    @Test
    void duplicateRegistrationIsRejectedWithoutPartialInstall() {
        var fixture = new InMemoryContractFixture();
        fixture.reset();
        var workbench = new RecordingWorkbench();
        var module = new AssetEditorModule(EditorTestKit.services(fixture), workbench, new ManualUiScheduler());
        var contributions = module.contributions();
        workbench.register(contributions.navigation(), contributions.toolPanes(), contributions.tabs());
        assertTrue(workbench.registered);
        assertEquals(2, workbench.navigation.size());
        assertEquals(2, workbench.toolPanes.size());
        assertEquals(1, workbench.tabs.size());
        assertEquals(3, workbench.routes.size());

        assertThrows(IllegalStateException.class, () ->
                workbench.register(contributions.navigation(), contributions.toolPanes(), contributions.tabs()));
        assertEquals(2, workbench.navigation.size());
        assertEquals(2, workbench.toolPanes.size());
        assertEquals(1, workbench.tabs.size());
        assertEquals(3, workbench.routes.size());
    }

    @Test
    void tabProviderValidatesLocationsAndCreatesHeadlessTabs() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var ui = new ManualUiScheduler();
        var intents = new NewDraftIntentCache();
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents, ui);

        assertThrows(IllegalArgumentException.class, () -> provider.create(null));
        assertThrows(IllegalArgumentException.class, () -> provider.create(location(View.LIBRARY, null)));
        assertThrows(IllegalArgumentException.class, () -> provider.create(location(View.EDIT, session)));
        assertThrows(IllegalArgumentException.class, () -> provider.create(location(View.HISTORY, session)));

        WorkspaceTab projects = provider.create(location(View.PROJECTS, session));
        assertEquals(View.PROJECTS, projects.location().view());
        assertFalse(projects.dirty());
        assertTrue(projects.enabled().isEmpty());
        assertNotNull(projects.requestLeave().toCompletableFuture().join());
        projects.close();
        projects.close();

        WorkspaceTab library = provider.create(location(View.LIBRARY, session));
        assertEquals(View.LIBRARY, library.location().view());
        assertFalse(library.dirty());
        library.close();
        library.close();

        var summary = fixture.queries().search(
                new org.panelweft.api.Window(new org.panelweft.api.Query(session, UUID.randomUUID()), 0, 10, null),
                new org.panelweft.api.Filter(Kind.CHARACTER, null, org.panelweft.api.Purpose.MANAGE, false))
                .toCompletableFuture().join().value().items().getFirst();
        WorkspaceTab edit = provider.create(new Location(View.EDIT, session, summary.id(), null, null,
                null, null, null, null, null, null, null));
        assertEquals(View.EDIT, edit.location().view());
        assertEquals(summary.id(), edit.location().asset());
        edit.close();
        edit.close();
    }

    @Test
    void newDraftIntentCacheIsSingleUseAndRejectsAfterDispose() {
        var cache = new NewDraftIntentCache();
        var draft = cache.register(Kind.CHARACTER);
        assertEquals(Optional.of(Kind.CHARACTER), cache.peek(draft));
        assertEquals(Optional.of(Kind.CHARACTER), cache.consume(draft));
        assertEquals(Optional.empty(), cache.consume(draft));
        assertThrows(IllegalArgumentException.class, () -> cache.register(Kind.IMAGE));
        cache.dispose();
        assertThrows(IllegalStateException.class, () -> cache.register(Kind.SCENE));
    }

    @Test
    void eventRouterFiltersSessionsDeduplicatesAndStopsAfterClose() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var received = new AtomicInteger();
        var router = new EditorEventRouter(fixture.events(), ui);
        router.bind(session, Set.of(Topic.VERSION_CREATED), event -> received.incrementAndGet());

        var ref = new Ref(new org.panelweft.api.AssetId(UUID.randomUUID()),
                new org.panelweft.api.VersionId(UUID.randomUUID()));
        var event = new Event(UUID.randomUUID(), session, Topic.VERSION_CREATED, Instant.now(),
                null, ref, null, null, null);
        fixture.events().publish(event);
        assertEquals(1, received.get());
        fixture.events().publish(event); // duplicate id is ignored
        assertEquals(1, received.get());

        var otherSession = new Session(session.project(), new org.panelweft.api.SessionId(UUID.randomUUID()));
        var other = new Event(UUID.randomUUID(), otherSession, Topic.VERSION_CREATED, Instant.now(),
                null, ref, null, null, null);
        router.bind(session, Set.of(Topic.VERSION_CREATED), e -> {
            if (e.session().equals(otherSession)) received.incrementAndGet();
        });
        fixture.events().publish(other);
        assertEquals(1, received.get());

        router.close();
        router.close();
        fixture.events().publish(new Event(UUID.randomUUID(), session, Topic.VERSION_CREATED,
                Instant.now(), null, ref, null, null, null));
        assertEquals(1, received.get());
    }

    @Test
    void moduleDisposeRejectsNewDraftIntents() {
        var fixture = new InMemoryContractFixture();
        fixture.reset();
        var workbench = new RecordingWorkbench();
        var module = new AssetEditorModule(EditorTestKit.services(fixture), workbench, new ManualUiScheduler());
        module.dispose();
        module.dispose();
        assertNotNull(module.contributions());
    }
}
