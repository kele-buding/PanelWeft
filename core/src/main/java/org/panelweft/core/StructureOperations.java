package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Chapter combinations are immutable versions. Shot and page orders instead have independent revisions. */
public final class StructureOperations implements StructureService {
    private final WriteCoordinator writes;

    public StructureOperations(WriteCoordinator writes) {
        this.writes = writes;
    }

    static List<String> schema() {
        return List.of("""
                CREATE TABLE novel_source(
                    novel_id TEXT PRIMARY KEY REFERENCES asset(id), source TEXT NOT NULL
                ) STRICT""", """
                CREATE TABLE chapter_member(
                    novel_version TEXT NOT NULL REFERENCES asset_version(id),
                    ordinal INTEGER NOT NULL CHECK(ordinal>=0), chapter_asset TEXT NOT NULL,
                    chapter_version TEXT NOT NULL, span_start INTEGER, span_end INTEGER,
                    PRIMARY KEY(novel_version,ordinal), UNIQUE(novel_version,chapter_asset),
                    UNIQUE(novel_version,ordinal,chapter_version),
                    FOREIGN KEY(chapter_asset,chapter_version) REFERENCES asset_version(asset_id,id),
                    CHECK((span_start IS NULL)=(span_end IS NULL)),
                    CHECK(span_start IS NULL OR (span_start>=0 AND span_end>=span_start))
                ) STRICT""", "CREATE INDEX chapter_use ON chapter_member(chapter_version)", """
                CREATE TABLE order_member(
                    kind TEXT NOT NULL CHECK(kind IN ('SHOTS','PAGES')),
                    ordinal INTEGER NOT NULL CHECK(ordinal>=0), asset_id TEXT NOT NULL REFERENCES asset(id),
                    PRIMARY KEY(kind,ordinal), UNIQUE(kind,asset_id)
                ) STRICT""", """
                CREATE TABLE draft(
                    id TEXT PRIMARY KEY REFERENCES draft_floor(id), edit_seq INTEGER NOT NULL CHECK(edit_seq>=0),
                    kind TEXT NOT NULL, base_id TEXT REFERENCES asset_version(id),
                    body TEXT NOT NULL CHECK(json_valid(body)), digest TEXT NOT NULL, saved_at TEXT NOT NULL
                ) STRICT""", "CREATE INDEX draft_date ON draft(saved_at DESC,id)",
                "CREATE INDEX draft_base ON draft(base_id)");
    }

    static void verify() {
        var invalid = sql().query("""
                SELECT 1 FROM order_member m JOIN asset a ON a.id=m.asset_id
                 WHERE a.kind<>CASE m.kind WHEN 'SHOTS' THEN 'SHOT' ELSE 'PAGE' END
                UNION ALL SELECT 1 FROM order_member GROUP BY kind HAVING count(*)<>max(ordinal)+1
                UNION ALL SELECT 1 FROM asset a WHERE a.kind='PAGE'
                    AND NOT EXISTS(SELECT 1 FROM order_member WHERE asset_id=a.id)
                UNION ALL SELECT 1 FROM chapter_member m JOIN asset_version v ON m.novel_version=v.id
                    JOIN asset book ON book.id=v.asset_id JOIN asset c ON c.id=m.chapter_asset
                 WHERE book.kind<>'NOVEL' OR c.kind<>'CHAPTER'
                UNION ALL SELECT 1 FROM chapter_member GROUP BY novel_version HAVING count(*)<>max(ordinal)+1
                UNION ALL SELECT 1 FROM asset a LEFT JOIN novel_source n ON a.id=n.novel_id
                 WHERE (a.kind='NOVEL')<>(n.novel_id IS NOT NULL)
                LIMIT 1""", row -> true);
        if (!invalid.isEmpty()) throw new IllegalStateException("Invalid chapter or order membership");
        DraftOperations.verify();
    }

