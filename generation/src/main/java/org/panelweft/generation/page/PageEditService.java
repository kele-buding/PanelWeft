package org.panelweft.generation.page;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.Binding;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Kind;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Slot;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Unit;
import org.panelweft.api.Window;
import org.panelweft.api.Write;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

/**
 * B's page editing entry. It reads Core page/order facts, resumes Core drafts and calls the
 * formal savePage port. It never writes page tables or a second draft store.
 */
public final class PageEditService {
    private final AssetQueryService queries;
    private final StructureService structures;
    private final AssetCommandService commands;
    private final DraftService drafts;

    public PageEditService(AssetQueryService queries, StructureService structures,
                           AssetCommandService commands, DraftService drafts) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.structures = Objects.requireNonNull(structures, "structures");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
    }

    public CompletionStage<Result<PageEditing>> open(Location location) {
        Objects.requireNonNull(location, "location");
        if (location.view() != View.PAGE || location.session() == null) {
            return completed(PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                    "页稿入口必须提供 PAGE 视图和会话"));
        }
        Session session = location.session();
        Query query = new Query(session, UUID.randomUUID());
        CompletionStage<Result<Optional<Draft>>> read;
        if (location.draft() == null) {
            read = CompletableFuture.completedFuture(PageResults.ok(Optional.empty()));
        } else {
            try {
                read = drafts.read(query, location.draft());
                if (read == null) {
                    read = CompletableFuture.completedFuture(PageResults.failed(
                            org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取没有返回结果"));
                }
            } catch (RuntimeException failure) {
                read = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取失败"));
            }
        }
        return read.exceptionally(failure -> PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.copyFailure(result));
                    }
                    Optional<Draft> draft = result.value();
                    if (draft.isPresent()) {
                        return completed(resume(session, draft.get()));
                    }
                    return openWithoutDraft(location, query);
                });
    }

    private Result<PageEditing> resume(Session session, Draft draft) {
        if (draft.head().kind() != Kind.PAGE || !(draft.edit() instanceof PageEdit edit)) {
            return PageResults.failed(org.panelweft.api.Code.STATE_CONFLICT,
                    "该草稿不是页面编辑草稿");
        }
        try {
            PageLayoutModel.requireDraft(edit.layout());
        } catch (IllegalArgumentException invalid) {
            return PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                    "草稿页面布局无效");
        }
        PageDraftCoordinator coordinator = new PageDraftCoordinator(drafts, draft.head());
        return PageResults.ok(new PageEditing(session, edit.base(), edit.orderRevision(),
                edit.linkRevision(), edit.keepFrom(), edit.name(), edit.layout(), coordinator));
    }

    private CompletionStage<Result<PageEditing>> openWithoutDraft(Location location, Query query) {
        if (location.exact() != null || location.asset() != null) {
            AssetId asset = location.asset() != null ? location.asset()
                    : location.exact().asset();
            return latestPageDraft(query, asset).thenCompose(found -> {
                if (found.status() != Status.OK) {
                    return completed(PageResults.copyFailure(found));
                }
                if (found.value().isPresent()) {
                    return completed(resume(location.session(), found.value().get()));
                }
                return openExisting(location, query);
            });
        }
        CompletionStage<Result<Order>> ordered;
        try {
            ordered = structures.order(query, OrderKind.PAGES);
            if (ordered == null) {
                ordered = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "页序读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            ordered = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "页序读取失败"));
        }
        return ordered.thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.copyFailure(result);
            }
            Order order = result.value();
            if (order == null || order.kind() != OrderKind.PAGES) {
                return PageResults.failed(org.panelweft.api.Code.PERSISTENCE_ERROR,
                        "页序结果无效");
            }
            return PageResults.ok(new PageEditing(location.session(), null,
                    order.revision(), null, null, "",
                    PageLayoutModel.single(null),
                    new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()))));
        });
    }

    private CompletionStage<Result<Optional<Draft>>> latestPageDraft(Query query,
                                                                     AssetId asset) {
        CompletionStage<Result<Batch<DraftHead>>> listed;
        try {
            listed = drafts.list(new Window(query, 0, 100, null), asset);
            if (listed == null) {
                listed = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿列表没有返回结果"));
            }
        } catch (RuntimeException failure) {
            listed = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿列表读取失败"));
        }
        CompletionStage<Result<Batch<DraftHead>>> safe = listed.exceptionally(failure ->
                PageResults.failed(org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿列表读取失败"));
        return safe.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(PageResults.copyFailure(result));
            }
            Batch<DraftHead> batch = result.value();
            if (batch == null) {
                return completed(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿列表结果为空"));
            }
            List<DraftHead> heads = new ArrayList<>();
            for (DraftHead head : batch.items()) {
                if (head != null && head.kind() == Kind.PAGE) {
                    heads.add(head);
                }
            }
            heads.sort(Comparator.comparing(DraftHead::savedAt).reversed()
                    .thenComparing(head -> head.id().value().toString()));
            return readLatestPageDraft(query, heads, 0);
        });
    }

    private CompletionStage<Result<Optional<Draft>>> readLatestPageDraft(
            Query query, List<DraftHead> heads, int index) {
        if (index >= heads.size()) {
            return completed(PageResults.ok(Optional.empty()));
        }
        DraftId draftId = heads.get(index).id();
        CompletionStage<Result<Optional<Draft>>> read;
        try {
            read = drafts.read(query, draftId);
            if (read == null) {
                read = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            read = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取失败"));
        }
        return read.exceptionally(failure -> PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "草稿读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.copyFailure(result));
                    }
                    if (result.value().isEmpty()) {
                        return readLatestPageDraft(query, heads, index + 1);
                    }
                    Draft draft = result.value().get();
                    if (!(draft.edit() instanceof PageEdit)) {
                        return completed(PageResults.failed(
                                org.panelweft.api.Code.STATE_CONFLICT,
                                "最新页面草稿不是版式草稿"));
                    }
                    try {
                        PageLayoutModel.requireDraft(((PageEdit) draft.edit()).layout());
                    } catch (IllegalArgumentException invalid) {
                        return completed(PageResults.failed(
                                org.panelweft.api.Code.INVALID_ARGUMENT, "页面布局无效"));
                    }
                    return completed(PageResults.ok(Optional.of(draft)));
                });
    }

    private CompletionStage<Result<PageEditing>> openExisting(Location location, Query query) {
        if (location.exact() != null) {
            return loadExisting(location, query, location.exact());
        }
        CompletionStage<Result<org.panelweft.api.Summary>> summary;
        try {
            summary = queries.summary(query, location.asset());
            if (summary == null) {
                summary = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "页面摘要读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            summary = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "页面摘要读取失败"));
        }
        return summary.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return completed(PageResults.copyFailure(result));
            }
            var value = result.value();
            if (value == null || value.kind() != Kind.PAGE) {
                return completed(PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                        "目标不是页面"));
            }
            return loadExisting(location, query, value.current());
        });
    }

    private CompletionStage<Result<PageEditing>> loadExisting(Location location, Query query,
                                                               Ref pageRef) {
        CompletionStage<Result<Detail>> detail;
        try {
            detail = queries.detail(query, pageRef);
            if (detail == null) {
                detail = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "页面详情读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            detail = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "页面详情读取失败"));
        }
        return detail.thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.copyFailure(result);
            }
            Detail value = result.value();
            if (value == null || value.kind() != Kind.PAGE
                    || !(value.content() instanceof PageLayout layout)
                    || value.info().content() != Access.AVAILABLE
                    || !value.info().ability().readable()) {
                return PageResults.failed(org.panelweft.api.Code.RESOURCE_UNREADABLE,
                        "页面不可读或内容不是页面布局");
            }
            try {
                PageLayoutModel.requireDraft(layout);
            } catch (IllegalArgumentException invalid) {
                return PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                        "页面布局无效");
            }
            return PageResults.ok(new PageEditing(location.session(), value.info().ref(), null,
                    value.linkRevision(), null, value.name(), layout,
                    new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()))));
        });
    }

    public CompletionStage<Result<PageSaveOutcome>> save(PageEditing editing,
                                                          OperationId operationId, UUID step) {
        Objects.requireNonNull(editing, "editing");
        Objects.requireNonNull(operationId, "operationId");
        String name = editing.name().strip();
        if (name.isEmpty()) {
            return completed(PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                    "页名不能为空"));
        }
        try {
            PageLayoutModel.requireFormal(editing.layout());
        } catch (IllegalArgumentException invalid) {
            return completed(PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                    "正式页稿缺少槽位或已保存画格"));
        }
        Session session = editing.session();
        Query query = new Query(session, UUID.randomUUID());
        return validateFrames(editing.layout(), query).thenCompose(checked -> {
            if (checked.status() != Status.OK) {
                return completed(PageResults.copyFailure(checked));
            }
            PageEdit pageEdit;
            try {
                pageEdit = pageEdit(editing);
            } catch (RuntimeException invalid) {
                return completed(PageResults.failed(org.panelweft.api.Code.STATE_CONFLICT,
                        "页面保存基准不完整"));
            }
            DraftMark submitted = editing.drafts().submitMark();
            Write write = new Write(session, operationId, null, submitted, step);
            CompletionStage<Result<Receipt>> called;
            try {
                called = commands.savePage(write, pageEdit);
                if (called == null) {
                    called = CompletableFuture.completedFuture(PageResults.unknown(
                            "页面保存没有返回结果，保留原操作号"));
                }
            } catch (RuntimeException failure) {
                called = CompletableFuture.completedFuture(PageResults.unknown(
                        "页面保存结果不明，保留原操作号"));
            }
            return called.handle((result, failure) -> new SaveCall(result, failure))
                    .thenCompose(call -> {
                        if (call.failure() != null || call.result() == null) {
                            return completed(PageResults.unknown(
                                    "页面保存结果未确认，保留原操作号"));
                        }
                        Result<Receipt> result = call.result();
                        if (result.status() != Status.OK) {
                            return completed(PageResults.copyFailure(result));
                        }
                        Receipt receipt = result.value();
                        OpKey expected = new OpKey(session.project(), Action.SAVE_PAGE, operationId);
                        if (receipt == null || receipt.key() == null
                                || !receipt.key().equals(expected)) {
                            return completed(PageResults.unknown(
                                    "页面保存回执与本次操作不匹配，保留原操作号"));
                        }
                        editing.drafts().formalSaveSucceeded(submitted);
                        return completed(PageResults.ok(new PageSaveOutcome(receipt, submitted)));
                    });
        });
    }

    /** Build the immutable edit value for a draft put or a formal save from the current form. */
    public PageEdit pageEdit(PageEditing editing) {
        Objects.requireNonNull(editing, "editing");
        String name = editing.name().strip();
        return editing.base() == null
                ? new PageEdit(null, name, editing.layout(), editing.orderRevision(),
                editing.keepFrom(), null, null, null)
                : new PageEdit(editing.base(), name, editing.layout(), null,
                editing.keepFrom(), editing.linkRevision(), null, null);
    }

    /**
     * Bind a successful saved page back to the editor. The saved version is the authoritative
     * new base; edits made while the save was in flight keep their higher local sequence and stay
     * dirty. The caller must only invoke this after a verified OK receipt/outcome.
     */
    public CompletionStage<Result<PageEditing>> rebaseAfterSave(PageEditing current,
                                                                 PageSaveOutcome outcome) {
        Objects.requireNonNull(current, "current");
        Objects.requireNonNull(outcome, "outcome");
        Receipt receipt = outcome.receipt();
        if (receipt.key() == null
                || receipt.key().action() != Action.SAVE_PAGE
                || !receipt.key().project().equals(current.session().project())
                || !outcome.submitted().draft().equals(current.drafts().draftId())
                || receipt.versions().isEmpty()) {
            return completed(PageResults.failed(org.panelweft.api.Code.PERSISTENCE_ERROR,
                    "页面保存回执不能绑定当前编辑器"));
        }
        Binding primary = receipt.versions().getFirst();
        CompletionStage<Result<Detail>> detail;
        try {
            detail = queries.detail(new Query(current.session(), UUID.randomUUID()),
                    primary.saved());
            if (detail == null) {
                detail = CompletableFuture.completedFuture(PageResults.failed(
                        org.panelweft.api.Code.PERSISTENCE_ERROR, "保存后的页面读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            detail = CompletableFuture.completedFuture(PageResults.failed(
                    org.panelweft.api.Code.PERSISTENCE_ERROR, "保存后的页面读取失败"));
        }
        return detail.thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.copyFailure(result);
            }
            Detail value = result.value();
            if (value == null || value.kind() != Kind.PAGE
                    || !(value.content() instanceof PageLayout savedLayout)
                    || value.info().content() != Access.AVAILABLE
                    || !value.info().ability().readable()) {
                return PageResults.failed(org.panelweft.api.Code.RESOURCE_UNREADABLE,
                        "保存后的页面不可读或不是页面布局");
            }
            boolean newerLocalEdits = current.drafts().localSequence()
                    > outcome.submitted().sequence();
            String name = newerLocalEdits ? current.name() : value.name();
            PageLayout layout = newerLocalEdits ? current.layout() : savedLayout;
            try {
                PageLayoutModel.requireDraft(layout);
            } catch (IllegalArgumentException invalid) {
                return PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                        "保存后的页面布局无效");
            }
            return PageResults.ok(new PageEditing(current.session(), primary.saved(), null,
                    value.linkRevision(), newerLocalEdits ? current.keepFrom() : null, name, layout,
                    current.drafts()));
        });
    }

    /**
     * Reconcile a page save whose response was lost. The caller supplies the original operation
     * id and the draft marker it submitted; only a matching persisted OK receipt advances the
     * formal draft lower bound. Query failures, a missing record or an UNKNOWN inner result keep
     * the original attempt intact.
     */
    public CompletionStage<Result<PageSaveOutcome>> reconcileSaved(PageEditing editing,
                                                                    OperationId operationId,
                                                                    DraftMark submitted) {
        Objects.requireNonNull(editing, "editing");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(submitted, "submitted");
        if (!editing.drafts().draftId().equals(submitted.draft())) {
            return completed(PageResults.failed(org.panelweft.api.Code.INVALID_ARGUMENT,
                    "页面保存标记不属于当前草稿"));
        }
        OpKey expected = new OpKey(editing.session().project(), Action.SAVE_PAGE, operationId);
        Query query = new Query(editing.session(), UUID.randomUUID());
        CompletionStage<Result<Lookup>> lookup;
        try {
            lookup = commands.receipt(query, expected);
            if (lookup == null) {
                return completed(PageResults.unknown("回执查询没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.unknown("回执查询失败，保留原操作号"));
        }
        return lookup.handle((result, failure) -> new LookupCall(result, failure))
                .thenCompose(call -> {
                    if (call.failure() != null || call.result() == null
                            || call.result().status() != Status.OK
                            || call.result().value() == null) {
                        return completed(PageResults.unknown(
                                "回执查询失败或未找到，保留原操作号"));
                    }
                    Lookup found = call.result().value();
                    if (!expected.equals(found.key())) {
                        return completed(PageResults.unknown(
                                "回执查询返回了其他操作，保留原操作号"));
                    }
                    Result<Receipt> outcome = found.outcome();
                    if (outcome.status() == Status.UNKNOWN) {
                        return completed(PageResults.unknown(
                                "页面保存结果仍未决，保留原操作号"));
                    }
                    if (outcome.status() != Status.OK) {
                        return completed(PageResults.copyFailure(outcome));
                    }
                    Receipt receipt = outcome.value();
                    if (receipt == null || receipt.key() == null
                            || !receipt.key().equals(expected)) {
                        return completed(PageResults.unknown(
                                "页面保存回执与本次操作不匹配，保留原操作号"));
                    }
                    editing.drafts().formalSaveSucceeded(submitted);
                    return completed(PageResults.ok(new PageSaveOutcome(receipt, submitted)));
                });
    }

    private CompletionStage<Result<Unit>> validateFrames(PageLayout layout, Query query) {
        CompletionStage<Result<Unit>> checked = CompletableFuture.completedFuture(
                PageResults.ok(Unit.DONE));
        for (Slot slot : layout.slots()) {
            Ref frame = slot.frame();
            checked = checked.thenCompose(previous -> {
                if (previous.status() != Status.OK) {
                    return completed(PageResults.copyFailure(previous));
                }
                CompletionStage<Result<Detail>> detail;
                try {
                    detail = queries.detail(query, frame);
                    if (detail == null) {
                        detail = CompletableFuture.completedFuture(PageResults.failed(
                                org.panelweft.api.Code.PERSISTENCE_ERROR,
                                "画格详情读取没有返回结果"));
                    }
                } catch (RuntimeException failure) {
                    detail = CompletableFuture.completedFuture(PageResults.failed(
                            org.panelweft.api.Code.PERSISTENCE_ERROR, "画格详情读取失败"));
                }
                return detail.thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return PageResults.copyFailure(result);
                    }
                    Detail value = result.value();
                    if (value == null || value.kind() != Kind.FRAME
                            || value.info().content() != Access.AVAILABLE
                            || !value.info().ability().readable()) {
                        return PageResults.failed(org.panelweft.api.Code.RESOURCE_UNREADABLE,
                                "页稿引用的画格不可读");
                    }
                    return PageResults.ok(Unit.DONE);
                });
            });
        }
        return checked;
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }

    private record SaveCall(Result<Receipt> result, Throwable failure) {}

    private record LookupCall(Result<Lookup> result, Throwable failure) {}
}
