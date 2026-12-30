package org.panelweft.generation.page;

import java.lang.reflect.Proxy;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftService;
import org.panelweft.api.Position;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;
import org.panelweft.api.VersionId;

import static org.junit.jupiter.api.Assertions.*;

class PageEditHistoryTest {
    private static final Session SESSION = new Session(new ProjectId(UUID.randomUUID()),
            new SessionId(UUID.randomUUID()));

    private static PageDraftCoordinator coordinator() {
        DraftService drafts = (DraftService) Proxy.newProxyInstance(
                DraftService.class.getClassLoader(), new Class<?>[]{DraftService.class},
                (proxy, method, args) -> {
                    throw new UnsupportedOperationException(method.getName());
                });
        return new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()));
    }

    private static PageEditing original(PageDraftCoordinator coordinator) {
        return new PageEditing(SESSION, null, 5L, null, null, "第一页",
                PageLayoutModel.single(null), coordinator);
    }

    @Test
    void undoAndRedoRestoreEditableContent() {
        var coordinator = coordinator();
        var original = original(coordinator);
        var renamed = original.withName("第二页");
        var stacked = renamed.withLayout(PageLayoutModel.stacked(null, null), Position.TOP);
        var history = new PageEditHistory();
        history.remember(original);
        history.remember(renamed);

        var undone = history.undo(stacked).orElseThrow();
        assertEquals("第二页", undone.name());
        assertEquals(PageLayoutModel.single(null), undone.layout());
        assertEquals(5L, undone.orderRevision());
        assertTrue(history.canRedo());

        var redone = history.redo(undone).orElseThrow();
        assertEquals("第二页", redone.name());
        assertEquals(PageLayoutModel.stacked(null, null), redone.layout());
        assertFalse(history.canRedo());
    }

    @Test
    void undoAfterSaveUsesTheLatestSavedBasis() {
        var coordinator = coordinator();
        var original = original(coordinator);
        var renamed = original.withName("第二页");
        var saved = new PageEditing(SESSION, pageRef(), null, 9L, null, "第二页",
                original.layout(), coordinator);
        var history = new PageEditHistory();
        history.remember(original);

        var undone = history.undo(saved).orElseThrow();

        assertEquals("第一页", undone.name());
        assertEquals(saved.base(), undone.base());
        assertEquals(9L, undone.linkRevision());
        assertNull(undone.orderRevision());
        assertSame(coordinator, undone.drafts());
        assertNotEquals(renamed, undone);
    }

    @Test
    void aNewEditClearsRedoAndEmptyHistoryReturnsEmpty() {
        var coordinator = coordinator();
        var original = original(coordinator);
        var history = new PageEditHistory();
        assertTrue(history.undo(original).isEmpty());
        assertTrue(history.redo(original).isEmpty());
        history.remember(original);
        var afterUndo = history.undo(original.withName("第二页")).orElseThrow();
        assertTrue(history.canRedo());

        history.remember(afterUndo);

        assertFalse(history.canRedo());
        assertTrue(history.canUndo());
    }

    private static Ref pageRef() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }
}
