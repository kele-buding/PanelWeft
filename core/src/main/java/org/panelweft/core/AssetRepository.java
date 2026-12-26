package org.panelweft.core;

import org.panelweft.api.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import java.util.function.Supplier;

import static org.panelweft.core.Results.fail;
import static org.panelweft.core.Results.ok;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** All reads in one request share its transaction snapshot. */
final class AssetRepository {
    private AssetRepository() {}

    private static final String SUMMARIES = """
            SELECT a.id,a.kind,a.active,a.current_id,v.version_number,v.name,
                   (SELECT count(*) FROM asset_version WHERE asset_id=a.id) AS total
              FROM asset a JOIN asset_version v ON a.current_id=v.id
            """;

    // In this migration the only allowed edges are script -> setting (one hop).
    private static final String VERSIONS = """
            SELECT a.kind,a.active,a.current_id,c.version_number AS current_number,
                   v.asset_id,v.id,v.version_number,v.origin,v.saved,v.source_note,v.change_note,v.restored_from,
                   ((a.active AND a.current_id=v.id) OR EXISTS(
                       SELECT 1 FROM version_link l JOIN asset_version o ON o.id=l.output_id
                         JOIN asset root ON root.current_id=o.id
                        WHERE l.input_id=v.id AND l.revision=o.link_rev AND root.active
                   )) AS in_use
            """;
    private static final String VERSION_TABLES = """
              FROM asset a JOIN asset_version v ON v.asset_id=a.id
                JOIN asset_version c ON c.id=a.current_id
            """;

