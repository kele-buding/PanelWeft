package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.Access;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Binding;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Draft;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.DraftService;
import org.panelweft.api.Edit;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PendingOperation;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.ShotMember;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.DraftReconcile;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.PlanMode;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotEditState;
import org.panelweft.editor.model.ShotFilterMatch;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;

/**
 * A-S3-03/04 / A-DD-W09 shot editor. It reads the project's unique SHOTS order, keeps
 * existing content in separate per-shot AssetEdit drafts and order/new/copy/removal in a
 * ShotOrder draft, submits the complete order with filterScript=null, and supports a
 * read-only script filter that never writes. All saves go through SaveCoordinator.
 */
public final class ShotEditorController implements SaveCoordinator.Target, DraftSink, AutoCloseable {
    private record LoadedOrder(Order order, List<Summary> summaries) { }

    private final Session session;
    private final AssetQueryService queries;
    private final StructureService structures;
    private final AssetCommandService commands;
    private final DraftService draftService;
    private final ProjectService projects;
    private final UiScheduler ui;
    private final BooleanSupplier alive;
    private final Runnable listener;
    private final ShotEditState state = new ShotEditState();
    private DraftId orderDraftId;
    private DraftCoordinator orderDrafts;
    private final Map<DraftId, DraftCoordinator> contentDrafts = new LinkedHashMap<>();
    private final Map<DraftId, ShotRow> frozenRows = new LinkedHashMap<>();
    private final Map<DraftId, Long> frozenContentMarks = new LinkedHashMap<>();
    private final SaveCoordinator saves;
    private final ShotOrderPlanner planner = new ShotOrderPlanner();
    private final ShotFilterMatcher matcher;
    private final RequestToken loadToken = new RequestToken();
    private final RequestToken filterToken = new RequestToken();
    private final RequestToken detailToken = new RequestToken();
    private final CompletableFuture<Void> loadDone = new CompletableFuture<>();

    private boolean closed;
    private Problem loadProblem;
    private Problem detailProblem;
    private Problem orderProblem;
    private DraftId pendingDraft;
    private boolean discarding;
    private boolean separateDraft;
    private boolean draftIdentity;
    private DraftId draftAddress;
    private long editVersion;
    private Order baseOrder;
    private List<DraftId> orderCheckpoint;
    private long frozenOrderSeq;
    private boolean frozenOrderSet;

    private ShotEditorController(Session session, DraftId orderDraftId, AssetQueryService queries,
                                 StructureService structures, AssetCommandService commands,
                                 DraftService draftService, ProjectService projects, UiScheduler ui,
                                 BooleanSupplier alive, Runnable listener) {
        this.session = Objects.requireNonNull(session, "session");
        this.queries = Objects.requireNonNull(queries, "queries");
        this.structures = Objects.requireNonNull(structures, "structures");
        this.commands = Objects.requireNonNull(commands, "commands");
        this.draftService = Objects.requireNonNull(draftService, "draftService");
        this.projects = Objects.requireNonNull(projects, "projects");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.alive = alive == null ? () -> true : alive;
        this.listener = listener == null ? () -> { } : listener;
        initOrderDraft(orderDraftId);
        this.matcher = new ShotFilterMatcher(queries, structures);
        this.saves = new SaveCoordinator(session, commands, structures, projects, this, ui, this.alive,
                this::onSaveState);
    }

    private void initOrderDraft(DraftId id) {
        if (orderDrafts != null) orderDrafts.close();
        this.orderDraftId = Objects.requireNonNull(id, "orderDraftId");
        state.orderDraftId(id);
        this.orderDrafts = new DraftCoordinator(session, id, draftService, ui, alive,
                snapshot -> onCoordinatorState());
    }

    /** Opens the project's SHOTS order and selects the shot at {@code exact} (or the first row). */
    public static ShotEditorController open(Session session, Ref exact, AssetQueryService queries,
                                            StructureService structures, AssetCommandService commands,
                                            DraftService drafts, ProjectService projects, UiScheduler ui,
                                            BooleanSupplier alive, Runnable listener) {
        var controller = new ShotEditorController(session, new DraftId(UUID.randomUUID()), queries, structures,
                commands, drafts, projects, ui, alive, listener);
        controller.loadOrder(exact, false);
        return controller;
    }

    /** New order draft opened from the tool pane: current order plus one fresh row. */
    public static ShotEditorController newOrderDraft(Session session, DraftId draftId, AssetQueryService queries,
                                                     StructureService structures, AssetCommandService commands,
                                                     DraftService drafts, ProjectService projects,
                                                     UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new ShotEditorController(session, draftId, queries, structures, commands, drafts,
                projects, ui, alive, listener);
        controller.draftIdentity = true;
        controller.draftAddress = draftId;
        controller.loadOrder(null, true);
        return controller;
    }

    /** Restores an order draft (ShotOrder) or an existing shot content draft (AssetEdit SHOT). */
    public static ShotEditorController openDraft(Session session, DraftId draftId, AssetQueryService queries,
                                                 StructureService structures, AssetCommandService commands,
                                                 DraftService drafts, ProjectService projects,
                                                 UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        Objects.requireNonNull(draftId, "draftId");
        var controller = new ShotEditorController(session, draftId, queries, structures, commands, drafts,
                projects, ui, alive, listener);
        controller.draftIdentity = true;
        controller.draftAddress = draftId;
        controller.loadDraft(draftId);
        return controller;
    }

    public ShotEditState state() { return state; }
    public Session session() { return session; }
    public AssetQueryService queries() { return queries; }
    public StructureService structures() { return structures; }
    public UiScheduler scheduler() { return ui; }
    public DraftId orderDraftId() { return orderDraftId; }
    public boolean dirty() { return live() && (orderDrafts.dirty()
            || contentDrafts.values().stream().anyMatch(DraftCoordinator::dirty)
            || state.rows().stream().anyMatch(ShotRow::dirty) || hasNewOrCopied()); }
    public boolean closed() { return closed; }
    public boolean readOnly() { return state.readOnly(); }
    public boolean draftIdentity() { return draftIdentity; }
    public DraftId draftAddress() { return draftAddress; }
    public long leaveVersion() { return editVersion; }
    public boolean leaveBlocked() {
        return discarding || saving() || hasPendingUnknown() || saves.acknowledging() || saves.hasPendingAck();
    }
    public boolean loaded() { return state.loaded(); }
    public Problem loadProblem() { return loadProblem; }
    public boolean hasSeparateDraft() { return separateDraft; }
    public Problem detailProblem() { return detailProblem; }
    public Problem orderProblem() { return orderProblem; }
    public CompletionStage<Void> loading() { return loadDone; }
    public SaveStatus saveStatus() { return saves.status(); }
    public PendingCheck pendingCheck() { return saves.pendingCheck(); }
    public boolean hasPendingUnknown() { return saves.hasPendingUnknown(); }
    public boolean saving() { return saves.status() == SaveStatus.SAVING; }
    public boolean hasPendingAck() { return saves.hasPendingAck(); }
    public DraftCoordinator orderDrafts() { return orderDrafts; }
    public SaveCoordinator saves() { return saves; }
    public Order baseOrder() { return baseOrder; }
    public boolean reorderPending() { return orderCheckpoint != null; }

    /** True when the draft id addresses this editor's order or one of its content drafts. */
    public boolean ownsPendingDraft(DraftId draft) {
        if (draft == null) return false;
        return orderDraftId.equals(draft) || contentDrafts.containsKey(draft)
                || state.rows().stream().anyMatch(row -> row.contentDraftId().equals(draft));
    }

    public boolean canSave() {
        return live() && state.loaded() && !state.readOnly() && !state.filterActive() && dirty()
                && !hasPendingUnknown() && pendingCheck() == null && !saving() && !conflict()
                && !state.stale() && !discarding && saves.planAllowsSave();
    }

