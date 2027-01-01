package org.panelweft.generation.plan;

import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.generation.store.PlanReplacements;
import org.panelweft.generation.store.PlanReplacements.Origin;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.task.TaskResults;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.generation.plan.PlanSteps.*;

/** A failed REPLACE_SLOTS receipt has no step or page version. Join Core's pending key and
 * draft marker with the immutable origin recorded before the user's confirmed command. */
public final class PlanPageWrites {
    private final Session session;
    private final ProjectTxSupport tx;
    private final ProjectService projects;
    private final AssetCommandService commands;
    private final PlanSteps steps;

    PlanPageWrites(Session session, ProjectTxSupport tx, ProjectService projects,
                   AssetCommandService commands, PlanSteps steps) {
        this.session = session;
        this.tx = tx;
        this.projects = projects;
        this.commands = commands;
        this.steps = steps;
    }

    private boolean valid(Location entry, AssetId asset) {
        return entry.view() == View.PAGE && session.equals(entry.session()) && entry.plan() != null
                && entry.step() != null && entry.exact() != null && asset.equals(entry.exact().asset());
    }

    private static boolean matches(Location entry, Origin origin) {
        return entry != null && origin.page().equals(entry.exact()) && origin.plan().equals(entry.plan())
                && origin.step().equals(entry.step());
    }

    /** The row alone never proves Core accepted a write. Recovery never calls replaceSlots. */
    public CompletionStage<Result<Unit>> record(PlanContext current, Write write, Swap swap) {
        var entry = current.entry();
        if (!valid(entry, swap.page().asset()) || !session.equals(write.session()) || write.submitted() == null
                || !entry.step().equals(write.step()) || !entry.plan().equals(current.plan().id())
                || !entry.step().equals(current.step().spec().id()) || current.step().spec().work() != Work.REPLACE
                || current.step().state() != StepState.AWAITING_ACCEPTANCE
                || !entry.exact().equals(swap.page()) || !entry.exact().equals(current.step().spec().base())
                || current.target().linkRevision() != swap.linkRevision()
                || !current.changes().equals(swap.selected())) return reject("换图原稿、计划或格位已变化，请重新核对");
        var key = new OpKey(session.project(), Action.REPLACE_SLOTS, write.id());
        var origin = new Origin(key, write.submitted(), swap.page(), entry.plan(), entry.step(), current.plan().revision());
        return steps.verifyPage(current).thenCompose(verified -> verified.status() == Status.OK
                ? clearToStart(entry) : PlanSteps.<Unit>failure(verified))
                .thenCompose(clear -> clear.status() != Status.OK ? completedFuture(clear)
                : tx.write(session, () -> PlanReplacements.insert(origin), inserted -> inserted)
                        .thenCompose(inserted -> inserted ? completedFuture(ok(Unit.DONE))
                                : reject("未能记录换图依据，请重新核对")))
                .exceptionally(TaskResults::storageFailure);
    }

    /** No plan transition may supersede a pending formal replacement. */
    CompletionStage<Result<Unit>> clearToStart(Location entry) {
        return pending(entry, entry.exact().asset()).thenCompose(reply -> {
            if (reply.status() != Status.OK) return failure(reply);
            return reply.value().isEmpty() ? completedFuture(ok(Unit.DONE)) : reject("原换图提交尚未交付，请先核对");
        });
    }

    public CompletionStage<Result<Optional<PendingOperation>>> pending(Location entry, AssetId page) {
        if (entry != null && !valid(entry, page)) return reject("当前项目或换图入口不符");
        return projects.pending(Optional.of(session)).thenCompose(reply -> {
            if (reply.status() != Status.OK) return PlanSteps.<Optional<PendingOperation>>failure(reply);
            var swaps = reply.value().stream().filter(item -> item.key().action() == Action.REPLACE_SLOTS
                    && page.equals(item.asset())).toList();
            if (swaps.isEmpty()) return completedFuture(ok(Optional.<PendingOperation>empty()));
            return tx.read(session, () -> {
                for (var item : swaps) {
                    if (!session.project().equals(item.key().project()) || item.submitted() == null) continue;
                    var tracked = PlanReplacements.find(item.key());
                    if (tracked.isEmpty()) {
                        if (entry == null) return Optional.of(item);
                    } else {
                        var origin = tracked.get();
                        if (!origin.mark().equals(item.submitted()) || !origin.page().asset().equals(page)) continue;
                        // Core closes the plan route on DONE. A normal page tab may then deliver
                        // the saved version, but never process a planned failure or an unknown result.
                        if (matches(entry, origin) || entry == null && item.status() == Status.OK) {
                            return Optional.of(item);
                        }
                    }
                }
                return Optional.<PendingOperation>empty();
            }).thenCompose(match -> match.isPresent() ? completedFuture(ok(match)) : reject(entry == null
                    ? "该页有计划换图未交付，请从原计划步骤核对"
                    : "无法确认原换图属于本步骤，请先核对普通换图或原计划的提交"));
        }).exceptionally(TaskResults::storageFailure);
    }

    /** Revalidate even a direct FAILED response. A service rejection without a matching
     * durable Core operation cannot justify failure feedback or acknowledgement. */
    public CompletionStage<Result<PlanContext>> failed(Location entry, OpKey key, DraftMark mark,
                                                         Result<Receipt> terminal) {
        if (entry.exact() == null || !valid(entry, entry.exact().asset())) return reject("请选择原计划的换图步骤");
        return pending(entry, entry.exact().asset()).thenCompose(reply -> {
            if (reply.status() != Status.OK) return PlanSteps.<PlanContext>failure(reply);
            var item = reply.value().orElse(null);
            if (item == null || item.status() != Status.FAILED
                    || key != null && (!key.equals(item.key()) || !item.submitted().equals(mark))) {
                return reject("未查实原换图失败，保留原提交待核对");
            }
            return commands.receipt(new Query(session, UUID.randomUUID()), item.key()).thenCompose(read -> {
                if (read.status() != Status.OK || !item.key().equals(read.value().key())
                        || read.value().outcome().status() != Status.FAILED
                        || terminal != null && !terminal.equals(read.value().outcome())) {
                    return reject("原换图失败回执尚未核实，请重试核对");
                }
                return tx.read(session, () -> PlanReplacements.find(item.key()).orElseThrow()).thenCompose(origin ->
                        steps.read(entry).thenCompose(current -> {
                            if (current.status() != Status.OK) return failure(current);
                            if (!matches(entry, origin) || !origin.mark().equals(item.submitted())) {
                                return reject("换图归属不符，请核对原计划");
                            }
                            return steps.restorePageFailure(current.value(), origin.revision(), origin.key())
                                    .thenCompose(restored -> restored.status() != Status.OK
                                            || restored.value().step().state() == StepState.BLOCKED
                                            ? completedFuture(restored) : reject("步骤已变化，请核对原换图和计划"));
                        }));
            });
        }).exceptionally(TaskResults::storageFailure);
    }
}
