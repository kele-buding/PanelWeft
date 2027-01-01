package org.panelweft.editor.support;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Action;
import org.panelweft.api.Ability;
import org.panelweft.api.Access;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Binding;
import org.panelweft.api.Change;
import org.panelweft.api.ChapterEdit;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.DraftId;
import org.panelweft.api.Evidence;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.NovelContent;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Origin;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.PageOrder;
import org.panelweft.api.PageRange;
import org.panelweft.api.Problem;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.ShotOrder;
import org.panelweft.api.Span;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.TextContent;
import org.panelweft.api.VersionId;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.api.Write;
import org.panelweft.editor.service.EditorResults;

/**
 * Module-local structure double for A's D3/D4 controller tests. It mirrors the public
 * N/M/B/C and rollback-shaped conflict outcomes; it is not evidence for real Core transactions.
 */
public final class StructureFlowDouble implements StructureService, AssetQueryService {
    public record ChapterSeed(String title, String body) { }
    private record Member(ChapterEdit edit, Ref exact, Ref saved, boolean appended) { }

    private static final class ChapterVersion {
        final Ref ref;
        final long number;
        final String title;
        final String body;

        ChapterVersion(Ref ref, long number, String title, String body) {
            this.ref = ref;
            this.number = number;
            this.title = title;
            this.body = body;
        }
    }

    private static final class ChapterAsset {
        final AssetId id;
        final List<ChapterVersion> versions = new ArrayList<>();

        ChapterAsset(AssetId id) { this.id = id; }
        ChapterVersion current() { return versions.getLast(); }
        ChapterVersion find(Ref ref) {
            return versions.stream().filter(v -> v.ref.equals(ref)).findFirst().orElse(null);
        }
        ChapterVersion append(String title, String body) {
            long number = versions.size() + 1L;
            var version = new ChapterVersion(new Ref(id, new VersionId(UUID.randomUUID())), number, title, body);
            versions.add(version);
            return version;
        }
    }

    private static final class NovelVersion {
        final Ref ref;
        final long number;
        final String name;
        final String source;
        final List<ChapterEntry> entries;
        final String sourceNote;
        final String changeNote;

        NovelVersion(Ref ref, long number, String name, String source, List<ChapterEntry> entries,
                     String sourceNote, String changeNote) {
            this.ref = ref;
            this.number = number;
            this.name = name;
            this.source = source;
            this.entries = List.copyOf(entries);
            this.sourceNote = sourceNote;
            this.changeNote = changeNote;
        }
    }

    private static final class NovelAsset {
        final AssetId id;
        final List<NovelVersion> versions = new ArrayList<>();
        Ref currentOverride;

        NovelAsset(AssetId id) { this.id = id; }
        NovelVersion current() {
            if (currentOverride != null) {
                NovelVersion pinned = find(currentOverride);
                if (pinned != null) return pinned;
            }
            return versions.getLast();
        }
        NovelVersion find(Ref ref) {
            return versions.stream().filter(v -> v.ref.equals(ref)).findFirst().orElse(null);
        }
    }

    public final List<Write> writes = new ArrayList<>();
    public final List<NovelEdit> edits = new ArrayList<>();
    private final Map<AssetId, ChapterAsset> chaptersByAsset = new LinkedHashMap<>();
    private final Map<AssetId, NovelAsset> novelsByAsset = new LinkedHashMap<>();
    private final Deque<Result<Receipt>> queued = new ArrayDeque<>();
    private final Map<OpKey, Result<Receipt>> operations = new HashMap<>();
    private final Map<OperationId, Problem> duplicateChecks = new HashMap<>();
    private final AssetQueryService baseQueries;

    public StructureFlowDouble() {
        this(null);
    }

    public StructureFlowDouble(AssetQueryService baseQueries) {
        this.baseQueries = baseQueries;
    }

    public void nextSaveNovel(Result<Receipt> result) {
        queued.add(result);
    }

    public Result<Receipt> queueFailure(Code code) {
        return EditorResults.failed(code, code.name());
    }

