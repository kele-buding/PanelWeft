package org.panelweft.core;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** SQL projection of immutable position groups. Only the selected revision contributes graph edges. */
final class LinkRepository {
    private LinkRepository() {}

    static final String LIVE = """
            WITH RECURSIVE live(id) AS (
                SELECT current_id FROM asset WHERE active=1
                UNION
                SELECT l.input_id FROM live x JOIN asset_version v ON v.id=x.id
                  JOIN version_link l ON l.output_id=v.id AND l.revision=v.link_rev
            )
            """;

    static Ref ref(String asset, String version) {
        return new Ref(new AssetId(UUID.fromString(asset)), new VersionId(UUID.fromString(version)));
    }

    static String id(Ref ref) { return ref.version().value().toString(); }

    private static Link link(ResultSet row) throws SQLException {
        var novel = row.getString("source_novel");
        return new Link(ref(row.getString("input_asset_id"), row.getString("input_id")),
                Use.valueOf(row.getString("use_kind")), row.getString("position"), row.getString("note"),
                novel == null ? null : ref(row.getString("source_novel_asset_id"), novel),
                row.getObject("chapter_index") == null ? null : row.getInt("chapter_index"));
    }

    static Arc arc(ResultSet row) throws SQLException {
        return new Arc(ref(row.getString("output_asset"), row.getString("output_id")),
                row.getLong("revision"), row.getInt("ordinal"), link(row));
    }

    static List<Link> links(Ref output, long revision) {
        return sql().query("SELECT * FROM version_link WHERE output_id=? AND revision=? ORDER BY ordinal",
                LinkRepository::link, id(output), revision);
    }

    static List<Correction> corrections(Ref output) {
        var groups = new HashMap<Long, List<Link>>();
        sql().query("SELECT * FROM version_link WHERE output_id=? ORDER BY revision,ordinal", row -> {
            groups.computeIfAbsent(row.getLong("revision"), k -> new ArrayList<>()).add(link(row));
            return true;
        }, id(output));
        return sql().query("SELECT revision,at,reason FROM link_correction WHERE output_id=? ORDER BY revision",
                row -> new Correction(Instant.parse(row.getString("at")), row.getString("reason"),
                        groups.getOrDefault(row.getLong("revision") - 1, List.of()),
                        groups.getOrDefault(row.getLong("revision"), List.of())), id(output));
    }

    static void insert(Ref output, long revision, List<Link> links) {
        int ordinal = 0;
        for (var link : links) {
            Ref novel = link.sourceNovel();
            sql().update("""
                    INSERT INTO version_link(output_id,revision,ordinal,input_asset_id,input_id,use_kind,
                      position,note,source_novel_asset_id,source_novel,chapter_index) VALUES(?,?,?,?,?,?,?,?,?,?,?)
                    """, id(output), revision, ordinal++, link.input().asset().value().toString(), id(link.input()),
                    link.use().name(), link.position(), link.note(), novel == null ? null : novel.asset().value().toString(),
                    novel == null ? null : id(novel), link.chapterIndex());
        }
    }

    static Set<IssueKind> problems(Ref current) {
        return Set.copyOf(sql().query("""
                SELECT DISTINCT kind FROM issue WHERE output_id=? AND state IN ('OPEN','DEFERRED','TO_UPDATE')
                """, row -> IssueKind.valueOf(row.getString(1)), id(current)));
    }

    static List<Link> panels(PageLayout layout) {
        return layout.slots().stream().filter(slot -> slot.frame() != null)
                .map(slot -> new Link(slot.frame(), Use.PANEL, slot.position().name(), null, null, null)).toList();
    }

    static boolean valid(AssetEdit edit, Detail prior) { return validate(edit, prior).status() == Status.OK; }

    static Result<Unit> validate(AssetEdit edit, Detail prior) {
        return validate(edit.kind(), edit.base(), edit.inputs(), prior == null ? List.of() : prior.effective());
    }

    private record Input(Kind kind, boolean active, boolean readable) {}
    private record PositionKey(Use use, String position) {}

