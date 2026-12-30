package org.panelweft.core;

import org.panelweft.api.*;

import java.time.Instant;
import java.util.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Metadata and individual holders only. Physical files are never manipulated in a transaction. */
final class ResourceLedger {
    private ResourceLedger() {}

    static List<String> schema() {
        return List.of("""
                CREATE TABLE resource(
                    id TEXT PRIMARY KEY, sha256 TEXT NOT NULL CHECK(length(sha256)=64),
                    rel_path TEXT NOT NULL UNIQUE, media TEXT NOT NULL CHECK(media IN ('PNG','JPEG')),
                    width INTEGER NOT NULL CHECK(width>0), height INTEGER NOT NULL CHECK(height>0),
                    access TEXT NOT NULL CHECK(access IN ('AVAILABLE','DENIED','MISSING','CORRUPT','UNCHECKED')),
                    failure_round INTEGER NOT NULL DEFAULT 0, revision INTEGER NOT NULL DEFAULT 0,
                    retired INTEGER NOT NULL DEFAULT 0 CHECK(retired IN (0,1))
                ) STRICT""",
                "CREATE INDEX resource_hash ON resource(sha256,retired)",
                "ALTER TABLE asset_version ADD COLUMN resource_id TEXT REFERENCES resource(id)",
                "CREATE INDEX version_resource ON asset_version(resource_id)",
                "ALTER TABLE operation ADD COLUMN batch_id TEXT",
                "ALTER TABLE operation ADD COLUMN prep_id TEXT",
                "ALTER TABLE operation ADD COLUMN resource_id TEXT",
                """
                CREATE TABLE import_batch(
                    id TEXT PRIMARY KEY, kind TEXT NOT NULL CHECK(kind IN ('IMAGE','FRAME'))
                ) STRICT""",
                """
                CREATE TABLE preparation(
                    id TEXT PRIMARY KEY, resource_id TEXT NOT NULL REFERENCES resource(id),
                    session_id TEXT NOT NULL, mismatch INTEGER NOT NULL CHECK(mismatch IN (0,1)),
                    state TEXT NOT NULL DEFAULT 'HELD' CHECK(state IN ('HELD','CONSUMED','RELEASED')),
                    locked_op INTEGER UNIQUE REFERENCES operation(seq), created TEXT NOT NULL,
                    CHECK(state='HELD' OR locked_op IS NULL)
                ) STRICT""",
                "CREATE INDEX preparation_resource ON preparation(resource_id,state)",
                """
                CREATE TABLE resource_hold(
                    resource_id TEXT NOT NULL REFERENCES resource(id),
                    purpose TEXT NOT NULL CHECK(purpose IN ('DRAFT','PENDING','READ','EXPORT','CANDIDATE')),
                    holder TEXT NOT NULL, generation INTEGER NOT NULL DEFAULT 0 CHECK(generation>=0),
                    session_id TEXT, op INTEGER REFERENCES operation(seq),
                    PRIMARY KEY(resource_id,purpose,holder,generation),
                    CHECK((purpose IN ('READ','EXPORT'))=(session_id IS NOT NULL)),
                    CHECK((purpose='PENDING')=(op IS NOT NULL)),
                    CHECK(purpose='DRAFT' OR generation=0)
                ) STRICT""",
                "CREATE INDEX hold_owner ON resource_hold(purpose,holder,generation)",
                "CREATE INDEX hold_operation ON resource_hold(op)",
                "CREATE UNIQUE INDEX candidate_owner ON resource_hold(holder) WHERE purpose='CANDIDATE'",
                """
                CREATE TABLE resource_guard(
                    resource_id TEXT PRIMARY KEY REFERENCES resource(id), op INTEGER UNIQUE REFERENCES operation(seq),
                    candidate_id TEXT NOT NULL, quarantine_path TEXT UNIQUE NOT NULL,
                    state TEXT NOT NULL, expected_hash TEXT NOT NULL
                ) STRICT""");
    }

    record Stored(ImageInfo info, String digest, long revision) {
        String key() { return info.id().value().toString(); }
        ImageInfo observed(Access access) {
            return new ImageInfo(info.id(), info.format(), info.width(), info.height(), access);
        }
    }

