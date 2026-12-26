package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.GraphSnapshot.*;
import static org.panelweft.core.LinkRepository.*;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** All queries pin a read snapshot. Traversals and path pagination run without a SQL connection. */
public final class DependencyOperations implements DependencyService {
    private final WriteCoordinator writes;

    public DependencyOperations(WriteCoordinator writes) {
        this.writes = writes;
    }

    private <S, T> CompletionStage<Result<T>> compute(Query query, Supplier<S> load,
                                                      BiFunction<S, BooleanSupplier, Result<T>> task) {
        var answer = new CompletableFuture<Result<T>>();
        BooleanSupplier active = () -> !answer.isCancelled() && writes.current(query.session());
        writes.read(query, () -> ok(load.get())).thenAcceptAsync(read -> {
            if (answer.isCancelled()) return;
            if (read.status() != Status.OK) {
                answer.complete(new Result<>(read.status(), null, read.problem()));
                return;
            }
            var result = task.apply(read.value(), active);
            answer.complete(active.getAsBoolean() ? result : fail(Code.SESSION_INVALID));
        }).exceptionally(error -> {
            answer.complete(storageFailure(error));
            return null;
        });
        return answer;
    }

    @Override public CompletionStage<Result<Usage>> usage(Query query, AssetId asset) {
        return compute(query, LinkRepository::snapshot, (graph, active) -> {
            if (!graph.assets.containsKey(asset)) return fail(Code.ASSET_MISSING);
            var sorted = Comparator.comparing((Arc edge) -> edge.output().asset().value().toString())
                    .thenComparingLong(edge -> graph.versions.get(edge.output()).number())
                    .thenComparingInt(Arc::ordinal);
            var users = graph.users.entrySet().stream().filter(entry -> entry.getKey().asset().equals(asset))
                    .flatMap(entry -> entry.getValue().stream()).sorted(sorted).map(graph::describe).toList();
            return ok(new Usage(asset, graph.revision, users));
        });
    }

    @Override public CompletionStage<Result<Batch<Trace>>> trace(Window window, Ref start, Direction direction) {
        return compute(window.query(), LinkRepository::snapshot, (graph, active) ->
                new TraceCursor(graph, direction).page(window, start, active));
    }

    @Override public CompletionStage<Result<Batch<Impact>>> impacts(Window window, Ref output) {
        return writes.read(window.query(), () -> IssueRepository.impacts(window, output));
    }

    private record PathData(GraphSnapshot graph, IssueRepository.Stored issue) {}

    @Override public CompletionStage<Result<Batch<Trace>>> paths(Window window, UUID issue) {
        return compute(window.query(), () -> new PathData(snapshot(), IssueRepository.find(issue)), (data, active) -> {
            var row = data.issue();
            if (row == null) return fail(Code.STATE_CONFLICT);
            var resource = row.key().reason().resource();
            var targets = new HashSet<Ref>();
            targets.add(row.actual());
            if (resource != null) {
                for (var edge : row.evidence()) {
                    var input = data.graph().versions.get(edge.input());
                    if (input != null && resource.equals(input.resource())) targets.add(edge.input());
                }
            }
            return new TraceCursor(data.graph(), row.evidence(), targets).page(window, row.key().output(), active);
        });
    }

    @Override public CompletionStage<Result<Receipt>> correct(Write write, Ref output, long linkRevision,
                                                              List<Link> verified, String reason) {
        var links = List.copyOf(verified);
        return writes.execute(write, Action.CORRECT, output.asset(), List.of(output, linkRevision, links, reason),
                op -> correct(op, write, output, linkRevision, links, reason));
    }

    private static Result<Receipt> correct(Operation op, Write write, Ref output, long revision,
                                           List<Link> links, String reason) {
        if (write.submitted() != null || revision < 0 || reason.isBlank()) return fail(Code.INVALID_ARGUMENT);
        var read = AssetRepository.detail(output);
        if (read.status() != Status.OK) return fail(read.problem().code());
        Detail prior = read.value();
        if (revision != prior.linkRevision()) return VersionWriter.conflict(output, prior.info().current());
        var valid = validate(prior.kind(), output, links, prior.effective());
        if (valid.status() != Status.OK) return fail(valid.problem().code());
        boolean changed = links.size() != prior.effective().size()
                || !AssetRepository.subtract(links, prior.effective()).isEmpty();
        Long order = null;
        Instant at = Instant.now();
        if (changed) {
            if (prior.kind() == Kind.PAGE || prior.info().origin() == Origin.GENERATED) {
                return fail(Code.ILLEGAL_REFERENCE);
            }
            long graph = VersionWriter.advance();
            if (sql().update("UPDATE asset_version SET link_rev=link_rev+1 WHERE id=? AND link_rev=?",
                    id(output), revision) != 1) return fail(Code.STATE_CONFLICT);
            sql().update("""
                    INSERT INTO link_correction(output_id,revision,graph_rev,op,at,reason) VALUES(?,?,?,?,?,?)
                    """, id(output), revision + 1, graph, op.seq(), at.toString(), reason);
            insert(output, revision + 1, links);
            sql().update("""
                    INSERT INTO asset_history(asset_id,op,before_id,after_id,subject_id,active,graph_rev,at)
                    SELECT id,?,current_id,current_id,?,active,?,? FROM asset WHERE id=?
                    """, op.seq(), id(output), graph, at.toString(), output.asset().value().toString());
            if (prior.kind() == Kind.SHOT && output.equals(prior.info().current())
                    && !Objects.equals(script(links), script(prior.effective()))) {
                order = StructureOperations.advanceOrder(OrderKind.SHOTS);
            }
        }
        return ok(new Receipt(op.key(), at, List.of(new Binding(null, output, prior.info().versionNumber())),
                order, List.of(), 0, changed, UUID.randomUUID()));
    }

    private static Ref script(List<Link> links) {
        return links.stream().filter(link -> link.use() == Use.SCRIPT).map(Link::input).findFirst().orElse(null);
    }

    @Override public CompletionStage<Result<Receipt>> review(Write write, Decision decision) {
        return writes.execute(write, Action.REVIEW, decision.output().asset(), decision, op -> {
            if (write.submitted() != null) return fail(Code.INVALID_ARGUMENT);
            var row = IssueRepository.find(decision.issue());
            if (!IssueRepository.matches(row, decision)
                    || sql().query(LIVE + "SELECT 1 FROM live WHERE id=?", r -> true, id(decision.output())).isEmpty()) {
                return fail(Code.STATE_CONFLICT);
            }
            sql().update("UPDATE project SET data_rev=data_rev+1 WHERE singleton=1");
            op.notices().add(IssueRepository.decide(row, decision, op.seq(), AssetRepository.graphRevision()));
            return ok(issueReceipt(op, decision.issue(), true, decision.choice() == Choice.KEEP ? 0 : 1));
        });
    }

    @Override public CompletionStage<Result<Receipt>> recheck(Write write, UUID issue, long revision) {
        // The dependency plan verifies the exact issue and performs I/O before acquiring the writer.
        return writes.execute(write, Action.RECHECK, null, List.of(issue, revision), op -> {
            if (write.submitted() != null || revision < 0) return fail(Code.INVALID_ARGUMENT);
            return ok(issueReceipt(op, issue, false, 0));
        });
    }

    private static Receipt issueReceipt(Operation op, UUID issue, boolean changed, int affected) {
        return new Receipt(op.key(), Instant.now(), List.of(), null, List.of(issue), affected, changed, UUID.randomUUID());
    }
}
