package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.Content;
import org.panelweft.api.Detail;
import org.panelweft.api.Evidence;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Origin;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageEdit;
import org.panelweft.api.PageOrder;
import org.panelweft.api.PageRange;
import org.panelweft.api.Problem;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.Swap;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.ShotMember;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.StructureService;
import org.panelweft.api.Removal;
import org.panelweft.editor.service.EditorResults;

/**
 * Module-local script/shot save and query double (T26/T27/T07). It implements the reference
 * rules of table F05-2, exact source chapter order, duplicate-name CHECK with Evidence,
 * version conflicts and cycle detection; it is not evidence for real Core transactions.
 */
public final class ScriptSaveFlowDouble implements AssetCommandService, AssetQueryService, StructureService {
    private static final class Version {
        final Ref ref;
        final long number;
        final String name;
        final Content content;
        final List<Link> links;
        final String sourceNote;
        final String changeNote;
        final long linkRevision;

        Version(Ref ref, long number, String name, Content content, List<Link> links,
                String sourceNote, String changeNote, long linkRevision) {
            this.ref = ref;
            this.number = number;
            this.name = name;
            this.content = content;
            this.links = List.copyOf(links);
            this.sourceNote = sourceNote;
            this.changeNote = changeNote;
            this.linkRevision = linkRevision;
        }
    }

    private static final class Asset {
        final AssetId id;
        final Kind kind;
        final List<Version> versions = new ArrayList<>();

        Asset(AssetId id, Kind kind) {
            this.id = id;
            this.kind = kind;
        }

        Version current() { return versions.getLast(); }
        Version find(Ref ref) {
            return versions.stream().filter(v -> v.ref.equals(ref)).findFirst().orElse(null);
        }
        Version append(String name, Content content, List<Link> links, String sourceNote, String changeNote) {
            long number = versions.size() + 1L;
            long linkRevision = versions.isEmpty() ? 0 : current().linkRevision + 1;
            var version = new Version(new Ref(id, new VersionId(UUID.randomUUID())), number, name, content,
                    links, sourceNote, changeNote, linkRevision);
            versions.add(version);
            return version;
        }
    }

    public final List<Write> writes = new ArrayList<>();
    public final List<AssetEdit> edits = new ArrayList<>();
    public final List<ShotOrder> shotOrders = new ArrayList<>();
    private final Map<AssetId, Asset> assets = new LinkedHashMap<>();
    private final Map<OpKey, Result<Receipt>> operations = new LinkedHashMap<>();
    private final Map<OperationId, Problem> duplicateChecks = new HashMap<>();
    private final Deque<Result<Receipt>> queued = new ArrayDeque<>();
    private boolean loseNextReply;
    private final AssetQueryService fallbackQueries;
    private final StructureService structures;
    private CompletableFuture<Result<Order>> heldOrder;
    private CompletableFuture<Result<Detail>> heldDetail;

    public CompletableFuture<Result<Order>> holdOrder() {
        return heldOrder = new CompletableFuture<>();
    }

    public CompletableFuture<Result<Detail>> holdDetail() {
        return heldDetail = new CompletableFuture<>();
    }

    private Order shotOrder = new Order(OrderKind.SHOTS, 1, List.of());

    public ScriptSaveFlowDouble(AssetQueryService fallbackQueries, StructureService structures) {
        this.fallbackQueries = fallbackQueries;
        this.structures = structures;
    }

    public void nextSave(Result<Receipt> result) { queued.add(result); }

    /** Commits the next save normally but answers UNKNOWN (reply lost after commit). */
    public void loseNextSaveReply() { loseNextReply = true; }

    public Order shotOrder() { return shotOrder; }

    public void setShotOrder(List<Ref> refs) {
        shotOrder = new Order(OrderKind.SHOTS, shotOrder.revision() + 1,
                refs.stream().map(Ref::asset).toList());
    }

    public void bumpOrderRevision() {
        shotOrder = new Order(OrderKind.SHOTS, shotOrder.revision() + 1, shotOrder.members());
    }

    // ---------------------------------------------------------------- seeding

    public Ref seed(Kind kind, String name, Content content, List<Link> links) {
        var asset = new Asset(new AssetId(UUID.randomUUID()), kind);
        var version = asset.append(name, content, links, null, null);
        assets.put(asset.id, asset);
        return version.ref;
    }