    static void verify() {
        var invalid = sql().query("""
                SELECT 1 FROM resource_guard
                UNION ALL
                SELECT 1 FROM resource WHERE rel_path<>'resources/'||id OR length(id)<>36
                    OR id GLOB '*[^0-9a-f-]*' OR sha256 GLOB '*[^0-9a-f]*'
                UNION ALL
                SELECT 1 FROM asset_version v JOIN asset a ON a.id=v.asset_id
                    LEFT JOIN resource r ON v.resource_id=r.id
                    WHERE (a.kind IN ('IMAGE','FRAME'))<>(v.resource_id IS NOT NULL) OR r.retired=1
                UNION ALL
                SELECT 1 FROM preparation p JOIN operation o ON o.seq=p.locked_op
                    WHERE o.status<>'UNKNOWN' OR o.prep_id IS NOT p.id OR o.resource_id IS NOT p.resource_id
                UNION ALL
                SELECT 1 FROM resource_hold h JOIN operation o ON o.seq=h.op
                    WHERE o.status<>'UNKNOWN' OR h.resource_id IS NOT o.resource_id
                UNION ALL
                SELECT 1 FROM operation o LEFT JOIN preparation p ON p.id=o.prep_id
                    LEFT JOIN resource_hold h ON h.op=o.seq
                    WHERE o.status='UNKNOWN' AND o.resource_id IS NOT NULL
                    AND (h.op IS NULL OR (o.prep_id IS NOT NULL AND p.locked_op IS NOT o.seq))
                LIMIT 1""", r -> true);
        if (!invalid.isEmpty()) throw new IllegalStateException("Inconsistent resource evidence");
    }

    static void recover(Session session) {
        String id = session.id().value().toString();
        sql().update("DELETE FROM resource_hold WHERE purpose IN ('READ','EXPORT') AND session_id<>?", id);
        sql().update("""
                UPDATE preparation SET state='RELEASED'
                WHERE session_id<>? AND state='HELD' AND locked_op IS NULL""", id);
    }

    static void detach(Session session) {
        String id = session.id().value().toString();
        sql().update("DELETE FROM resource_hold WHERE purpose IN ('READ','EXPORT') AND session_id=?", id);
        sql().update("""
                UPDATE preparation SET state='RELEASED'
                WHERE session_id=? AND state='HELD' AND locked_op IS NULL""", id);
    }

    static List<ResourceId> duplicates(String digest) {
        return sql().query("SELECT id FROM resource WHERE sha256=? AND retired=0 ORDER BY id",
                r -> new ResourceId(UUID.fromString(r.getString(1))), digest);
    }

    static PreparedImage prepare(Session session, Stored stored, boolean create, boolean mismatch) {
        ImageInfo info = stored.info();
        if (create) {
            sql().update("""
                    INSERT INTO resource(id,sha256,rel_path,media,width,height,access)
                    VALUES(?,?,?,?,?,?,'AVAILABLE')""", stored.key(), stored.digest(), "resources/" + stored.key(),
                    info.format().name(), info.width(), info.height());
        }
        var prep = new PreparationId(UUID.randomUUID());
        int written = sql().update("""
                INSERT INTO preparation(id,resource_id,session_id,mismatch,created)
                SELECT ?,id,?,?,? FROM resource WHERE id=? AND sha256=? AND revision=? AND retired=0
                    AND NOT EXISTS(SELECT 1 FROM resource_guard WHERE resource_id=resource.id)
                """, prep.value().toString(), session.id().value().toString(), mismatch ? 1 : 0,
                Instant.now().toString(), stored.key(), stored.digest(), stored.revision());
        if (written != 1) throw new IllegalStateException("Resource no longer available");
        return new PreparedImage(prep, stored.observed(Access.AVAILABLE), mismatch);
    }

