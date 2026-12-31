package org.panelweft.generation.page;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.Layout;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Slot;
import org.panelweft.api.VersionId;

import static org.junit.jupiter.api.Assertions.*;

class PageLayoutModelTest {
    private static Ref frame() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    @Test
    void singleAndStackedRequireTheExactFrozenPositions() {
        Ref first = frame();
        Ref second = frame();

        var single = PageLayoutModel.single(first);
        var stacked = PageLayoutModel.stacked(first, second);

        assertEquals(Layout.SINGLE, single.layout());
        assertEquals(List.of(new Slot(Position.FULL, first)), single.slots());
        assertEquals(List.of(new Slot(Position.TOP, first), new Slot(Position.BOTTOM, second)),
                stacked.slots());
        assertTrue(PageLayoutModel.complete(single));
        assertTrue(PageLayoutModel.complete(stacked));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.requireDraft(
                new PageLayout(Layout.SINGLE,
                        List.of(new Slot(Position.TOP, first)))));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.requireDraft(
                new PageLayout(Layout.STACKED, List.of(new Slot(Position.TOP, first)))));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.requireDraft(
                new PageLayout(Layout.STACKED, List.of(new Slot(Position.BOTTOM, first),
                        new Slot(Position.TOP, second)))));
    }

    @Test
    void draftSlotsMayBeEmptyButFormalSaveMustNotContainAnyMissingFrame() {
        Ref first = frame();
        var draft = PageLayoutModel.stacked(first, null);

        PageLayoutModel.requireDraft(draft);
        assertFalse(PageLayoutModel.complete(draft));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.requireFormal(draft));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.requireFormal(
                new PageLayout(Layout.SINGLE,
                        List.of(new Slot(Position.FULL, null)))));
        assertTrue(PageLayoutModel.complete(PageLayoutModel.stacked(first, frame())));
    }

    @Test
    void selectingAFrameChangesOnlyTheNamedSlot() {
        Ref first = frame();
        Ref second = frame();
        Ref replacement = frame();
        var stacked = PageLayoutModel.stacked(first, second);

        var changed = PageLayoutModel.selectFrame(stacked, Position.TOP, replacement);

        assertEquals(List.of(new Slot(Position.TOP, replacement),
                new Slot(Position.BOTTOM, second)), changed.slots());
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.selectFrame(
                stacked, Position.FULL, replacement));
    }

    @Test
    void layoutSwitchRequiresExplicitPlacementOrConfirmedOriginalSlot() {
        Ref first = frame();
        Ref second = frame();
        Ref replacement = frame();
        var single = PageLayoutModel.single(first);

        var expanded = PageLayoutModel.switchLayout(single, Layout.STACKED, Position.BOTTOM,
                replacement);
        assertEquals(List.of(new Slot(Position.TOP, replacement),
                new Slot(Position.BOTTOM, first)), expanded.slots());
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.switchLayout(
                single, Layout.STACKED, Position.FULL, replacement));

        var emptyStack = PageLayoutModel.stacked(null, null);
        var shrunk = PageLayoutModel.switchLayout(emptyStack, Layout.SINGLE, Position.TOP, null);
        assertEquals(Layout.SINGLE, shrunk.layout());
        assertNull(shrunk.slots().getFirst().frame());

        var full = PageLayoutModel.stacked(first, second);
        assertEquals(PageLayoutModel.single(first),
                PageLayoutModel.switchLayout(full, Layout.SINGLE, Position.TOP, null));
        assertEquals(PageLayoutModel.single(second),
                PageLayoutModel.switchLayout(full, Layout.SINGLE, Position.BOTTOM, null));
        assertThrows(IllegalArgumentException.class, () ->
                PageLayoutModel.switchLayout(full, Layout.SINGLE, null, null));
        assertThrows(IllegalArgumentException.class, () -> PageLayoutModel.switchLayout(
                single, Layout.SINGLE, Position.TOP, null));
    }
}
