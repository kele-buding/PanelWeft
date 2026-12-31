package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.panelweft.api.Layout;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Slot;

/**
 * Pure page-layout rules shared by the editor and the page preview. Formal pages contain exactly
 * one FULL slot for SINGLE, or ordered TOP/BOTTOM slots for STACKED. Drafts may temporarily have
 * a null slot frame, but no frame is inferred from a different position.
 */
public final class PageLayoutModel {
    private PageLayoutModel() {}

    public static PageLayout single(Ref frame) {
        return new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, frame)));
    }

    public static PageLayout stacked(Ref top, Ref bottom) {
        return new PageLayout(Layout.STACKED, List.of(
                new Slot(Position.TOP, top), new Slot(Position.BOTTOM, bottom)));
    }

    public static PageLayout selectFrame(PageLayout layout, Position position, Ref frame) {
        requireDraft(layout);
        Objects.requireNonNull(position, "position");
        List<Slot> slots = new ArrayList<>(layout.slots());
        for (int index = 0; index < slots.size(); index++) {
            Slot slot = slots.get(index);
            if (slot.position() == position) {
                slots.set(index, new Slot(position, frame));
                return new PageLayout(layout.layout(), slots);
            }
        }
        throw new IllegalArgumentException("position is not part of this layout: " + position);
    }

    /** Position means destination on expansion, explicitly confirmed source on reduction. */
    public static PageLayout switchLayout(PageLayout current, Layout target, Position position,
                                          Ref otherFrame) {
        requireDraft(current);
        Objects.requireNonNull(target, "target");
        if (target == current.layout()) throw new IllegalArgumentException("版式未改变");
        if (position != Position.TOP && position != Position.BOTTOM) {
            throw new IllegalArgumentException("请明确选择上格或下格");
        }
        if (target == Layout.SINGLE) {
            return single(current.slots().get(position == Position.TOP ? 0 : 1).frame());
        }
        Ref retained = current.slots().getFirst().frame();
        return position == Position.TOP ? stacked(retained, otherFrame) : stacked(otherFrame, retained);
    }

    public static boolean complete(PageLayout layout) {
        try {
            requireFormal(layout);
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static void requireDraft(PageLayout layout) {
        Objects.requireNonNull(layout, "layout");
        List<Slot> slots = layout.slots();
        if (layout.layout() == Layout.SINGLE) {
            if (slots.size() != 1 || slots.getFirst().position() != Position.FULL) {
                throw new IllegalArgumentException("SINGLE layout requires exactly one FULL slot");
            }
            return;
        }
        if (slots.size() != 2 || slots.get(0).position() != Position.TOP
                || slots.get(1).position() != Position.BOTTOM) {
            throw new IllegalArgumentException("STACKED layout requires ordered TOP and BOTTOM slots");
        }
    }

    public static void requireFormal(PageLayout layout) {
        requireDraft(layout);
        if (layout.slots().stream().anyMatch(slot -> slot.frame() == null)) {
            throw new IllegalArgumentException("正式页稿的每个槽位都必须有已保存画格版本");
        }
    }
}