    static Stored find(ResourceId id) {
        var rows = sql().query("""
                SELECT media,width,height,access,sha256,revision FROM resource r
                WHERE id=? AND retired=0 AND NOT EXISTS(SELECT 1 FROM resource_guard WHERE resource_id=r.id)
                """, row -> new Stored(new ImageInfo(id, Media.valueOf(row.getString(1)),
                row.getInt(2), row.getInt(3), Access.valueOf(row.getString(4))),
                row.getString(5), row.getLong(6)), id.value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private record Token(String resource, String owner, String state, boolean mismatch, boolean locked) {}

    private static Token token(PreparationId id) {
        var rows = sql().query("""
                SELECT resource_id,session_id,state,mismatch,locked_op IS NOT NULL
                FROM preparation WHERE id=?""", r -> new Token(r.getString(1), r.getString(2), r.getString(3),
                r.getBoolean(4), r.getBoolean(5)), id.value().toString());
        return rows.isEmpty() ? null : rows.getFirst();
    }

    static Result<Unit> release(Session session, PreparationId preparation) {
        var p = token(preparation);
        if (p == null) return Results.fail(Code.STATE_CONFLICT);
        if (!p.owner.equals(session.id().value().toString())) return Results.fail(Code.SESSION_INVALID);
        if (p.locked) return Results.fail(Code.RESOURCE_BUSY);
        sql().update("UPDATE preparation SET state='RELEASED' WHERE id=? AND state='HELD'",
                preparation.value().toString());
        return Results.ok(Unit.DONE);
    }

    private static Code authorize(Session session, ResourceId resource, PreparationId prep, DraftMark mark,
                                  boolean saving, boolean seen) {
        String id = resource.value().toString();
        if (prep != null) {
            Token p = token(prep);
            if (p == null || !p.resource.equals(id) || !p.state.equals("HELD")) return Code.STATE_CONFLICT;
            if (!p.owner.equals(session.id().value().toString())) return Code.SESSION_INVALID;
            if (saving && p.locked) return Code.RESOURCE_BUSY;
            if (p.mismatch && !seen) return Code.INVALID_ARGUMENT;
        } else {
            if (mark == null) return Code.STATE_CONFLICT;
            var held = sql().query("""
                    SELECT 1 FROM resource_hold WHERE purpose='DRAFT' AND holder=? AND resource_id=?
                    AND (generation=? OR (?=1 AND generation<?))""", r -> true,
                    mark.draft().value().toString(), id, mark.sequence(), saving ? 0 : 1, mark.sequence());
            if (held.isEmpty()) return Code.STATE_CONFLICT;
        }
        return find(resource) == null ? Code.RESOURCE_UNREADABLE : null;
    }

    static Code protectDraft(Session session, DraftMark mark, AssetEdit edit) {
        if (!(edit.content() instanceof ImageContent image)) return null;
        if (edit.kind() != Kind.FRAME || edit.base() == null) return Code.INVALID_ARGUMENT;
        Code error = authorize(session, image.resource(), edit.preparation(), mark, false, true);
        if (error != null) return error;
        sql().update("""
                INSERT INTO resource_hold(resource_id,purpose,holder,generation) VALUES(?,'DRAFT',?,?)
                ON CONFLICT DO NOTHING""", image.resource().value().toString(),
                mark.draft().value().toString(), mark.sequence());
        return null;
    }

    static Code reserve(long seq, Write write, Object intent) {
        ResourceId resource;
        PreparationId prep;
        boolean seen = true;
        if (intent instanceof Incoming item) {
            resource = item.image();
            prep = item.preparation();
        } else if (intent instanceof Adoption item) {
            resource = item.selected().image();
            prep = null;
            if (!candidateHeld(resource, item.selected().source().candidate())) return Code.STATE_CONFLICT;
        } else if (intent instanceof ImportImage item) {
            resource = item.ready();
            prep = item.preparation();
            seen = item.formatSeen();
            sql().update("UPDATE operation SET batch_id=? WHERE seq=?", item.batch().toString(), seq);
        } else if (intent instanceof AssetEdit edit && edit.content() instanceof ImageContent image) {
            if (edit.kind() != Kind.FRAME || edit.base() == null || write.submitted() == null) {
                return Code.INVALID_ARGUMENT;
            }
            resource = image.resource();
            prep = edit.preparation();
        } else {
            return null;
        }
        String id = resource.value().toString();
        String token = prep == null ? null : prep.value().toString();
        sql().update("UPDATE operation SET resource_id=?,prep_id=? WHERE seq=?", id, token, seq);
        if (intent instanceof ImportImage && write.submitted() != null) return Code.INVALID_ARGUMENT;
        Code error = intent instanceof Adoption ? null
                : authorize(write.session(), resource, prep, write.submitted(), true, seen);
        if (error != null) return error;
        if (intent instanceof ImportImage item) {
            String batch = item.batch().toString();
            sql().update("INSERT INTO import_batch VALUES(?,?) ON CONFLICT DO NOTHING", batch, item.kind().name());
            if (!sql().query("SELECT 1 FROM import_batch WHERE id=? AND kind<>?", r -> true,
                    batch, item.kind().name()).isEmpty()) return Code.STATE_CONFLICT;
        }
        if (token != null && sql().update("""
                UPDATE preparation SET locked_op=? WHERE id=? AND state='HELD' AND locked_op IS NULL""",
                seq, token) != 1) return Code.RESOURCE_BUSY;
        sql().update("INSERT INTO resource_hold(resource_id,purpose,holder,op) VALUES(?,'PENDING',?,?)",
                id, UUID.randomUUID().toString(), seq);
        return null;
    }

    static boolean candidateHeld(ResourceId image, CandidateId candidate) {
        return !sql().query("""
                SELECT 1 FROM resource_hold WHERE resource_id=? AND purpose='CANDIDATE' AND holder=?""",
                row -> true, image.value().toString(), candidate.value().toString()).isEmpty();
    }

    static boolean occupyCandidate(long seq, Incoming item) {
        return sql().update("""
                INSERT INTO resource_hold(resource_id,purpose,holder)
                SELECT p.resource_id,'CANDIDATE',? FROM preparation p
                JOIN resource r ON r.id=p.resource_id
                WHERE p.locked_op=? AND p.id=? AND p.resource_id=? AND p.state='HELD'
                    AND r.retired=0 AND r.access='AVAILABLE'
                ON CONFLICT DO NOTHING""", item.candidate().value().toString(), seq,
                item.preparation().value().toString(), item.image().value().toString()) == 1;
    }

    static boolean handoffCandidate(ResourceId image, CandidateId candidate, Ref saved) {
        return sql().update("""
                DELETE FROM resource_hold WHERE resource_id=? AND purpose='CANDIDATE' AND holder=?
                    AND EXISTS(SELECT 1 FROM asset_version WHERE id=? AND resource_id=resource_hold.resource_id)
                """, image.value().toString(), candidate.value().toString(), LinkRepository.id(saved)) == 1;
    }

    static void finish(long seq, Status status) {
        sql().update("""
                UPDATE preparation SET locked_op=NULL,state=? WHERE locked_op=?""",
                status == Status.OK ? "CONSUMED" : "HELD", seq);
        sql().update("DELETE FROM resource_hold WHERE op=? AND purpose='PENDING'", seq);
    }

    static Code holdExport(Session session, UUID lease, Collection<ResourceId> originals) {
        var unique = new LinkedHashSet<>(originals);
        if (unique.isEmpty()) return Code.INVALID_ARGUMENT;
        if (!sql().query("SELECT 1 FROM resource_hold WHERE purpose='EXPORT' AND holder=?",
                row -> true, lease.toString()).isEmpty()) return Code.STATE_CONFLICT;
        for (var id : unique) if (find(id) == null) return Code.RESOURCE_UNREADABLE;
        for (var id : unique) hold(session, id, "EXPORT", lease);
        return null;
    }

    static void hold(Session session, ResourceId id, String purpose, UUID holder) {
        sql().update("INSERT INTO resource_hold(resource_id,purpose,holder,session_id) VALUES(?,?,?,?)",
                id.value().toString(), purpose, holder.toString(), session.id().value().toString());
    }

    static void drop(Session session, String purpose, UUID holder) {
        sql().update("DELETE FROM resource_hold WHERE purpose=? AND holder=? AND session_id=?",
                purpose, holder.toString(), session.id().value().toString());
    }

    static boolean covers(Session session, ResourceId id, UUID lease) {
        return !sql().query("""
                SELECT 1 FROM resource_hold WHERE resource_id=? AND purpose='EXPORT'
                AND holder=? AND session_id=?""", r -> true, id.value().toString(),
                lease.toString(), session.id().value().toString()).isEmpty();
    }
}
