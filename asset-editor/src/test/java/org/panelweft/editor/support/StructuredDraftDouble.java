package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Swap;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import org.panelweft.editor.service.EditorResults;

/** In-memory draft service supporting every Edit variant A uses in D3/D4 tests. */
public final class StructuredDraftDouble implements DraftService {
    private final Map<DraftId, Draft> stored = new LinkedHashMap<>();
    private final Map<DraftId, Long> through = new LinkedHashMap<>();
    private final Deque<Code> faults = new ArrayDeque<>();
    public final List<DraftMark> putMarks = new ArrayList<>();
    public final List<Edit> putEdits = new ArrayList<>();
    public int discardCount;

    public void failNextPut(Code code) { faults.add(code); }

    @Override
    public CompletionStage<Result<Batch<DraftHead>>> list(Window window, org.panelweft.api.AssetId asset) {
        var heads = new ArrayList<DraftHead>();
        for (Draft draft : stored.values()) {
            if (asset == null || (draft.head().base() != null && draft.head().base().asset().equals(asset))) {
                heads.add(draft.head());
            }
        }
        return done(EditorResults.ok(new Batch<>(window.query(), heads, null, 1)));
    }

    @Override
    public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
        return done(EditorResults.ok(Optional.ofNullable(stored.get(id))));
    }

    @Override
    public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
        putMarks.add(mark);
        putEdits.add(edit);
        if (!faults.isEmpty()) {
            Code code = faults.poll();
            return done(EditorResults.failed(code, code.name()));
        }
        // DraftService stores the image hold, never a session-scoped preparation.
        if (edit instanceof AssetEdit asset && asset.kind() == Kind.FRAME && asset.preparation() != null) {
            edit = new AssetEdit(asset.kind(), asset.base(), asset.baseLinkRevision(), asset.name(),
                    asset.content(), asset.inputs(), null, asset.sourceNote(), asset.changeNote());
        }
        long floor = through.getOrDefault(mark.draft(), -1L);
        if (mark.sequence() <= floor) return done(EditorResults.failed(Code.STATE_CONFLICT, "草稿序号已退休"));
        Draft existing = stored.get(mark.draft());
        if (existing != null) {
            long current = existing.head().sequence();
            if (current == mark.sequence()) {
                if (!existing.edit().equals(edit)) {
                    return done(EditorResults.failed(Code.STATE_CONFLICT, "同序异内容"));
                }
                return done(EditorResults.ok(existing.head()));
            }
            if (current > mark.sequence()) {
                return done(EditorResults.failed(Code.STATE_CONFLICT, "旧序草稿"));
            }
        }
        DraftHead head = new DraftHead(mark.draft(), mark.sequence(), kindOf(edit), baseOf(edit), Instant.now());
        stored.put(mark.draft(), new Draft(head, edit));
        return done(EditorResults.ok(head));
    }

    @Override
    public CompletionStage<Result<Unit>> discard(Session session, DraftMark mark) {
        discardCount++;
        long floor = Math.max(through.getOrDefault(mark.draft(), -1L), mark.sequence());
        through.put(mark.draft(), floor);
        Draft existing = stored.get(mark.draft());
        if (existing != null && existing.head().sequence() <= mark.sequence()) stored.remove(mark.draft());
        return done(EditorResults.ok(Unit.DONE));
    }

    public Draft stored(DraftId id) { return stored.get(id); }
    public boolean hasDraft(DraftId id) { return stored.containsKey(id); }

    /** Test hook to model a concurrent/external writer that left same-sequence different content. */
    public void forceStore(Draft draft) {
        stored.put(draft.head().id(), draft);
    }

    private static Kind kindOf(Edit edit) {
        return switch (edit) {
            case AssetEdit asset -> asset.kind();
            case NovelEdit ignored -> Kind.NOVEL;
            case ShotOrder ignored -> Kind.SHOT;
            case PageOrder ignored -> Kind.PAGE;
            case PageEdit ignored -> Kind.PAGE;
            case Swap ignored -> Kind.PAGE;
        };
    }

    private static org.panelweft.api.Ref baseOf(Edit edit) {
        return switch (edit) {
            case AssetEdit asset -> asset.base();
            case NovelEdit novel -> novel.base();
            case ShotOrder ignored -> null;
            case PageOrder ignored -> null;
            case PageEdit page -> page.base();
            case Swap swap -> null;
        };
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