    /** Creates one novel v1 with chapter assets v1 and returns the current novel Ref. */
    public Ref seedNovel(String name, String source, ChapterSeed... seeds) {
        var entries = new ArrayList<ChapterEntry>();
        for (ChapterSeed seed : seeds) {
            var chapter = new ChapterAsset(new AssetId(UUID.randomUUID()));
            var version = chapter.append(seed.title(), seed.body());
            chaptersByAsset.put(chapter.id, chapter);
            entries.add(new ChapterEntry(version.ref, seed.title()));
        }
        var novel = new NovelAsset(new AssetId(UUID.randomUUID()));
        var ref = new Ref(novel.id, new VersionId(UUID.randomUUID()));
        novel.versions.add(new NovelVersion(ref, 1, name, source, entries, null, null));
        novelsByAsset.put(novel.id, novel);
        return ref;
    }

    /** Advances a chapter's own current version C without touching the book combination. */
    public Ref reviseChapter(Ref chapterBase, String title, String body) {
        var chapter = chaptersByAsset.get(chapterBase.asset());
        if (chapter == null) throw new IllegalArgumentException("unknown chapter");
        return chapter.append(title, body).ref;
    }

    /** Advances the novel's current version, optionally with a different combination. */
    public Ref advanceNovel(Ref novelBase, String name, String source, List<ChapterEntry> entries) {
        var novel = novelsByAsset.get(novelBase.asset());
        if (novel == null) throw new IllegalArgumentException("unknown novel");
        var old = novel.find(novelBase);
        var ref = new Ref(novel.id, new VersionId(UUID.randomUUID()));
        novel.currentOverride = null;
        novel.versions.add(new NovelVersion(ref, novel.versions.size() + 1L, name,
                source == null ? old.source : source, entries, null, null));
        return ref;
    }

    /** Moves the novel's independent current pointer to an existing version without adding one. */
    public Ref switchNovelCurrent(Ref version) {
        var novel = novelsByAsset.get(version.asset());
        if (novel == null || novel.find(version) == null) throw new IllegalArgumentException("unknown novel version");
        novel.currentOverride = version;
        return version;
    }

    public ChapterEntry entry(Ref chapterRef) {
        var chapter = chaptersByAsset.get(chapterRef.asset());
        if (chapter == null) throw new IllegalArgumentException("unknown chapter");
        return new ChapterEntry(chapterRef, chapter.find(chapterRef).title);
    }

    public String body(Ref chapterRef) {
        var chapter = chaptersByAsset.get(chapterRef.asset());
        return chapter.find(chapterRef).body;
    }

    public Ref currentNovel(Ref anyVersion) {
        return novelsByAsset.get(anyVersion.asset()).current().ref;
    }

    /** Current Ref of any chapter or novel asset known to this double. */
    public Ref current(AssetId asset) {
        NovelAsset novel = novelsByAsset.get(asset);
        if (novel != null) return novel.current().ref;
        ChapterAsset chapter = chaptersByAsset.get(asset);
        return chapter == null ? null : chapter.current().ref;
    }

    public String novelSource(Ref anyVersion) {
        return novelsByAsset.get(anyVersion.asset()).find(anyVersion).source;
    }

    public List<ChapterEntry> entriesOf(Ref novel) {
        return novelsByAsset.get(novel.asset()).find(novel).entries;
    }

    public int novelVersionCount(Ref novel) {
        return novelsByAsset.get(novel.asset()).versions.size();
    }

    public int chapterVersionCount(Ref chapter) {
        return chaptersByAsset.get(chapter.asset()).versions.size();
    }

    /** Direct detail lookup without a Query, for test assertions. */
    public Detail detailOf(Ref ref) {
        if (ref == null) return null;
        return detail(null, ref).toCompletableFuture().join().value();
    }