    /** A generation request must name the selected row's published version, never the order draft. */
    public Result<Ref> generationSource() {
        var row = state.selectedRow();
        if (!live() || !state.loaded() || row == null || !row.detailLoaded()
                || state.filterActive() && !state.visibleRows().contains(row)) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请选择已加载的分镜");
        }
        var plan = saves.planStep();
        if (plan != null && plan.planContext() && plan.mode() != PlanMode.EXITED) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请在更新计划中核对当前步骤");
        }
        if (leaveBlocked() || pendingCheck() != null) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请先核对分镜保存结果");
        }
        if (row.isNew() || row.dirty() || row.base() == null || !row.assetId().equals(row.base().asset())) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请先保存所选分镜，再生成画格");
        }
        return EditorResults.ok(row.base());
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    public boolean editable() {
        return live() && state.loaded() && !state.readOnly() && !discarding;
    }

    private void changed() {
        if (live()) listener.run();
    }

    /** Runs a UI callback only while this editor is still live. */
    public void onUi(Runnable action) {
        ui.run(() -> {
            if (live()) action.run();
        });
    }

    private void onCoordinatorState() {
        changed();
    }

    private void onSaveState() {
        state.saveStatus(saves.status());
        if (saves.lastProblem() != null) state.pendingProblem(saves.lastProblem());
        changed();
    }

    private DraftCoordinator contentDraft(DraftId id) {
        return contentDrafts.computeIfAbsent(id, key -> {
            var coordinator = new DraftCoordinator(session, key, draftService, ui, alive,
                    snapshot -> onCoordinatorState());
            if (orderDrafts.savePaused()) coordinator.saveStarted();
            return coordinator;
        });
    }

    private boolean hasNewOrCopied() {
        return state.rows().stream().anyMatch(ShotRow::isNew);
    }

    private DraftId topDraftId() {
        if (orderDrafts.dirty() || hasNewOrCopied() || !state.pendingRemovals().isEmpty()) return orderDraftId;
        DraftId single = null;
        int count = 0;
        for (ShotRow row : state.rows()) {
            if (!row.isNew() && row.dirty()) {
                single = row.contentDraftId();
                count++;
            }
        }
        if (count == 1 && single != null) return single;
        return orderDraftId;
    }

    // ---------------------------------------------------------------- DraftSink router

    @Override public DraftId draftId() {
        // Later typing can promote a single edit to an order draft. Receipt lookup
        // must still address the operation that actually left this editor.
        return pendingDraft != null && hasPendingUnknown() ? pendingDraft : topDraftId();
    }

    @Override
    public long sequence() {
        DraftId top = topDraftId();
        if (orderDraftId.equals(top)) return orderDrafts.sequence();
        DraftCoordinator coordinator = contentDrafts.get(top);
        return coordinator == null ? 0 : coordinator.sequence();
    }

    @Override public boolean conflict() {
        return orderDrafts.conflict() || contentDrafts.values().stream().anyMatch(DraftCoordinator::conflict);
    }

    @Override public Problem lastProblem() {
        if (orderDrafts.lastProblem() != null) return orderDrafts.lastProblem();
        for (DraftCoordinator coordinator : contentDrafts.values()) {
            if (coordinator.lastProblem() != null) return coordinator.lastProblem();
        }
        return null;
    }

    @Override
    public DraftMark markNewEdit(Edit snapshot) {
        return orderDrafts.markNewEdit(snapshot);
    }

    @Override
    public void saveStarted() {
        loadToken.invalidate();
        detailToken.invalidate();
        // encode() also runs for validation and repeat clicks. Freeze only on dispatch,
        // and keep the same marks through UNKNOWN and original-key verification.
        if (!frozenOrderSet && saves.inFlight() != null) {
            frozenOrderSeq = orderDrafts.sequence();
            frozenOrderSet = true;
            for (ShotRow row : state.rows()) {
                if (!row.dirty()) continue;
                frozenRows.put(row.local(), row);
                if (!row.isNew()) {
                    DraftCoordinator channel = contentDrafts.get(row.contentDraftId());
                    frozenContentMarks.put(row.contentDraftId(), channel == null ? 0L : channel.sequence());
                }
            }
        }
        orderDrafts.saveStarted();
        contentDrafts.values().forEach(DraftCoordinator::saveStarted);
    }

    @Override
    public void onSaveTerminal(SaveAttempt attempt, Result<Receipt> result) {
        DraftId top = attempt.submitted().draft();
        if (orderDraftId.equals(top)) {
            orderDrafts.onSaveTerminal(attempt, result);
        } else {
            DraftCoordinator coordinator = contentDrafts.get(top);
            if (coordinator != null) coordinator.onSaveTerminal(attempt, result);
            orderDrafts.onSaveUnknown(attempt);
        }
        for (Map.Entry<DraftId, Long> entry : frozenContentMarks.entrySet()) {
            if (entry.getKey().equals(top)) continue;
            DraftCoordinator coordinator = contentDrafts.get(entry.getKey());
            if (coordinator == null) continue;
            if (result.status() == Status.OK) {
                DraftMark mark = new DraftMark(entry.getKey(), entry.getValue());
                SaveAttempt synthetic = new SaveAttempt(attempt.opId(), Action.SAVE_SHOTS, mark,
                        attempt.write(), null, entry.getValue(), null);
                coordinator.onSaveTerminal(synthetic, result);
            } else {
                coordinator.onSaveUnknown(attempt);
            }
        }
        for (DraftCoordinator coordinator : contentDrafts.values()) {
            if (!coordinator.draftId().equals(top) && !frozenContentMarks.containsKey(coordinator.draftId())) {
                coordinator.onSaveUnknown(attempt);
            }
        }
        state.orderSequence(orderDrafts.sequence());
        pendingDraft = null;
        frozenRows.clear();
        frozenContentMarks.clear();
        frozenOrderSet = false;
        // A display read can lose its token when a save begins. Resume only a
        // still-unloaded selection, never a failed read or a formal write.
        ui.run(() -> {
            ShotRow row = state.selectedRow();
            if (live() && row != null && !row.detailLoaded() && detailProblem == null) loadShotDetail(row.local());
        });
    }

    @Override
    public void onSaveUnknown(SaveAttempt attempt) {
        orderDrafts.onSaveUnknown(attempt);
        contentDrafts.values().forEach(coordinator -> coordinator.onSaveUnknown(attempt));
    }

    @Override
    public CompletionStage<DraftRebase> rebindAfterSave(DraftMark submitted, Edit rebound) {
        if (orderDraftId.equals(submitted.draft())) return orderDrafts.rebindAfterSave(submitted, rebound);
        DraftCoordinator coordinator = contentDrafts.get(submitted.draft());
        if (coordinator == null) return CompletableFuture.completedFuture(DraftRebase.CONFLICT);
        return coordinator.rebindAfterSave(submitted, rebound);
    }

    @Override
    public CompletionStage<DraftReconcile> reconcileAfterSave(DraftMark submitted, Receipt receipt, Edit expected) {
        if (orderDraftId.equals(submitted.draft())) return orderDrafts.reconcileAfterSave(submitted, receipt, expected);
        DraftCoordinator coordinator = contentDrafts.get(submitted.draft());
        if (coordinator == null) return CompletableFuture.completedFuture(DraftReconcile.NONE);
        return coordinator.reconcileAfterSave(submitted, receipt, expected);
    }

    // ---------------------------------------------------------------- loading

    private void loadOrder(Ref exact, boolean addFresh) {
        long token = loadToken.next();
        state.saveStatus(SaveStatus.DIRTY);
        loadOrderData().whenComplete((loaded, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (loaded == null || loaded.status() != Status.OK) {
                loadProblem = loaded == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取分镜顺序失败", null)
                        : loaded.problem();
                state.loaded(false);
                state.pendingProblem(loadProblem);
                state.saveStatus(SaveStatus.FAILED);
                changed();
                loadDone.complete(null);
                return;
            }
            applyLoadedOrder(loaded.value(), exact, addFresh);
        }));
    }

    private CompletionStage<Result<LoadedOrder>> loadOrderData() {
        return EditorResults.guard(structures.order(new Query(session, UUID.randomUUID()), OrderKind.SHOTS))
                .thenCompose(order -> {
                    if (order.status() != Status.OK) {
                        return EditorResults.completed(new Result<>(order.status(), null, order.problem()));
                    }
                    Order value = order.value();
                    if (value.kind() != OrderKind.SHOTS) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "不是分镜顺序"));
                    }
                    return loadSummaries(value.members(), 0, new ArrayList<>()).thenApply(summaries -> {
                        if (summaries.status() == Status.OK) {
                            return EditorResults.ok(new LoadedOrder(value, summaries.value()));
                        }
                        return new Result<LoadedOrder>(summaries.status(), null, summaries.problem());
                    });
                });
    }

    private CompletionStage<Result<List<Summary>>> loadSummaries(List<AssetId> members, int index,
                                                                 List<Summary> acc) {
        if (index >= members.size()) return CompletableFuture.completedFuture(EditorResults.ok(List.copyOf(acc)));
        AssetId asset = members.get(index);
        return EditorResults.guard(queries.summary(new Query(session, UUID.randomUUID()), asset))
                .thenCompose(summary -> {
                    if (summary.status() != Status.OK) {
                        return CompletableFuture.completedFuture(new Result<List<Summary>>(summary.status(), null, summary.problem()));
                    }
                    if (!asset.equals(summary.value().id()) || summary.value().kind() != Kind.SHOT) {
                        return EditorResults.completed(EditorResults.failed(Code.STALE_QUERY, "编排与分镜摘要不一致，请重读"));
                    }
                    acc.add(summary.value());
                    return loadSummaries(members, index + 1, acc);
                });
    }

    private void applyLoadedOrder(LoadedOrder loaded, Ref exact, boolean addFresh) {
        Order order = loaded.order();
        baseOrder = order;
        state.orderRevision(order.revision());
        state.orderDraftId(orderDraftId);
        state.rows(List.of());
        state.pendingRemovals().clear();
        orderCheckpoint = null;
        state.stale(false);
        state.filterScript(null);
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(false);
        var rows = new ArrayList<ShotRow>();
        AssetId wanted = exact == null ? null : exact.asset();
        DraftId select = null;
        boolean readOnly = false;
        for (Summary summary : loaded.summaries()) {
            DraftId local = new DraftId(UUID.randomUUID());
            Ref base = summary.current();
            if (wanted != null && wanted.equals(summary.id()) && exact != null) base = exact;
            rows.add(ShotRow.existing(local, summary.id(), base, summary.name()));
            if (wanted != null && wanted.equals(summary.id())) {
                select = local;
                if (exact != null && !exact.equals(summary.current())) readOnly = true;
            }
        }
        // A removed shot may still be opened through an exact historical link.
        if (exact != null && select == null) {
            select = new DraftId(UUID.randomUUID());
            rows.add(ShotRow.existing(select, exact.asset(), exact, "历史分镜"));
            readOnly = true;
        }
        state.rows(rows);
        state.readOnly(readOnly);
        state.loaded(true);
        state.pendingProblem(null);
        state.saveStatus(SaveStatus.CLEAN);
        state.versionNumber(0);
        state.versionCount(0);
        loadProblem = null;
        if (addFresh) {
            var fresh = ShotRow.fresh(new DraftId(UUID.randomUUID()), null, "新分镜");
            state.rows().add(fresh);
            select = fresh.local();
            state.selectedLocal(select);
            markOrderEdited();
        } else {
            if (select == null && !rows.isEmpty()) select = rows.getFirst().local();
            state.selectedLocal(select);
        }
        changed();
        if (select != null) {
            ShotRow row = state.row(select);
            if (row != null && !row.isNew() && !row.detailLoaded()) {
                loadShotDetail(select).whenComplete((ignored, error) -> ui.run(() -> {
                    loadDone.complete(null);
                }));
            } else {
                loadDone.complete(null);
            }
        } else {
            loadDone.complete(null);
        }
    }

    private void loadDraft(DraftId draftId) {
        long token = loadToken.next();
        EditorResults.guard(draftService.read(new Query(session, UUID.randomUUID()), draftId))
                .whenComplete((stored, error) -> ui.run(() -> {
                    if (!live() || !loadToken.accepts(token)) {
                        loadDone.complete(null);
                        return;
                    }
                    if (stored == null || stored.status() != Status.OK || stored.value().isEmpty()) {
                        failLoad(stored == null || stored.status() != Status.OK
                                ? (stored == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "草稿读取失败", null)
                                : stored.problem())
                                : EditorResults.problem(Code.INVALID_ARGUMENT, "没有可恢复的分镜草稿", null));
                        return;
                    }
                    Draft draft = stored.value().get();
                    if (!draftId.equals(draft.head().id()) || draft.head().kind() != Kind.SHOT) {
                        failLoad(EditorResults.problem(Code.STATE_CONFLICT, "分镜草稿身份不一致", null));
                    } else if (draft.edit() instanceof ShotOrder order) {
                        loadOrderDraft(draft, order, token);
                    } else if (draft.edit() instanceof AssetEdit edit && edit.kind() == Kind.SHOT) {
                        // The recovered key belongs to the body channel, not the project order.
                        initOrderDraft(new DraftId(UUID.randomUUID()));
                        loadContentDraft(draft, edit, token);
                    } else {
                        failLoad(EditorResults.problem(Code.INVALID_ARGUMENT, "该草稿不是分镜类型", null));
                    }
                }));
    }

    private void failLoad(Problem problem) {
        loadProblem = problem;
        state.loaded(false);
        state.pendingProblem(problem);
        state.saveStatus(SaveStatus.FAILED);
        changed();
        loadDone.complete(null);
    }

    private void loadOrderDraft(Draft draft, ShotOrder orderEdit, long token) {
        loadOrderData().whenComplete((loaded, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (loaded == null || loaded.status() != Status.OK) {
                failLoad(loaded == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取分镜顺序失败", null)
                        : loaded.problem());
                return;
            }
            LoadedOrder data = loaded.value();
            Order core = data.order();
            baseOrder = core;
            state.orderRevision(orderEdit.revision());
            state.rows(List.of());
            state.pendingRemovals().clear();
            state.pendingRemovals().addAll(orderEdit.removed());
            state.filterScript(null);
            state.filterMatch(null);
            state.filterProblem(null);
            Map<AssetId, Summary> byAsset = new LinkedHashMap<>();
            for (Summary summary : data.summaries()) byAsset.put(summary.id(), summary);
            var rows = new ArrayList<ShotRow>();
            Set<DraftId> locals = new HashSet<>();
            boolean stale = core.revision() != orderEdit.revision();
            for (ShotMember member : orderEdit.members()) {
                if (!locals.add(member.local()) || orderDraftId.equals(member.local())) {
                    failLoad(EditorResults.problem(Code.STATE_CONFLICT, "编排草稿成员身份重复", null));
                    return;
                }
                if (member.base() == null) {
                    ShotRow row = fromEdit(member.local(), null, member.copiedFrom(), member.edit(), true);
                    rows.add(row);
                    continue;
                }
                AssetId asset = member.base().asset();
                Summary summary = byAsset.get(asset);
                stale |= summary == null || !summary.current().equals(member.base());
                String fallbackName = summary == null ? "分镜" : summary.name();
                Ref base = member.base();
                if (member.edit() != null) {
                    rows.add(fromEdit(member.local(), asset, null, member.edit(), false));
                } else {
                    rows.add(new ShotRow(member.local(), member.local(), asset, base, null, fallbackName,
                            "", "", "", null, List.of(), false, false, false, null, null));
                }
            }
            // Never append current members to a staged order from another revision.
            state.rows(rows);
            state.stale(stale);
            if (stale) orderProblem = EditorResults.problem(Code.STRUCTURE_CONFLICT,
                    "草稿与当前编排的依据不一致，已保留完整草稿。请核对后再处理。", null);
            state.readOnly(false);
            state.loaded(false);
            state.pendingProblem(orderProblem);
            state.saveStatus(SaveStatus.DIRTY);
            state.orderSequence(draft.head().sequence());
            orderDrafts.adoptRestored(draft);
            loadContentDraftsForRows(rows, token);
        }));
    }

    private void loadContentDraftsForRows(List<ShotRow> rows, long token) {
        // Keep the editor unavailable until all independent channels have been checked.
        loadContentDraftChain(rows, 0, token).whenComplete((ignored, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (error != null) {
                failLoad(EditorResults.problem(Code.PERSISTENCE_ERROR, "分镜正文草稿未能完整读取，请重试", null));
                return;
            }
            finishRestore(token, rows.isEmpty() ? null : rows.getFirst().local());
        }));
    }

    private void finishRestore(long token, DraftId selection) {
        CompletionStage<Result<Unit>> checked = EditorResults.completed(EditorResults.ok(Unit.DONE));
        for (ShotRow row : state.rows()) {
            if (!row.dirty() || row.isNew() || state.stale()) continue;
            checked = checked.thenCompose(result -> result.status() == Status.OK
                    ? checkBasis(row) : EditorResults.completed(result));
        }
        checked.whenComplete((result, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (error != null || result.status() != Status.OK) {
                state.stale(true);
                orderProblem = error == null ? result.problem()
                        : EditorResults.problem(Code.PERSISTENCE_ERROR, "草稿基准未能核对，请重读", null);
            }
            state.loaded(true);
            state.pendingProblem(orderProblem);
            state.selectedLocal(selection);
            saves.markDirty();
            ShotRow selected = state.selectedRow();
            if (selected != null && !selected.isNew() && !selected.detailLoaded()) {
                loadShotDetail(selection).whenComplete((r, e) -> loadDone.complete(null));
            } else {
                loadDone.complete(null);
            }
        }));
    }

    private CompletionStage<Void> loadContentDraftChain(List<ShotRow> rows, int index, long token) {
        if (index >= rows.size() || !live() || !loadToken.accepts(token)) return CompletableFuture.completedFuture(null);
        ShotRow row = rows.get(index);
        if (row.isNew()) return loadContentDraftChain(rows, index + 1, token);
        DraftId id = row.contentDraftId();
        return ui.deliver(() -> EditorResults.guard(draftService.read(new Query(session, UUID.randomUUID()), id)))
                .thenCompose(read -> {
                    if (!live() || !loadToken.accepts(token)) return CompletableFuture.completedFuture(null);
                    if (read.status() != Status.OK) {
                        return CompletableFuture.failedFuture(new EditorApplyException(read.problem()));
                    }
                    if (read.value().isPresent()) {
                        Draft stored = read.value().get();
                        if (!(stored.edit() instanceof AssetEdit edit) || edit.kind() != Kind.SHOT
                                || !id.equals(stored.head().id()) || stored.head().kind() != Kind.SHOT
                                || edit.base() == null || !edit.base().equals(stored.head().base())
                                || !row.assetId().equals(edit.base().asset())) {
                            return CompletableFuture.failedFuture(new IllegalStateException("分镜正文草稿归属不一致"));
                        }
                        // The order is a complete snapshot, even for a clean member.
                        // An independent draft can contain an earlier, reverted edit.
                        if (row.dirty() && row.edit().equals(edit)) {
                            contentDraft(id).adoptRestored(stored);
                        } else {
                            separateDraft = true;
                            contentDraft(id).reserveSequence(stored.head().sequence());
                        }
                    }
                    return loadContentDraftChain(rows, index + 1, token);
                });
    }

    private ShotRow applyContentEdit(ShotRow row, AssetEdit edit) {
        TextContent content = edit.content() instanceof TextContent text ? text : new TextContent("", "", "");
        Ref script = null;
        Link scriptLink = null;
        var refs = new ArrayList<LinkSlot>();
        for (Link link : edit.inputs()) {
            if (link.use() == Use.SCRIPT) {
                script = link.input();
                scriptLink = link;
            } else {
                refs.add(new LinkSlot(link.position(), link.input(), link.use(), link.note(), "", 0, link));
            }
        }
        return new ShotRow(row.local(), row.contentDraftId(), row.assetId(), edit.base(), row.copiedFrom(),
                edit.name(), content.text(), content.action(), content.dialogue(), script, refs,
                row.newOrCopied(), true, true, edit.baseLinkRevision(), scriptLink);
    }

    private ShotRow fromEdit(DraftId local, AssetId asset, Ref copiedFrom, AssetEdit edit, boolean isNew) {
        TextContent content = edit.content() instanceof TextContent text ? text : new TextContent("", "", "");
        Ref script = null;
        Link scriptLink = null;
        var refs = new ArrayList<LinkSlot>();
        for (Link link : edit.inputs()) {
            if (link.use() == Use.SCRIPT) {
                script = link.input();
                scriptLink = link;
            }
            else refs.add(new LinkSlot(link.position(), link.input(), link.use(), link.note(), "", 0, link));
        }
        return new ShotRow(local, local, asset, edit.base(), copiedFrom, edit.name(), content.text(),
                content.action(), content.dialogue(), script, refs, isNew, true, true,
                edit.baseLinkRevision(), scriptLink);
    }

    private void loadContentDraft(Draft draft, AssetEdit edit, long token) {
        if (edit.base() == null || !edit.base().equals(draft.head().base())) {
            failLoad(EditorResults.problem(Code.INVALID_ARGUMENT, "分镜内容草稿缺少基准", null));
            return;
        }
        loadOrderData().whenComplete((loaded, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            if (loaded == null || loaded.status() != Status.OK) {
                failLoad(loaded == null ? EditorResults.problem(Code.PERSISTENCE_ERROR, "读取分镜顺序失败", null)
                        : loaded.problem());
                return;
            }
            LoadedOrder data = loaded.value();
            Order core = data.order();
            baseOrder = core;
            state.orderRevision(core.revision());
            var rows = new ArrayList<ShotRow>();
            DraftId select = null;
            for (Summary summary : data.summaries()) {
                DraftId local = new DraftId(UUID.randomUUID());
                if (summary.id().equals(edit.base().asset())) {
                    local = draft.head().id();
                    ShotRow baseRow = ShotRow.existing(local, summary.id(), summary.current(), summary.name());
                    if (!summary.current().equals(edit.base())) {
                        state.stale(true);
                        orderProblem = EditorResults.problem(Code.VERSION_CONFLICT,
                                "该草稿来自旧版本，已保留原基准和输入，请核对当前正式版本。", null);
                    }
                    ShotRow applied = applyContentEdit(baseRow, edit);
                    rows.add(applied);
                    select = local;
                } else {
                    rows.add(ShotRow.existing(local, summary.id(), summary.current(), summary.name()));
                }
            }
            if (select == null) {
                failLoad(EditorResults.problem(Code.INVALID_ARGUMENT, "分镜内容草稿对应的分镜不在当前编排", null));
                return;
            }
            state.rows(rows);
            state.readOnly(false);
            contentDraft(draft.head().id()).adoptRestored(draft);
            finishRestore(token, select);
        }));
    }

    private CompletionStage<Result<Detail>> readDetail(Ref base) {
        return EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), base)).thenApply(result -> {
            if (result.status() != Status.OK) return result;
            Detail detail = result.value();
            if (detail.kind() != Kind.SHOT || !base.equals(detail.info().ref())
                    || !(detail.content() instanceof TextContent)) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜详情与请求版本不一致");
            }
            return result;
        });
    }

    /** Display reads never retarget a dirty edit or participate in receipt application. */
    public CompletionStage<Result<Detail>> loadShotDetail(DraftId local) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        ShotRow row = state.row(local);
        if (row == null || row.isNew() || row.dirty()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前分镜不能重读详情"));
        }
        long token = detailToken.next();
        long edits = editVersion;
        DraftId selection = state.selectedLocal();
        Ref filter = state.filterScript();
        boolean inSave = saving(), unknown = hasPendingUnknown();
        detailProblem = null;
        return ui.deliver(() -> readDetail(row.base())).thenApply(result -> {
            if (!live() || !detailToken.accepts(token) || state.row(local) != row
                    || !Objects.equals(selection, state.selectedLocal()) || !Objects.equals(filter, state.filterScript())
                    || edits != editVersion || inSave != saving() || unknown != hasPendingUnknown()) {
                return EditorResults.failed(Code.STALE_QUERY, "分镜已切换或编辑状态已变化");
            }
            if (result.status() == Status.OK) {
                state.replaceRow(row.withDetail(result.value()));
            } else if (local.equals(selection)) {
                detailProblem = result.problem();
            }
            changed();
            return result;
        });
    }

    public void selectRow(DraftId local) {
        if (!live() || !state.loaded() || discarding) return;
        ShotRow row = state.row(local);
        if (row == null || (state.readOnly() && !local.equals(state.selectedLocal()))) return;
        if (!local.equals(state.selectedLocal())) loadToken.invalidate();
        detailToken.invalidate();
        detailProblem = null;
        state.selectedLocal(local);
        changed();
        if (!row.isNew() && !row.detailLoaded()) {
            loadShotDetail(local);
        }
    }

    // ---------------------------------------------------------------- editing

    public Result<ShotRow> addShot() {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (state.filterActive()) return EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能新增分镜");
        if (state.stale()) return EditorResults.failed(Code.STATE_CONFLICT, "顺序依据已变化，请重读后新增");
        detailToken.invalidate();
        detailProblem = null;
        var row = ShotRow.fresh(new DraftId(UUID.randomUUID()), null, "新分镜");
        state.rows().add(row);
        state.selectedLocal(row.local());
        orderCheckpoint = null;
        markOrderEdited();
        return EditorResults.ok(row);
    }

    public Result<Unit> onNameChanged(DraftId local, String value) {
        return editField(local, value, 0);
    }

    public Result<Unit> onDescriptionChanged(DraftId local, String value) {
        return editField(local, value, 1);
    }

    public Result<Unit> onActionChanged(DraftId local, String value) {
        return editField(local, value, 2);
    }

    public Result<Unit> onDialogueChanged(DraftId local, String value) {
        return editField(local, value, 3);
    }

    private Result<Unit> editField(DraftId local, String value, int field) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (state.filterActive()) return EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能编辑");
        ShotRow row = state.row(local);
        if (row == null) return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在");
        if (!row.isNew() && !row.detailLoaded()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请先读取该分镜详情");
        }
        String next = value == null ? "" : value;
        ShotRow updated = switch (field) {
            case 0 -> next.equals(row.name()) ? row : row.withName(next);
            case 1 -> next.equals(row.description()) ? row : row.withDescription(next);
            case 2 -> next.equals(row.action()) ? row : row.withAction(next);
            default -> next.equals(row.dialogue()) ? row : row.withDialogue(next);
        };
        if (updated == row) return EditorResults.ok(Unit.DONE);
        state.replaceRow(updated);
        if (updated.isNew()) markOrderEdited();
        else markContentEdited(updated);
        return EditorResults.ok(Unit.DONE);
    }

    /** Sets or clears the exact SCRIPT version associated with one shot. */
    public CompletionStage<Result<Unit>> setScriptRef(DraftId local, Ref scriptRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!editable()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑"));
        if (state.filterActive()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能编辑"));
        ShotRow row = state.row(local);
        if (row == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在"));
        if (!row.isNew() && !row.detailLoaded()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先读取该分镜详情"));
        }
        if (scriptRef == null) {
            detailToken.invalidate();
            if (row.scriptRef() == null) return EditorResults.completed(EditorResults.ok(Unit.DONE));
            return applyScriptRef(row.withScriptRef(null));
        }
        long token = detailToken.next();
        DraftId selection = state.selectedLocal();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), scriptRef)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!editable() || !detailToken.accepts(token) || state.filterActive()
                            || !Objects.equals(selection, state.selectedLocal()) || !row.sameBasis(state.row(local))) {
                        return EditorResults.completed(EditorResults.failed(Code.STALE_QUERY, "分镜已变化，请重新选择引用"));
                    }
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Unit>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (value.kind() != Kind.SCRIPT || !scriptRef.equals(value.info().ref())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "关联脚本必须是指定脚本的具体版本", "script"));
                    }
                    if (value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT,
                                "所选脚本版本当前不可用", "script"));
                    }
                    ShotRow current = state.row(local);
                    if (current == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在"));
                    return applyScriptRef(current.withScriptRef(scriptRef));
                }));
    }

    private CompletionStage<Result<Unit>> applyScriptRef(ShotRow updated) {
        state.replaceRow(updated);
        if (updated.isNew()) markOrderEdited();
        else markContentEdited(updated);
        return EditorResults.completed(EditorResults.ok(Unit.DONE));
    }

    public CompletionStage<Result<LinkSlot>> addReference(DraftId local, Ref ref, Use use, String note,
                                                         String displayName, long versionNumber) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!editable()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑"));
        if (state.filterActive()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能编辑"));
        ShotRow row = state.row(local);
        if (row == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在"));
        if (!row.isNew() && !row.detailLoaded()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "请先读取该分镜详情"));
        }
        if (ref == null || use == null || !allowedUse(use)) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不支持该引用用途", "references"));
        }
        long token = detailToken.next();
        DraftId selection = state.selectedLocal();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), ref)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!editable() || !detailToken.accepts(token) || state.filterActive()
                            || !Objects.equals(selection, state.selectedLocal()) || !row.sameBasis(state.row(local))) {
                        return EditorResults.completed(EditorResults.failed(Code.STALE_QUERY, "分镜已变化，请重新选择引用"));
                    }
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<LinkSlot>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (!ref.equals(value.info().ref())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "所选版本不一致", "references"));
                    }
                    if (value.info().content() != Access.AVAILABLE || !value.info().ability().readable()) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "所选版本当前不可用", "references"));
                    }
                    String mismatch = kindMismatch(use, value.kind(), value.content());
                    if (mismatch != null) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, mismatch, "references"));
                    }
                    ShotRow current = state.row(local);
                    if (current == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在"));
                    boolean duplicate = current.references().stream()
                            .anyMatch(slot -> !slot.removalPending() && slot.ref().equals(ref) && slot.use() == use);
                    if (duplicate) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "重复引用", "references"));
                    }
                    int number = current.references().size() + 1;
                    String position = "ref-" + number;
                    while (positionTaken(current, position)) position = "ref-" + (++number);
                    var slot = new LinkSlot(position, ref, use, note,
                            displayName == null || displayName.isBlank() ? value.name() : displayName,
                            versionNumber > 0 ? versionNumber : value.info().versionNumber());
                    var refs = new ArrayList<>(current.references());
                    refs.add(slot);
                    ShotRow updated = current.withReferences(refs);
                    state.replaceRow(updated);
                    if (updated.isNew()) markOrderEdited();
                    else markContentEdited(updated);
                    return EditorResults.completed(EditorResults.ok(slot));
                }));
    }

    public CompletionStage<Result<LinkSlot>> addReference(DraftId local, Ref ref, Use use, String note) {
        return addReference(local, ref, use, note, null, 0);
    }

    public CompletionStage<Result<LinkSlot>> addReference(DraftId local, Ref ref, Use use) {
        return addReference(local, ref, use, null, null, 0);
    }

    private static boolean allowedUse(Use use) {
        return use == Use.CHARACTER || use == Use.SCENE || use == Use.PROP || use == Use.MATERIAL;
    }

    private static String kindMismatch(Use use, Kind kind, org.panelweft.api.Content content) {
        return switch (use) {
            case CHARACTER -> kind == Kind.CHARACTER ? null : "角色引用只能指向角色版本";
            case SCENE -> kind == Kind.SCENE ? null : "场景引用只能指向场景版本";
            case PROP -> kind == Kind.PROP ? null : "道具引用只能指向道具版本";
            case MATERIAL -> kind == Kind.IMAGE || kind == Kind.FRAME
                    ? (content instanceof ImageContent ? null : "素材引用必须是图像或画格")
                    : "素材引用只能指向图像或画格版本";
            default -> "分镜不支持该引用用途";
        };
    }

    private static boolean positionTaken(ShotRow row, String position) {
        return row.references().stream().anyMatch(slot -> slot.position().equals(position));
    }

    public void toggleReferenceRemoval(DraftId local, LinkSlot slot) {
        if (!editable() || state.filterActive() || slot == null) return;
        ShotRow row = state.row(local);
        if (row == null || !row.detailLoaded() || !row.references().contains(slot)) return;
        slot.toggleRemoval();
        ShotRow updated = row.withReferences(row.references());
        state.replaceRow(updated);
        if (updated.isNew()) markOrderEdited();
        else markContentEdited(updated);
    }

    // ---------------------------------------------------------------- order moves

    public Result<Unit> moveUnfiltered(int from, int to) {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (state.filterActive()) return EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能调序");
        if (state.stale()) return EditorResults.failed(Code.STATE_CONFLICT, "顺序依据已变化，请重读后调整");
        var moved = planner.moveUnfiltered(state.rows(), from, to);
        if (moved.status() != Status.OK) return new Result<>(moved.status(), null, moved.problem());
        if (orderCheckpoint == null) {
            orderCheckpoint = new ArrayList<>();
            for (ShotRow row : state.rows()) orderCheckpoint.add(row.local());
        }
        state.rows(moved.value());
        markOrderEdited();
        return EditorResults.ok(Unit.DONE);
    }

    public Result<Unit> moveUp(DraftId local) {
        int index = state.indexOf(local);
        if (index <= 0) return EditorResults.failed(Code.INVALID_ARGUMENT, "已在首位");
        return moveUnfiltered(index, index - 1);
    }

    public Result<Unit> moveDown(DraftId local) {
        int index = state.indexOf(local);
        if (index < 0 || index >= state.rows().size() - 1) return EditorResults.failed(Code.INVALID_ARGUMENT, "已在末位");
        return moveUnfiltered(index, index + 1);
    }

    /** Restores the order captured before the first pending move; content and selection stay. */
    public Result<Unit> cancelReorder() {
        if (!editable()) return EditorResults.failed(Code.STATE_CONFLICT, "当前不能编辑");
        if (state.filterActive()) return EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能调序");
        if (orderCheckpoint == null) return EditorResults.failed(Code.STATE_CONFLICT, "没有待取消的调序");
        Map<DraftId, ShotRow> byLocal = new LinkedHashMap<>();
        for (ShotRow row : state.rows()) byLocal.put(row.local(), row);
        var restored = new ArrayList<ShotRow>();
        for (DraftId local : orderCheckpoint) {
            ShotRow row = byLocal.remove(local);
            if (row != null) restored.add(row);
        }
        for (ShotRow row : state.rows()) {
            if (byLocal.containsKey(row.local())) restored.add(row);
        }
        orderCheckpoint = null;
        state.rows(restored);
        markOrderEdited();
        return EditorResults.ok(Unit.DONE);
    }

    // ---------------------------------------------------------------- draft staging

    private ShotOrder orderDraftSnapshot() {
        var members = new ArrayList<ShotMember>();
        for (ShotRow row : state.rows()) {
            if (row.isNew()) {
                members.add(new ShotMember(row.local(), null, row.copiedFrom(), row.edit()));
            } else if (row.dirty()) {
                members.add(new ShotMember(row.local(), row.base(), null, row.edit()));
            } else {
                members.add(new ShotMember(row.local(), row.base(), null, null));
            }
        }
        return new ShotOrder(state.orderRevision(), members, state.pendingRemovals(), null);
    }

    private void markOrderEdited() {
        if (!editable() || state.filterActive()) return;
        editVersion++;
        advanceOrderDraft();
        saves.onEdit(sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    private void markContentEdited(ShotRow row) {
        if (!editable() || state.filterActive()) return;
        if (row.baseLinkRevision() == null) return;
        editVersion++;
        DraftCoordinator coordinator = contentDraft(row.contentDraftId());
        coordinator.markNewEdit(row.edit());
        if (orderDraftId.equals(topDraftId())) advanceOrderDraft();
        saves.onEdit(sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    private void advanceOrderDraft() {
        DraftMark mark = orderDrafts.markNewEdit(orderDraftSnapshot());
        state.orderSequence(mark.sequence());
    }

    /** A read never schedules a put. Promote a changed basis at the next explicit write. */
    private void prepareOrderDraft() {
        if (orderDrafts.dirty() && !orderDraftSnapshot().equals(orderDrafts.latestSnapshot())) {
            advanceOrderDraft();
        }
    }

    // ---------------------------------------------------------------- filter (read-only)

    public CompletionStage<Result<ShotFilterMatch>> setFilterScript(Ref scriptRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "尚未加载"));
        if (scriptRef == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "未指定筛选脚本"));
        }
        if (saving() || hasPendingUnknown() || discarding || state.readOnly()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        loadToken.invalidate();
        detailToken.invalidate();
        state.filterScript(scriptRef);
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(true);
        long token = filterToken.next();
        Order snapshot = baseOrder;
        changed();
        Query query = new Query(session, UUID.randomUUID());
        return ui.deliver(() -> matcher.match(snapshot, scriptRef, query, null))
                .thenCompose(result -> ui.deliver(() -> {
                    if (!live() || !filterToken.accepts(token) || !scriptRef.equals(state.filterScript())) {
                        return EditorResults.completedFailure(Code.SESSION_INVALID);
                    }
                    state.filterLoading(false);
                    if (result.status() == Status.OK) {
                        state.filterMatch(result.value());
                        state.filterProblem(null);
                        changed();
                        return EditorResults.completed(result);
                    }
                    state.filterMatch(null);
                    state.filterProblem(result.problem());
                    changed();
                    return EditorResults.completed(result);
                }));
    }

    public void clearFilter() {
        if (closed) return;
        loadToken.invalidate();
        detailToken.invalidate();
        filterToken.invalidate();
        state.filterScript(null);
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(false);
        changed();
    }

    /**
     * Leaves the read-only filter, re-reads the authoritative SHOTS revision and shows the
     * full order again. Local edits and selection are preserved; no write is submitted and
     * an explicit move/save is still required before anything changes formally.
     */
    public CompletionStage<Result<Order>> returnToFullOrder() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "尚未加载"));
        }
        if (saving() || hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对，暂不能重读顺序"));
        }
        clearFilter();
        return reloadOrderInternal(false);
    }

    /**
     * Re-reads the order revision and recomputes the current read-only script filter without
     * touching drafts or submitting anything. Used after a stale match or failed read.
     */
    public CompletionStage<Result<ShotFilterMatch>> retryFilter() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "尚未加载"));
        }
        Ref script = state.filterScript();
        if (script == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前没有筛选"));
        }
        if (saving() || hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对，暂不能重读顺序"));
        }
        long token = filterToken.next();
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(true);
        changed();
        return reloadOrderInternal(false).thenCompose(reloaded -> {
            if (!live() || !filterToken.accepts(token) || !script.equals(state.filterScript())) {
                return EditorResults.completedFailure(Code.STALE_QUERY);
            }
            if (reloaded.status() != Status.OK) {
                if (live() && script.equals(state.filterScript())) {
                    state.filterLoading(false);
                    state.filterProblem(reloaded.problem());
                    changed();
                }
                return EditorResults.completed(new Result<ShotFilterMatch>(reloaded.status(), null,
                        reloaded.problem()));
            }
            return setFilterScript(script);
        });
    }

    /** Events invalidate any filter match; the local full order and edits are preserved. */
    public boolean onExternalEvent(org.panelweft.api.Topic topic, Ref version) {
        if (!live() || !state.loaded() || state.readOnly() || discarding) return false;
        boolean relevant = topic == org.panelweft.api.Topic.ORDER_CHANGED;
        if (!relevant && version != null) {
            if (state.filterScript() != null && version.asset().equals(state.filterScript().asset())) relevant = true;
            for (ShotRow row : state.rows()) {
                if (version.asset().equals(row.assetId()) || row.base() != null
                        && version.asset().equals(row.base().asset())) relevant = true;
            }
        }
        if (!relevant) return false;
        loadToken.invalidate();
        state.stale(true);
        if (dirty() && !saving() && !hasPendingUnknown()) {
            orderProblem = EditorResults.problem(Code.STALE_QUERY, "正式分镜已变化，已保留本地输入和原基准，请重读核对。", null);
        }
        if (state.filterActive()) {
            filterToken.invalidate();
            state.filterMatch(null);
            state.filterLoading(false);
            state.filterProblem(EditorResults.problem(Code.STALE_QUERY, "筛选依据已变化，请重读", null));
        }
        changed();
        return true;
    }

    /** Flushes the current order/content drafts for a keep-draft leave; keeps input dirty. */
    public CompletionStage<Result<Unit>> keepCurrent() {
        if (!live() || !state.loaded() || leaveBlocked() || !dirty()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        prepareOrderDraft();
        CompletionStage<Result<Unit>> chain = CompletableFuture.completedFuture(EditorResults.ok(Unit.DONE));
        if (orderDrafts.dirty()) {
            chain = chain.thenCompose(previous -> previous.status() == Status.OK
                    ? orderDrafts.keepCurrent()
                    : CompletableFuture.completedFuture(previous));
        }
        for (DraftCoordinator coordinator : contentDrafts.values()) {
            if (!coordinator.dirty()) continue;
            chain = chain.thenCompose(previous -> previous.status() == Status.OK
                    ? coordinator.keepCurrent()
                    : CompletableFuture.completedFuture(previous));
        }
        return chain;
    }

    // ---------------------------------------------------------------- reload / conflict

    /** Automatic refresh never starts on a dirty editor. A pinned tab only reads its original Ref. */
    public CompletionStage<Result<Order>> refreshOrder() {
        if (dirty()) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        return reloadOrderInternal(false);
    }

    public CompletionStage<Result<Order>> reloadOrderAfterConflict() {
        if (state.filterActive()) {
            return retryFilter().thenApply(result -> result.status() == Status.OK
                    ? EditorResults.ok(baseOrder) : new Result<>(result.status(), null, result.problem()));
        }
        return reloadOrderInternal(false);
    }

    private record Refresh(long token, long edits, DraftId selected, Ref base, Ref filter, boolean discard) { }

    private boolean current(Refresh read) {
        ShotRow row = state.selectedRow();
        return live() && loadToken.accepts(read.token()) && editVersion == read.edits()
                && !saving() && !hasPendingUnknown() && discarding == read.discard()
                && Objects.equals(read.selected(), state.selectedLocal())
                && Objects.equals(read.base(), row == null ? null : row.base())
                && Objects.equals(read.filter(), state.filterScript());
    }

    private CompletionStage<Result<Order>> reloadOrderInternal(boolean discard) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded() || saving() || hasPendingUnknown() || discarding != discard) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
        ShotRow selected = state.selectedRow();
        if (state.readOnly()) return reloadSelection();
        var read = new Refresh(loadToken.next(), editVersion, state.selectedLocal(),
                selected == null ? null : selected.base(), state.filterScript(), discard);
        List<ShotRow> prior = discard ? List.of() : List.copyOf(state.rows());
        return ui.deliver(this::loadOrderData).thenCompose(loaded -> {
            if (!current(read)) return EditorResults.completedFailure(Code.STALE_QUERY);
            if (loaded.status() != Status.OK) return rejectReload(loaded);
            LoadedOrder data = loaded.value();
            var latest = new LinkedHashMap<AssetId, Summary>();
            for (Summary summary : data.summaries()) latest.put(summary.id(), summary);
            boolean structureEdited = !discard && (hasNewOrCopied() || !state.pendingRemovals().isEmpty()
                    || !prior.stream().map(ShotRow::assetId).toList().equals(baseOrder.members()));
            if (structureEdited && (!baseOrder.members().equals(data.order().members())
                    || baseOrder.revision() != state.orderRevision())) {
                return rejectReload(EditorResults.failed(Code.STRUCTURE_CONFLICT,
                        "本地和正式编排均已变化，已保留本地顺序。请取消本地调序后重读，或暂存草稿后另行核对。"));
            }
            // SHOTS protects membership and current versions. Same-version corrections
            // also require comparing the exact linkRevision of every locally edited row.
            var details = new LinkedHashMap<AssetId, Detail>();
            CompletionStage<Result<Unit>> checked = EditorResults.completed(EditorResults.ok(Unit.DONE));
            for (ShotRow row : prior) {
                if (row.isNew()) continue;
                Summary summary = latest.get(row.assetId());
                if (!row.dirty()) {
                    if (row.detailLoaded() && !row.local().equals(read.selected()) && summary != null) {
                        checked = checked.thenCompose(result -> result.status() != Status.OK
                                ? EditorResults.completed(result)
                                : readDetail(summary.current()).thenApply(detail -> {
                                    if (detail.status() == Status.OK) details.put(row.assetId(), detail.value());
                                    return result;
                                }));
                    }
                    continue;
                }
                if (summary == null || !row.base().equals(summary.current())) {
                    return rejectReload(EditorResults.failed(Code.VERSION_CONFLICT,
                            "分镜「" + row.name() + "」已移出编排或有新版本，保留原基准和本地输入。请暂存并核对。"));
                }
                checked = checked.thenCompose(result -> result.status() == Status.OK
                        ? checkBasis(row) : EditorResults.completed(result));
            }
            var checks = checkedOrder(data.order(), checked);
            return ui.deliver(() -> checks).thenCompose(result -> {
                if (!current(read)) return EditorResults.completedFailure(Code.STALE_QUERY);
                if (result.status() != Status.OK) return rejectReload(result);
                return installOrder(data.order(), latest, prior, structureEdited, details);
            });
        });
    }

    private CompletionStage<Result<Unit>> checkBasis(ShotRow row) {
        return readDetail(row.base()).thenApply(detail -> {
            if (detail.status() != Status.OK) return new Result<>(detail.status(), null, detail.problem());
            if (!row.base().equals(detail.value().info().current())
                    || !Objects.equals(row.baseLinkRevision(), detail.value().linkRevision())) {
                return EditorResults.failed(Code.VERSION_CONFLICT,
                        "分镜「" + row.name() + "」的版本或引用已变，保留原基准和本地输入。请暂存并核对。");
            }
            return EditorResults.ok(Unit.DONE);
        });
    }

    private CompletionStage<Result<Order>> checkedOrder(Order expected, CompletionStage<Result<Unit>> checks) {
        return checks.thenCompose(result -> {
            if (result.status() != Status.OK) {
                return EditorResults.completed(new Result<Order>(result.status(), null, result.problem()));
            }
            return EditorResults.guard(structures.order(new Query(session, UUID.randomUUID()), OrderKind.SHOTS))
                    .thenApply(actual -> actual.status() != Status.OK || expected.equals(actual.value())
                            ? actual : EditorResults.failed(Code.STALE_QUERY, "读取期间编排已变化，请重新读取"));
        });
    }

    private CompletionStage<Result<Order>> rejectReload(Result<?> error) {
        state.stale(true);
        orderProblem = error.problem();
        state.pendingProblem(orderProblem);
        changed();
        return EditorResults.completed(new Result<>(error.status(), null, error.problem()));
    }

    private CompletionStage<Result<Order>> installOrder(Order order, Map<AssetId, Summary> latest,
                                                         List<ShotRow> prior, boolean structureEdited,
                                                         Map<AssetId, Detail> details) {
        Map<AssetId, ShotRow> previous = new LinkedHashMap<>();
        for (ShotRow row : prior) if (!row.isNew()) previous.put(row.assetId(), row);
        var rows = new ArrayList<ShotRow>();
        if (structureEdited) {
            for (ShotRow row : prior) {
                rows.add(row.isNew() ? row : refreshedRow(latest.get(row.assetId()), row));
            }
        } else {
            for (AssetId id : order.members()) rows.add(refreshedRow(latest.get(id), previous.get(id)));
            orderCheckpoint = null;
            state.pendingRemovals().clear();
        }
        rows.replaceAll(row -> !row.isNew() && details.containsKey(row.assetId())
                ? row.withDetail(details.get(row.assetId())) : row);
        // Publish the order and revision together, then load the selection on demand.
        detailToken.invalidate();
        detailProblem = null;
        orderProblem = null;
        AssetId selected = state.selectedRow() == null ? null : state.selectedRow().assetId();
        baseOrder = order;
        state.orderRevision(order.revision());
        state.rows(rows);
        if (state.selectedRow() == null) {
            state.selectedLocal(rows.stream().filter(r -> selected != null && selected.equals(r.assetId()))
                    .map(ShotRow::local).findFirst().orElse(rows.isEmpty() ? null : rows.getFirst().local()));
        }
        state.stale(false);
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
        return reloadSelection();
    }

    private static ShotRow refreshedRow(Summary summary, ShotRow old) {
        if (old != null && old.dirty()) return old;
        DraftId id = old == null ? new DraftId(UUID.randomUUID()) : old.local();
        return ShotRow.existing(id, summary.id(), summary.current(), summary.name());
    }

    private CompletionStage<Result<Order>> reloadSelection() {
        ShotRow row = state.selectedRow();
        if (row == null || row.isNew() || row.dirty()) return EditorResults.completed(EditorResults.ok(baseOrder));
        return loadShotDetail(row.local()).thenApply(result -> result.status() == Status.OK
                ? EditorResults.ok(baseOrder) : new Result<>(result.status(), null, result.problem()));
    }

    // ---------------------------------------------------------------- SaveCoordinator.Target

    @Override public Action action() { return Action.SAVE_SHOTS; }

    @Override
    public boolean ownsPending(PendingOperation operation) {
        if (operation == null || operation.submitted() == null) return false;
        if (operation.key().action() != Action.SAVE_SHOTS) return false;
        if (!session.project().equals(operation.key().project())) return false;
        DraftId draft = operation.submitted().draft();
        if (draft.equals(orderDraftId)) return true;
        if (contentDrafts.containsKey(draft)) return true;
        return state.rows().stream().anyMatch(row -> row.contentDraftId().equals(draft));
    }

    @Override
    public Result<Edit> encode(long sequence) {
        if (state.filterActive()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能提交完整编排");
        }
        if (!state.loaded() || state.readOnly()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "当前不能保存");
        }
        if (state.stale() || discarding || conflict()) {
            return EditorResults.failed(Code.STATE_CONFLICT, "请先核对编排、版本与草稿冲突");
        }
        Result<ShotOrder> built = planner.build(state.rows(), state.orderRevision(), state.pendingRemovals());
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
        if (orderDrafts.dirty() && !built.value().equals(orderDrafts.latestSnapshot())) {
            return EditorResults.failed(Code.STATE_CONFLICT, "编排草稿已变化，请核对后再保存");
        }
        return EditorResults.ok(built.value());
    }

    @Override
    public CompletionStage<Void> onSaveOk(Receipt receipt, SaveAttempt attempt) {
        if (!live() || !state.loaded()) {
            throw new EditorApplyException(EditorResults.problem(Code.PENDING, "保存结果应用待核对", null));
        }
        if (!attempt.key().equals(receipt.key())) {
            throw new EditorApplyException(EditorResults.problem(Code.PENDING, "保存回执与操作不符", null));
        }
        var bindings = new LinkedHashMap<DraftId, Binding>();
        for (Binding binding : receipt.versions()) {
            if (binding.local() == null) {
                throw new EditorApplyException(EditorResults.problem(Code.PENDING, "回执缺少成员绑定", null));
            }
            boolean known = state.rows().stream().anyMatch(row -> row.local().equals(binding.local())
                    || row.contentDraftId().equals(binding.local()));
            if (!known || bindings.put(binding.local(), binding) != null) {
                throw new EditorApplyException(EditorResults.problem(Code.PENDING, "回执成员不属于当前编排", null));
            }
        }
        if (attempt.snapshot() instanceof ShotOrder submitted) {
            for (ShotMember member : submitted.members()) {
                if (member.edit() != null && !bindings.containsKey(member.local())) {
                    // A re-save of unchanged content may return no new version; only new/copied members require one.
                    if (member.base() == null || member.copiedFrom() != null) {
                        throw new EditorApplyException(EditorResults.problem(Code.PENDING, "新分镜缺少正式绑定", null));
                    }
                }
            }
        }
        // A restored editor may only have the original mark and its receipt.
        if (!frozenOrderSet && attempt.snapshot() == null) {
            frozenContentMarks.clear();
            if (orderDraftId.equals(attempt.submitted().draft())) {
                frozenOrderSeq = attempt.snapshotSeq();
                frozenOrderSet = true;
            } else {
                frozenOrderSeq = orderDrafts.sequence();
                frozenOrderSet = true;
                frozenContentMarks.put(attempt.submitted().draft(), attempt.snapshotSeq());
            }
        }
        if (receipt.structureRevision() == null) {
            throw new EditorApplyException(EditorResults.problem(Code.PENDING, "回执缺少正式编排修订，请核对原操作", null));
        }
        return applyBindingsAndReload(bindings, receipt.structureRevision(), attempt);
    }

    private CompletionStage<Void> applyBindingsAndReload(Map<DraftId, Binding> bindings, long newRevision,
                                                         SaveAttempt attempt) {
        Map<DraftId, ShotMember> submittedMembers = new LinkedHashMap<>();
        if (attempt.snapshot() instanceof ShotOrder submitted) {
            for (ShotMember member : submitted.members()) submittedMembers.put(member.local(), member);
        }
        // Read back the receipt's exact versions before changing any row. In particular
        // a selection change cannot cancel a save read or replace input typed meanwhile.
        var details = new LinkedHashMap<DraftId, Detail>();
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (Binding binding : bindings.values()) {
            ShotRow row = state.row(binding.local());
            ShotMember member = submittedMembers.get(binding.local());
            if (row == null || row.assetId() != null && !row.assetId().equals(binding.saved().asset())
                    || attempt.snapshot() != null && (member == null || member.edit() == null)) {
                throw new EditorApplyException(EditorResults.problem(Code.PENDING, "正式绑定与提交成员不匹配", null));
            }
            chain = chain.thenCompose(ignored -> readDetail(binding.saved()).thenAccept(result -> {
                if (result.status() != Status.OK) {
                    throw new EditorApplyException(EditorResults.problem(Code.PENDING,
                            "保存结果应用待核对，请重试核对原操作", null));
                }
                details.put(binding.local(), result.value());
            }));
        }
        return chain.thenCompose(ignored -> ui.deliver(() -> {
            if (!live()) throw new EditorApplyException(EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null));
            var updated = new ArrayList<ShotRow>();
            for (ShotRow row : state.rows()) {
                ShotMember member = submittedMembers.get(row.local());
                Detail detail = details.get(row.local());
                boolean covered = member != null && member.edit() != null && row == frozenRows.get(row.local())
                        && Objects.equals(row.base(), member.base()) && member.edit().equals(row.edit())
                        && (row.isNew() || sameContentSequence(row));
                if (detail != null) {
                    // A corrected reference set must not silently become the basis
                    // for a later edit which still contains the original references.
                    if (!covered && row.dirty() && !detail.original().equals(detail.effective())
                            && !detail.info().ref().equals(row.base())) {
                        throw new EditorApplyException(EditorResults.problem(Code.PENDING,
                                "保存后的引用已被更正，请先核对本地输入", null));
                    }
                    updated.add(row.afterSave(detail, !covered && row.dirty()));
                } else if (covered && !row.isNew()) {
                    // Core omits the binding of an unchanged existing member.
                    updated.add(row.withDirty(false));
                } else {
                    updated.add(row);
                }
            }
            state.rows(updated);
            state.orderRevision(newRevision);
            if (attempt.snapshot() instanceof ShotOrder submitted) {
                var ids = submitted.members().stream().map(m -> bindings.containsKey(m.local())
                        ? bindings.get(m.local()).saved().asset() : m.base().asset()).toList();
                baseOrder = new Order(OrderKind.SHOTS, newRevision, ids);
                // A later move can be cancelled only back to the newly committed list.
                orderCheckpoint = state.rows().stream().map(ShotRow::assetId).toList().equals(ids) ? null
                        : submitted.members().stream().map(ShotMember::local).toList();
                state.pendingRemovals().removeAll(submitted.removed());
                state.stale(false);
                orderProblem = null;
            } else {
                // Recovery has no frozen member list. Never certify the local sequence
                // using an unrelated revision from a later order query.
                state.stale(true);
            }
            state.pendingProblem(null);
            boolean newer = orderDrafts.sequence() > frozenOrderSeq || state.rows().stream().anyMatch(ShotRow::dirty);
            if (!newer) {
                draftIdentity = false;
                draftAddress = null;
                state.saveStatus(SaveStatus.SAVED);
                changed();
                return CompletableFuture.completedFuture(null);
            }
            state.saveStatus(SaveStatus.DIRTY);
            var rebinds = new ArrayList<CompletionStage<DraftRebase>>();
            if (orderDrafts.sequence() > frozenOrderSeq && frozenOrderSet) {
                DraftMark mark = orderDraftId.equals(attempt.submitted().draft())
                        ? attempt.submitted() : new DraftMark(orderDraftId, frozenOrderSeq);
                rebinds.add(orderDrafts.rebindAfterSave(mark, orderDraftSnapshot()));
            }
            for (Map.Entry<DraftId, Long> entry : frozenContentMarks.entrySet()) {
                DraftCoordinator coordinator = contentDrafts.get(entry.getKey());
                if (coordinator == null || coordinator.sequence() <= entry.getValue()) continue;
                ShotRow row = state.rows().stream().filter(r -> r.contentDraftId().equals(entry.getKey()))
                        .findFirst().orElse(null);
                if (row == null) continue;
                DraftMark mark = new DraftMark(entry.getKey(), entry.getValue());
                rebinds.add(coordinator.rebindAfterSave(mark, row.edit()));
            }
            if (rebinds.isEmpty()) {
                changed();
                return CompletableFuture.completedFuture(null);
            }
            CompletionStage<Void> all = CompletableFuture.completedFuture(null);
            for (CompletionStage<DraftRebase> stage : rebinds) {
                all = all.thenCompose(x -> stage).thenAccept(outcome -> {
                    if (outcome == DraftRebase.READ_FAILED || outcome == DraftRebase.CONFLICT) {
                        throw new EditorApplyException(EditorResults.problem(Code.PENDING,
                                "分镜新输入尚未完成改绑，请核对原操作", null));
                    }
                });
            }
            return all.thenAccept(x -> changed());
        }));
    }

    private boolean sameContentSequence(ShotRow row) {
        DraftCoordinator channel = contentDrafts.get(row.contentDraftId());
        long sequence = channel == null ? 0L : channel.sequence();
        return Objects.equals(frozenContentMarks.get(row.contentDraftId()), sequence);
    }

    @Override
    public void onCheck(Problem problem, SaveAttempt attempt) {
        state.pendingProblem(problem);
        state.saveStatus(SaveStatus.CHECK);
        changed();
    }

    @Override
    public void onFailed(Problem problem, SaveAttempt attempt) {
        state.pendingProblem(problem);
        state.saveStatus(SaveStatus.FAILED);
        changed();
    }

    @Override
    public void onUnknown(SaveAttempt attempt) {
        pendingDraft = attempt.submitted().draft();
        state.pendingProblem(attempt.problem());
        state.saveStatus(SaveStatus.AWAITING_VERIFY);
        changed();
    }

    /** Structure conflicts are never auto-rebased; the user re-reads and re-applies explicitly. */
    @Override public boolean canRebase(Code code) { return false; }

    @Override public void installRebase(Ref current, long linkRevision) { }

    // ---------------------------------------------------------------- commands

    public CompletionStage<Result<Receipt>> save() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded() || state.readOnly()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前不能保存"));
        }
        if (state.filterActive()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "筛选只读，清除筛选后才能提交完整编排"));
        }
        if (!saving() && !hasPendingUnknown()) {
            if (!dirty() || state.stale() || discarding) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT,
                        state.stale() ? "编排或版本已变化，请先重读核对" : "当前没有可保存的修改"));
            }
            prepareOrderDraft();
        }
        return saves.save(this);
    }

    public CompletionStage<Result<Receipt>> confirmDuplicate() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        PendingCheck check = saves.pendingCheck();
        if (check == null) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待确认的同名结果"));
        return saves.confirmCheck(check, this);
    }

    public void cancelCheck() {
        if (!live()) return;
        saves.cancelCheck();
        state.pendingProblem(null);
        state.saveStatus(saves.status());
        changed();
    }

    public CompletionStage<Result<Lookup>> verifyUnknown() {
        return saves.verifyUnknown(this);
    }

    public CompletionStage<Result<Lookup>> recover(PendingOperation operation) {
        if (ownsPending(operation) && !hasPendingUnknown()) pendingDraft = operation.submitted().draft();
        return saves.recover(operation, this);
    }

    public CompletionStage<Result<Unit>> retryAcknowledge() {
        return saves.retryAcknowledge().thenCompose(result -> ui.deliver(() -> {
            changed();
            return EditorResults.completed(result);
        }));
    }

    /** Discards the order and content drafts after the user confirmed, then reloads the order. */
    public CompletionStage<Result<Unit>> discardConfirmed() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (saving() || hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "保存结果待核对"));
        }
        if (discarding) return EditorResults.completedFailure(Code.STATE_CONFLICT);
        discarding = true;
        loadToken.invalidate();
        detailToken.invalidate();
        changed();
        long orderSeq = orderDrafts.sequence();
        boolean hadOrder = orderDrafts.dirty();
        Map<DraftId, Long> contentSeqs = new LinkedHashMap<>();
        for (Map.Entry<DraftId, DraftCoordinator> entry : contentDrafts.entrySet()) {
            if (entry.getValue().dirty()) contentSeqs.put(entry.getKey(), entry.getValue().sequence());
        }
        CompletionStage<Result<Unit>> chain = hadOrder ? orderDrafts.discard(new DraftMark(orderDraftId, orderSeq))
                : EditorResults.completed(EditorResults.ok(Unit.DONE));
        for (Map.Entry<DraftId, Long> entry : contentSeqs.entrySet()) {
            DraftCoordinator coordinator = contentDrafts.get(entry.getKey());
            chain = chain.thenCompose(result -> result.status() == Status.OK
                    ? coordinator.discard(new DraftMark(entry.getKey(), entry.getValue()))
                    : CompletableFuture.completedFuture(result));
        }
        return chain.thenCompose(result -> ui.<Result<Unit>>deliver(() -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (result.status() != Status.OK) {
                changed();
                return EditorResults.completed(result);
            }
            state.saveStatus(SaveStatus.CLEAN);
            state.pendingProblem(null);
            if (state.filterActive()) clearFilter();
            saves.cancelCheck();
            return reloadOrderInternal(true).thenApply(reloaded -> reloaded.status() == Status.OK
                    ? EditorResults.ok(Unit.DONE) : new Result<Unit>(reloaded.status(), null, reloaded.problem()));
        })).whenComplete((ignored, error) -> {
            discarding = false;
            if (!live()) return;
            // A later channel or the order read may have failed after a discard
            // retired one of the marks. Keep every still-visible edit recoverable.
            if ((error != null || ignored.status() != Status.OK) && (dirty() || state.stale())) {
                if (hadOrder && !orderDrafts.dirty()) advanceOrderDraft();
                for (var id : contentSeqs.keySet()) {
                    ShotRow row = state.row(id);
                    if (row != null && row.dirty() && !contentDraft(id).dirty()) contentDraft(id).markNewEdit(row.edit());
                }
            }
            changed();
        });
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        loadToken.invalidate();
        filterToken.invalidate();
        detailToken.invalidate();
        saves.close();
        orderDrafts.close();
        contentDrafts.values().forEach(DraftCoordinator::close);
        contentDrafts.clear();
    }
}
