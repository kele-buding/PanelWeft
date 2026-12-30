package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Action;
import org.panelweft.api.AssetId;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftHead;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Kind;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Window;
import org.panelweft.api.Write;

/**
 * B-side page-order editing over frozen StructureService and DraftService ports. It stages only a
 * complete PageOrder with a stable DraftId and monotonically increasing sequence, then submits the
 * same PageOrder and the same DraftMark. It never creates or edits a page version.
 */
public final class PageOrderService {
    private final StructureService structures;
    private final DraftService drafts;

    public PageOrderService(StructureService structures, DraftService drafts) {
        this.structures = Objects.requireNonNull(structures, "structures");
        this.drafts = Objects.requireNonNull(drafts, "drafts");
    }

    public CompletionStage<Result<PageOrderEditing>> open(Session session) {
        Objects.requireNonNull(session, "session");
        return order(session).thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.<PageOrderEditing>copyFailure(result);
            }
            Order order = result.value();
            PageDraftCoordinator coordinator = new PageDraftCoordinator(drafts,
                    new DraftId(UUID.randomUUID()));
            return PageResults.ok(new PageOrderEditing(session, order.revision(), order.members(),
                    order.members(), coordinator, -1, -1));
        });
    }

    public CompletionStage<Result<PageOrderEditing>> restore(Session session, DraftId draftId) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(draftId, "draftId");
        CompletionStage<Result<Optional<Draft>>> read;
        try {
            read = drafts.read(new Query(session, UUID.randomUUID()), draftId);
            if (read == null) {
                read = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            read = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页序草稿读取失败"));
        }
        return read.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿读取失败"))
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return PageResults.<PageOrderEditing>copyFailure(result);
                    }
                    Optional<Draft> found = result.value();
                    if (found == null || found.isEmpty()) {
                        return PageResults.failed(Code.INVALID_ARGUMENT, "页序草稿不存在");
                    }
                    Draft draft = found.get();
                    if (!draftId.equals(draft.head().id())
                            || !(draft.edit() instanceof PageOrder order)) {
                        return PageResults.failed(Code.INVALID_ARGUMENT, "该草稿不是完整页序稿");
                    }
                    PageDraftCoordinator coordinator = new PageDraftCoordinator(drafts,
                            draft.head());
                    return PageResults.ok(new PageOrderEditing(session, order.revision(),
                            order.members(), order.members(), coordinator, order.revision(),
                            draft.head().sequence()));
                });
    }

    /**
     * Read-only discovery for reopening the page-order editor without remembering a DraftId in the
     * view. Drafts stay Core-owned; only the newest readable PageOrder draft is returned.
     */
    public CompletionStage<Result<Optional<DraftHead>>> latestPageOrderDraft(Session session) {
        Objects.requireNonNull(session, "session");
        Window window = new Window(new Query(session, UUID.randomUUID()), 0, 100, null);
        CompletionStage<Result<Batch<DraftHead>>> listed;
        try {
            listed = drafts.list(window, null);
            if (listed == null) {
                listed = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿列表没有返回结果"));
            }
        } catch (RuntimeException failure) {
            listed = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页序草稿列表读取失败"));
        }
        return listed.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿列表读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.<Optional<DraftHead>>copyFailure(result));
                    }
                    Batch<DraftHead> batch = result.value();
                    if (batch == null || batch.items() == null) {
                        return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                                "页序草稿列表结果无效"));
                    }
                    List<DraftHead> heads = new ArrayList<>(batch.items());
                    heads.sort(Comparator.comparing(DraftHead::savedAt).reversed());
                    return newestPageOrderDraft(session, heads, 0);
                });
    }

    private CompletionStage<Result<Optional<DraftHead>>> newestPageOrderDraft(
            Session session, List<DraftHead> heads, int index) {
        if (index >= heads.size()) {
            return completed(PageResults.ok(Optional.empty()));
        }
        DraftHead head = heads.get(index);
        if (head == null || head.kind() != Kind.PAGE) {
            return newestPageOrderDraft(session, heads, index + 1);
        }
        CompletionStage<Result<Optional<Draft>>> read;
        try {
            read = drafts.read(new Query(session, UUID.randomUUID()), head.id());
            if (read == null) {
                read = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            read = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页序草稿读取失败"));
        }
        return read.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序草稿读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.<Optional<DraftHead>>copyFailure(result));
                    }
                    Optional<Draft> found = result.value();
                    if (found != null && found.isPresent()
                            && found.get().edit() instanceof PageOrder) {
                        return completed(PageResults.ok(Optional.of(head)));
                    }
                    return newestPageOrderDraft(session, heads, index + 1);
                });
    }

    public CompletionStage<Result<PageOrderEditing>> move(PageOrderEditing editing,
                                                           int from, int to) {
        Objects.requireNonNull(editing, "editing");
        if (from < 0 || from >= editing.local().size() || to < 0
                || to >= editing.local().size()) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "页序移动位置无效"));
        }
        if (from == to) return completed(PageResults.ok(editing));
        List<AssetId> moved = new ArrayList<>(editing.local());
        AssetId item = moved.remove(from);
        moved.add(to, item);
        return reorder(editing, moved);
    }

    public CompletionStage<Result<PageOrderEditing>> reorder(PageOrderEditing editing,
                                                              List<AssetId> local) {
        Objects.requireNonNull(editing, "editing");
        if (!completePermutation(local, editing.members())) {
            return completed(check("页序必须提交与当前页成员完全相同的完整列表"));
        }
        DraftMark mark;
        try {
            mark = editing.drafts().beginEdit();
        } catch (IllegalStateException discarded) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "页序草稿已放弃"));
        }
        CompletionStage<Result<DraftHead>> stored = editing.drafts().store(editing.session(),
                mark, new PageOrder(editing.revision(), local));
        return stored.thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.<PageOrderEditing>copyFailure(result);
            }
            return PageResults.ok(new PageOrderEditing(editing.session(), editing.revision(),
                    editing.members(), local, editing.drafts(), editing.revision(),
                    mark.sequence()));
        });
    }

    public CompletionStage<Result<PageOrderSubmission>> submit(PageOrderEditing editing,
                                                                 OperationId operationId) {
        Objects.requireNonNull(editing, "editing");
        Objects.requireNonNull(operationId, "operationId");
        if (editing.drafts().discarded()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "页序草稿已放弃"));
        }
        if (!editing.staged()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT,
                    "请先暂存当前页序；最新确认必须对应已暂存的同一 DraftMark"));
        }
        if (!completePermutation(editing.local(), editing.members())) {
            return completed(check("页序成员已变化，请重新读取页序并由用户再次确认"));
        }
        DraftMark mark = editing.drafts().submitMark();
        if (mark.sequence() != editing.stagedSequence()) {
            return completed(PageResults.failed(Code.STATE_CONFLICT, "当前页序有更新的暂存稿，请重新确认"));
        }
        PageOrder order = new PageOrder(editing.revision(), editing.local());
        Write write = new Write(editing.session(), operationId, null, mark, null);
        CompletionStage<Result<Receipt>> called;
        try {
            called = structures.reorderPages(write, order);
            if (called == null) {
                return completed(PageResults.unknown("整序提交没有返回结果，保留原操作号"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.unknown("整序提交结果待核对，保留原操作号"));
        }
        OpKey expected = new OpKey(editing.session().project(), Action.ORDER_PAGES,
                operationId);
        return called.exceptionally(failure -> PageResults.unknown(
                        "整序提交结果待核对，保留原操作号"))
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return PageResults.<PageOrderSubmission>copyFailure(result);
                    }
                    Receipt receipt = result.value();
                    if (receipt == null || !expected.equals(receipt.key())
                            || receipt.structureRevision() == null) {
                        return PageResults.unknown("整序回执与本次操作不匹配，保留原操作号");
                    }
                    long nextRevision = receipt.structureRevision();
                    PageOrderEditing next = new PageOrderEditing(editing.session(), nextRevision,
                            editing.local(), editing.local(), editing.drafts(), -1, -1);
                    editing.drafts().formalSaveSucceeded(mark);
                    return PageResults.ok(new PageOrderSubmission(next, receipt));
                });
    }

    public CompletionStage<Result<PageOrderEditing>> reload(PageOrderEditing editing) {
        Objects.requireNonNull(editing, "editing");
        return order(editing.session()).thenApply(result -> {
            if (result.status() != Status.OK) {
                return PageResults.<PageOrderEditing>copyFailure(result);
            }
            Order current = result.value();
            return PageResults.ok(new PageOrderEditing(editing.session(), current.revision(),
                    current.members(), editing.local(), editing.drafts(), -1, -1));
        });
    }

    /**
     * Explicit user action after a reload whose member set changed: adopt the newly read complete
     * order as the local basis. This is never called by reload itself, so no silent merge happens.
     */
    public Result<PageOrderEditing> acceptCurrentOrder(PageOrderEditing editing) {
        Objects.requireNonNull(editing, "editing");
        List<AssetId> current = List.copyOf(editing.members());
        return PageResults.ok(new PageOrderEditing(editing.session(), editing.revision(),
                current, current, editing.drafts(), -1, -1));
    }

    private CompletionStage<Result<Order>> order(Session session) {
        CompletionStage<Result<Order>> order;
        try {
            order = structures.order(new Query(session, UUID.randomUUID()), OrderKind.PAGES);
            if (order == null) {
                order = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            order = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "页序读取失败"));
        }
        return order.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "页序读取失败"))
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return PageResults.<Order>copyFailure(result);
                    }
                    Order value = result.value();
                    if (value == null || value.kind() != OrderKind.PAGES) {
                        return PageResults.failed(Code.PERSISTENCE_ERROR, "页序结果无效");
                    }
                    return result;
                });
    }

    private static boolean completePermutation(List<AssetId> candidate, List<AssetId> baseline) {
        if (candidate == null || baseline == null || candidate.size() != baseline.size()) {
            return false;
        }
        Set<AssetId> candidateSet = new HashSet<>(candidate);
        Set<AssetId> baselineSet = new HashSet<>(baseline);
        return candidateSet.size() == candidate.size() && candidateSet.equals(baselineSet);
    }

    private static <T> Result<T> check(String message) {
        return new Result<>(Status.CHECK, null, new Problem(Code.STRUCTURE_CONFLICT, message,
                null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
