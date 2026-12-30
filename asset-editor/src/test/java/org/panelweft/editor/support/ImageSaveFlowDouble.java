package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Access;
import org.panelweft.api.Ability;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Binding;
import org.panelweft.api.Change;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Evidence;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Origin;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageRange;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.Swap;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;
import org.panelweft.editor.service.EditorResults;

/**
 * Module-local FRAME save/query double used for HandEdit D4 tests: it mirrors FRAME
 * versioning, stable links, version conflict, duplicate CHECK, unchanged receipt and
 * LOST_REPLY/ROLLBACK-shaped outcomes without touching real Core.
 */
public final class ImageSaveFlowDouble implements AssetCommandService, AssetQueryService {
    private final AssetQueryService baseQueries;
    private final AssetCommandService baseCommands;
    private final Map<Ref, Detail> frames = new LinkedHashMap<>();
    private final Map<AssetId, Ref> current = new LinkedHashMap<>();
    private final Map<Ref, Long> linkRevisions = new LinkedHashMap<>();
    private final Map<AssetId, Long> versionCounts = new LinkedHashMap<>();
    private final Map<OpKey, Result<Receipt>> operations = new LinkedHashMap<>();
    private final Map<OperationId, Problem> duplicateProblems = new HashMap<>();
    private final Deque<Result<Receipt>> queued = new ArrayDeque<>();
    private final Deque<Code> receiptFaults = new ArrayDeque<>();
    private boolean loseNext;
    private boolean rollbackNext;
    public final List<Write> saveWrites = new ArrayList<>();
    public final List<AssetEdit> saveEdits = new ArrayList<>();

    public ImageSaveFlowDouble(AssetQueryService baseQueries, AssetCommandService baseCommands) {
        this.baseQueries = baseQueries;
        this.baseCommands = baseCommands;
    }

    public Ref seedFrame(String name, ResourceId resource, long linkRevision) {
        AssetId asset = new AssetId(UUID.randomUUID());
        Ref ref = new Ref(asset, new VersionId(UUID.randomUUID()));
        var info = new VersionInfo(ref, 1, ref, 1, true, Origin.MANUAL, Instant.now(),
                null, null, null, Access.AVAILABLE, new Ability(true, true, true));
        frames.put(ref, new Detail(info, Kind.FRAME, name, new ImageContent(resource), List.of(), List.of(),
                List.of(), null, linkRevision));
        current.put(asset, ref);
        linkRevisions.put(ref, linkRevision);
        versionCounts.put(asset, 1L);
        return ref;
    }

    /** Advances an existing frame to a new version/current pointer for conflict tests. */
    public Ref reviseFrame(Ref base, String name, ResourceId resource) {
        Ref previous = current.get(base.asset());
        Detail prior = frames.get(previous);
        long number = prior.info().versionNumber() + 1;
        Ref next = new Ref(base.asset(), new VersionId(UUID.randomUUID()));
        long linkRevision = prior.linkRevision() + 1;
        var info = new VersionInfo(next, number, next, number, true, Origin.MANUAL, Instant.now(),
                null, null, null, Access.AVAILABLE, new Ability(true, true, true));
        frames.put(next, new Detail(info, Kind.FRAME, name, new ImageContent(resource), List.of(), List.of(),
                List.of(), null, linkRevision));
        current.put(base.asset(), next);
        linkRevisions.put(next, linkRevision);
        versionCounts.put(base.asset(), number);
        return next;
    }

