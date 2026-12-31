package org.panelweft.generation.page;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.generation.page.PageBatches.safe;
import static org.panelweft.generation.page.PageResults.*;

/** Page forms own no persistence. Every version, binding and draft is obtained from Core. */
public final class PageEditService {
    private final AssetQueryService queries;
    private final StructureService structures;
    private final AssetCommandService commands;
    private final DraftService drafts;

    public PageEditService(AssetQueryService queries, StructureService structures,
                           AssetCommandService commands, DraftService drafts) {
        this.queries = Objects.requireNonNull(queries);
        this.structures = Objects.requireNonNull(structures);
        this.commands = Objects.requireNonNull(commands);
        this.drafts = Objects.requireNonNull(drafts);
    }

    public CompletionStage<Result<PageEditing>> open(Location at) {
        if (at.view() != View.PAGE || at.session() == null || at.plan() != null && at.step() == null) {
            return completedFuture(failed(Code.INVALID_ARGUMENT, "页稿入口缺少会话或计划步骤"));
        }
        Query query = new Query(at.session(), UUID.randomUUID());
        AssetId asset = at.exact() == null ? at.asset() : at.exact().asset();
        if (at.draft() != null) {
            return PageDraftLookup.read(drafts, query, at.draft(), asset, PageEdit.class)
                    .thenCompose(found -> found.status() != Status.OK ? completedFuture(copyFailure(found))
                            : openDraft(at, query, found.value()));
        }
        // Exact references are pinned views. A validated plan handoff targets a specific live base.
        if (at.exact() != null) return load(at, query, at.exact(), null);
        if (asset != null) {
            return safe(() -> queries.summary(query, asset), "页面摘要读取失败").thenCompose(summary -> {
                if (summary.status() != Status.OK) return completedFuture(copyFailure(summary));
                if (summary.value().kind() != Kind.PAGE || !summary.value().id().equals(asset)) {
                    return completedFuture(failed(Code.INVALID_ARGUMENT, "页面身份不符"));
                }
                Ref current = summary.value().current();
                if (at.step() != null) return load(at, query, current, null);
                return PageDraftLookup.latest(drafts, query, asset, PageEdit.class, current)
                        .thenCompose(found -> found.status() != Status.OK
                                ? completedFuture(copyFailure(found))
                                : load(at, query, current, found.value().orElse(null)));
            });
        }
        if (at.step() != null) return completedFuture(failed(Code.INVALID_ARGUMENT, "计划步骤缺少页面"));
        return safe(() -> structures.order(query, OrderKind.PAGES), "页序读取失败").thenApply(result -> {
            if (result.status() != Status.OK) return copyFailure(result);
            if (result.value().kind() != OrderKind.PAGES) return failed(Code.STATE_CONFLICT, "页序结果无效");
            return ok(new PageEditing(at.session(), null, result.value().revision(), null, null, "",
                    PageLayoutModel.single(null), new PageDraftCoordinator(drafts,
                            new DraftId(UUID.randomUUID()), at.session(), PageEdit.class, false)));
        });
    }

    CompletionStage<Result<PageEditing>> openDraft(Location at, Query query, Draft draft) {
        Ref base = draft.head().base();
        if (!query.session().equals(at.session()) || !draft.head().id().equals(at.draft())
                || draft.head().kind() != Kind.PAGE || !(draft.edit() instanceof PageEdit edit)
                || !Objects.equals(base, edit.base())
                || at.asset() != null && (base == null || !at.asset().equals(base.asset()))
                || at.exact() != null && !at.exact().equals(base) || at.step() != null && base == null) {
            return completedFuture(failed(Code.STATE_CONFLICT, "草稿与指定页版不符"));
        }
        return base == null ? completedFuture(resume(at.session(), draft, null)) : load(at, query, base, draft);
    }

