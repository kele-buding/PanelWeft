package org.panelweft.core;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.ImpactAnalyzer.*;
import static org.panelweft.core.LinkRepository.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Current issue heads plus append-only decisions and evidence for every revision. */
final class IssueRepository {
    private IssueRepository() {}
    record Stored(UUID issue, Key key, Ref actual, IssueState state, long revision, Set<Arc> evidence) {
        Stored next(Ref actual, IssueState state, Set<Arc> evidence) {
            return new Stored(issue, key, actual, state, Math.incrementExact(revision), evidence);
        }
        Set<Link> firstEdges() {
            var first = new HashSet<Link>();
            for (var arc : evidence) if (arc.output().equals(key.output())) first.add(arc.link());
            return first;
        }
    }
    record Notice(UUID issue, Ref output) {
        Event event(Session session, OpKey cause) {
            return new Event(UUID.randomUUID(), session, Topic.ISSUES_CHANGED, Instant.now(), cause,
                    output, issue, null, null);
        }
    }

    private static final String HEADS = """
            SELECT i.*,v.asset_id AS output_asset,x.asset_id AS actual_asset,t.asset_id AS target_asset
              FROM issue i JOIN asset_version v ON v.id=i.output_id
              JOIN asset_version x ON x.id=i.actual_id LEFT JOIN asset_version t ON t.id=i.target_id
            """;
    private static final String EVIDENCE = """
            SELECT p.issue_id,l.*,v.asset_id AS output_asset FROM issue_position p
              JOIN version_link l ON l.output_id=p.output_id AND l.revision=p.link_rev AND l.ordinal=p.ordinal
              JOIN asset_version v ON v.id=l.output_id
            """;
    private static final String PENDING = "state IN ('OPEN','DEFERRED','TO_UPDATE')";

    private static Stored head(ResultSet row, Set<Arc> evidence) throws SQLException {
        var output = ref(row.getString("output_asset"), row.getString("output_id"));
        var actual = ref(row.getString("actual_asset"), row.getString("actual_id"));
        var target = row.getString("target_id") == null ? null : ref(row.getString("target_asset"), row.getString("target_id"));
        var resource = row.getString("resource_id") == null ? null : new ResourceId(UUID.fromString(row.getString("resource_id")));
        var reason = new Reason(IssueKind.valueOf(row.getString("kind")), resource == null ? actual : null,
                target, resource, row.getLong("trigger_epoch"));
        return new Stored(UUID.fromString(row.getString("id")), new Key(output, reason), actual,
                IssueState.valueOf(row.getString("state")), row.getLong("revision"), evidence);
    }

    static Map<Key, Stored> snapshot() {
        var evidence = new HashMap<String, Set<Arc>>();
        sql().query(EVIDENCE + "JOIN issue i ON i.id=p.issue_id AND i.revision=p.issue_rev", row ->
                evidence.computeIfAbsent(row.getString("issue_id"), k -> new HashSet<>()).add(arc(row)));
        var heads = new HashMap<Key, Stored>();
        sql().query(HEADS, row -> {
            var item = head(row, evidence.getOrDefault(row.getString("id"), Set.of()));
            return heads.put(item.key(), item);
        });
        return heads;
    }

    static Stored find(UUID issue) {
        var result = sql().query(HEADS + "WHERE i.id=?", row -> head(row, evidence(issue)), issue.toString());
        return result.isEmpty() ? null : result.getFirst();
    }

    /** Resolved issues retain their last nonempty evidence for historical path queries. */
    private static Set<Arc> evidence(UUID issue) {
        return new LinkedHashSet<>(sql().query(EVIDENCE + """
                WHERE p.issue_id=? AND p.issue_rev=(SELECT max(issue_rev) FROM issue_position WHERE issue_id=?)
                ORDER BY p.output_id,p.ordinal
                """, LinkRepository::arc, issue.toString(), issue.toString()));
    }

    private static Issue issue(Stored row) {
        var history = sql().query("""
                SELECT at,state,choice,reason FROM issue_record WHERE issue_id=? ORDER BY revision
                """, r -> new ReviewRecord(Instant.parse(r.getString(1)), IssueState.valueOf(r.getString(2)),
                r.getString(3) == null ? null : Choice.valueOf(r.getString(3)), r.getString(4)), row.issue().toString());
        var positions = row.evidence().stream().filter(edge -> edge.output().equals(row.key().output()))
                .sorted(Comparator.comparingInt(Arc::ordinal)).map(edge -> edge.link().position()).toList();
        var reason = row.key().reason();
        return new Issue(row.issue(), row.revision(), reason.kind(), row.state(), row.key().output(), row.actual(),
                reason.target(), reason.resource(), positions, history);
    }

    static List<Issue> unresolved(Ref output) { return issues(output, true); }

    private static List<Issue> issues(Ref output, boolean pending) {
        var heads = sql().query(HEADS + "WHERE i.output_id=?" + (pending ? " AND " + PENDING : "")
                        + " ORDER BY i.trigger_epoch,i.kind,i.id",
                row -> head(row, evidence(UUID.fromString(row.getString("id")))), id(output));
        return heads.stream().map(IssueRepository::issue).toList();
    }

