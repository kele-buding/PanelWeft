package org.panelweft.core;

import java.util.List;
import org.panelweft.api.Kind;
import org.panelweft.api.Use;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

final class DependencySchema {
    private DependencySchema() {}

    static List<String> statements() {
        return List.of(
                "ALTER TABLE asset_version ADD COLUMN content_access TEXT NOT NULL DEFAULT 'AVAILABLE'",
                "ALTER TABLE asset_version ADD COLUMN content_round INTEGER NOT NULL DEFAULT 0 CHECK(content_round>=0)",
                "ALTER TABLE version_link ADD COLUMN source_novel_asset_id TEXT REFERENCES asset(id)",
                "ALTER TABLE version_link ADD COLUMN source_novel TEXT REFERENCES asset_version(id)",
                "ALTER TABLE version_link ADD COLUMN chapter_index INTEGER CHECK(chapter_index>=0)",
                "CREATE INDEX link_input_asset ON version_link(input_asset_id,output_id,revision)",
                """
                CREATE TABLE link_correction(
                    output_id TEXT NOT NULL REFERENCES asset_version(id), revision INTEGER NOT NULL CHECK(revision>0),
                    graph_rev INTEGER NOT NULL, op INTEGER NOT NULL UNIQUE REFERENCES operation(seq),
                    at TEXT NOT NULL, reason TEXT NOT NULL CHECK(length(trim(reason))>0),
                    PRIMARY KEY(output_id,revision)
                ) STRICT
                """,
                """
                CREATE TABLE issue(
                    id TEXT PRIMARY KEY, output_id TEXT NOT NULL REFERENCES asset_version(id),
                    kind TEXT NOT NULL CHECK(kind IN ('CHANGED','DISABLED','BROKEN')),
                    actual_id TEXT NOT NULL REFERENCES asset_version(id), target_id TEXT REFERENCES asset_version(id),
                    resource_id TEXT REFERENCES resource(id), trigger_epoch INTEGER NOT NULL CHECK(trigger_epoch>=0),
                    state TEXT NOT NULL CHECK(state IN ('OPEN','DEFERRED','TO_UPDATE','KEPT','RESOLVED')),
                    revision INTEGER NOT NULL CHECK(revision>=0),
                    CHECK((kind='CHANGED')=(target_id IS NOT NULL)),
                    CHECK(resource_id IS NULL OR kind='BROKEN')
                ) STRICT
                """,
                "CREATE INDEX by_output_state ON issue(output_id,state)",
                "CREATE INDEX by_actual_kind ON issue(actual_id,kind)",
                "CREATE UNIQUE INDEX issue_trigger ON issue(output_id,kind,actual_id,trigger_epoch) WHERE resource_id IS NULL",
                "CREATE UNIQUE INDEX issue_file ON issue(output_id,resource_id,trigger_epoch) WHERE resource_id IS NOT NULL",
                """
                CREATE TABLE issue_record(
                    issue_id TEXT NOT NULL REFERENCES issue(id), revision INTEGER NOT NULL CHECK(revision>=0),
                    graph_rev INTEGER NOT NULL, actual_id TEXT NOT NULL REFERENCES asset_version(id),
                    state TEXT NOT NULL, choice TEXT, reason TEXT NOT NULL CHECK(length(trim(reason))>0),
                    at TEXT NOT NULL, op INTEGER REFERENCES operation(seq), PRIMARY KEY(issue_id,revision)
                ) STRICT
                """,
                "CREATE INDEX issue_operation ON issue_record(op)",
                """
                CREATE TABLE issue_position(
                    issue_id TEXT NOT NULL, issue_rev INTEGER NOT NULL, output_id TEXT NOT NULL,
                    link_rev INTEGER NOT NULL, ordinal INTEGER NOT NULL,
                    PRIMARY KEY(issue_id,issue_rev,output_id,link_rev,ordinal),
                    FOREIGN KEY(issue_id,issue_rev) REFERENCES issue_record(issue_id,revision),
                    FOREIGN KEY(output_id,link_rev,ordinal) REFERENCES version_link(output_id,revision,ordinal)
                ) STRICT
                """,
                // A pre-existing D2 script may already point to a historical or disabled setting.
                "CREATE TABLE issue_bootstrap(singleton INTEGER PRIMARY KEY CHECK(singleton=1)) STRICT",
                "INSERT INTO issue_bootstrap SELECT 1 WHERE EXISTS(SELECT 1 FROM version_link)");
    }

