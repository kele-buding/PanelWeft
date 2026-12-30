package org.panelweft.core;

import org.panelweft.api.*;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

final class AssetSchema {
    private AssetSchema() {}

    static List<String> statements() {
        return List.of(
                """
                CREATE TABLE asset(
                    id TEXT PRIMARY KEY, kind TEXT NOT NULL,
                    active INTEGER NOT NULL DEFAULT 1 CHECK(active IN (0,1)),
                    current_id TEXT NOT NULL, current_epoch INTEGER NOT NULL, active_epoch INTEGER NOT NULL,
                    FOREIGN KEY(id,current_id) REFERENCES asset_version(asset_id,id)
                        DEFERRABLE INITIALLY DEFERRED
                ) STRICT
                """,
                "CREATE INDEX asset_kind ON asset(kind,active,id)",
                """
                CREATE TABLE asset_version(
                    id TEXT PRIMARY KEY, asset_id TEXT NOT NULL REFERENCES asset(id),
                    version_number INTEGER NOT NULL CHECK(version_number>0),
                    name TEXT NOT NULL CHECK(length(trim(name))>0), name_key TEXT NOT NULL,
                    origin TEXT NOT NULL CHECK(origin IN ('MANUAL','IMPORTED','GENERATED')),
                    saved TEXT NOT NULL, source_note TEXT, change_note TEXT, restored_from TEXT,
                    content TEXT NOT NULL CHECK(json_valid(content)),
                    link_rev INTEGER NOT NULL DEFAULT 0 CHECK(link_rev>=0),
                    UNIQUE(asset_id,version_number), UNIQUE(asset_id,id),
                    FOREIGN KEY(asset_id,restored_from) REFERENCES asset_version(asset_id,id)
                ) STRICT
                """,
                "CREATE INDEX version_name ON asset_version(name_key,asset_id)",
                """
                CREATE TABLE version_link(
                    output_id TEXT NOT NULL REFERENCES asset_version(id),
                    revision INTEGER NOT NULL CHECK(revision>=0), ordinal INTEGER NOT NULL CHECK(ordinal>=0),
                    input_asset_id TEXT NOT NULL, input_id TEXT NOT NULL, use_kind TEXT NOT NULL,
                    position TEXT NOT NULL, note TEXT,
                    PRIMARY KEY(output_id,revision,ordinal), UNIQUE(output_id,revision,use_kind,position),
                    CHECK(output_id<>input_id),
                    FOREIGN KEY(input_asset_id,input_id) REFERENCES asset_version(asset_id,id)
                ) STRICT
                """,
                "CREATE INDEX link_reverse ON version_link(input_id,output_id,revision)",
                """
                CREATE TABLE asset_history(
                    seq INTEGER PRIMARY KEY, asset_id TEXT NOT NULL REFERENCES asset(id),
                    op INTEGER NOT NULL REFERENCES operation(seq), before_id TEXT, after_id TEXT NOT NULL,
                    subject_id TEXT NOT NULL, active INTEGER NOT NULL CHECK(active IN (0,1)),
                    graph_rev INTEGER NOT NULL, at TEXT NOT NULL,
                    FOREIGN KEY(asset_id,before_id) REFERENCES asset_version(asset_id,id),
                    FOREIGN KEY(asset_id,after_id) REFERENCES asset_version(asset_id,id),
                    FOREIGN KEY(asset_id,subject_id) REFERENCES asset_version(asset_id,id)
                ) STRICT
                """,
                "CREATE INDEX history_asset ON asset_history(asset_id,seq DESC)",
                "CREATE INDEX history_op ON asset_history(op)",
                """
                CREATE TABLE draft_floor(
                    id TEXT PRIMARY KEY, through_seq INTEGER CHECK(through_seq>=0),
                    bound_id TEXT REFERENCES asset_version(id), last_op INTEGER REFERENCES operation(seq)
                ) STRICT
                """);
    }

