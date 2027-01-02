package org.panelweft.core;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** All access is scoped to the calling project transaction. No command payloads are journaled. */
final class OperationRepository {
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY).build();
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();

    private OperationRepository() {}

    static String digest(Object... parts) {
        try {
            byte[] bytes = JSON.writeValueAsBytes(parts);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException | JsonProcessingException error) {
            throw new IllegalStateException("Cannot encode operation");
        }
    }

    private static String encode(Problem problem) {
        try {
            return JSON.writeValueAsString(problem);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Invalid operation problem");
        }
    }

    private static Problem decode(String text) {
        try {
            return JSON.readValue(text, Problem.class);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Invalid operation problem");
        }
    }

    record Entry(long seq, String digest, String basis, Status status, String problem, OpKey key) {
        Result<Receipt> result() {
            return switch (status) {
                case OK -> Results.ok(receipt(seq, key));
                case UNKNOWN -> Results.fail(Code.PENDING);
                case CHECK, FAILED -> new Result<>(status, null, decode(problem));
            };
        }
    }

    static Entry find(OpKey key) {
        var hits = sql().query("""
                SELECT seq,digest,basis,status,problem FROM operation
                WHERE project_id=? AND action=? AND operation_id=?""",
                row -> new Entry(row.getLong(1), row.getString(2), row.getString(3),
                        Status.valueOf(row.getString(4)), row.getString(5), key),
                key.project().value().toString(), key.action().name(), key.id().value().toString());
        return hits.isEmpty() ? null : hits.getFirst();
    }

    static boolean reserved(Action action, DraftMark mark, AssetId asset, String basis) {
        return !sql().query("""
                SELECT 1 FROM operation WHERE status='UNKNOWN'
                    AND (draft_id=? OR asset_id=? OR (action=? AND basis=?)) LIMIT 1""",
                row -> true, mark == null ? null : mark.draft().value().toString(),
                asset == null ? null : asset.value().toString(), action.name(), basis).isEmpty();
    }

    static long accept(OpKey key, String digest, String basis, DraftMark mark, AssetId asset, UUID step) {
        sql().update("""
                INSERT INTO operation(project_id,action,operation_id,digest,basis,recorded,
                    draft_id,edit_seq,asset_id,step_id) VALUES(?,?,?,?,?,?,?,?,?,?)""",
                key.project().value().toString(), key.action().name(), key.id().value().toString(),
                digest, basis, TIME.format(Instant.now()), mark == null ? null : mark.draft().value().toString(),
                mark == null ? null : mark.sequence(), asset == null ? null : asset.value().toString(),
                step == null ? null : step.toString());
        return sql().query("SELECT last_insert_rowid()", row -> row.getLong(1)).getFirst();
    }

    static void locate(long seq, OpKey key, Object intent) {
        UUID subject = switch (key.action()) {
            case SAVE_NOVEL, SAVE_SHOTS, ORDER_PAGES, CREATE_PLAN -> key.project().value();
            case FEEDBACK -> ((Feedback) intent).step();
            case REVIEW -> ((Decision) intent).issue();
            case RECHECK -> (UUID) ((List<?>) intent).getFirst();
            default -> null;
        };
        if (subject != null) {
            sql().update("UPDATE operation SET subject_id=? WHERE seq=?", subject.toString(), seq);
        }
    }

    static void commit(long seq, Receipt receipt) {
        sql().update("""
                INSERT INTO receipt(op,recorded,structure_rev,affected,changed,diagnostic)
                VALUES(?,?,?,?,?,?)""", seq, TIME.format(receipt.recorded()), receipt.structureRevision(),
                receipt.affected(), receipt.changed() ? 1 : 0, receipt.diagnostic().toString());
        int index = 0;
        for (var version : receipt.versions()) {
            int count = sql().update("""
                    INSERT INTO op_binding(op,ordinal,local_id,version_id)
                    SELECT ?,?,?,id FROM asset_version WHERE asset_id=? AND id=? AND version_number=?""",
                    seq, index++, version.local() == null ? null : version.local().value().toString(),
                    version.saved().asset().value().toString(), version.saved().version().value().toString(),
                    version.versionNumber());
            if (count != 1) throw new IllegalStateException("Invalid receipt binding");
        }
        index = 0;
        for (var id : receipt.objects()) {
            sql().update("INSERT INTO op_object(op,ordinal,object_id) VALUES(?,?,?)", seq, index++, id.toString());
        }
        if (receipt.key().action() != Action.CREATE_PROJECT) ResourceOperations.finish(seq, Status.OK);
        finish(seq, Status.OK, null);
    }

    static void finish(long seq, Status status, Problem problem) {
        if (status != Status.OK) ResourceOperations.finish(seq, status);
        int count = sql().update("""
                UPDATE operation SET phase='FINAL',status=?,problem=?,ended=?
                WHERE seq=? AND phase='ACCEPTED'""", status.name(), problem == null ? null : encode(problem),
                TIME.format(Instant.now()), seq);
        if (count != 1) throw new IllegalStateException("Operation no longer accepted");
    }

    private static Receipt receipt(long op, OpKey key) {
        var versions = sql().query("""
                SELECT b.local_id,v.asset_id,v.id,v.version_number FROM op_binding b
                    JOIN asset_version v ON b.version_id=v.id WHERE b.op=? ORDER BY b.ordinal""",
                r -> new Binding(draft(r.getString(1)), new Ref(new AssetId(uuid(r, 2)), new VersionId(uuid(r, 3))),
                        r.getLong(4)), op);
        var objects = sql().query("SELECT object_id FROM op_object WHERE op=? ORDER BY ordinal",
                r -> uuid(r, 1), op);
        return sql().query("""
                SELECT recorded,structure_rev,affected,changed,diagnostic FROM receipt WHERE op=?""",
                r -> new Receipt(key, Instant.parse(r.getString(1)), versions,
                        r.getObject(2) == null ? null : r.getLong(2), objects, r.getInt(3),
                        r.getBoolean(4), uuid(r, 5)), op).getFirst();
    }

    static List<PendingOperation> pending(ProjectId project) {
        // A replacement without B's origin may be a legacy plan write, not an ordinary swap.
        // Expose the existing step through the action-specific subject without rewriting history.
        return sql().query("""
                SELECT action,operation_id,draft_id,edit_seq,asset_id,status,recorded,batch_id,resource_id,
                       CASE WHEN action='REPLACE_SLOTS' THEN coalesce(subject_id,step_id) ELSE subject_id END,candidate_id
                FROM operation WHERE delivered=0 AND action<>'CREATE_PROJECT' AND project_id=?
                ORDER BY recorded,operation_id""", r -> {
            var key = new OpKey(project, Action.valueOf(r.getString(1)), new OperationId(uuid(r, 2)));
            var mark = r.getString(3) == null ? null : new DraftMark(draft(r.getString(3)), r.getLong(4));
            var asset = r.getString(5) == null ? null : new AssetId(uuid(r, 5));
            return new PendingOperation(key, mark, asset, r.getString(8) == null ? null : uuid(r, 8),
                    r.getString(9) == null ? null : new ResourceId(uuid(r, 9)),
                    r.getString(11) == null ? null : new CandidateId(uuid(r, 11)),
                    r.getString(10) == null ? null : uuid(r, 10), null,
                    Status.valueOf(r.getString(6)), Instant.parse(r.getString(7)));
        }, project.value().toString());
    }

    static Result<Unit> acknowledge(OpKey key, Status status) {
        var found = find(key);
        if (status == Status.UNKNOWN || found == null || found.result().status() != status) {
            return Results.fail(Code.STATE_CONFLICT);
        }
        sql().update("UPDATE operation SET delivered=1 WHERE seq=?", found.seq());
        return Results.ok(Unit.DONE);
    }

    static void verify() {
        var count = sql().query("""
                SELECT count(*) FROM operation WHERE action='CREATE_PROJECT' AND status='OK'""",
                r -> r.getInt(1)).getFirst();
        if (count != 1) throw new IllegalStateException("Missing or ambiguous creation");
        var invalid = sql().query("""
                SELECT 1 FROM operation o LEFT JOIN receipt r ON o.seq=r.op
                LEFT JOIN op_binding b ON b.op=o.seq AND b.ordinal=0
                LEFT JOIN asset_version v ON v.id=b.version_id
                LEFT JOIN op_object p ON p.op=o.seq AND p.ordinal=0
                LEFT JOIN asset_history h ON h.op=o.seq
                WHERE (o.status='OK')<>(r.op IS NOT NULL)
                   OR (o.status<>'OK' AND h.op IS NOT NULL)
                   OR (o.action='CREATE_PROJECT' AND (p.object_id IS NOT o.project_id OR b.op IS NOT NULL
                       OR EXISTS(SELECT 1 FROM op_object WHERE op=o.seq AND ordinal<>0)))
                   OR (o.status='OK' AND o.action IN
                       ('SAVE_ASSET','SET_ACTIVE','RESTORE_VERSION','SWITCH_VERSION','IMPORT_IMAGE',
                        'SAVE_PAGE','REPLACE_SLOTS','ADOPT') AND
                       (b.op IS NULL OR o.draft_id IS NOT b.local_id
                        OR (o.asset_id IS NOT NULL AND o.asset_id<>v.asset_id)
                        OR r.changed<>(h.op IS NOT NULL)
                        OR (r.changed=1 AND h.after_id IS NOT b.version_id)
                        OR EXISTS(SELECT 1 FROM op_binding WHERE op=o.seq AND ordinal<>0)))
                UNION ALL
                SELECT 1 FROM operation o LEFT JOIN receipt r ON r.op=o.seq
                WHERE o.status='OK' AND (
                   (o.action='SAVE_NOVEL' AND NOT EXISTS (
                       SELECT 1 FROM op_binding b WHERE b.op=o.seq AND b.ordinal=0 AND b.local_id=o.draft_id))
                   OR (o.action IN ('SAVE_SHOTS','ORDER_PAGES') AND r.structure_rev IS NULL)
                   OR (o.action IN ('SAVE_NOVEL','SAVE_SHOTS') AND EXISTS (
                       SELECT 1 FROM asset_history h WHERE h.op=o.seq AND NOT EXISTS (
                           SELECT 1 FROM op_binding b WHERE b.op=o.seq AND b.version_id=h.after_id))))
                UNION ALL
                SELECT 1 FROM draft_floor d JOIN operation o ON d.last_op=o.seq
                LEFT JOIN op_binding b ON b.op=d.last_op AND b.local_id=d.id
                WHERE o.status<>'OK' OR d.id IS NOT o.draft_id OR d.through_seq IS NOT o.edit_seq
                   OR d.bound_id IS NOT b.version_id
                LIMIT 1""", row -> true);
        if (!invalid.isEmpty()) throw new IllegalStateException("Inconsistent operation history");
    }

    /** Only local atomic operations with a known journal format can be proven rolled back. */
    static void recover(ProjectId project) {
        var incomplete = sql().query("""
                SELECT seq FROM operation WHERE project_id=? AND phase='ACCEPTED' AND step_id IS NULL
                AND action IN ('SAVE_ASSET','SWITCH_VERSION','RESTORE_VERSION','SET_ACTIVE','IMPORT_IMAGE',
                       'SAVE_NOVEL','SAVE_SHOTS','ORDER_PAGES','SAVE_PAGE','REPLACE_SLOTS','CORRECT','REVIEW','RECHECK')
                AND basis LIKE 'text-v1:%'""", row -> row.getLong(1), project.value().toString());
        // Checked by CandidateTransactions.verify on exclusive reopen. Both participants shared
        // the same SQLite commit. No inference is made about a provider request or its billing.
        var localCandidates = sql().query("""
                SELECT seq FROM operation WHERE project_id=? AND phase='ACCEPTED'
                    AND action IN ('RETAIN','ADOPT') AND basis LIKE 'candidate-v1:%'
                    AND candidate_id IS NOT NULL AND resource_id IS NOT NULL AND subject_id IS NOT NULL
                """, row -> row.getLong(1), project.value().toString());
        for (long op : localCandidates) {
            finish(op, Status.FAILED, Results.fail(Code.PERSISTENCE_ERROR).problem());
        }
        for (long op : incomplete) {
            finish(op, Status.FAILED, Results.fail(Code.PERSISTENCE_ERROR).problem());
        }
    }

    private static DraftId draft(String id) {
        return id == null ? null : new DraftId(UUID.fromString(id));
    }

    private static UUID uuid(ResultSet row, int index) throws SQLException {
        return UUID.fromString(row.getString(index));
    }
}
