package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Workbench read model. Totals and bounded lists share one project snapshot. No bodies or image bytes. */
public final class OverviewQuery {
    public record Saved(Caption caption, Instant at) {}
    public record Issues(long problems, long assets) {}
    public record Resume(UUID plan, UUID step, String target, long remaining) {}
    public record Snapshot(Map<Kind, Long> counts, List<Saved> recent, List<Saved> frames, List<Saved> pages,
                           Map<IssueKind, Issues> issues, long unfinished, List<Resume> plans) {
        public Snapshot {
            counts = Map.copyOf(counts);
            recent = List.copyOf(recent);
            frames = List.copyOf(frames);
            pages = List.copyOf(pages);
            issues = Map.copyOf(issues);
            plans = List.copyOf(plans);
        }
    }

    private final WriteCoordinator writes;

    public OverviewQuery(WriteCoordinator writes) { this.writes = writes; }

    /** One row per reason, without evidence or bodies. A deferred decision is still pending. */
    public record Change(Caption output, UUID issue, IssueKind kind, boolean pending, boolean reviewed) {}

    public CompletionStage<Result<List<Change>>> changes(Query query) {
        return writes.read(query, () -> Results.ok(List.copyOf(sql().query(LinkRepository.LIVE + """
                SELECT a.id,v.id,a.kind,v.name,v.version_number,v.id=a.current_id,a.active,i.id,i.kind,
                       x.id IS NOT NULL AND i.%s AS pending,
                       EXISTS (SELECT 1 FROM issue_record r WHERE r.issue_id=i.id
                               AND (r.choice IS NOT NULL OR r.state='RESOLVED')) AS reviewed
                FROM issue i JOIN asset_version v ON i.output_id=v.id JOIN asset a ON v.asset_id=a.id
                LEFT JOIN live x ON x.id=i.output_id
                WHERE pending OR reviewed
                ORDER BY v.name_key,a.id,v.version_number DESC,i.trigger_epoch,i.kind,i.id
                """.formatted(IssueRepository.PENDING), row -> new Change(
                new Caption(LinkRepository.ref(row.getString(1), row.getString(2)), Kind.valueOf(row.getString(3)),
                        row.getString(4), row.getLong(5), row.getBoolean(6), row.getBoolean(7)),
                UUID.fromString(row.getString(8)), IssueKind.valueOf(row.getString(9)),
                row.getBoolean(10), row.getBoolean(11))))));
    }

    public CompletionStage<Result<Snapshot>> load(Query query) {
        return writes.read(query, () -> {
            var counts = new EnumMap<Kind, Long>(Kind.class);
            sql().query("SELECT kind,count(*) FROM asset GROUP BY kind", row ->
                    counts.put(Kind.valueOf(row.getString(1)), row.getLong(2)));

            // Match IssueRepository.impacts(null), including live historical versions. Count each
            // output asset only once per reason, even if several of its versions are still referenced.
            var issues = new EnumMap<IssueKind, Issues>(IssueKind.class);
            sql().query(LinkRepository.LIVE + """
                    SELECT i.kind,count(*),count(DISTINCT v.asset_id)
                    FROM live x JOIN issue i ON i.output_id=x.id JOIN asset_version v ON v.id=x.id
                    WHERE i.state IN ('OPEN','DEFERRED','TO_UPDATE') GROUP BY i.kind
                    """, row -> issues.put(IssueKind.valueOf(row.getString(1)),
                    new Issues(row.getLong(2), row.getLong(3))));

            // Only DONE is terminal. Leave readiness, blocking and execution to the plan service.
            long unfinished = sql().query("SELECT count(DISTINCT plan_id) FROM plan_step WHERE state<>'DONE'",
                    row -> row.getLong(1)).getFirst();
            var plans = sql().query("""
                    WITH remaining AS (
                        SELECT plan_id,min(ordinal) AS first_open,count(*) AS n FROM plan_step
                        WHERE state<>'DONE' GROUP BY plan_id
                    )
                    SELECT p.id,s.id,v.name,r.n FROM remaining r JOIN update_plan p ON p.id=r.plan_id
                      JOIN plan_step s ON s.plan_id=p.id AND s.ordinal=r.first_open
                      JOIN asset_version v ON v.id=s.base_id ORDER BY p.commit_no DESC LIMIT 2
                    """, row -> new Resume(UUID.fromString(row.getString(1)), UUID.fromString(row.getString(2)),
                    row.getString(3), row.getLong(4)));
            return Results.ok(new Snapshot(counts, saved(null), saved(Kind.FRAME), saved(Kind.PAGE),
                    issues, unfinished, plans));
        });
    }

    // Recent saves follow the newest formal version per asset, even after switching the current
    // pointer back. Previews instead show the current version. Instant.toString has variable precision.
    private static List<Saved> saved(Kind preview) {
        String join = preview == null
                ? "v.asset_id=a.id AND v.version_number=(SELECT max(version_number) FROM asset_version WHERE asset_id=a.id)"
                : "v.id=a.current_id WHERE a.kind=? AND a.active";
        return sql().query("""
                SELECT a.id,v.id,a.kind,v.name,v.version_number,v.id=a.current_id,a.active,v.saved
                FROM asset a JOIN asset_version v ON %s
                ORDER BY rtrim(v.saved,'Z') DESC,a.id LIMIT ?
                """.formatted(join), row -> new Saved(new Caption(LinkRepository.ref(row.getString(1), row.getString(2)),
                Kind.valueOf(row.getString(3)), row.getString(4), row.getLong(5), row.getBoolean(6),
                row.getBoolean(7)), Instant.parse(row.getString(8))),
                preview == null ? new Object[]{5} : new Object[]{preview.name(), 3});
    }
}
