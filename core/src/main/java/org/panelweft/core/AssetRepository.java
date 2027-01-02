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
            SELECT a.id,a.kind,a.active,a.current_id,v.version_number,v.name,CASE WHEN v.content_access<>'AVAILABLE' THEN v.content_access ELSE coalesce(r.access,'AVAILABLE') END AS access,
                   (SELECT count(*) FROM asset_version WHERE asset_id=a.id) AS total
              FROM asset a JOIN asset_version v ON a.current_id=v.id LEFT JOIN resource r ON r.id=v.resource_id
            """;

    private static final String VERSIONS = LinkRepository.LIVE + """
            SELECT a.kind,a.active,a.current_id,c.version_number AS current_number,
                   v.asset_id,v.id,v.version_number,v.origin,v.saved,v.source_note,v.change_note,v.restored_from,
                   CASE WHEN v.content_access<>'AVAILABLE' THEN v.content_access ELSE coalesce(r.access,'AVAILABLE') END AS access, EXISTS(SELECT 1 FROM live WHERE id=v.id) AS in_use
            """;
    private static final String VERSION_TABLES = """
              FROM asset a JOIN asset_version v ON v.asset_id=a.id
                JOIN asset_version c ON c.id=a.current_id LEFT JOIN resource r ON r.id=v.resource_id
            """;

    static Map<Ref, AssetOperations.Caption> captions(Set<Ref> exact) {
        var result = new HashMap<Ref, AssetOperations.Caption>();
        var ids = exact.stream().map(r -> r.version().value().toString()).toList();
        for (int start = 0; start < ids.size(); start += 400) {
            var part = ids.subList(start, Math.min(start + 400, ids.size()));
            String params = String.join(",", Collections.nCopies(part.size(), "?"));
            var rows = sql().query("""
                    SELECT v.asset_id,v.id,a.kind,v.name,v.version_number,v.id=a.current_id,a.active
                    FROM asset_version v JOIN asset a ON v.asset_id=a.id WHERE v.id IN (%s)
                    """.formatted(params), r -> new AssetOperations.Caption(ref(r.getString(1), r.getString(2)),
                    Kind.valueOf(r.getString(3)), r.getString(4), r.getLong(5), r.getBoolean(6), r.getBoolean(7)),
                    part.toArray());
            for (var row : rows) if (exact.contains(row.ref())) result.put(row.ref(), row);
        }
        return Map.copyOf(result);
    }

    static String normalize(String name) {
        return name.strip().toLowerCase(Locale.ROOT);
    }

    static Ref ref(AssetId id, String version) {
        return new Ref(id, new VersionId(UUID.fromString(version)));
    }

    private static Ref ref(String asset, String version) {
        return ref(new AssetId(UUID.fromString(asset)), version);
    }

    private static Ability ability(Kind kind, boolean active, Purpose purpose, Access access) {
        boolean eligible = switch (purpose) {
            case GENERATE -> kind == Kind.CHARACTER || kind == Kind.SCENE || kind == Kind.PROP || kind == Kind.SHOT;
            case LAYOUT -> kind == Kind.FRAME;
            default -> true;
        };
        boolean readable = access == Access.AVAILABLE;
        return new Ability(readable, true, readable && active && eligible);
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
        // Ignore spacing for substring search only. Stored names, duplicate checks and ordering keep name_key.
        String key = filter.fragment() == null ? "" : normalize(filter.fragment())
                .replace(" ", "").replace("\u3000", "").replace("\u00a0", "");
        boolean all = filter.purpose() == Purpose.TRACE ||
                filter.purpose() == Purpose.MANAGE && filter.includeDisabled();
        return page(window, () -> sql().query(SUMMARIES + """
                WHERE (? IS NULL OR a.kind=?) AND (a.active OR ?)
                  AND (?='' OR instr(replace(replace(replace(v.name_key,' ',''),char(12288),''),char(160),''),?)>0)
                ORDER BY v.name_key,a.id LIMIT ? OFFSET ?
                """, row -> summary(row, filter.purpose()), kind, kind, all ? 1 : 0, key, key,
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
                row.getLong("version_number"), row.getLong("total"), Access.valueOf(row.getString("access")),
                ability(kind, active, purpose, Access.valueOf(row.getString("access"))), LinkRepository.problems(current));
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
                restored == null ? null : ref(exact.asset(), restored), Access.valueOf(row.getString("access")),
                ability(kind, row.getBoolean("active"), purpose, Access.valueOf(row.getString("access"))));
    }

    static Result<Detail> detail(Ref exact) {
        if (!exists(exact.asset())) return fail(Code.ASSET_MISSING);
        String id = exact.version().value().toString();
        var found = sql().query(VERSIONS + ",v.name,v.content,v.resource_id,v.link_rev " + VERSION_TABLES
                + "WHERE a.id=? AND v.id=?", row -> {
            var kind = Kind.valueOf(row.getString("kind"));
            long revision = row.getLong("link_rev");
            var original = LinkRepository.links(exact, 0);
            return new Detail(version(row, Purpose.MANAGE), kind, row.getString("name"),
                    VersionContent.read(kind, exact, row.getString("content"), row.getString("resource_id")),
                    original, revision == 0 ? original : LinkRepository.links(exact, revision),
                    revision == 0 ? List.of() : LinkRepository.corrections(exact),
                    Origin.GENERATED.name().equals(row.getString("origin"))
                            ? GenerationArchive.read(exact, original) : null, revision);
        }, exact.asset().value().toString(), id);
        return found.isEmpty() ? fail(Code.VERSION_MISSING) : ok(found.getFirst());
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
            boolean created = switch (action) {
                case SAVE_ASSET, IMPORT_IMAGE, ADOPT, SAVE_NOVEL, SAVE_SHOTS, SAVE_PAGE, REPLACE_SLOTS, RESTORE_VERSION -> true;
                default -> false;
            };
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