    @Override public CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel) {
        return writes.read(query, () -> {
            var info = AssetRepository.summary(novel.asset());
            if (info.value() == null) return fail(Code.ASSET_MISSING);
            if (info.value().kind() != Kind.NOVEL) return fail(Code.INVALID_ARGUMENT);
            if (!AssetRepository.validInput(novel, Kind.NOVEL, true)) return fail(Code.VERSION_MISSING);
            return ok(entries(novel));
        });
    }

    static List<ChapterEntry> entries(Ref novel) {
        return sql().query("""
                SELECT c.chapter_asset,c.chapter_version,v.name FROM chapter_member c
                JOIN asset_version v ON v.id=c.chapter_version
                WHERE c.novel_version=? ORDER BY c.ordinal
                """, r -> new ChapterEntry(AssetRepository.ref(new AssetId(UUID.fromString(r.getString(1))),
                r.getString(2)), r.getString(3)), novel.version().value().toString());
    }

    static NovelContent novel(Ref exact) {
        String source = sql().query("SELECT source FROM novel_source WHERE novel_id=?", row -> row.getString(1),
                exact.asset().value().toString()).getFirst();
        return new NovelContent(source, entries(exact));
    }

    static boolean hasChapter(Ref novel, int index, Ref chapter) {
        return !sql().query("""
                SELECT 1 FROM chapter_member c JOIN asset_version v ON c.novel_version=v.id
                WHERE v.asset_id=? AND c.novel_version=? AND c.ordinal=? AND c.chapter_asset=? AND c.chapter_version=?
                """, row -> true, novel.asset().value().toString(), novel.version().value().toString(), index,
                chapter.asset().value().toString(), chapter.version().value().toString()).isEmpty();
    }

    static void copyChapters(Ref source, Ref saved) {
        sql().update("""
                INSERT INTO chapter_member(novel_version,ordinal,chapter_asset,chapter_version,span_start,span_end)
                SELECT ?,ordinal,chapter_asset,chapter_version,span_start,span_end FROM chapter_member
                WHERE novel_version=?""", saved.version().value().toString(), source.version().value().toString());
    }

    @Override public CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit) {
        var asset = edit.base() == null ? null : edit.base().asset();
        return writes.execute(write, Action.SAVE_NOVEL, asset, edit, op -> NovelWriter.save(op, write, edit));
    }

    @Override public CompletionStage<Result<Order>> order(Query query, OrderKind kind) {
        return writes.read(query, () -> ok(order(kind)));
    }

    static Order order(OrderKind kind) {
        long revision = sql().query("SELECT shot_rev,page_rev FROM project WHERE singleton=1",
                r -> r.getLong(kind == OrderKind.SHOTS ? 1 : 2)).getFirst();
        var members = sql().query("SELECT asset_id FROM order_member WHERE kind=? ORDER BY ordinal",
                r -> new AssetId(UUID.fromString(r.getString(1))), kind.name());
        return new Order(kind, revision, members);
    }

    static Order pages() {
        return order(OrderKind.PAGES);
    }

    static boolean containsShot(AssetId shot) {
        return !sql().query("SELECT 1 FROM order_member WHERE kind='SHOTS' AND asset_id=?",
                r -> true, shot.value().toString()).isEmpty();
    }

    static long addPage(AssetId page) {
        sql().update("""
                INSERT INTO order_member(kind,ordinal,asset_id)
                SELECT 'PAGES',count(*),? FROM order_member WHERE kind='PAGES'
                """, page.value().toString());
        return advanceOrder(OrderKind.PAGES);
    }

    @Override public CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order) {
        return writes.execute(write, Action.SAVE_SHOTS, null, order, op -> ShotWriter.save(op, write, order));
    }

    @Override public CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order) {
        return writes.execute(write, Action.ORDER_PAGES, null, order, op -> {
            Order current = pages();
            if (current.revision() != order.revision() || current.members().size() != order.members().size()
                    || !new HashSet<>(current.members()).equals(new HashSet<>(order.members()))) {
                return fail(Code.STRUCTURE_CONFLICT);
            }
            boolean changed = !current.members().equals(order.members());
            long revision = changed ? replaceOrder(OrderKind.PAGES, order.members()) : current.revision();
            return saved(op, List.of(), revision, changed);
        });
    }

    static long replaceOrder(OrderKind kind, List<AssetId> ids) {
        sql().update("DELETE FROM order_member WHERE kind=?", kind.name());
        int index = 0;
        for (var id : ids) {
            sql().update("INSERT INTO order_member(kind,ordinal,asset_id) VALUES(?,?,?)",
                    kind.name(), index++, id.value().toString());
        }
        return advanceOrder(kind);
    }

    static long advanceOrder(OrderKind kind) {
        if (kind == OrderKind.SHOTS) sql().update("UPDATE project SET shot_rev=shot_rev+1 WHERE singleton=1");
        else sql().update("UPDATE project SET page_rev=page_rev+1 WHERE singleton=1");
        return sql().query("SELECT shot_rev,page_rev FROM project WHERE singleton=1",
                row -> row.getLong(kind == OrderKind.SHOTS ? 1 : 2)).getFirst();
    }

    static Result<Receipt> saved(Operation op, List<Binding> bindings, Long revision, boolean changed) {
        return ok(new Receipt(op.key(), Instant.now(), bindings, revision, List.of(), 0, changed, UUID.randomUUID()));
    }

    /** One confirmation covers the entire displayed set, including collisions inside a batch. */
    static final class Names {
        private final Set<String> names = new HashSet<>();
        private final Set<Ref> matches = new TreeSet<>(Comparator.comparing(ref -> ref.asset().value().toString()));
        private boolean repeated;

        void add(Kind kind, String name, Ref base) {
            if (!names.add(kind.name() + "/" + AssetRepository.normalize(name))) repeated = true;
            matches.addAll(AssetRepository.matches(kind, name, base == null ? null : base.asset()));
        }

        Optional<Result<Receipt>> check(Operation op, Write write) {
            var all = List.copyOf(matches);
            if (write.confirmed() == null ? !repeated && all.isEmpty() : op.confirms(all)) return Optional.empty();
            return Optional.of(new Result<>(Status.CHECK, null, new Problem(Code.DUPLICATE_NAME,
                    "请核对此次提交涉及的同类重名项", "name", UUID.randomUUID(), all, List.of(),
                    List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()))));
        }
    }
}