    @Override
    public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel) {
        if (novel == null) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少原文版本"));
        var asset = novelsByAsset.get(novel.asset());
        if (asset == null) return done(EditorResults.failed(Code.ASSET_MISSING, "原文不存在"));
        var version = asset.find(novel);
        if (version == null) return done(EditorResults.failed(Code.VERSION_MISSING, "原文版本不存在"));
        return done(EditorResults.ok(version.entries));
    }

    @Override
    public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
        writes.add(write);
        edits.add(edit);
        if (!queued.isEmpty()) return done(queued.poll());
        if (write == null || write.session() == null) return done(EditorResults.failed(Code.SESSION_INVALID, "会话无效"));
        if (write.submitted() == null) return done(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少草稿提交标记"));
        try {
            Result<Receipt> result = duplicateCheck(write, edit);
            if (result.status() == Status.OK) {
                operations.putIfAbsent(new OpKey(write.session().project(), Action.SAVE_NOVEL, write.id()), result);
            }
            return done(result);
        } catch (RuntimeException failure) {
            return done(EditorResults.failed(Code.PERSISTENCE_ERROR, "结构保存失败"));
        }
    }

    private Problem duplicatePrior(Write write) {
        return duplicateChecks.get(write.id());
    }

    private Result<Receipt> duplicateCheck(Write write, NovelEdit edit) {
        if (edit.base() != null || write.confirmed() != null) return apply(write, edit);
        var name = edit.name().strip();
        if (name.isEmpty()) return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        var matches = new ArrayList<Ref>();
        for (NovelAsset novel : novelsByAsset.values()) {
            var current = novel.current();
            if (current.name.equalsIgnoreCase(name)) matches.add(current.ref);
        }
        if (matches.isEmpty()) return apply(write, edit);
        var problem = new Problem(Code.DUPLICATE_NAME, "请核对同类型的重名资产", "name", UUID.randomUUID(),
                matches, List.of(), List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()));
        duplicateChecks.put(write.id(), problem);
        return new Result<>(Status.CHECK, null, problem);
    }

    private Result<Receipt> apply(Write write, NovelEdit edit) {
        if (edit.name() == null || edit.name().strip().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "名称不能为空", "name");
        }
        if (write.confirmed() != null) {
            Problem prior = duplicateChecks.get(write.confirmed().prior());
            if (prior == null || !write.confirmed().equals(prior.evidence())) {
                return EditorResults.failed(Code.OPERATION_MISMATCH, "同名确认凭据无效");
            }
        }
        DraftId rootLocal = write.submitted().draft();
        if (edit.base() == null) return firstImport(write, edit, rootLocal);
        return update(write, edit, rootLocal);
    }

    private Result<Receipt> firstImport(Write write, NovelEdit edit, DraftId rootLocal) {
        String source = edit.source();
        if (source == null || source.isEmpty() || source.charAt(0) == '\ufeff' || edit.chapters().isEmpty()) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "原文或章节不完整", "source");
        }
        int offset = 0;
        var locals = new HashSet<DraftId>();
        locals.add(rootLocal);
        for (ChapterEdit chapter : edit.chapters()) {
            if (chapter.title().isBlank()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标题不能为空", "chapterTitle");
            }
            if (!locals.add(chapter.local())) return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标识重复");
            Span span = chapter.original();
            if (chapter.base() != null || span == null || span.start() != offset || span.end() > source.length()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "章节区间不连续");
            }
            offset = span.end();
            if (offset > 0 && offset < source.length()) {
                char a = source.charAt(offset - 1);
                char b = source.charAt(offset);
                if ((a == '\r' && b == '\n') || Character.isSurrogatePair(a, b)) {
                    return EditorResults.failed(Code.INVALID_ARGUMENT, "章节区间切断了换行或代理对");
                }
            }
        }
        if (offset != source.length()) return EditorResults.failed(Code.INVALID_ARGUMENT, "章节区间未覆盖全文");
        if (!edit.removed().isEmpty()) return EditorResults.failed(Code.INVALID_ARGUMENT, "首次导入不能移除章节");

        var bindings = new ArrayList<Binding>();
        var entries = new ArrayList<ChapterEntry>();
        for (ChapterEdit chapter : edit.chapters()) {
            var asset = new ChapterAsset(new AssetId(UUID.randomUUID()));
            var version = asset.append(chapter.title().strip(), chapter.body());
            chaptersByAsset.put(asset.id, asset);
            bindings.add(new Binding(chapter.local(), version.ref, 1));
            entries.add(new ChapterEntry(version.ref, chapter.title().strip()));
        }
        var novel = new NovelAsset(new AssetId(UUID.randomUUID()));
        var ref = new Ref(novel.id, new VersionId(UUID.randomUUID()));
        novel.versions.add(new NovelVersion(ref, 1, edit.name().strip(), source, entries,
                note(edit.sourceNote()), note(edit.changeNote())));
        novelsByAsset.put(novel.id, novel);
        bindings.addFirst(new Binding(rootLocal, ref, 1));
        return EditorResults.ok(receipt(write, bindings, true));
    }

    private Result<Receipt> update(Write write, NovelEdit edit, DraftId rootLocal) {
        var novel = novelsByAsset.get(edit.base().asset());
        if (novel == null) return EditorResults.failed(Code.ASSET_MISSING, "原文不存在");
        var baseVersion = novel.find(edit.base());
        if (baseVersion == null) return EditorResults.failed(Code.VERSION_MISSING, "原文版本不存在");
        if (!novel.current().ref.equals(edit.base())) {
            return conflict(edit.base(), novel.current().ref);
        }
        var remaining = new LinkedHashMap<AssetId, ChapterEntry>();
        for (ChapterEntry entry : baseVersion.entries) remaining.put(entry.chapter().asset(), entry);
        var locals = new HashSet<DraftId>();
        locals.add(rootLocal);
        var members = new ArrayList<Member>();
        var bindings = new ArrayList<Binding>();
        var entries = new ArrayList<ChapterEntry>();
        var changedNames = new ArrayList<ChangedName>();
        for (ChapterEdit chapter : edit.chapters()) {
            if (chapter.title().isBlank()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标题不能为空", "chapterTitle");
            }
            if (!locals.add(chapter.local())) return EditorResults.failed(Code.INVALID_ARGUMENT, "章节标识重复");
            if (chapter.base() == null) {
                var asset = new ChapterAsset(new AssetId(UUID.randomUUID()));
                var version = asset.append(chapter.title().strip(), chapter.body());
                chaptersByAsset.put(asset.id, asset);
                bindings.add(new Binding(chapter.local(), version.ref, 1));
                members.add(new Member(chapter, version.ref, version.ref, true));
                entries.add(new ChapterEntry(version.ref, chapter.title().strip()));
                changedNames.add(new ChangedName(chapter.title().strip(), null, asset.id));
                continue;
            }
            if (chapter.original() != null) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "已有章节不能再带原始区间");
            }
            var locked = remaining.remove(chapter.base().asset());
            if (locked == null) return EditorResults.failed(Code.ILLEGAL_REFERENCE, "章节不属于原组合");
            var chapterAsset = chaptersByAsset.get(chapter.base().asset());
            var chapterVersion = chapterAsset == null ? null : chapterAsset.find(chapter.base());
            if (chapterVersion == null) return EditorResults.failed(Code.VERSION_MISSING, "章节版本不存在");
            boolean same = chapterVersion.title.equals(chapter.title().strip())
                    && chapterVersion.body.equals(chapter.body());
            if (!(same && locked.chapter().equals(chapter.base()))
                    && !chapter.base().equals(chapterAsset.current().ref)) {
                return conflict(chapter.base(), chapterAsset.current().ref);
            }
            Ref exact = chapter.base();
            boolean appended = false;
            if (!same) {
                var next = chapterAsset.append(chapter.title().strip(), chapter.body());
                bindings.add(new Binding(chapter.local(), next.ref, next.number));
                exact = next.ref;
                appended = true;
            }
            members.add(new Member(chapter, exact, chapter.base(), appended));
            entries.add(new ChapterEntry(exact, chapter.title().strip()));
            if (!same) changedNames.add(new ChangedName(chapter.title().strip(), chapter.base().asset(), null));
        }
        if (!remaining.keySet().equals(edit.removed())) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "移除集合与旧成员不一致");
        }
        if (!changedNames.isEmpty() && write.confirmed() == null) {
            boolean repeated = new HashSet<>(changedNames.stream().map(c -> c.name().toLowerCase()).toList()).size()
                    != changedNames.size();
            var matches = new ArrayList<Ref>();
            for (ChangedName changed : changedNames) {
                for (ChapterAsset other : chaptersByAsset.values()) {
                    if (changed.baseAsset() != null && changed.baseAsset().equals(other.id)) continue;
                    if (changed.newAsset() != null && changed.newAsset().equals(other.id)) continue;
                    if (other.current().title.equalsIgnoreCase(changed.name())) {
                        if (!matches.contains(other.current().ref)) matches.add(other.current().ref);
                    }
                }
            }
            if (repeated || !matches.isEmpty()) {
                var problem = new Problem(Code.DUPLICATE_NAME, "请核对同类型的重名资产", "name",
                        UUID.randomUUID(), matches, List.of(), List.of(), List.of(),
                        new Evidence(write.id(), UUID.randomUUID()));
                duplicateChecks.put(write.id(), problem);
                return new Result<>(Status.CHECK, null, problem);
            }
        }
        boolean changed = bookChanged(baseVersion, edit, members);
        if (!changed) {
            bindings.addFirst(new Binding(rootLocal, baseVersion.ref, baseVersion.number));
            return EditorResults.ok(receipt(write, bindings, false));
        }
        var ref = new Ref(novel.id, new VersionId(UUID.randomUUID()));
        long number = novel.versions.size() + 1L;
        novel.currentOverride = null;
        novel.versions.add(new NovelVersion(ref, number, edit.name().strip(), baseVersion.source, entries,
                note(edit.sourceNote()), note(edit.changeNote())));
        bindings.addFirst(new Binding(rootLocal, ref, number));
        return EditorResults.ok(receipt(write, bindings, true));
    }

    private record ChangedName(String name, AssetId baseAsset, AssetId newAsset) { }

    private static boolean bookChanged(NovelVersion base, NovelEdit edit, List<Member> members) {
        if (!base.name.equals(edit.name().strip()) || base.entries.size() != members.size()) return true;
        for (int i = 0; i < members.size(); i++) {
            if (members.get(i).appended()) return true;
            if (!base.entries.get(i).chapter().equals(members.get(i).exact())) return true;
        }
        return false;
    }

    private static Result<Receipt> conflict(Ref seen, Ref current) {
        var problem = new Problem(Code.VERSION_CONFLICT, "请核对当前版本及引用修订", "base",
                UUID.randomUUID(), List.of(), List.of(new Change(seen, current)), List.of(), List.of(), null);
        return new Result<>(Status.CHECK, null, problem);
    }

    private Receipt receipt(Write write, List<Binding> bindings, boolean changed) {
        return new Receipt(new OpKey(write.session().project(), Action.SAVE_NOVEL, write.id()), Instant.now(),
                bindings, null, List.of(), 0, changed, UUID.randomUUID());
    }

    private static String note(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    // ---------------------------------------------------------------- AssetQueryService for seeded books

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        if (baseQueries == null) {
            return done(EditorResults.ok(new Batch<>(window.query(), List.of(), null, 1)));
        }
        return baseQueries.search(window, filter);
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        NovelAsset novel = novelsByAsset.get(asset);
        if (novel != null) {
            var cur = novel.current();
            return done(EditorResults.ok(new Summary(asset, Kind.NOVEL, cur.name, true, cur.ref, cur.number,
                    novel.versions.size(), Access.AVAILABLE, new Ability(true, true, true), Set.of())));
        }
        ChapterAsset chapter = chaptersByAsset.get(asset);
        if (chapter != null) {
            var cur = chapter.current();
            return done(EditorResults.ok(new Summary(asset, Kind.CHAPTER, cur.title, true, cur.ref, cur.number,
                    chapter.versions.size(), Access.AVAILABLE, new Ability(true, true, true), Set.of())));
        }
        return baseQueries != null ? baseQueries.summary(query, asset)
                : done(EditorResults.failed(Code.ASSET_MISSING, "资产不存在"));
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        NovelAsset novel = novelsByAsset.get(exact.asset());
        if (novel != null) {
            NovelVersion version = novel.find(exact);
            if (version == null) return done(EditorResults.failed(Code.VERSION_MISSING, "原文版本不存在"));
            var cur = novel.current();
            var info = new VersionInfo(version.ref, version.number, cur.ref, cur.number, false, Origin.IMPORTED,
                    Instant.now(), version.sourceNote, version.changeNote, null, Access.AVAILABLE,
                    new Ability(true, true, true));
            return done(EditorResults.ok(new Detail(info, Kind.NOVEL, version.name,
                    new NovelContent(version.source, version.entries), List.of(), List.of(), List.of(), null, 0)));
        }
        ChapterAsset chapter = chaptersByAsset.get(exact.asset());
        if (chapter != null) {
            ChapterVersion version = chapter.find(exact);
            if (version == null) return done(EditorResults.failed(Code.VERSION_MISSING, "章节版本不存在"));
            var cur = chapter.current();
            var info = new VersionInfo(version.ref, version.number, cur.ref, cur.number, false, Origin.IMPORTED,
                    Instant.now(), null, null, null, Access.AVAILABLE, new Ability(true, true, true));
            return done(EditorResults.ok(new Detail(info, Kind.CHAPTER, version.title,
                    new TextContent(version.body, "", ""), List.of(), List.of(), List.of(), null, 0)));
        }
        return baseQueries != null ? baseQueries.detail(query, exact)
                : done(EditorResults.failed(Code.VERSION_MISSING, "版本不存在"));
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        NovelAsset novel = novelsByAsset.get(asset);
        if (novel != null) {
            var cur = novel.current();
            List<VersionInfo> all = new ArrayList<>();
            for (int i = novel.versions.size() - 1; i >= 0; i--) {
                var v = novel.versions.get(i);
                all.add(new VersionInfo(v.ref, v.number, cur.ref, cur.number, false, Origin.IMPORTED,
                        Instant.now(), v.sourceNote, v.changeNote, null, Access.AVAILABLE,
                        new Ability(true, true, true)));
            }
            return pageVersions(window, all);
        }
        ChapterAsset chapter = chaptersByAsset.get(asset);
        if (chapter != null) {
            var cur = chapter.current();
            List<VersionInfo> all = new ArrayList<>();
            for (int i = chapter.versions.size() - 1; i >= 0; i--) {
                var v = chapter.versions.get(i);
                all.add(new VersionInfo(v.ref, v.number, cur.ref, cur.number, false, Origin.IMPORTED,
                        Instant.now(), null, null, null, Access.AVAILABLE, new Ability(true, true, true)));
            }
            return pageVersions(window, all);
        }
        return baseQueries != null ? baseQueries.versions(window, asset, purpose)
                : done(EditorResults.failed(Code.ASSET_MISSING, "资产不存在"));
    }

    private static CompletionStage<Result<Batch<VersionInfo>>> pageVersions(Window window, List<VersionInfo> all) {
        long revision = 1;
        if (window.revision() != null && window.revision() != revision) {
            return done(EditorResults.failed(Code.STALE_QUERY, "版本列表已更新"));
        }
        int from = Math.min(window.offset(), all.size());
        int to = Math.min(all.size(), from + window.limit());
        Integer next = to < all.size() ? to : null;
        return done(EditorResults.ok(new Batch<>(window.query(), all.subList(from, to), next, revision)));
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        if (baseQueries != null) return baseQueries.freezeExport(query, range);
        return done(EditorResults.failed(Code.STATE_CONFLICT, "结构替身不提供导出"));
    }

    @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "结构替身不提供顺序"));
    }

    @Override public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "结构替身不提供分镜保存"));
    }

    @Override public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) {
        return done(EditorResults.failed(Code.STATE_CONFLICT, "结构替身不提供页序保存"));
    }

    private static <T> CompletionStage<Result<T>> done(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