    static String normalize(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    static Ref ref(AssetId id, String version) {
        return new Ref(id, new VersionId(UUID.fromString(version)));
    }

    private static Ref ref(String asset, String version) {
        return ref(new AssetId(UUID.fromString(asset)), version);
    }

    private static Ability ability(Kind kind, boolean active, Purpose purpose) {
        boolean eligible = switch (purpose) {
            case GENERATE -> kind == Kind.CHARACTER || kind == Kind.SCENE || kind == Kind.SHOT;
            case LAYOUT -> kind == Kind.FRAME;
            default -> true;
        };
        return new Ability(true, true, active && eligible);
    }

    static long graphRevision() {
        return sql().query("SELECT graph_rev FROM project WHERE singleton=1", row -> row.getLong(1)).getFirst();
    }

    private static <T> Result<Batch<T>> page(Window window, Supplier<List<T>> load) {
        long revision = sql().query("SELECT data_rev FROM project WHERE singleton=1",
                row -> row.getLong(1)).getFirst();
        if (window.revision() != null && window.revision() != revision) return fail(Code.STALE_QUERY);
        List<T> rows = load.get();
        boolean more = rows.size() > window.limit();
        var items = more ? rows.subList(0, window.limit()) : rows;
        Integer next = more ? Math.addExact(window.offset(), items.size()) : null;
        return ok(new Batch<>(window.query(), items, next, revision));
    }

    static Result<Batch<Summary>> search(Window window, Filter filter) {
        String kind = filter.kind() == null ? null : filter.kind().name();
        String key = filter.fragment() == null ? "" : normalize(filter.fragment());
        boolean all = filter.purpose() == Purpose.TRACE ||
                filter.purpose() == Purpose.MANAGE && filter.includeDisabled();
        return page(window, () -> sql().query(SUMMARIES + """
                WHERE (? IS NULL OR a.kind=?) AND instr(v.name_key,?)>0 AND (a.active OR ?)
                ORDER BY v.name_key,a.id LIMIT ? OFFSET ?
                """, row -> summary(row, filter.purpose()), kind, kind, key, all ? 1 : 0,
                (long) window.limit() + 1, window.offset()));
    }

    static Result<Summary> summary(AssetId asset) {
        var found = sql().query(SUMMARIES + "WHERE a.id=?", row -> summary(row, Purpose.MANAGE),
                asset.value().toString());
        return found.isEmpty() ? fail(Code.ASSET_MISSING) : ok(found.getFirst());
    }

    private static Summary summary(ResultSet row, Purpose purpose) throws SQLException {
        Ref current = ref(row.getString("id"), row.getString("current_id"));
        Kind kind = Kind.valueOf(row.getString("kind"));
        boolean active = row.getBoolean("active");
        return new Summary(current.asset(), kind, row.getString("name"), active, current,
                row.getLong("version_number"), row.getLong("total"), Access.AVAILABLE,
                ability(kind, active, purpose), Set.of());
    }

    static List<Ref> matches(Kind kind, String name, AssetId excluded) {
        String id = excluded == null ? null : excluded.value().toString();
        return sql().query("""
                SELECT a.id,a.current_id FROM asset a JOIN asset_version v ON a.current_id=v.id
                WHERE a.kind=? AND v.name_key=? AND (? IS NULL OR a.id<>?) ORDER BY a.id
                """, row -> ref(row.getString(1), row.getString(2)), kind.name(), normalize(name), id, id);
    }

    private static boolean exists(AssetId asset) {
        return !sql().query("SELECT 1 FROM asset WHERE id=?", row -> true, asset.value().toString()).isEmpty();
    }

    static boolean validInput(Ref input, Kind kind, boolean retained) {
        return !sql().query("""
                SELECT 1 FROM asset a JOIN asset_version v ON v.asset_id=a.id
                 WHERE a.id=? AND v.id=? AND a.kind=? AND (a.active OR ?)
                """, row -> true, input.asset().value().toString(), input.version().value().toString(),
                kind.name(), retained ? 1 : 0).isEmpty();
    }

    static Result<Batch<VersionInfo>> versions(Window window, AssetId asset, Purpose purpose) {
        if (!exists(asset)) return fail(Code.ASSET_MISSING);
        return page(window, () -> sql().query(VERSIONS + VERSION_TABLES + """
                WHERE a.id=? ORDER BY v.version_number DESC,v.id LIMIT ? OFFSET ?
                """, row -> version(row, purpose), asset.value().toString(),
                (long) window.limit() + 1, window.offset()));
    }

    private static VersionInfo version(ResultSet row, Purpose purpose) throws SQLException {
        Ref exact = ref(row.getString("asset_id"), row.getString("id"));
        Ref current = ref(exact.asset(), row.getString("current_id"));
        String restored = row.getString("restored_from");
        Kind kind = Kind.valueOf(row.getString("kind"));
        return new VersionInfo(exact, row.getLong("version_number"), current, row.getLong("current_number"),
                row.getBoolean("in_use"), Origin.valueOf(row.getString("origin")),
                Instant.parse(row.getString("saved")), row.getString("source_note"), row.getString("change_note"),
                restored == null ? null : ref(exact.asset(), restored), Access.AVAILABLE,
                ability(kind, row.getBoolean("active"), purpose));
    }

    static Result<Detail> detail(Ref exact) {
        if (!exists(exact.asset())) return fail(Code.ASSET_MISSING);
        String id = exact.version().value().toString();
        var links = sql().query("""
                SELECT input_asset_id,input_id,use_kind,position,note FROM version_link
                WHERE output_id=? AND revision=0 ORDER BY ordinal
                """, AssetRepository::link, id);
        var found = sql().query(VERSIONS + ",v.name,v.content,v.link_rev " + VERSION_TABLES
                + "WHERE a.id=? AND v.id=?", row -> new Detail(version(row, Purpose.MANAGE),
                Kind.valueOf(row.getString("kind")), row.getString("name"),
                TextSnapshot.decode(row.getString("content")), links, links, List.of(), null,
                row.getLong("link_rev")), exact.asset().value().toString(), id);
        return found.isEmpty() ? fail(Code.VERSION_MISSING) : ok(found.getFirst());
    }

    private static Link link(ResultSet row) throws SQLException {
        return new Link(ref(row.getString("input_asset_id"), row.getString("input_id")),
                Use.valueOf(row.getString("use_kind")), row.getString("position"), row.getString("note"),
                null, null);
    }

    static Result<Usage> usage(AssetId asset) {
        if (!exists(asset)) return fail(Code.ASSET_MISSING);
        var users = sql().query("""
                SELECT l.*,v.asset_id AS output_asset,i.version_number,c.id AS current_id,
                       c.version_number AS current_number,(a.active AND a.current_id=v.id) AS in_use
                  FROM version_link l JOIN asset_version v ON v.id=l.output_id AND v.link_rev=l.revision
                  JOIN asset a ON a.id=v.asset_id JOIN asset_version i ON i.id=l.input_id
                  JOIN asset source ON source.id=i.asset_id JOIN asset_version c ON c.id=source.current_id
                 WHERE l.input_asset_id=? ORDER BY v.asset_id,v.version_number,l.ordinal
                """, row -> new Edge(ref(row.getString("output_asset"), row.getString("output_id")),
                link(row), row.getLong("version_number"), ref(asset, row.getString("current_id")),
                row.getLong("current_number"), row.getBoolean("in_use"), Access.AVAILABLE),
                asset.value().toString());
        return ok(new Usage(asset, graphRevision(), users));
    }

    static Result<Batch<HistoryEntry>> history(Window window, AssetId asset) {
        if (!exists(asset)) return fail(Code.ASSET_MISSING);
        return page(window, () -> sql().query("""
                SELECT h.at,o.action,h.before_id,b.version_number AS before_no,
                       h.after_id,v.version_number,v.source_note,v.change_note
                  FROM asset_history h JOIN operation o ON h.op=o.seq
                  JOIN asset_version v ON h.after_id=v.id LEFT JOIN asset_version b ON h.before_id=b.id
                 WHERE h.asset_id=? ORDER BY h.seq DESC LIMIT ? OFFSET ?
                """, row -> {
            String before = row.getString("before_id");
            var action = Action.valueOf(row.getString("action"));
            boolean created = action == Action.SAVE_ASSET || action == Action.RESTORE_VERSION;
            return new HistoryEntry(Instant.parse(row.getString("at")), action,
                    before == null ? null : ref(asset, before), before == null ? null : row.getLong("before_no"),
                    ref(asset, row.getString("after_id")), row.getLong("version_number"),
                    created ? row.getString("source_note") : null, created ? row.getString("change_note") : null);
        }, asset.value().toString(), (long) window.limit() + 1, window.offset()));
    }

    static Result<Diff> compare(Ref left, Ref right) {
        if (!left.asset().equals(right.asset())) return fail(Code.INVALID_ARGUMENT);
        var a = detail(left);
        if (a.value() == null) return fail(a.problem().code());
        var b = detail(right);
        if (b.value() == null) return fail(b.problem().code());
        var l = a.value().effective();
        var r = b.value().effective();
        return ok(new Diff(a.value(), b.value(), subtract(l, r), subtract(r, l)));
    }

    static List<Link> subtract(List<Link> from, List<Link> other) {
        var counts = new HashMap<Link, Integer>();
        for (Link link : other) counts.merge(link, 1, Integer::sum);
        var remaining = new ArrayList<Link>();
        for (Link link : from) {
            if (counts.getOrDefault(link, 0) == 0) remaining.add(link);
            else counts.merge(link, -1, Integer::sum);
        }
        return remaining;
    }
}
