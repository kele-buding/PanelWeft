package org.panelweft.core;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.DraftCodec.base;
import static org.panelweft.core.DraftCodec.kind;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

final class DraftStore {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final String HEAD = """
            SELECT d.id,d.edit_seq,d.kind,d.saved_at,d.base_id,v.asset_id,f.through_seq
            """;
    private static final String FROM_DRAFT = """
             FROM draft d JOIN draft_floor f ON d.id=f.id LEFT JOIN asset_version v ON v.id=d.base_id
            """;

    private DraftStore() {}

    record Floor(long through, AssetId bound, long lastOperation) {
        boolean accepts(DraftId id, Edit edit) {
            if (bound == null) return true;
            if (edit instanceof ShotOrder shots) {
                return shots.members().stream().anyMatch(m -> id.equals(m.local())
                        && m.base() != null && bound.equals(m.base().asset()));
            }
            return base(edit) != null && bound.equals(base(edit).asset());
        }
    }

    static Floor floor(DraftId id) {
        String value = id.value().toString();
        sql().update("INSERT INTO draft_floor(id) VALUES(?) ON CONFLICT DO NOTHING", value);
        return sql().query("""
                SELECT COALESCE(f.through_seq,-1),v.asset_id,f.last_op FROM draft_floor f
                LEFT JOIN asset_version v ON f.bound_id=v.id WHERE f.id=?""",
                r -> new Floor(r.getLong(1), r.getString(2) == null ? null : new AssetId(UUID.fromString(r.getString(2))),
                        r.getLong(3)), value).getFirst();
    }

    private static DraftHead head(ResultSet row) throws SQLException {
        var baseId = row.getString("base_id");
        var ref = baseId == null ? null : LinkRepository.ref(row.getString("asset_id"), baseId);
        var head = new DraftHead(new DraftId(UUID.fromString(row.getString("id"))), row.getLong("edit_seq"),
                Kind.valueOf(row.getString("kind")), ref, Instant.parse(row.getString("saved_at")));
        if (row.getObject("through_seq") != null && row.getLong("through_seq") >= head.sequence()) {
            throw new IllegalStateException("Retired draft");
        }
        return head;
    }

    private static Draft decode(ResultSet row) throws SQLException {
        var head = head(row);
        String body = row.getString("body");
        if (!OperationRepository.digest(body).equals(row.getString("digest"))) {
            throw new IllegalStateException("Damaged draft");
        }
        var edit = DraftCodec.decode(body);
        if (kind(edit) != head.kind() || !Objects.equals(base(edit), head.base())) {
            throw new IllegalStateException("Wrong draft metadata");
        }
        return new Draft(head, edit);
    }

    static void verify() {
        sql().query(HEAD + ",d.body,d.digest" + FROM_DRAFT, row -> {
            var draft = decode(row);
            if (!DraftReferences.valid(draft.edit())) throw new IllegalStateException("Invalid draft references");
            if (draft.edit() instanceof AssetEdit edit && edit.content() instanceof ImageContent image) {
                var held = sql().query("""
                        SELECT h.resource_id FROM resource_hold h JOIN resource r ON r.id=h.resource_id
                        WHERE h.purpose='DRAFT' AND h.holder=? AND h.generation=? AND r.retired=0""",
                        r -> r.getString(1), draft.head().id().value().toString(), draft.head().sequence());
                if (edit.preparation() != null || !held.equals(List.of(image.resource().value().toString()))) {
                    throw new IllegalStateException("Unprotected image draft");
                }
            }
            return true;
        });
        if (!sql().query("""
                SELECT 1 FROM resource_hold h LEFT JOIN draft d ON d.id=h.holder AND d.edit_seq=h.generation
                WHERE h.purpose='DRAFT' AND (d.kind IS NULL OR d.kind<>'FRAME') LIMIT 1""",
                row -> true).isEmpty()) throw new IllegalStateException("Orphan draft hold");
    }

    static Optional<Draft> get(DraftId id) {
        return sql().query(HEAD + ",d.body,d.digest" + FROM_DRAFT + " WHERE d.id=?",
                DraftStore::decode, id.value().toString()).stream().findFirst();
    }

    static Result<Batch<DraftHead>> list(Window window, AssetId asset) {
        long revision = sql().query("SELECT draft_rev FROM project WHERE singleton=1", r -> r.getLong(1)).getFirst();
        if (window.revision() != null && window.revision() != revision) return fail(Code.STALE_QUERY);
        String filter = asset == null ? null : asset.value().toString();
        var rows = sql().query(HEAD + FROM_DRAFT + """
                WHERE (? IS NULL OR v.asset_id=?) ORDER BY d.saved_at DESC,d.id LIMIT ? OFFSET ?
                """, DraftStore::head, filter, filter, window.limit() + 1L, window.offset());
        Integer next = rows.size() > window.limit() ? Math.addExact(window.offset(), window.limit()) : null;
        return ok(new Batch<>(window.query(), next == null ? rows : rows.subList(0, window.limit()), next, revision));
    }

    static DraftHead store(DraftMark mark, Edit edit, Instant savedAt) {
        String body = DraftCodec.encode(edit);
        Ref base = base(edit);
        sql().update("""
                INSERT INTO draft(id,edit_seq,kind,base_id,body,digest,saved_at) VALUES(?,?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET edit_seq=excluded.edit_seq,kind=excluded.kind,base_id=excluded.base_id,
                    body=excluded.body,digest=excluded.digest,saved_at=excluded.saved_at""",
                mark.draft().value().toString(), mark.sequence(), kind(edit).name(), base == null ? null : LinkRepository.id(base),
                body, OperationRepository.digest(body), TIME.format(savedAt));
        bump();
        return new DraftHead(mark.draft(), mark.sequence(), kind(edit), base, savedAt);
    }

    static void clear(DraftMark mark) {
        if (sql().update("DELETE FROM draft WHERE id=? AND edit_seq<=?",
                mark.draft().value().toString(), mark.sequence()) > 0) bump();
        ResourceOperations.releaseDraft(mark.draft(), mark.sequence());
    }

    private static void bump() {
        sql().update("UPDATE project SET draft_rev=draft_rev+1 WHERE singleton=1");
    }
}
