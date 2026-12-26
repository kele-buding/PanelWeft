package org.panelweft.core;

import java.util.HashSet;
import org.panelweft.api.*;

import static org.panelweft.core.AssetRepository.validInput;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** A draft can be unfinished or based on a historical version, but may only refer to this project. */
final class DraftReferences {
    private DraftReferences() {}

    static boolean valid(Edit edit) {
        if (!version(DraftCodec.base(edit), DraftCodec.kind(edit))) return false;
        return switch (edit) {
            case AssetEdit a -> asset(a);
            case NovelEdit n -> {
                var locals = new HashSet<DraftId>();
                yield n.chapters().stream().allMatch(c -> locals.add(c.local()) && version(c.base(), Kind.CHAPTER))
                        && n.removed().stream().allMatch(id -> member(id, Kind.CHAPTER));
            }
            case ShotOrder order -> {
                var locals = new HashSet<DraftId>();
                yield version(order.filterScript(), Kind.SCRIPT)
                        && order.members().stream().allMatch(m -> locals.add(m.local()) && version(m.base(), Kind.SHOT)
                        && version(m.copiedFrom(), Kind.SHOT) && (m.edit() == null || asset(m.edit())))
                        && order.removed().stream().allMatch(r -> member(r.asset(), Kind.SHOT));
            }
            case PageOrder p -> p.members().stream().allMatch(id -> member(id, Kind.PAGE));
            case PageEdit p -> p.layout().slots().stream().allMatch(s -> version(s.frame(), Kind.FRAME));
            case Swap swap -> swap.selected().stream().allMatch(s -> version(s.original(), Kind.FRAME)
                    && version(s.replacement(), Kind.FRAME)) && swap.otherDecisions().stream()
                    .allMatch(d -> present(d.output()) && present(d.actual()) && present(d.target()));
        };
    }

    private static boolean asset(AssetEdit data) {
        boolean type = switch (data.kind()) {
            case CHARACTER, SCENE, PROP, SCRIPT, SHOT -> data.content() instanceof TextContent;
            case FRAME -> data.base() != null && data.content() instanceof ImageContent;
            default -> false;
        };
        return type && data.inputs().stream().allMatch(link -> present(link.input())
                && version(link.sourceNovel(), Kind.NOVEL));
    }

    private static boolean version(Ref ref, Kind kind) {
        return ref == null || validInput(ref, kind, true);
    }

    private static boolean present(Ref ref) {
        return !sql().query("SELECT 1 FROM asset_version WHERE id=? AND asset_id=?", row -> true,
                LinkRepository.id(ref), ref.asset().value().toString()).isEmpty();
    }

    private static boolean member(AssetId id, Kind kind) {
        return !sql().query("SELECT 1 FROM asset WHERE id=? AND kind=?", row -> true,
                id.value().toString(), kind.name()).isEmpty();
    }
}