    static Result<Unit> validate(Kind kind, Ref base, List<Link> links, List<Link> retained) {
        var previous = new HashSet<>(retained);
        var positions = new HashSet<PositionKey>();
        boolean hasScript = false;
        for (var link : links) {
            var input = link.input();
            if (base != null && input.asset().equals(base.asset()) || link.position().isBlank()
                    || !positions.add(new PositionKey(link.use(), link.position()))
                    || link.use() == Use.SCRIPT && hasScript) return fail(Code.ILLEGAL_REFERENCE);
            hasScript |= link.use() == Use.SCRIPT;
            var matches = sql().query("""
                    SELECT a.kind,a.active,v.content_access='AVAILABLE'
                         AND (v.resource_id IS NULL OR r.access='AVAILABLE' AND r.retired=0) AS readable
                      FROM asset a JOIN asset_version v ON a.id=v.asset_id LEFT JOIN resource r ON r.id=v.resource_id
                     WHERE v.id=? AND a.id=?
                    """, row -> new Input(Kind.valueOf(row.getString(1)), row.getBoolean(2), row.getBoolean(3)),
                    id(input), input.asset().value().toString());
            if (matches.isEmpty()) return fail(Code.ILLEGAL_REFERENCE);
            var source = matches.getFirst();
            if (!compatible(kind, link.use(), source.kind())) return fail(Code.ILLEGAL_REFERENCE);
            if (source.kind() == Kind.CHAPTER) {
                if (link.sourceNovel() == null || !StructureOperations.hasChapter(
                        link.sourceNovel(), link.chapterIndex(), input)) return fail(Code.ILLEGAL_REFERENCE);
            } else if (link.sourceNovel() != null) return fail(Code.ILLEGAL_REFERENCE);
            if (!previous.contains(link)) {
                if (!source.active()) return fail(Code.ILLEGAL_REFERENCE);
                if (!source.readable()) return fail(Code.RESOURCE_UNREADABLE);
            }
        }
        return ok(Unit.DONE);
    }

    static boolean compatible(Kind output, Use use, Kind input) {
        return switch (output) {
            case CHARACTER, SCENE, PROP -> use == Use.REFERENCE_IMAGE && input == Kind.IMAGE;
            case SCRIPT, SHOT, FRAME -> switch (use) {
                case SOURCE -> output == Kind.SCRIPT && (input == Kind.NOVEL || input == Kind.CHAPTER)
                        || output == Kind.FRAME && input == Kind.SHOT;
                case SCRIPT -> output == Kind.SHOT && input == Kind.SCRIPT;
                case CHARACTER -> input == Kind.CHARACTER;
                case PROP -> input == Kind.PROP;
                case SCENE -> input == Kind.SCENE;
                case MATERIAL -> input == Kind.IMAGE || input == Kind.FRAME;
                default -> false;
            };
            case PAGE -> use == Use.PANEL && input == Kind.FRAME;
            default -> false;
        };
    }

    /** Load identifiers and display metadata separately, so a missing input cannot erase its recorded position. */
    static GraphSnapshot snapshot() {
        var versions = new HashMap<Ref, Version>();
        var assets = new HashMap<AssetId, Asset>();
        var links = new HashMap<Ref, List<Arc>>();
        long[] rev = sql().query("SELECT graph_rev,data_rev FROM project WHERE singleton=1",
                row -> new long[]{row.getLong(1), row.getLong(2)}).getFirst();
        sql().query("SELECT id,kind,current_id,active,current_epoch,active_epoch FROM asset", row -> {
            var current = ref(row.getString(1), row.getString(3));
            return assets.put(current.asset(), new Asset(Kind.valueOf(row.getString(2)), current,
                    row.getBoolean(4), row.getLong(5), row.getLong(6)));
        });
        sql().query("""
                SELECT v.asset_id,v.id,v.version_number,v.link_rev,v.content_access,v.content_round,
                       v.resource_id,r.access,r.failure_round
                  FROM asset_version v LEFT JOIN resource r ON r.id=v.resource_id
                """, row -> {
            var ref = ref(row.getString(1), row.getString(2));
            return versions.put(ref, new Version(ref, row.getLong(3), row.getLong(4),
                    Access.valueOf(row.getString(5)), row.getLong(6),
                    row.getString(7) == null ? null : new ResourceId(UUID.fromString(row.getString(7))),
                    row.getString(8) == null ? Access.UNCHECKED : Access.valueOf(row.getString(8)), row.getLong(9)));
        });
        sql().query("""
                SELECT l.*, v.asset_id AS output_asset FROM version_link l
                JOIN asset_version v ON l.output_id=v.id AND l.revision=v.link_rev
                ORDER BY l.output_id,l.ordinal
                """, row -> {
            var edge = arc(row);
            return links.computeIfAbsent(edge.output(), key -> new ArrayList<>()).add(edge);
        });
        return new GraphSnapshot(rev[0], rev[1], assets, versions, links);
    }
}