    public Ref seedText(Kind kind, String name, String text) {
        return seed(kind, name, new TextContent(text, "", ""), List.of());
    }

    public Ref seedScript(String name, String plot, String action, String dialogue, List<Link> links) {
        return seed(Kind.SCRIPT, name, new TextContent(plot, action, dialogue), links);
    }

    public Ref seedImage(String name) {
        return seed(Kind.IMAGE, name, new ImageContent(new org.panelweft.api.ResourceId(UUID.randomUUID())), List.of());
    }

    public Ref seedFrame(String name) {
        return seed(Kind.FRAME, name, new ImageContent(new org.panelweft.api.ResourceId(UUID.randomUUID())), List.of());
    }

    /** Appends a new current version of an existing asset (for same-name history). */
    public Ref revise(Ref base, String name, Content content, List<Link> links) {
        Asset asset = assets.get(base.asset());
        if (asset == null) throw new IllegalArgumentException("unknown asset");
        var version = asset.append(name, content, links, null, null);
        return version.ref;
    }

    public Ref reviseText(Ref base, String name, String text) {
        return revise(base, name, new TextContent(text, "", ""), List.of());
    }

    public Ref current(AssetId asset) {
        Asset state = assets.get(asset);
        return state == null ? null : state.current().ref;
    }

    public String nameOf(Ref ref) {
        Asset state = assets.get(ref.asset());
        Version version = state == null ? null : state.find(ref);
        return version == null ? null : version.name;
    }

    public Content contentOf(Ref ref) {
        Asset state = assets.get(ref.asset());
        Version version = state == null ? null : state.find(ref);
        return version == null ? null : version.content;
    }

    public List<Link> linksOf(Ref ref) {
        Asset state = assets.get(ref.asset());
        Version version = state == null ? null : state.find(ref);
        return version == null ? null : version.links;
    }

    public int versionCount(AssetId asset) {
        Asset state = assets.get(asset);
        return state == null ? 0 : state.versions.size();
    }

