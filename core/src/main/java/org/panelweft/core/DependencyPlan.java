package org.panelweft.core;

import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.core.ImpactAnalyzer.Key;
import org.panelweft.core.IssueRepository.Stored;
import org.panelweft.core.ResourceOperations.Observation;
import org.panelweft.core.WriteCoordinator.Operation;
import org.panelweft.persistence.ProjectTransactions;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** A disposable optimistic calculation. The single writer only validates its basis and applies deltas. */
record DependencyPlan(GraphSnapshot before, List<Stored> changes, Set<Ref> resumed, Problem rejection,
                      Observation observation, Ref recoveredContent) {
    static final DependencyPlan NONE = new DependencyPlan(null, List.of(), Set.of(), null, null, null);

    private record Basis(GraphSnapshot graph, Map<Key, Stored> issues, Set<DraftId> reused) {
        static Basis read(Object intent) {
            return new Basis(LinkRepository.snapshot(), IssueRepository.snapshot(), GraphProjection.reused(intent));
        }

        DependencyPlan reject(Problem problem) {
            return new DependencyPlan(graph, List.of(), Set.of(), problem, null, null);
        }

        DependencyPlan compute(GraphSnapshot projected, Observation observation, Ref recoveredContent) {
            var cycle = projected.cycle();
            if (cycle != null) return reject(cycle);
            var analysis = ImpactAnalyzer.analyze(graph, projected);
            // A historical output can return with a still-pending decision and unchanged evidence.
            // Count it once in the receipt without writing another issue record or repeating an event.
            var resumed = new HashSet<Ref>();
            for (var key : analysis.findings().keySet()) {
                var existing = issues.get(key);
                if (!graph.live.contains(key.output()) && existing != null
                        && existing.state() != IssueState.KEPT && existing.state() != IssueState.RESOLVED) {
                    resumed.add(key.output());
                }
            }
            return new DependencyPlan(graph, IssueRepository.diff(analysis, issues), resumed, null,
                    observation, recoveredContent);
        }
    }

    static CompletionStage<DependencyPlan> prepare(ProjectTransactions tx, ResourceOperations resources,
                                                     Operation op, Write write, Object intent) {
        var session = write.session();
        return switch (op.key().action()) {
            case SAVE_ASSET, SAVE_PAGE, SAVE_SHOTS, SAVE_NOVEL, REPLACE_SLOTS, SWITCH_VERSION,
                    RESTORE_VERSION, SET_ACTIVE, CORRECT, ADOPT ->
                tx.read(session.project().value(), session.id().value(), () -> Basis.read(intent))
                        .thenApplyAsync(basis -> {
                            var after = new GraphProjection(basis.graph()).project(op, write, intent, basis.reused());
                            return basis.compute(after, null, null);
                        });
            case RECHECK -> recheck(tx, resources, session, (List<?>) intent);
            // Imported originals are always new and have no production inputs or existing users.
            default -> completedFuture(NONE);
        };
    }

    static CompletionStage<DependencyPlan> resource(ProjectTransactions tx, Session session,
                                                     ResourceId id, Access observed) {
        return tx.read(session.project().value(), session.id().value(), () -> Basis.read(null))
                .thenApplyAsync(basis -> basis.compute(new GraphProjection(basis.graph()).resource(id, observed),
                        null, null));
    }

    static CompletionStage<DependencyPlan> content(ProjectTransactions tx, Session session, Ref ref, Access observed) {
        return tx.read(session.project().value(), session.id().value(), () -> Basis.read(null))
                .thenApplyAsync(basis -> basis.compute(new GraphProjection(basis.graph()).content(ref, observed),
                        null, null));
    }

    private record Check(Basis basis, Stored row, Ref recovered) {}

    private static CompletionStage<DependencyPlan> recheck(ProjectTransactions tx, ResourceOperations resources,
                                                            Session session, List<?> intent) {
        return tx.read(session.project().value(), session.id().value(), () -> {
            var basis = Basis.read(null);
            var row = IssueRepository.find((UUID) intent.getFirst());
            if (row == null || row.revision() != (long) intent.get(1) || row.state() == IssueState.RESOLVED
                    || !basis.graph().live.contains(row.key().output())) return new Check(basis, null, null);
            var reason = row.key().reason();
            Ref recovered = null;
            if (reason.kind() == IssueKind.BROKEN && reason.resource() == null
                    && GraphSnapshot.broken(basis.graph().versions.get(row.actual()).content())) {
                // A successful full decode, including any projected layout, is required for restoration.
                var snapshot = ContentCheck.read(row.actual());
                var detail = snapshot != null && snapshot.access() == Access.AVAILABLE
                        ? AssetRepository.detail(row.actual()).value() : null;
                if (detail != null && (!(detail.content() instanceof PageLayout layout)
                        || LinkRepository.panels(layout).equals(detail.effective()))) recovered = row.actual();
            }
            return new Check(basis, row, recovered);
        }).thenComposeAsync(check -> {
            var basis = check.basis();
            if (check.row() == null) return completedFuture(basis.reject(fail(Code.STATE_CONFLICT).problem()));
            var id = check.row().key().reason().resource();
            if (id != null) {
                if (resources == null) return completedFuture(basis.reject(fail(Code.RESOURCE_UNREADABLE).problem()));
                return resources.observe(session, id).thenApplyAsync(result -> {
                    if (result.status() != Status.OK) return basis.reject(result.problem());
                    var observation = result.value();
                    var projected = new GraphProjection(basis.graph()).resource(id, observation.access());
                    return basis.compute(projected, observation, null);
                });
            }
            if (check.recovered() != null) {
                var projected = new GraphProjection(basis.graph()).content(check.recovered(), Access.AVAILABLE);
                return completedFuture(basis.compute(projected, null, check.recovered()));
            }
            // Re-evaluate even an unchanged graph. A surviving reason does not gain another history row.
            var analysis = ImpactAnalyzer.scan(basis.graph(), Set.of(check.row().key().output()));
            return completedFuture(new DependencyPlan(basis.graph(), IssueRepository.diff(analysis, basis.issues()),
                    Set.of(), null, null, null));
        });
    }

    boolean current() {
        if (before == null) return true;
        return sql().query("SELECT graph_rev,data_rev FROM project", row ->
                row.getLong(1) == before.revision && row.getLong(2) == before.dataRevision).getFirst();
    }

    List<Event> commitResource(Session session) {
        if (rejection != null) throw new IllegalStateException("Invalid graph");
        return IssueRepository.apply(changes, before.revision + 1, null).stream()
                .map(notice -> notice.event(session, null)).toList();
    }

    Result<Receipt> finish(Operation op, Object intent, Receipt receipt) {
        if (before == null) return ok(receipt);
        if (rejection != null) return new Result<>(Status.FAILED, null, rejection);
        long revision = before.revision + 1;
        if (op.key().action() == Action.RECHECK) {
            boolean changed = false;
            if (observation != null && observation.access() != observation.row().info().access()) {
                if (!ResourceOperations.updateAccess(observation.row(), observation.access())) {
                    return fail(Code.STATE_CONFLICT);
                }
                changed = true;
            }
            if (recoveredContent != null) {
                sql().update("UPDATE asset_version SET content_access='AVAILABLE' WHERE id=?",
                        LinkRepository.id(recoveredContent));
                changed = true;
            }
            if (changed) revision = VersionWriter.advance();
            else if (changes.isEmpty()) return ok(receipt);
            else {
                sql().update("UPDATE project SET data_rev=data_rev+1 WHERE singleton=1");
                revision = before.revision;
            }
        } else {
            if (!receipt.changed()) return ok(receipt);
            if (op.key().action() == Action.SAVE_SHOTS && changes.isEmpty()) return ok(receipt);
            if (AssetRepository.graphRevision() != revision) throw new IllegalStateException("Wrong graph revision");
        }
        op.notices().addAll(IssueRepository.apply(changes, revision, op.seq()));
        var pending = new HashMap<UUID, Ref>();
        for (var row : changes) {
            if (row.state() == IssueState.OPEN) pending.put(row.issue(), row.key().output());
        }
        if (intent instanceof Swap swap && !swap.otherDecisions().isEmpty()) {
            var page = receipt.versions().getFirst().saved();
            if (!decideRemaining(op, swap, page, revision, pending)) return VersionWriter.conflict(swap.page(), swap.page());
        }
        var affected = new HashSet<>(pending.values());
        affected.addAll(resumed);
        return ok(new Receipt(receipt.key(), receipt.recorded(), receipt.versions(), receipt.structureRevision(),
                receipt.objects(), affected.size(), true, receipt.diagnostic()));
    }

    private boolean decideRemaining(Operation op, Swap swap, Ref page, long revision, Map<UUID, Ref> pending) {
        var applied = new HashSet<UUID>();
        var created = new HashMap<Key, Stored>();
        changes.forEach(row -> created.put(row.key(), row));
        for (var decision : swap.otherDecisions()) {
            if (!swap.page().equals(decision.output()) || !applied.add(decision.issue())) return false;
            Stored old = IssueRepository.find(decision.issue());
            if (!IssueRepository.matches(old, decision)) return false;
            Stored next = created.get(new Key(page, old.key().reason()));
            if (next == null || !old.firstEdges().containsAll(next.firstEdges())) return false;
            op.notices().add(IssueRepository.decide(next, decision, op.seq(), revision));
            if (decision.choice() == Choice.KEEP) pending.remove(next.issue());
        }
        return true;
    }
}