    private Result<PageEditing> resume(Session session, Draft draft, Detail original) {
        PageEdit edit = (PageEdit) draft.edit();
        try {
            PageLayoutModel.requireDraft(edit.layout());
        } catch (IllegalArgumentException invalid) {
            return failed(Code.INVALID_ARGUMENT, "草稿页面布局无效");
        }
        var coordinator = new PageDraftCoordinator(drafts, draft.head(), session, PageEdit.class);
        var form = new PageEditing(session, edit.base(), edit.orderRevision(), edit.linkRevision(),
                original == null || ((PageLayout) original.content()).layout() != Layout.STACKED
                        ? null : edit.keepFrom(), edit.name(), edit.layout(), coordinator, original,
                edit.sourceNote(), edit.changeNote());
        // Legacy expansion drafts can contain a placement. Core rejects different bodies at the
        // same mark. Keep the stored head until the corrected form is explicitly saved.
        if (!pageEdit(form).equals(edit)) coordinator.beginEdit();
        return ok(form);
    }

    private CompletionStage<Result<PageEditing>> load(Location at, Query query, Ref ref, Draft draft) {
        boolean pinned = at.exact() != null && at.step() == null && draft == null;
        return readPage(query, ref).thenApply(result -> {
            if (result.status() != Status.OK) return copyFailure(result);
            Detail value = result.value();
            if (at.position() != null && ((PageLayout) value.content()).slots().stream()
                    .noneMatch(slot -> slot.position() == at.position())) {
                return failed(Code.INVALID_ARGUMENT, "指定页版没有该格位");
            }
            if (!pinned && (at.draft() == null || at.step() != null) && !ref.equals(value.info().current())) {
                return failed(Code.STALE_QUERY, "当前页版已变化，请重新打开");
            }
            if (draft != null) {
                if (at.step() != null && ((PageEdit) draft.edit()).linkRevision() != value.linkRevision()) {
                    return failed(Code.STATE_CONFLICT, "计划草稿的引用基准已变化");
                }
                return resume(at.session(), draft, value);
            }
            return ok(new PageEditing(at.session(), ref, null, value.linkRevision(), null,
                    value.name(), (PageLayout) value.content(),
                    new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()), at.session(),
                            PageEdit.class, pinned), value, null, null));
        });
    }

    CompletionStage<Result<Detail>> readPage(Query query, Ref ref) {
        return safe(() -> queries.detail(query, ref), "页面详情读取失败").thenApply(result -> {
            if (result.status() != Status.OK) return result;
            Detail value = result.value();
            if (!ref.equals(value.info().ref()) || value.kind() != Kind.PAGE
                    || !(value.content() instanceof PageLayout layout) || !PageLayoutModel.complete(layout)
                    || value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                return failed(Code.RESOURCE_UNREADABLE, "指定页面版本不可读或身份不符");
            }
            return result;
        });
    }

    public PageEdit pageEdit(PageEditing form) {
        if (form.readOnly()) throw new IllegalStateException("指定版本只读");
        return new PageEdit(form.base(), form.name().strip(), form.layout(), form.orderRevision(),
                form.keepFrom(), form.linkRevision(), form.sourceNote(), form.changeNote());
    }

    PageSubmission freeze(PageEditing form, OperationId id, UUID step) {
        return new PageSubmission(form, new Write(form.session(), id, null, form.drafts().submitMark(), step),
                pageEdit(form));
    }

    /** Only the editor and failed save that requested this order may accept it. */
    public static final class OrderReview {
        private final PageSubmission conflict;
        private final Order order;

        private OrderReview(PageSubmission conflict, Order order) {
            this.conflict = conflict;
            this.order = order;
        }

        public Order order() {
            return order;
        }
    }

    public CompletionStage<Result<OrderReview>> reviewOrder(PageEditing current) {
        var conflict = current.drafts().orderConflict(current);
        if (conflict == null) return completedFuture(failed(Code.STATE_CONFLICT, "当前页稿无需核对页序"));
        var query = new Query(current.session(), UUID.randomUUID());
        return safe(() -> structures.order(query, OrderKind.PAGES), "页序读取失败").thenApply(result -> {
            if (result.status() != Status.OK) return copyFailure(result);
            var order = result.value();
            if (current.drafts().orderConflict(current) != conflict || order.kind() != OrderKind.PAGES
                    || order.revision() <= current.orderRevision()) {
                return failed(Code.STALE_QUERY, "页稿已切换或页序未更新，请重新核对");
            }
            return ok(new OrderReview(conflict, order));
        });
    }

    /** Called only on explicit confirmation, with the latest user input. Never submits a page. */
    public CompletionStage<Result<PageEditing>> confirmOrder(PageEditing current, OrderReview review) {
        var coordinator = current.drafts();
        var mark = coordinator.beginOrderUpdate(current, review.conflict);
        if (mark == null) return completedFuture(failed(Code.STATE_CONFLICT, "页序核对与当前页稿不符"));
        var updated = current.withOrderRevision(review.order.revision());
        return safe(() -> coordinator.store(current.session(), mark, pageEdit(updated)), "页序暂存失败")
                .thenApply(stored -> {
                    coordinator.endOrderUpdate(stored.status() == Status.OK);
                    return stored.status() == Status.OK ? ok(updated) : copyFailure(stored);
                });
    }

    public CompletionStage<Result<PageSaveOutcome>> save(PageEditing form, OperationId id, UUID step) {
        if (form.readOnly()) return completedFuture(failed(Code.FORBIDDEN, "指定版本只读"));
        return save(freeze(form, id, step));
    }

    CompletionStage<Result<PageSaveOutcome>> save(PageSubmission attempt) {
        PageEdit edit = attempt.edit();
        PageEditing form = attempt.form();
        if (form.readOnly() || form.drafts().discarded()) {
            return completedFuture(failed(Code.FORBIDDEN, "当前页稿不可写"));
        }
        if (edit.name().isBlank() || !PageLayoutModel.complete(edit.layout())) {
            return completedFuture(failed(Code.INVALID_ARGUMENT, "请填写页名并选齐各格的正式画格"));
        }
        if (!form.preservesArtwork()) {
            return completedFuture(failed(Code.INVALID_ARGUMENT, "请保留原画格，替换已有画格须使用逐格换图"));
        }
        if (!form.drafts().reserve(attempt)) {
            return completedFuture(failed(Code.STATE_CONFLICT, "请先核对并绑定上次保存结果"));
        }
        Query query = new Query(attempt.write().session(), UUID.randomUUID());
        return validateFrames(edit.layout(), query).thenCompose(checked -> {
            if (checked.status() != Status.OK) {
                form.drafts().finish(attempt);
                return completedFuture(checked.status() == Status.UNKNOWN
                        ? failed(Code.PERSISTENCE_ERROR, "画格预检未完成，尚未提交页稿，请重试")
                        : PageResults.<PageSaveOutcome>copyFailure(checked));
            }
            try {
                return commands.savePage(attempt.write(), edit).handle((reply, failure) ->
                        accept(attempt, failure == null ? reply : null));
            } catch (RuntimeException failure) {
                return completedFuture(unknown("页面保存结果未确认，请核对原操作"));
            }
        });
    }

    private Result<PageSaveOutcome> accept(PageSubmission attempt, Result<Receipt> result) {
        var coordinator = attempt.form().drafts();
        if (result == null || result.status() == Status.UNKNOWN) return unknown("保存结果未确认，请核对原操作");
        if (result.status() != Status.OK) {
            if (attempt.edit().base() == null && result.problem().code() == Code.STRUCTURE_CONFLICT) {
                coordinator.orderChanged(attempt);
            } else {
                coordinator.finish(attempt);
            }
            return copyFailure(result);
        }
        var receipt = result.value();
        var versions = receipt.versions();
        if (!attempt.key().equals(receipt.key()) || versions.size() != 1
                || !attempt.write().submitted().draft().equals(versions.getFirst().local())
                || attempt.edit().base() != null
                && !attempt.edit().base().asset().equals(versions.getFirst().saved().asset())) {
            return unknown("页稿回执身份不符，请核对原操作");
        }
        coordinator.formalSaveSucceeded(attempt.write().submitted());
        return ok(new PageSaveOutcome(receipt, attempt));
    }

    public CompletionStage<Result<PageSaveOutcome>> reconcileSaved(PageEditing form, OperationId id,
                                                                   DraftMark submitted) {
        if (form.readOnly() || !form.drafts().draftId().equals(submitted.draft())
                || submitted.sequence() > form.drafts().localSequence()) {
            return completedFuture(failed(Code.INVALID_ARGUMENT, "页面保存标记不属于当前草稿"));
        }
        var pending = form.drafts().lastAttempt();
        if (pending == null || !pending.write().id().equals(id) || !pending.write().submitted().equals(submitted)
                || !pending.write().session().equals(form.session())) {
            return completedFuture(failed(Code.OPERATION_MISMATCH, "请核对原保存操作与次序"));
        }
        return reconcileSaved(pending);
    }

    CompletionStage<Result<PageSaveOutcome>> reconcileSaved(PageSubmission attempt) {
        var query = new Query(attempt.write().session(), UUID.randomUUID());
        return safe(() -> commands.receipt(query, attempt.key()), "回执查询失败").thenApply(reply -> {
            if (reply.status() != Status.OK || !attempt.key().equals(reply.value().key())) {
                return unknown("未查到原操作回执，请稍后再核对");
            }
            return accept(attempt, reply.value().outcome());
        });
    }

    public CompletionStage<Result<PageEditing>> rebaseAfterSave(PageEditing current, PageSaveOutcome outcome) {
        var attempt = outcome.attempt();
        if (current.readOnly() || current.drafts() != attempt.form().drafts()
                || !current.session().equals(attempt.write().session())
                || !Objects.equals(current.base(), attempt.edit().base())
                || !attempt.key().equals(outcome.receipt().key())
                || current.drafts().formalSequence() != outcome.submitted().sequence()) {
            return completedFuture(failed(Code.STATE_CONFLICT, "页面保存回执不能绑定当前编辑器"));
        }
        Binding binding = outcome.receipt().versions().getFirst();
        return readPage(new Query(current.session(), UUID.randomUUID()), binding.saved()).thenApply(result -> {
            if (result.status() != Status.OK) return copyFailure(result);
            Detail value = result.value();
            if (value.info().versionNumber() != binding.versionNumber()
                    || !value.content().equals(attempt.edit().layout()) || !value.name().equals(attempt.edit().name())) {
                return failed(Code.OPERATION_MISMATCH, "保存的页面与原提交不符");
            }
            var saved = new PageEditing(current.session(), binding.saved(), null, value.linkRevision(),
                    null, value.name(), (PageLayout) value.content(), current.drafts(), value, null, null);
            var next = current.drafts().localSequence() > outcome.submitted().sequence()
                    ? saved.withContentFrom(current) : saved;
            current.drafts().bound(attempt);
            return ok(next);
        });
    }

    private CompletionStage<Result<Unit>> validateFrames(PageLayout layout, Query query) {
        CompletionStage<Result<Unit>> chain = completedFuture(ok(Unit.DONE));
        for (Ref ref : layout.slots().stream().map(Slot::frame).distinct().toList()) {
            chain = chain.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                return safe(() -> queries.detail(query, ref), "画格详情读取失败").thenApply(result -> {
                    if (result.status() != Status.OK) return copyFailure(result);
                    Detail detail = result.value();
                    if (detail.kind() != Kind.FRAME || !ref.equals(detail.info().ref())
                            || detail.info().content() != Access.AVAILABLE || !detail.info().ability().readable()) {
                        return failed(Code.RESOURCE_UNREADABLE, "页稿引用的画格不可读或版本不符");
                    }
                    return ok(Unit.DONE);
                });
            });
        }
        return chain;
    }
}