    public Detail detailOf(Ref ref) { return frames.get(ref); }
    public Ref currentOf(AssetId asset) { return current.get(asset); }
    public void enqueue(Result<Receipt> result) { queued.add(result); }
    public void loseNextReply() { loseNext = true; }
    public void rollbackNext() { rollbackNext = true; }
    public void failNextReceipt(Code code) { receiptFaults.add(code); }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        saveWrites.add(write);
        saveEdits.add(edit);
        if (!queued.isEmpty()) return done(queued.poll());
        if (edit.kind() != Kind.FRAME) return baseCommands.save(write, edit);
        Session session = write.session();
        if (session == null) return done(EditorResults.failed(Code.SESSION_INVALID, "会话无效"));
        OpKey key = new OpKey(session.project(), Action.SAVE_ASSET, write.id());
        if (rollbackNext) {
            rollbackNext = false;
            return done(EditorResults.failed(Code.PERSISTENCE_ERROR, "回滚"));
        }
        if (write.submitted() == null) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少草稿标记"));
        if (edit.name() == null || edit.name().strip().isEmpty()) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
        }
        if (edit.base() == null || !frames.containsKey(edit.base())) {
            return done(EditorResults.failed(Code.ASSET_MISSING, "画格基准不存在"));
        }
        Detail prior = frames.get(edit.base());
        Ref cur = current.get(edit.base().asset());
        if (!edit.base().equals(cur) || edit.baseLinkRevision() == null
                || edit.baseLinkRevision() != prior.linkRevision()) {
            var problem = new Problem(Code.VERSION_CONFLICT, "请核对当前版本及引用修订", "base",
                    UUID.randomUUID(), List.of(), List.of(new Change(edit.base(), cur)), List.of(), List.of(), null);
            Result<Receipt> conflict = new Result<>(Status.CHECK, null, problem);
            operations.put(key, conflict);
            return done(conflict);
        }
        // Duplicate name check (same kind FRAME, excluding the edited base asset).
        if (write.confirmed() != null) {
            Problem checkProblem = duplicateProblems.get(write.confirmed().prior());
            if (checkProblem == null || !write.confirmed().equals(checkProblem.evidence())) {
                return done(EditorResults.failed(Code.OPERATION_MISMATCH, "同名确认凭据无效"));
            }
        }
        var matches = new ArrayList<Ref>();
        for (Detail frame : frames.values()) {
            Ref currentRef = current.get(frame.info().ref().asset());
            if (currentRef != null && currentRef.equals(frame.info().ref())
                    && !frame.info().ref().asset().equals(edit.base().asset())
                    && frame.kind() == Kind.FRAME && frame.name().equalsIgnoreCase(edit.name().strip())) {
                matches.add(currentRef);
            }
        }
        if (write.confirmed() == null && !matches.isEmpty()) {
            var problem = new Problem(Code.DUPLICATE_NAME, "请核对同类型的重名资产", "name", UUID.randomUUID(),
                    matches, List.of(), List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()));
            duplicateProblems.put(write.id(), problem);
            Result<Receipt> check = new Result<>(Status.CHECK, null, problem);
            operations.put(key, check);
            return done(check);
        }
        boolean unchanged = prior.name().equals(edit.name().strip())
                && prior.content().equals(edit.content())
                && sameLinks(prior.effective(), edit.inputs());
        Result<Receipt> result;
        if (unchanged) {
            var binding = new Binding(write.submitted().draft(), cur, prior.info().versionNumber());
            result = EditorResults.ok(new Receipt(key, Instant.now(), List.of(binding), null, List.of(), 0, false, UUID.randomUUID()));
        } else {
            long number = prior.info().versionNumber() + 1;
            Ref saved = new Ref(edit.base().asset(), new VersionId(UUID.randomUUID()));
            long linkRevision = prior.linkRevision() + (sameLinks(prior.effective(), edit.inputs()) ? 0 : 1);
            var info = new VersionInfo(saved, number, saved, number, true, Origin.IMPORTED, Instant.now(),
                    note(edit.sourceNote()), note(edit.changeNote()), null, Access.AVAILABLE,
                    new Ability(true, true, true));
            frames.put(saved, new Detail(info, Kind.FRAME, edit.name().strip(), edit.content(),
                    edit.inputs(), edit.inputs(), List.of(), null, linkRevision));
            current.put(edit.base().asset(), saved);
            linkRevisions.put(saved, linkRevision);
            versionCounts.put(edit.base().asset(), number);
            var binding = new Binding(write.submitted().draft(), saved, number);
            result = EditorResults.ok(new Receipt(key, Instant.now(), List.of(binding), null, List.of(), 0, true, UUID.randomUUID()));
        }
        operations.put(key, result);
        if (loseNext) {
            loseNext = false;
            return done(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "保存结果待核对", null)));
        }
        return done(result);
    }

    private static boolean sameLinks(List<Link> a, List<Link> b) {
        if (a.size() != b.size()) return false;
        var remaining = new ArrayList<>(a);
        for (Link link : b) {
            if (!remaining.remove(link)) return false;
        }
        return remaining.isEmpty();
    }

    private static String note(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    @Override public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return baseCommands.importImage(write, image);
    }
    @Override public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
        return baseCommands.savePage(write, page);
    }
    @Override public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
        return baseCommands.replaceSlots(write, change);
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        if (!receiptFaults.isEmpty()) {
            Code code = receiptFaults.poll();
            if (code == Code.PENDING) return done(EditorResults.ok(new Lookup(original,
                    new Result<>(Status.UNKNOWN, null, EditorResults.problem(Code.PENDING, "查无记录", null)))));
            return done(EditorResults.failed(code, "读取回执失败"));
        }
        Result<Receipt> outcome = operations.get(original);
        if (outcome == null) {
            outcome = new Result<>(Status.UNKNOWN, null, EditorResults.problem(Code.PENDING, "查无记录", null));
        }
        return done(EditorResults.ok(new Lookup(original, outcome)));
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, org.panelweft.api.Filter filter) {
        return baseQueries.search(window, filter);
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        Ref cur = current.get(asset);
        if (cur == null) return baseQueries.summary(query, asset);
        Detail detail = frames.get(cur);
        Summary summary = new Summary(asset, Kind.FRAME, detail.name(), true, cur, detail.info().versionNumber(),
                versionCounts.getOrDefault(asset, 1L), Access.AVAILABLE, new Ability(true, true, true), java.util.Set.of());
        return done(EditorResults.ok(summary));
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        Detail frame = frames.get(exact);
        if (frame != null) return done(EditorResults.ok(frame));
        return baseQueries.detail(query, exact);
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset,
                                                                 org.panelweft.api.Purpose purpose) {
        return baseQueries.versions(window, asset, purpose);
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        return baseQueries.freezeExport(query, range);
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