    static Result<Batch<Impact>> impacts(Window window, Ref output) {
        long revision = sql().query("SELECT data_rev FROM project", r -> r.getLong(1)).getFirst();
        if (window.revision() != null && window.revision() != revision) return fail(Code.STALE_QUERY);
        List<Ref> versions;
        if (output == null) {
            versions = sql().query(LIVE + """
                    SELECT v.asset_id,v.id FROM live x JOIN asset_version v ON x.id=v.id
                    WHERE EXISTS(SELECT 1 FROM issue WHERE output_id=v.id AND state IN ('OPEN','DEFERRED','TO_UPDATE'))
                    ORDER BY v.asset_id,v.version_number LIMIT ? OFFSET ?
                    """, row -> ref(row.getString(1), row.getString(2)), (long) window.limit() + 1, window.offset());
        } else {
            if (sql().query("SELECT 1 FROM asset_version WHERE id=? AND asset_id=?", row -> true,
                    id(output), output.asset().value().toString()).isEmpty()) return fail(Code.VERSION_MISSING);
            versions = window.offset() > 0 ? List.of() : List.of(output);
        }
        var items = new ArrayList<Impact>();
        for (var ref : versions) {
            if (items.size() == window.limit()) break;
            var causes = issues(ref, output == null);
            if (!causes.isEmpty()) items.add(new Impact(ref, causes));
        }
        Integer next = versions.size() > window.limit() ? Math.addExact(window.offset(), items.size()) : null;
        return ok(new Batch<>(window.query(), items, next, revision));
    }

    static List<Stored> diff(Analysis analysis, Map<Key, Stored> old) {
        var changes = new ArrayList<Stored>();
        analysis.findings().forEach((key, finding) -> {
            var previous = old.get(key);
            if (previous == null) {
                changes.add(new Stored(UUID.randomUUID(), key, finding.actual(), IssueState.OPEN, 0, finding.evidence()));
            } else if (previous.state() == IssueState.RESOLVED || !previous.actual().equals(finding.actual())
                    || !previous.evidence().equals(finding.evidence())) {
                changes.add(previous.next(finding.actual(), IssueState.OPEN, finding.evidence()));
            }
        });
        old.forEach((key, previous) -> {
            if (analysis.outputs().contains(key.output()) && previous.state() != IssueState.RESOLVED
                    && !analysis.findings().containsKey(key)) {
                changes.add(previous.next(previous.actual(), IssueState.RESOLVED, Set.of()));
            }
        });
        return changes;
    }

    static List<Notice> apply(List<Stored> changes, long graphRevision, Long op) {
        var notices = new ArrayList<Notice>();
        for (var row : changes) {
            String reason = row.state() == IssueState.RESOLVED ? "原触发条件或制作路径已经消失"
                    : row.revision() == 0 ? "发现影响当前成稿的制作引用" : "制作引用的有效证据已变化";
            record(row, graphRevision, op, null, reason);
            notices.add(new Notice(row.issue(), row.key().output()));
        }
        return notices;
    }

    private static void record(Stored row, long graphRevision, Long op, Choice choice, String note) {
        var reason = row.key().reason();
        String issue = row.issue().toString();
        if (row.revision() == 0) {
            sql().update("""
                    INSERT INTO issue(id,output_id,kind,actual_id,target_id,resource_id,trigger_epoch,state,revision)
                    VALUES(?,?,?,?,?,?,?,?,0)
                    """, issue, id(row.key().output()), reason.kind().name(), id(row.actual()),
                    reason.target() == null ? null : id(reason.target()),
                    reason.resource() == null ? null : reason.resource().value().toString(),
                    reason.epoch(), row.state().name());
        } else {
            int updated = sql().update("""
                    UPDATE issue SET actual_id=?,state=?,revision=? WHERE id=? AND revision=?
                    """, id(row.actual()), row.state().name(), row.revision(), issue, row.revision() - 1);
            if (updated != 1) throw new IllegalStateException("Stale issue");
        }
        sql().update("""
                INSERT INTO issue_record(issue_id,revision,graph_rev,actual_id,state,choice,reason,at,op)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, issue, row.revision(), graphRevision, id(row.actual()), row.state().name(),
                choice == null ? null : choice.name(), note, Instant.now().toString(), op);
        for (var arc : row.evidence()) {
            sql().update("""
                    INSERT INTO issue_position(issue_id,issue_rev,output_id,link_rev,ordinal) VALUES(?,?,?,?,?)
                    """, issue, row.revision(), id(arc.output()), arc.revision(), arc.ordinal());
        }
    }

    static boolean matches(Stored stored, Decision decision) {
        return stored != null && stored.key().reason().kind() == IssueKind.CHANGED
                && stored.state() != IssueState.RESOLVED && stored.state() != IssueState.KEPT
                && stored.revision() == decision.revision() && stored.key().output().equals(decision.output())
                && stored.actual().equals(decision.actual()) && stored.key().reason().target().equals(decision.target());
    }

    static Notice decide(Stored row, Decision decision, long op, long graphRevision) {
        var state = switch (decision.choice()) {
            case KEEP -> IssueState.KEPT;
            case DEFER -> IssueState.DEFERRED;
            case MANUAL, GENERATE -> IssueState.TO_UPDATE;
        };
        record(row.next(row.actual(), state, row.evidence()), graphRevision, op, decision.choice(), decision.reason());
        return new Notice(row.issue(), row.key().output());
    }
}