    // Run under the project lock, before admitting the first request in a new session.
    static List<Ref> verify(boolean legacy) {
        var suspect = new java.util.ArrayList<Ref>();
        rejectRows("""
                SELECT 1 FROM asset a LEFT JOIN asset_history h
                  ON h.seq=(SELECT MAX(seq) FROM asset_history WHERE asset_id=a.id)
                WHERE h.seq IS NULL OR a.current_id<>h.after_id OR a.active<>h.active LIMIT 1
                """);
        rejectRows("""
                WITH chain AS (
                    SELECT h.*,lag(after_id) OVER(PARTITION BY asset_id ORDER BY seq) AS previous
                      FROM asset_history h
                )
                SELECT 1 FROM chain h JOIN operation o ON o.seq=h.op
                WHERE o.status<>'OK' OR h.before_id IS NOT h.previous LIMIT 1
                """);
        rejectRows("""
                SELECT 1 FROM asset_version GROUP BY asset_id HAVING MAX(version_number)<>COUNT(*) LIMIT 1
                """);
        rejectRows("""
                SELECT 1 FROM asset_version v LEFT JOIN (
                    SELECT h.after_id AS id,count(*) AS n FROM asset_history h
                      JOIN operation o ON h.op=o.seq WHERE o.action IN
                        ('SAVE_ASSET','RESTORE_VERSION','SAVE_NOVEL','SAVE_SHOTS','IMPORT_IMAGE','SAVE_PAGE','REPLACE_SLOTS','ADOPT')
                     GROUP BY h.after_id
                ) creation ON v.id=creation.id WHERE creation.n IS NOT 1 LIMIT 1
                """);
        if (legacy) rejectRows("""
                SELECT 1 FROM version_link l
                  JOIN asset_version v ON v.id=l.output_id JOIN asset a ON a.id=v.asset_id
                  JOIN asset i ON i.id=l.input_asset_id
                WHERE a.kind<>'SCRIPT' OR i.kind NOT IN ('CHARACTER','SCENE','PROP') OR i.kind<>l.use_kind
                      OR l.revision<>0 OR length(trim(l.position))=0 LIMIT 1
                """);
        sql().query("""
                SELECT a.kind,a.id AS asset_id,v.id,v.saved,v.name,v.name_key,v.content,v.link_rev,%s AS resource FROM asset_version v
                  JOIN asset a ON a.id=v.asset_id
                """.formatted(legacy ? "NULL" : "v.resource_id"), row -> {
            var exact = new Ref(new AssetId(UUID.fromString(row.getString("asset_id"))),
                    new VersionId(UUID.fromString(row.getString("id"))));
            Instant.parse(row.getString("saved"));
            var name = row.getString("name");
            var kind = Kind.valueOf(row.getString("kind"));
            if (name.isBlank() || !name.equals(name.strip()) || !AssetRepository.normalize(name).equals(
                    row.getString("name_key")) || legacy && (row.getLong("link_rev") != 0
                    || !java.util.Set.of(Kind.CHARACTER, Kind.SCENE, Kind.PROP, Kind.SCRIPT).contains(kind))) {
                throw new IllegalStateException("Invalid asset snapshot");
            }
            Content content;
            try {
                content = VersionContent.read(kind, exact, row.getString("content"), row.getString("resource"));
            } catch (IllegalStateException unreadable) {
                if (legacy || !VersionContent.localFailure(kind, row.getString("content"))) throw unreadable;
                suspect.add(exact);
                return true;
            }
            if (content instanceof PageLayout layout
                    && !LinkRepository.panels(layout).equals(LinkRepository.links(exact, 0))) {
                throw new IllegalStateException("Layout does not match archived panel references");
            }
            return true;
        });
        return suspect;
    }

    private static void rejectRows(String check) {
        if (!sql().query(check, row -> true).isEmpty()) {
            throw new IllegalStateException("Asset history or reference mismatch");
        }
    }
}