    static void verifyRevisions() {
        reject("""
                SELECT 1 FROM asset_version v LEFT JOIN (
                    SELECT output_id,max(revision) AS top,count(*) AS n FROM link_correction GROUP BY output_id
                ) c ON v.id=c.output_id
                WHERE v.link_rev<>coalesce(c.top,0) OR v.link_rev<>coalesce(c.n,0) LIMIT 1
                """);
    }

    static void verify() {
        verifyRevisions();
        reject("""
                SELECT 1 FROM version_link l JOIN asset_version v ON v.id=l.output_id
                LEFT JOIN chapter_member m ON m.novel_version=l.source_novel AND m.ordinal=l.chapter_index
                LEFT JOIN asset_version n ON n.id=l.source_novel
                WHERE l.revision>v.link_rev OR v.asset_id=l.input_asset_id OR length(trim(l.position))=0
                   OR (l.source_novel IS NULL)<>(l.chapter_index IS NULL)
                   OR (l.source_novel IS NULL)<>(l.source_novel_asset_id IS NULL)
                   OR (l.source_novel IS NOT NULL AND (m.chapter_version IS NOT l.input_id
                     OR n.asset_id IS NOT l.source_novel_asset_id)) LIMIT 1
                """);
        reject("""
                SELECT 1 FROM version_link WHERE use_kind='SCRIPT' GROUP BY output_id,revision HAVING count(*)>1
                """);
        sql().query("""
                SELECT DISTINCT a.kind,l.use_kind,b.kind,l.source_novel IS NOT NULL
                FROM version_link l JOIN asset_version v ON v.id=l.output_id
                JOIN asset a ON a.id=v.asset_id JOIN asset b ON b.id=l.input_asset_id
                """, row -> {
            Kind input = Kind.valueOf(row.getString(3));
            if (!LinkRepository.compatible(Kind.valueOf(row.getString(1)), Use.valueOf(row.getString(2)), input)
                    || (input == Kind.CHAPTER) != row.getBoolean(4)) {
                throw new IllegalStateException("Invalid production reference");
            }
            return true;
        });
        reject("""
                SELECT 1 FROM issue i LEFT JOIN issue_record r ON r.issue_id=i.id AND r.revision=i.revision
                WHERE r.state IS NOT i.state OR r.actual_id IS NOT i.actual_id
                   OR (i.revision+1)<>(SELECT count(*) FROM issue_record x WHERE x.issue_id=i.id)
                   OR (i.state<>'RESOLVED' AND NOT EXISTS(SELECT 1 FROM issue_position p
                      WHERE p.issue_id=i.id AND p.issue_rev=i.revision AND p.output_id=i.output_id))
                LIMIT 1
                """);
        reject("""
                SELECT 1 FROM link_correction c JOIN operation o ON o.seq=c.op
                WHERE o.status<>'OK' OR o.action<>'CORRECT'
                UNION ALL SELECT 1 FROM issue_record r JOIN operation o ON o.seq=r.op WHERE o.status<>'OK'
                LIMIT 1
                """);
        if (LinkRepository.snapshot().cycle() != null) throw new IllegalStateException("Cyclic production references");
    }

    private static void reject(String check) {
        if (!sql().query(check, row -> true).isEmpty()) throw new IllegalStateException("Invalid dependency records");
    }

    /** Once, under the migration lock, initialize the pre-existing one-hop D2 graph. */
    static void recover() {
        if (sql().update("DELETE FROM issue_bootstrap WHERE singleton=1") != 0) {
            var graph = LinkRepository.snapshot();
            IssueRepository.apply(IssueRepository.diff(ImpactAnalyzer.analyze(null, graph), IssueRepository.snapshot()),
                    graph.revision, null);
        }
    }
}
