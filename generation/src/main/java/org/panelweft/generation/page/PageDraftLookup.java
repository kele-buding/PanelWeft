package org.panelweft.generation.page;

import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.AssetId;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.Kind;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.Window;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Kind.PAGE covers three different editors. Only a matching body can own an editor's DraftId. */
final class PageDraftLookup {
    private static final Comparator<DraftHead> NEWEST = Comparator.comparing(DraftHead::savedAt)
            .reversed().thenComparing(head -> head.id().value().toString());

    private PageDraftLookup() {}

    static CompletionStage<Result<Draft>> read(DraftService drafts, Query query, DraftId id,
                                                AssetId asset, Class<? extends Edit> type) {
        return readChecked(drafts, query, id, asset, null).thenApply(result -> {
            if (result.status() != Status.OK || type.isInstance(result.value().edit())) return result;
            String name = type == Swap.class ? "换图" : type == PageOrder.class ? "页序" : "页面版式";
            return PageResults.failed(Code.STATE_CONFLICT, "指定草稿不是" + name + "草稿");
        });
    }

    static CompletionStage<Result<Optional<Draft>>> latest(DraftService drafts, Query query,
            AssetId asset, Class<? extends Edit> type) {
        return latest(drafts, query, asset, type, null);
    }

    static CompletionStage<Result<Optional<Draft>>> latest(DraftService drafts, Query query,
            AssetId asset, Class<? extends Edit> type, Ref exactBase) {
        return PageBatches.scan(query, first -> scan(drafts, first, asset, type, exactBase));
    }

    private static CompletionStage<Result<Optional<Draft>>> scan(DraftService drafts, Window window,
            AssetId asset, Class<? extends Edit> type, Ref exactBase) {
        return PageBatches.read(window, w -> drafts.list(w, asset), "草稿列表读取失败").thenCompose(list -> {
            if (list.status() != Status.OK) return completedFuture(PageResults.copyFailure(list));
            var batch = list.value();
            CompletionStage<Result<Optional<Draft>>> match = completedFuture(PageResults.ok(Optional.empty()));
            for (DraftHead head : batch.items().stream().sorted(NEWEST).toList()) {
                if (head.kind() != Kind.PAGE || type == PageOrder.class && head.base() != null
                        || asset != null && (head.base() == null || !asset.equals(head.base().asset()))
                        || exactBase != null && !exactBase.equals(head.base())) continue;
                match = match.thenCompose(found -> {
                    if (found.status() != Status.OK || found.value().isPresent()) return completedFuture(found);
                    return readChecked(drafts, window.query(), head.id(), asset, head).thenApply(result -> {
                        if (result.status() != Status.OK) return PageResults.copyFailure(result);
                        return PageResults.ok(Optional.of(result.value()).filter(d -> type.isInstance(d.edit())));
                    });
                });
            }
            if (batch.nextOffset() == null) return match;
            return match.thenComposeAsync(found -> found.status() != Status.OK || found.value().isPresent()
                    ? completedFuture(found)
                    : scan(drafts, PageBatches.next(window, batch), asset, type, exactBase));
        });
    }

    private static CompletionStage<Result<Draft>> readChecked(DraftService drafts, Query query,
            DraftId id, AssetId asset, DraftHead listed) {
        return PageBatches.safe(() -> drafts.read(query, id), "草稿读取失败").thenApply(result -> {
            if (result.status() != Status.OK) return PageResults.copyFailure(result);
            Draft draft = result.value().orElse(null);
            if (listed != null && (draft == null || !listed.equals(draft.head()))) {
                return PageResults.failed(Code.STALE_QUERY, "草稿已变化，请重新读取");
            }
            if (draft == null) return PageResults.failed(Code.INVALID_ARGUMENT, "指定草稿不存在");
            Ref base = switch (draft.edit()) {
                case Swap swap -> swap.page();
                case PageEdit page -> page.base();
                default -> null;
            };
            DraftHead head = draft.head();
            if (!head.id().equals(id) || head.kind() != Kind.PAGE
                    || !(draft.edit() instanceof PageEdit || draft.edit() instanceof Swap
                    || draft.edit() instanceof PageOrder)
                    || !Objects.equals(base, head.base())
                    || asset != null && (base == null || !asset.equals(base.asset()))) {
                return PageResults.failed(Code.STATE_CONFLICT, "草稿身份、类型或页面基准不匹配");
            }
            return PageResults.ok(draft);
        });
    }
}
