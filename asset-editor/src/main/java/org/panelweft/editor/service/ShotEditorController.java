package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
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
import org.panelweft.api.Removal;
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
import org.panelweft.editor.model.DraftState;
import org.panelweft.editor.model.LinkSlot;
import org.panelweft.editor.model.PendingCheck;
import org.panelweft.editor.model.SaveAttempt;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.model.ShotEditState;
import org.panelweft.editor.model.ShotFilterMatch;
import org.panelweft.editor.model.ShotRow;
import org.panelweft.editor.runtime.RequestToken;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.Location;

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
    private final DraftId orderDraftId;
    private final DraftCoordinator orderDrafts;
    private final Map<DraftId, DraftCoordinator> contentDrafts = new LinkedHashMap<>();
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
        this.orderDraftId = Objects.requireNonNull(orderDraftId, "orderDraftId");
        state.orderDraftId(orderDraftId);
        this.orderDrafts = new DraftCoordinator(session, orderDraftId, draftService, ui, this.alive,
                snapshot -> onCoordinatorState());
        this.matcher = new ShotFilterMatcher(queries, structures);
        this.saves = new SaveCoordinator(session, commands, structures, projects, this, ui, this.alive,
                this::onSaveState);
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
        return saving() || hasPendingUnknown() || saves.acknowledging() || saves.hasPendingAck();
    }
    public boolean loaded() { return state.loaded(); }
    public Problem loadProblem() { return loadProblem; }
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
                && !hasPendingUnknown() && pendingCheck() == null && !saving() && !orderDrafts.conflict()
                    && saves.planAllowsSave();
    }

    private boolean live() {
        return !closed && alive.getAsBoolean();
    }

    private boolean editable() {
        return live() && state.loaded() && !state.readOnly();
    }

    private void changed() {
        if (!closed) listener.run();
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
        return contentDrafts.computeIfAbsent(id, key -> new DraftCoordinator(session, key, draftService, ui,
                alive, snapshot -> onCoordinatorState()));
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

    @Override public DraftId draftId() { return topDraftId(); }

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
        if (!orderDraftId.equals(top)) {
            for (DraftCoordinator coordinator : contentDrafts.values()) {
                if (!coordinator.draftId().equals(top)
                        && !frozenContentMarks.containsKey(coordinator.draftId())) {
                    coordinator.onSaveUnknown(attempt);
                }
            }
        } else {
            for (DraftCoordinator coordinator : contentDrafts.values()) {
                if (!frozenContentMarks.containsKey(coordinator.draftId())) {
                    coordinator.onSaveUnknown(attempt);
                }
            }
        }
        frozenContentMarks.clear();
        frozenOrderSet = false;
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
                    if (draft.edit() instanceof ShotOrder order) {
                        loadOrderDraft(draft, order, token);
                    } else if (draft.edit() instanceof AssetEdit edit && edit.kind() == Kind.SHOT) {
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
            Set<AssetId> seen = new HashSet<>();
            for (ShotMember member : orderEdit.members()) {
                if (member.base() == null) {
                    ShotRow row = fromEdit(member.local(), null, member.copiedFrom(), member.edit(), true);
                    rows.add(row);
                    continue;
                }
                AssetId asset = member.base().asset();
                Summary summary = byAsset.get(asset);
                seen.add(asset);
                String fallbackName = summary == null ? "分镜" : summary.name();
                Ref base = member.base();
                if (member.edit() != null) {
                    rows.add(fromEdit(member.local(), asset, null, member.edit(), false).withBase(base));
                } else {
                    rows.add(new ShotRow(member.local(), member.local(), asset, base, null, fallbackName,
                            "", "", "", null, List.of(), false, false, false, null, null));
                }
            }
            // Core members added after the draft was staged: keep them visible and mark stale.
            boolean stale = false;
            for (Summary summary : data.summaries()) {
                if (!seen.contains(summary.id())) {
                    stale = true;
                    DraftId local = new DraftId(UUID.randomUUID());
                    rows.add(ShotRow.existing(local, summary.id(), summary.current(), summary.name()));
                }
            }
            state.rows(rows);
            state.stale(stale);
            state.readOnly(false);
            state.loaded(true);
            state.pendingProblem(null);
            state.saveStatus(SaveStatus.DIRTY);
            state.orderSequence(draft.head().sequence());
            orderDrafts.adoptRestored(draft);
            loadContentDraftsForRows(data, rows, token, draft);
        }));
    }

    private void loadContentDraftsForRows(LoadedOrder data, List<ShotRow> rows, long token, Draft orderDraft) {
        // Existing rows whose content was staged separately restore their AssetEdit draft.
        loadContentDraftChain(rows, 0, data).whenComplete((ignored, error) -> ui.run(() -> {
            if (!live() || !loadToken.accepts(token)) {
                loadDone.complete(null);
                return;
            }
            DraftId select = rows.isEmpty() ? null : rows.getFirst().local();
            state.selectedLocal(select);
            changed();
            if (select != null) {
                ShotRow row = state.row(select);
                if (row != null && !row.isNew() && !row.detailLoaded()) {
                    loadShotDetail(select).whenComplete((r, e) -> ui.run(() -> loadDone.complete(null)));
                } else {
                    loadDone.complete(null);
                }
            } else {
                loadDone.complete(null);
            }
        }));
    }

    private CompletionStage<Void> loadContentDraftChain(List<ShotRow> rows, int index, LoadedOrder data) {
        if (index >= rows.size()) return CompletableFuture.completedFuture(null);
        ShotRow row = rows.get(index);
        if (row.isNew()) return loadContentDraftChain(rows, index + 1, data);
        DraftId id = row.contentDraftId();
        if (contentDrafts.containsKey(id) && contentDrafts.get(id).sequence() > 0) {
            return loadContentDraftChain(rows, index + 1, data);
        }
        return EditorResults.guard(draftService.read(new Query(session, UUID.randomUUID()), id))
                .thenCompose(read -> {
                    if (read.status() == Status.OK && read.value().isPresent()) {
                        Draft stored = read.value().get();
                        if (stored.edit() instanceof AssetEdit edit && edit.kind() == Kind.SHOT
                                && edit.base() != null && edit.base().equals(row.base())
                                && stored.head().kind() == Kind.SHOT) {
                            DraftCoordinator coordinator = contentDraft(id);
                            coordinator.adoptRestored(stored);
                            ShotRow applied = applyContentEdit(row, edit);
                            state.replaceRow(applied);
                        }
                    }
                    return loadContentDraftChain(rows, index + 1, data);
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
        if (edit.base() == null) {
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
            state.loaded(true);
            state.pendingProblem(null);
            state.saveStatus(SaveStatus.DIRTY);
            state.selectedLocal(select);
            DraftCoordinator coordinator = contentDraft(draft.head().id());
            coordinator.adoptRestored(draft);
            changed();
            ShotRow selected = state.row(select);
            if (selected != null && !selected.detailLoaded()) {
                loadShotDetail(select).whenComplete((r, e) -> ui.run(() -> loadDone.complete(null)));
            } else {
                loadDone.complete(null);
            }
        }));
    }

    /** Loads the exact detail of an existing row (summary-only list, detail on demand). */
    public CompletionStage<Result<Detail>> loadShotDetail(DraftId local) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        ShotRow row = state.row(local);
        if (row == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜不存在"));
        if (row.isNew()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "新分镜没有正式详情"));
        long token = detailToken.next();
        Ref base = row.base();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), base)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!live() || !detailToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
                    if (detail.status() != Status.OK) {
                        return EditorResults.completed(new Result<Detail>(detail.status(), null, detail.problem()));
                    }
                    Detail value = detail.value();
                    if (value.kind() != Kind.SHOT || !base.equals(value.info().ref())) {
                        return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "目标不是分镜版本"));
                    }
                    ShotRow current = state.row(local);
                    if (current == null || !base.equals(current.base())) {
                        return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "分镜基准已变化"));
                    }
                    TextContent content = value.content() instanceof TextContent text ? text : new TextContent("", "", "");
                    Ref script = null;
                    Link scriptLink = null;
                    var refs = new ArrayList<LinkSlot>();
                    for (Link link : value.effective()) {
                        if (link.use() == Use.SCRIPT) {
                            script = link.input();
                            scriptLink = link;
                        }
                        else refs.add(new LinkSlot(link.position(), link.input(), link.use(), link.note(), "", 0, link));
                    }
                    ShotRow updated = current.dirty()
                            ? current.withDetail(current.name(), current.description(), current.action(),
                            current.dialogue(), current.scriptRef(), current.scriptLink(),
                            current.references(), value.linkRevision())
                            : current.withDetail(value.name(), content.text(), content.action(), content.dialogue(),
                            script, scriptLink, refs, value.linkRevision());
                    state.replaceRow(updated);
                    changed();
                    return EditorResults.completed(EditorResults.ok(value));
                }));
    }

    public void selectRow(DraftId local) {
        if (!live() || !state.loaded()) return;
        ShotRow row = state.row(local);
        if (row == null) return;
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
            if (row.scriptRef() == null) return EditorResults.completed(EditorResults.ok(Unit.DONE));
            return applyScriptRef(row.withScriptRef(null));
        }
        long token = detailToken.next();
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), scriptRef)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!live() || !detailToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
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
        return ui.deliver(() -> EditorResults.guard(queries.detail(new Query(session, UUID.randomUUID()), ref)))
                .thenCompose(detail -> ui.deliver(() -> {
                    if (!live() || !detailToken.accepts(token)) return EditorResults.completedFailure(Code.SESSION_INVALID);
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
        if (row == null || !row.references().contains(slot)) return;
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
        if (closed || !state.loaded() || state.filterActive()) return;
        editVersion++;
        DraftMark mark = orderDrafts.markNewEdit(orderDraftSnapshot());
        state.orderSequence(mark.sequence());
        saves.onEdit(sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        changed();
    }

    private void markContentEdited(ShotRow row) {
        if (closed || !state.loaded() || state.filterActive()) return;
        if (row.baseLinkRevision() == null) return;
        editVersion++;
        DraftCoordinator coordinator = contentDraft(row.contentDraftId());
        DraftMark mark = coordinator.markNewEdit(row.edit());
        saves.onEdit(sequence());
        state.saveStatus(saves.status());
        state.pendingProblem(null);
        // Two or more edited existing shots merge into the complete order draft top mark.
        long dirtyRows = state.rows().stream().filter(r -> !r.isNew() && r.dirty()).count();
        if (dirtyRows >= 2) {
            orderDrafts.markNewEdit(orderDraftSnapshot());
            state.orderSequence(orderDrafts.sequence());
        }
        changed();
    }

    // ---------------------------------------------------------------- filter (read-only)

    public CompletionStage<Result<ShotFilterMatch>> setFilterScript(Ref scriptRef) {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!state.loaded()) return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "尚未加载"));
        if (scriptRef == null) {
            clearFilter();
            return EditorResults.completed(EditorResults.ok(new ShotFilterMatch(state.orderRevision(), null,
                    List.of(), List.of(), false)));
        }
        state.filterScript(scriptRef);
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(true);
        long token = filterToken.next();
        Order snapshot = baseOrder;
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
        return reloadOrderInternal(false, false);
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
        state.filterMatch(null);
        state.filterProblem(null);
        state.filterLoading(true);
        changed();
        return reloadOrderInternal(false, false).thenCompose(reloaded -> {
            if (reloaded.status() != Status.OK) {
                if (live() && script.equals(state.filterScript())) {
                    state.filterLoading(false);
                    state.filterProblem(reloaded.problem());
                    changed();
                }
                return EditorResults.completed(new Result<ShotFilterMatch>(reloaded.status(), null,
                        reloaded.problem()));
            }
            if (!live() || !script.equals(state.filterScript())) {
                return EditorResults.completedFailure(Code.SESSION_INVALID);
            }
            return setFilterScript(script);
        });
    }

    /** Events invalidate any filter match; the local full order and edits are preserved. */
    public boolean onExternalEvent(org.panelweft.api.Topic topic, Ref version) {
        if (closed || !state.loaded()) return false;
        boolean relevant = topic == org.panelweft.api.Topic.ORDER_CHANGED;
        if (!relevant && version != null) {
            if (state.filterScript() != null && version.asset().equals(state.filterScript().asset())) relevant = true;
            for (ShotRow row : state.rows()) {
                if (version.asset().equals(row.assetId()) || row.base() != null
                        && version.asset().equals(row.base().asset())) relevant = true;
            }
        }
        if (!relevant) return false;
        state.stale(true);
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
        if (closed || !state.loaded() || leaveBlocked() || !dirty()) {
            return EditorResults.completedFailure(Code.STATE_CONFLICT);
        }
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

    /** Re-reads the authoritative order when there is no local dirty input. */
    public CompletionStage<Result<Order>> refreshOrder() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (dirty() || saving() || hasPendingUnknown()) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "当前有未保存输入，请先保存或放弃"));
        }
        return reloadOrderInternal(true);
    }

    /**
     * After a STRUCTURE_CONFLICT the local order, selection and edits are kept. This re-reads
     * the current order revision and merges new/removed members without auto-submitting; the
     * user decides whether to save again with a new operation key.
     */
    public CompletionStage<Result<Order>> reloadOrderAfterConflict() {
        if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
        return reloadOrderInternal(false);
    }

    private CompletionStage<Result<Order>> reloadOrderInternal(boolean replaceRows) {
        return reloadOrderInternal(replaceRows, true);
    }

    private CompletionStage<Result<Order>> reloadOrderInternal(boolean replaceRows, boolean reapplyFilter) {
        long token = loadToken.next();
        ShotRow selected = state.selectedRow();
        return ui.<Result<LoadedOrder>>deliver(() -> loadOrderData()).thenCompose(loaded ->
                ui.<Result<Order>>deliver(() -> {
            if (!live() || !loadToken.accepts(token)) {
                return EditorResults.completed(new Result<Order>(Status.FAILED, null,
                        EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null)));
            }
            if (loaded.status() != Status.OK) {
                return EditorResults.completed(new Result<Order>(loaded.status(), null, loaded.problem()));
            }
            LoadedOrder data = loaded.value();
            Order order = data.order();
            baseOrder = order;
            state.orderRevision(order.revision());
            if (replaceRows) {
                var rows = new ArrayList<ShotRow>();
                AssetId wanted = selected == null ? null : selected.assetId();
                DraftId select = null;
                for (Summary summary : data.summaries()) {
                    DraftId local = new DraftId(UUID.randomUUID());
                    rows.add(ShotRow.existing(local, summary.id(), summary.current(), summary.name()));
                    if (wanted != null && wanted.equals(summary.id())) select = local;
                }
                state.rows(rows);
                state.selectedLocal(select != null ? select : rows.isEmpty() ? null : rows.getFirst().local());
            } else {
                Map<AssetId, Summary> byAsset = new LinkedHashMap<>();
                for (Summary summary : data.summaries()) byAsset.put(summary.id(), summary);
                var merged = new ArrayList<ShotRow>();
                Set<AssetId> seen = new HashSet<>();
                for (ShotRow row : state.rows()) {
                    if (row.isNew()) {
                        merged.add(row);
                        continue;
                    }
                    Summary summary = byAsset.get(row.assetId());
                    if (summary == null) {
                        if (row.dirty()) merged.add(row);
                        continue;
                    }
                    seen.add(row.assetId());
                    ShotRow updated = row;
                    if (!row.dirty()) updated = row.withBase(summary.current());
                    merged.add(updated);
                }
                for (Summary summary : data.summaries()) {
                    if (seen.contains(summary.id())) continue;
                    DraftId local = new DraftId(UUID.randomUUID());
                    merged.add(ShotRow.existing(local, summary.id(), summary.current(), summary.name()));
                }
                state.rows(merged);
                if (state.selectedRow() == null && !merged.isEmpty()) {
                    state.selectedLocal(merged.getFirst().local());
                }
            }
            state.stale(false);
            saves.cancelCheck();
            state.pendingProblem(null);
            state.saveStatus(saves.status());
            if (reapplyFilter && state.filterActive()) {
                Ref script = state.filterScript();
                clearFilter();
                if (script != null) setFilterScript(script);
            }
            changed();
            return EditorResults.completed(EditorResults.ok(order));
        }));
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
        frozenContentMarks.clear();
        for (ShotRow row : state.rows()) {
            if (!row.isNew() && row.dirty()) {
                DraftCoordinator coordinator = contentDraft(row.contentDraftId());
                frozenContentMarks.put(row.contentDraftId(), coordinator.sequence());
            }
        }
        frozenOrderSeq = orderDrafts.sequence();
        frozenOrderSet = true;
        Result<ShotOrder> built = planner.build(state.rows(), state.orderRevision(), state.pendingRemovals());
        if (built.status() != Status.OK) return new Result<>(built.status(), null, built.problem());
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
                    boolean isNew = state.rows().stream().anyMatch(row -> row.local().equals(member.local()) && row.isNew());
                    if (isNew) {
                        throw new EditorApplyException(EditorResults.problem(Code.PENDING, "新分镜缺少正式绑定", null));
                    }
                }
            }
        }
        // Freeze the frozen marks for a receipt-only recovery where encode() was not called here.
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
        CompletionStage<Result<Long>> revisionStage;
        if (receipt.structureRevision() != null) {
            revisionStage = EditorResults.completed(EditorResults.ok(receipt.structureRevision()));
        } else {
            revisionStage = ui.deliver(() -> EditorResults.guard(
                    structures.order(new Query(session, UUID.randomUUID()), OrderKind.SHOTS)))
                    .thenApply(order -> order.status() == Status.OK
                            ? EditorResults.ok(order.value().revision())
                            : new Result<Long>(order.status(), null, order.problem()));
        }
        return revisionStage.thenCompose(rev -> ui.deliver(() -> {
            if (!live()) throw new EditorApplyException(EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null));
            if (rev.status() != Status.OK) {
                throw new EditorApplyException(EditorResults.problem(Code.PENDING, "保存结果应用待核对", null));
            }
            return applyBindingsAndReload(bindings, rev.value(), attempt);
        }));
    }

    private CompletionStage<Void> applyBindingsAndReload(Map<DraftId, Binding> bindings, long newRevision,
                                                         SaveAttempt attempt) {
        Map<DraftId, ShotMember> submittedMembers = new LinkedHashMap<>();
        if (attempt.snapshot() instanceof ShotOrder submitted) {
            for (ShotMember member : submitted.members()) submittedMembers.put(member.local(), member);
        }
        var boundRows = new ArrayList<ShotRow>();
        for (ShotRow row : state.rows()) {
            Binding binding = bindings.get(row.local());
            if (binding == null) binding = bindings.get(row.contentDraftId());
            if (binding == null) continue;
            ShotRow updated = row.bound(binding.saved().asset(), binding.saved(), row.local());
            // Inputs typed while the save was in flight must stay dirty under the new formal base.
            ShotMember frozen = submittedMembers.get(updated.local());
            if (attempt.snapshot() instanceof ShotOrder && !sameSubmittedContent(updated, frozen)) {
                updated = updated.withDirty(true);
            } else if (attempt.snapshot() == null && row.dirty()) {
                updated = updated.withDirty(true);
            }
            state.replaceRow(updated);
            boundRows.add(updated);
        }
        state.orderRevision(newRevision);
        state.pendingRemovals().clear();
        orderCheckpoint = null;
        state.stale(false);
        state.pendingProblem(null);
        // Refresh exact link revisions of bound rows; keep local fields when newer input exists.
        CompletionStage<Void> chain = CompletableFuture.completedFuture(null);
        for (ShotRow row : boundRows) {
            chain = chain.thenCompose(ignored -> loadShotDetail(row.local()).thenAccept(result -> {
                if (result != null && result.status() != Status.OK) {
                    throw new EditorApplyException(EditorResults.problem(Code.PENDING,
                            "保存结果应用待核对，请重试核对原操作", null));
                }
            }));
        }
        return chain.thenCompose(ignored -> ui.deliver(() -> {
            if (!live()) throw new EditorApplyException(EditorResults.problem(Code.SESSION_INVALID, "会话已失效", null));
            rebuildBaseOrder(newRevision);
            boolean newer = orderDrafts.sequence() > frozenOrderSeq
                    || contentDrafts.values().stream().anyMatch(c -> c.sequence()
                    > frozenContentMarks.getOrDefault(c.draftId(), 0L))
                    || state.rows().stream().anyMatch(row -> !row.isNew() && row.dirty()
                    && !frozenContentMarks.containsKey(row.contentDraftId()));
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

    /** Compares a row's current local content with the frozen member snapshot submitted to Core. */
    private static boolean sameSubmittedContent(ShotRow row, ShotMember frozenMember) {
        if (frozenMember == null) return !row.dirty();
        AssetEdit frozen = frozenMember.edit();
        if (frozen == null) return !row.dirty();
        if (!(frozen.content() instanceof TextContent text)) return false;
        return frozen.kind() == Kind.SHOT
                && row.name().strip().equals(frozen.name().strip())
                && row.description().equals(text.text())
                && row.action().equals(text.action())
                && row.dialogue().equals(text.dialogue())
                && row.links().equals(frozen.inputs())
                && frozen.sourceNote() == null
                && frozen.changeNote() == null;
    }

    private void rebuildBaseOrder(long revision) {
        var members = new ArrayList<AssetId>();
        for (ShotRow row : state.rows()) {
            if (row.assetId() != null) members.add(row.assetId());
        }
        baseOrder = new Order(OrderKind.SHOTS, revision, members);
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
        long orderSeq = orderDrafts.sequence();
        Map<DraftId, Long> contentSeqs = new LinkedHashMap<>();
        for (Map.Entry<DraftId, DraftCoordinator> entry : contentDrafts.entrySet()) {
            contentSeqs.put(entry.getKey(), entry.getValue().sequence());
        }
        CompletionStage<Result<Unit>> chain = orderDrafts.discard(new DraftMark(orderDraftId, orderSeq));
        for (Map.Entry<DraftId, Long> entry : contentSeqs.entrySet()) {
            DraftCoordinator coordinator = contentDrafts.get(entry.getKey());
            chain = chain.thenCompose(result -> result.status() == Status.OK
                    ? coordinator.discard(new DraftMark(entry.getKey(), entry.getValue()))
                    : CompletableFuture.completedFuture(result));
        }
        return chain.thenCompose(result -> ui.deliver(() -> {
            if (!live()) return EditorResults.completedFailure(Code.SESSION_INVALID);
            if (result.status() != Status.OK) {
                changed();
                return EditorResults.completed(result);
            }
            state.saveStatus(SaveStatus.CLEAN);
            state.pendingProblem(null);
            saves.cancelCheck();
            return reloadOrderInternal(true).thenApply(reloaded -> reloaded.status() == Status.OK
                    ? EditorResults.ok(Unit.DONE) : new Result<Unit>(reloaded.status(), null, reloaded.problem()));
        }));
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