    // ---------------------------------------------------------------- save

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        writes.add(write);
        edits.add(edit);
        if (!queued.isEmpty()) return done(queued.poll());
        if (write == null || write.session() == null) {
            return done(EditorResults.failed(Code.SESSION_INVALID, "会话无效"));
        }
        writeSession = write.session();
        if (write.submitted() == null) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少草稿提交标记"));
        }
        if (!(edit.content() instanceof TextContent text)) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "文本内容无效"));
        }
        String name = edit.name() == null ? "" : edit.name().strip();
        if (name.isEmpty()) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
        if (edit.kind() == Kind.SCRIPT && text.text().isBlank() && text.action().isBlank()
                && text.dialogue().isBlank()) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "至少一项内容非空", "content"));
        }
        Ref base = edit.base();
        Asset target = base == null ? null : assets.get(base.asset());
        Version baseVersion = null;
        if (base != null) {
            if (target == null) return done(EditorResults.failed(Code.ASSET_MISSING, "资产不存在"));
            baseVersion = target.find(base);
            if (baseVersion == null) return done(EditorResults.failed(Code.VERSION_MISSING, "版本不存在"));
            if (target.kind != edit.kind()) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "类型不符"));
            if (!target.current().ref.equals(base) || baseVersion.linkRevision != edit.baseLinkRevision()) {
                return done(conflict(base, target.current().ref));
            }
        }
        Result<Unit> links = validateLinks(edit, target);
        if (links.status() != Status.OK) return done(new Result<>(links.status(), null, links.problem()));
        Result<Receipt> duplicate = checkName(write, edit, target);
        if (duplicate != null) return done(duplicate);
        if (write.confirmed() != null) {
            // Evidence was validated in checkName; if it failed to match, checkName returned.
        }
        if (baseVersion != null && baseVersion.name.equals(name) && baseVersion.content.equals(text)
                && baseVersion.links.equals(edit.inputs())
                && Objects.equals(baseVersion.sourceNote, edit.sourceNote())
                && Objects.equals(baseVersion.changeNote, edit.changeNote())) {
            Receipt receipt = receipt(write, List.of(new Binding(write.submitted().draft(), baseVersion.ref,
                    baseVersion.number)), false);
            operations.put(receipt.key(), EditorResults.ok(receipt));
            return done(EditorResults.ok(receipt));
        }
        Asset state = target != null ? target : new Asset(new AssetId(UUID.randomUUID()), edit.kind());
        Version saved = state.append(name, text, edit.inputs(), edit.sourceNote(), edit.changeNote());
        assets.put(state.id, state);
        Receipt receipt = receipt(write, List.of(new Binding(write.submitted().draft(), saved.ref, saved.number)), true);
        operations.put(receipt.key(), EditorResults.ok(receipt));
        if (loseNextReply) {
            loseNextReply = false;
            return done(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "保存结果待核对", null)));
        }
        return done(EditorResults.ok(receipt));
    }

    private Result<Receipt> checkName(Write write, AssetEdit edit, Asset target) {
        String name = edit.name().strip();
        var matches = new ArrayList<Ref>();
        for (Asset asset : assets.values()) {
            if (asset.kind != edit.kind()) continue;
            if (target != null && asset.id.equals(target.id)) continue;
            if (asset.current().name.equalsIgnoreCase(name)) matches.add(asset.current().ref);
        }
        Evidence confirmation = write.confirmed();
        if (confirmation == null && matches.isEmpty()) return null;
        if (confirmation != null) {
            Problem prior = duplicateChecks.get(confirmation.prior());
            if (prior == null || !confirmation.equals(prior.evidence())) {
                return EditorResults.failed(Code.OPERATION_MISMATCH, "同名确认凭据无效");
            }
            if (matches.equals(prior.matches())) return null;
        }
        var problem = new Problem(Code.DUPLICATE_NAME, "同类型资产重名", "name", UUID.randomUUID(),
                matches, List.of(), List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()));
        duplicateChecks.put(write.id(), problem);
        return new Result<>(Status.CHECK, null, problem);
    }

    private static Result<Receipt> conflict(Ref seen, Ref current) {
        var problem = new Problem(Code.VERSION_CONFLICT, "请核对当前版本及引用修订", "base",
                UUID.randomUUID(), List.of(), List.of(new Change(seen, current)), List.of(), List.of(), null);
        return new Result<>(Status.CHECK, null, problem);
    }

    private Result<Unit> validateLinks(AssetEdit edit, Asset target) {
        int sources = 0;
        int scripts = 0;
        for (Link link : edit.inputs()) {
            if (link.use() == Use.SOURCE) {
                if (edit.kind() != Kind.SCRIPT || ++sources > 1) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "来源引用无效", "references");
                }
                Result<Unit> checked = validateSource(link);
                if (checked.status() != Status.OK) return checked;
                continue;
            }
            if (link.use() == Use.SCRIPT) {
                if (edit.kind() != Kind.SHOT || ++scripts > 1) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "分镜最多引用一个脚本版本", "references");
                }
                Result<Unit> checked = validateInput(link, Kind.SCRIPT);
                if (checked.status() != Status.OK) return checked;
                continue;
            }
            if (link.use() == Use.CHARACTER || link.use() == Use.SCENE || link.use() == Use.PROP) {
                Kind expected = switch (link.use()) {
                    case CHARACTER -> Kind.CHARACTER;
                    case SCENE -> Kind.SCENE;
                    case PROP -> Kind.PROP;
                    default -> throw new IllegalStateException();
                };
                if (edit.kind() != Kind.SCRIPT && edit.kind() != Kind.SHOT && edit.kind() != Kind.FRAME) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "该所有者不能使用此引用", "references");
                }
                Result<Unit> checked = validateInput(link, expected);
                if (checked.status() != Status.OK) return checked;
                continue;
            }
            if (link.use() == Use.MATERIAL) {
                if (edit.kind() != Kind.SCRIPT && edit.kind() != Kind.SHOT && edit.kind() != Kind.FRAME) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "该所有者不能使用素材引用", "references");
                }
                Result<Unit> checked = validateInput(link, Kind.IMAGE, Kind.FRAME);
                if (checked.status() != Status.OK) return checked;
                continue;
            }
            if (link.use() == Use.REFERENCE_IMAGE) {
                if (edit.kind() != Kind.CHARACTER && edit.kind() != Kind.SCENE && edit.kind() != Kind.PROP) {
                    return EditorResults.failed(Code.ILLEGAL_REFERENCE, "只有设定可以引用参考图", "references");
                }
                Result<Unit> checked = validateInput(link, Kind.IMAGE);
                if (checked.status() != Status.OK) return checked;
                continue;
            }
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "该用途不适用于此所有者", "references");
        }
        if (target != null) {
            List<Ref> cycle = findCycle(target.id, edit.inputs());
            if (cycle != null) {
                var problem = new Problem(Code.REFERENCE_CYCLE, "引用关系成环", "references", UUID.randomUUID(),
                        List.of(), List.of(), cycle, List.of(), null);
                return new Result<>(Status.FAILED, null, problem);
            }
        }
        return EditorResults.ok(Unit.DONE);
    }

    private Result<Unit> validateSource(Link link) {
        Detail input = lookupDetail(link.input());
        if (input == null || input.kind() != Kind.NOVEL && input.kind() != Kind.CHAPTER) {
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "来源必须指向原文或章节版本", "references");
        }
        if (input.kind() == Kind.CHAPTER) {
            if (link.sourceNovel() == null || link.chapterIndex() == null) {
                return EditorResults.failed(Code.ILLEGAL_REFERENCE, "章节来源缺少书版或章序", "references");
            }
            Result<List<ChapterEntry>> chapters = structures == null ? null
                    : structures.chapters(new Query(session(), UUID.randomUUID()), link.sourceNovel())
                    .toCompletableFuture().join();
            if (chapters == null || chapters.status() != Status.OK) {
                return EditorResults.failed(Code.ILLEGAL_REFERENCE, "章节来源书版不存在", "references");
            }
            int index = link.chapterIndex();
            if (index < 0 || index >= chapters.value().size()
                    || !chapters.value().get(index).chapter().equals(link.input())) {
                return EditorResults.failed(Code.ILLEGAL_REFERENCE, "来源章节与章序不匹配", "references");
            }
        } else if (link.sourceNovel() != null || link.chapterIndex() != null) {
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "整书来源不能携带章节信息", "references");
        }
        return EditorResults.ok(Unit.DONE);
    }

    private Result<Unit> validateInput(Link link, Kind... allowed) {
        Detail input = lookupDetail(link.input());
        if (input == null) {
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "引用目标不存在", "references");
        }
        boolean ok = false;
        for (Kind kind : allowed) if (input.kind() == kind) ok = true;
        if (!ok) return EditorResults.failed(Code.ILLEGAL_REFERENCE, "引用目标类型与用途不符", "references");
        if (input.info().content() != Access.AVAILABLE || !input.info().ability().readable()) {
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "引用目标不可用", "references");
        }
        if (link.use() == Use.MATERIAL && !(input.content() instanceof ImageContent)) {
            return EditorResults.failed(Code.ILLEGAL_REFERENCE, "素材引用必须指向图像或画格", "references");
        }
        return EditorResults.ok(Unit.DONE);
    }

    /** Returns a closed reference cycle path if the proposed links reach {@code target}. */
    private List<Ref> findCycle(AssetId target, List<Link> proposed) {
        Map<AssetId, List<Link>> graph = new HashMap<>();
        for (Asset asset : assets.values()) {
            graph.put(asset.id, asset.current().links);
        }
        graph.put(target, proposed);
        for (Link link : proposed) {
            List<Ref> path = new ArrayList<>();
            if (reach(graph, link.input().asset(), target, new HashSet<>(), path)) {
                path.add(0, link.input());
                path.add(refOf(target));
                return path;
            }
        }
        return null;
    }

    private boolean reach(Map<AssetId, List<Link>> graph, AssetId from, AssetId target,
                          Set<AssetId> seen, List<Ref> path) {
        if (!seen.add(from)) return false;
        if (from.equals(target)) return true;
        path.add(refOf(from));
        for (Link link : graph.getOrDefault(from, List.of())) {
            if (reach(graph, link.input().asset(), target, seen, path)) return true;
        }
        path.removeLast();
        return false;
    }

    private Ref refOf(AssetId id) {
        Asset asset = assets.get(id);
        return asset == null ? new Ref(id, new VersionId(UUID.randomUUID())) : asset.current().ref;
    }

    private Session session() {
        return writeSession;
    }

    private Session writeSession;

    private Receipt receipt(Write write, List<Binding> bindings, boolean changed) {
        writeSession = write.session();
        return new Receipt(new OpKey(write.session().project(), Action.SAVE_ASSET, write.id()), Instant.now(),
                bindings, null, List.of(), 0, changed, UUID.randomUUID());
    }

    @Override
    public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供导入"));
    }

    @Override
    public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供页面保存"));
    }

    @Override
    public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供换图"));
    }

    // ---------------------------------------------------------------- structure (SHOTS)

    @Override
    public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel) {
        return structures == null ? done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供章节"))
                : structures.chapters(query, novel);
    }

    @Override
    public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
        return structures == null ? done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供整书"))
                : structures.saveNovel(write, edit);
    }

    @Override
    public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
        if (kind != OrderKind.SHOTS) return done(EditorResults.failed(Code.STATE_CONFLICT, "替身只提供分镜顺序"));
        if (heldOrder != null) {
            var pending = heldOrder;
            heldOrder = null;
            return pending;
        }
        return done(EditorResults.ok(shotOrder));
    }

    @Override
    public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供页序"));
    }

    @Override
    public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) {
        writes.add(write);
        shotOrders.add(order);
        if (!queued.isEmpty()) return done(queued.poll());
        if (write == null || write.session() == null) {
            return done(EditorResults.failed(Code.SESSION_INVALID, "会话无效"));
        }
        writeSession = write.session();
        if (write.submitted() == null) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少草稿提交标记"));
        }
        if (order.filterScript() != null) {
            return done(EditorResults.failed(Code.INVALID_ARGUMENT, "A 不提交筛选编排"));
        }
        if (order.revision() != shotOrder.revision()) {
            var problem = new Problem(Code.STRUCTURE_CONFLICT, "分镜顺序修订已变化", "order",
                    UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null);
            return done(new Result<>(Status.CHECK, null, problem));
        }
        Set<AssetId> remaining = new LinkedHashSet<>(shotOrder.members());
        for (ShotMember member : order.members()) {
            if (member.base() != null) remaining.remove(member.base().asset());
        }
        Set<AssetId> removedIds = new LinkedHashSet<>();
        for (Removal removal : order.removed()) removedIds.add(removal.asset());
        if (!remaining.equals(removedIds)) {
            var problem = new Problem(Code.STRUCTURE_CONFLICT, "分镜成员与现行编排不一致", "order",
                    UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null);
            return done(new Result<>(Status.CHECK, null, problem));
        }
        // First pass: validate every member without mutating any asset (a CHECK must leave no ghost version).
        record Planned(ShotMember member, Asset existing, Version baseVersion, String name, boolean append) { }
        var planned = new ArrayList<Planned>();
        var names = new ArrayList<NameEntry>();
        for (ShotMember member : order.members()) {
            if (member.base() == null) {
                if (member.edit() == null) {
                    return done(EditorResults.failed(Code.INVALID_ARGUMENT, "新分镜缺少内容"));
                }
                String name = member.edit().name().strip();
                if (name.isEmpty()) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
                if (!(member.edit().content() instanceof TextContent)) {
                    return done(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜内容无效"));
                }
                Result<Unit> links = validateLinks(member.edit(), null);
                if (links.status() != Status.OK) return done(new Result<>(links.status(), null, links.problem()));
                names.add(new NameEntry(name, null));
                planned.add(new Planned(member, null, null, name, true));
            } else {
                Asset asset = assets.get(member.base().asset());
                if (asset == null) return done(EditorResults.failed(Code.ASSET_MISSING, "分镜资产不存在"));
                Version baseVersion = asset.find(member.base());
                if (baseVersion == null) return done(EditorResults.failed(Code.VERSION_MISSING, "分镜版本不存在"));
                if (asset.kind != Kind.SHOT) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "目标不是分镜"));
                if (member.edit() != null) {
                    if (!member.base().equals(member.edit().base())) {
                        return done(EditorResults.failed(Code.INVALID_ARGUMENT, "分镜编辑基准不一致"));
                    }
                    if (!asset.current().ref.equals(member.base())
                            || baseVersion.linkRevision != member.edit().baseLinkRevision()) {
                        return done(conflict(member.base(), asset.current().ref));
                    }
                    Result<Unit> links = validateLinks(member.edit(), asset);
                    if (links.status() != Status.OK) {
                        return done(new Result<>(links.status(), null, links.problem()));
                    }
                    String name = member.edit().name().strip();
                    if (name.isEmpty()) {
                        return done(EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name"));
                    }
                    names.add(new NameEntry(name, asset.id));
                    boolean same = baseVersion.name.equals(name)
                            && baseVersion.content.equals(member.edit().content())
                            && baseVersion.links.equals(member.edit().inputs());
                    planned.add(new Planned(member, asset, baseVersion, name, !same));
                } else {
                    planned.add(new Planned(member, asset, baseVersion, baseVersion.name, false));
                }
            }
        }
        Result<Receipt> duplicate = checkShotNames(write, names);
        if (duplicate != null) return done(duplicate);
        // Second pass: apply only after names were accepted.
        var bindings = new ArrayList<Binding>();
        var newIds = new ArrayList<AssetId>();
        boolean contentChanged = false;
        for (Planned plan : planned) {
            ShotMember member = plan.member();
            if (member.base() == null) {
                Asset asset = new Asset(new AssetId(UUID.randomUUID()), Kind.SHOT);
                Version saved = asset.append(plan.name(), member.edit().content(), member.edit().inputs(),
                        member.edit().sourceNote(), member.edit().changeNote());
                assets.put(asset.id, asset);
                bindings.add(new Binding(member.local(), saved.ref, saved.number));
                newIds.add(asset.id);
                contentChanged = true;
            } else {
                Asset asset = plan.existing();
                newIds.add(asset.id);
                if (plan.append()) {
                    Version saved = asset.append(plan.name(), member.edit().content(), member.edit().inputs(),
                            member.edit().sourceNote(), member.edit().changeNote());
                    bindings.add(new Binding(member.local(), saved.ref, saved.number));
                    contentChanged = true;
                }
            }
        }
        boolean orderChanged = !newIds.equals(shotOrder.members()) || !order.removed().isEmpty();
        if (!orderChanged && !contentChanged) {
            Receipt receipt = new Receipt(new OpKey(write.session().project(), Action.SAVE_SHOTS, write.id()),
                    Instant.now(), List.of(), shotOrder.revision(), List.of(), 0, false, UUID.randomUUID());
            operations.put(receipt.key(), EditorResults.ok(receipt));
            return done(EditorResults.ok(receipt));
        }
        long revision = orderChanged ? shotOrder.revision() + 1 : shotOrder.revision();
        shotOrder = new Order(OrderKind.SHOTS, revision, newIds);
        Receipt receipt = new Receipt(new OpKey(write.session().project(), Action.SAVE_SHOTS, write.id()),
                Instant.now(), bindings, revision, List.of(), 0, true, UUID.randomUUID());
        operations.put(receipt.key(), EditorResults.ok(receipt));
        if (loseNextReply) {
            loseNextReply = false;
            return done(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "保存结果待核对", null)));
        }
        return done(EditorResults.ok(receipt));
    }

    private record NameEntry(String name, AssetId excluded) { }

    private Result<Receipt> checkShotNames(Write write, List<NameEntry> entries) {
        if (entries.isEmpty()) return null;
        var matches = new ArrayList<Ref>();
        boolean repeated = false;
        var seen = new HashSet<String>();
        for (NameEntry entry : entries) {
            if (!seen.add(entry.name().toLowerCase())) repeated = true;
            for (Asset asset : assets.values()) {
                if (asset.kind != Kind.SHOT) continue;
                if (entry.excluded() != null && asset.id.equals(entry.excluded())) continue;
                if (asset.current().name.equalsIgnoreCase(entry.name()) && !matches.contains(asset.current().ref)) {
                    matches.add(asset.current().ref);
                }
            }
        }
        Evidence confirmation = write.confirmed();
        if (confirmation == null && matches.isEmpty() && !repeated) return null;
        if (confirmation != null) {
            Problem prior = duplicateChecks.get(confirmation.prior());
            if (prior == null || !confirmation.equals(prior.evidence())) {
                return EditorResults.failed(Code.OPERATION_MISMATCH, "同名确认凭据无效");
            }
            if (matches.equals(prior.matches()) && !repeated) return null;
        }
        var problem = new Problem(Code.DUPLICATE_NAME, "同类型资产重名", "name", UUID.randomUUID(),
                matches, List.of(), List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()));
        duplicateChecks.put(write.id(), problem);
        return new Result<>(Status.CHECK, null, problem);
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        Result<Receipt> outcome = operations.getOrDefault(original,
                EditorResults.failed(Code.PENDING, "无记录"));
        return done(EditorResults.ok(new Lookup(original, outcome)));
    }

    // ---------------------------------------------------------------- queries

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        var all = new ArrayList<Summary>();
        for (Asset asset : assets.values()) {
            if (filter != null && filter.kind() != null && asset.kind != filter.kind()) continue;
            Version current = asset.current();
            if (filter != null && filter.fragment() != null && !filter.fragment().isBlank()
                    && !current.name.toLowerCase().contains(filter.fragment().toLowerCase())) continue;
            all.add(new Summary(asset.id, asset.kind, current.name, true, current.ref, current.number,
                    asset.versions.size(), Access.AVAILABLE, new Ability(true, true, true), Set.of()));
        }
        int from = Math.min(window.offset(), all.size());
        int to = Math.min(all.size(), from + window.limit());
        Integer next = to < all.size() ? to : null;
        return done(EditorResults.ok(new Batch<>(window.query(), all.subList(from, to), next, 1)));
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        Asset state = assets.get(asset);
        if (state == null) {
            return fallbackQueries != null ? fallbackQueries.summary(query, asset)
                    : done(EditorResults.failed(Code.ASSET_MISSING, "资产不存在"));
        }
        Version current = state.current();
        return done(EditorResults.ok(new Summary(asset, state.kind, current.name, true, current.ref,
                current.number, state.versions.size(), Access.AVAILABLE, new Ability(true, true, true), Set.of())));
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        if (heldDetail != null) {
            var pending = heldDetail;
            heldDetail = null;
            return pending;
        }
        if (exact == null) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少版本"));
        Asset state = assets.get(exact.asset());
        if (state == null) {
            return fallbackQueries != null ? fallbackQueries.detail(query, exact)
                    : done(EditorResults.failed(Code.VERSION_MISSING, "版本不存在"));
        }
        Version version = state.find(exact);
        if (version == null) return done(EditorResults.failed(Code.VERSION_MISSING, "版本不存在"));
        Version current = state.current();
        var info = new VersionInfo(version.ref, version.number, current.ref, current.number, false,
                Origin.MANUAL, Instant.now(), version.sourceNote, version.changeNote, null,
                Access.AVAILABLE, new Ability(true, true, true));
        return done(EditorResults.ok(new Detail(info, state.kind, version.name, version.content,
                version.links, version.links, List.of(), null, version.linkRevision)));
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        Asset state = assets.get(asset);
        if (state == null) {
            return fallbackQueries != null ? fallbackQueries.versions(window, asset, purpose)
                    : done(EditorResults.failed(Code.ASSET_MISSING, "资产不存在"));
        }
        Version current = state.current();
        List<VersionInfo> all = new ArrayList<>();
        for (int i = state.versions.size() - 1; i >= 0; i--) {
            Version version = state.versions.get(i);
            all.add(new VersionInfo(version.ref, version.number, current.ref, current.number, false,
                    Origin.MANUAL, Instant.now(), version.sourceNote, version.changeNote, null,
                    Access.AVAILABLE, new Ability(true, true, true)));
        }
        int from = Math.min(window.offset(), all.size());
        int to = Math.min(all.size(), from + window.limit());
        Integer next = to < all.size() ? to : null;
        return done(EditorResults.ok(new Batch<>(window.query(), all.subList(from, to), next, 1)));
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        return fallbackQueries != null ? fallbackQueries.freezeExport(query, range)
                : done(EditorResults.failed(Code.STATE_CONFLICT, "替身不提供导出"));
    }

    private Detail lookupDetail(Ref ref) {
        if (ref == null) return null;
        Asset state = assets.get(ref.asset());
        if (state != null) {
            Version version = state.find(ref);
            if (version == null) return null;
            Version current = state.current();
            var info = new VersionInfo(version.ref, version.number, current.ref, current.number, false,
                    Origin.MANUAL, Instant.now(), version.sourceNote, version.changeNote, null,
                    Access.AVAILABLE, new Ability(true, true, true));
            return new Detail(info, state.kind, version.name, version.content, version.links, version.links,
                    List.of(), null, version.linkRevision);
        }
        if (fallbackQueries == null) return null;
        Result<Detail> detail = fallbackQueries.detail(new Query(session(), UUID.randomUUID()), ref)
                .toCompletableFuture().join();
        return detail.status() == Status.OK ? detail.value() : null;
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
