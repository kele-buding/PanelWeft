package org.panelweft.generation.plan;

import java.util.*;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.generation.store.PlanFeedback;
import org.panelweft.generation.store.PlanReplacements;
import org.panelweft.generation.store.PlanReplacements.Origin;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.generation.task.TaskResults;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.api.StepState.*;
import static org.panelweft.generation.plan.PlanSteps.*;

/** A failed REPLACE_SLOTS receipt has no step or page version. Join Core's pending key and
 * draft marker with the immutable origin recorded before the user's confirmed command. */
public final class PlanPageWrites {
    private final Session session;
    private final ProjectTxSupport tx;
    private final ProjectService projects;
    private final AssetCommandService commands;
    private final PlanSteps steps;

    /** Optional host bridge to Core's step journal. No table or command access from B. */
    @FunctionalInterface
    public interface StepHistory {
        CompletionStage<Result<Long>> latest(Query query, UUID plan, UUID step, long observed,
                                             Ref page, DraftMark submitted, OpKey key, long origin);
    }

    @FunctionalInterface
    public interface ResumeCheck {
        CompletionStage<Result<Fact>> verify(Query query, UUID plan, UUID step, long revision);
    }

    private StepHistory history;
    private ResumeCheck resume;

    public void useHistory(StepHistory history) {
        if (this.history != null) throw new IllegalStateException("Step history already bound");
        this.history = Objects.requireNonNull(history);
    }

    public void useResumeCheck(ResumeCheck check) {
        if (resume != null) throw new IllegalStateException("Resume check already bound");
        resume = Objects.requireNonNull(check);
    }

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

    private static boolean matches(PendingOperation item, Origin origin) {
        return origin.key().equals(item.key()) && origin.mark().equals(item.submitted())
                && origin.page().asset().equals(item.asset()) && origin.step().equals(item.subject());
    }

    private Location page(Origin origin) {
        return new Location(View.PAGE, session, origin.page().asset(), origin.page(), null, null,
                null, null, null, null, origin.plan(), origin.step());
    }

    /** Read-only inbox routing. A step id alone cannot identify the original plan, version or revision. */
    public CompletionStage<Result<Location>> recoveryPage(PendingOperation item) {
        if (item.key().action() != Action.REPLACE_SLOTS || !item.key().project().equals(session.project())
                || item.asset() == null || item.submitted() == null) return reject("无法核实换图操作和原稿");
        var ordinary = new Location(View.PAGE, session, item.asset(), null, null, null,
                null, null, null, null, null, null);
        return tx.read(session, () -> PlanReplacements.find(item.key())).thenCompose(tracked -> {
            if (tracked.isEmpty()) return item.subject() == null ? completedFuture(ok(ordinary))
                    : PlanSteps.<Location>reject("缺少原计划的换图依据，保留待核对");
            var origin = tracked.get();
            if (!matches(item, origin)) return reject("换图归属不符，保留待核对");
            var entry = page(origin);
            return steps.read(entry).thenCompose(current -> {
                if (current.status() != Status.OK) return failure(current);
                // Core closes handoff on DONE. The ordinary page can verify the success or
                // explicitly confirm a historical failure, but must never advance this step.
                if (current.value().step().state() != DONE) return completedFuture(ok(entry));
                return item.status() == Status.OK || item.status() == Status.FAILED
                        ? completedFuture(ok(ordinary)) : reject("原计划已完成，请核对原换图结果");
            });
        }).exceptionally(TaskResults::storageFailure);
    }

    /** The row alone never proves Core accepted a write. Recovery never calls replaceSlots. */
    public CompletionStage<Result<Unit>> record(PlanContext current, Write write, Swap swap) {
        var entry = current.entry();
        if (!valid(entry, swap.page().asset()) || !session.equals(write.session()) || write.submitted() == null
                || !entry.step().equals(write.step()) || !entry.plan().equals(current.plan().id())
                || !entry.step().equals(current.step().spec().id()) || current.step().spec().work() != Work.REPLACE
                || current.step().state() != AWAITING_ACCEPTANCE
                || !entry.exact().equals(swap.page()) || !entry.exact().equals(current.step().spec().base())
                || current.target().linkRevision() != swap.linkRevision()
                || !current.changes().equals(swap.selected())) return reject("换图原稿、计划或格位已变化，请重新核对");
        var key = new OpKey(session.project(), Action.REPLACE_SLOTS, write.id());
        var origin = new Origin(key, write.submitted(), swap.page(), entry.plan(), entry.step(), current.plan().revision());
        // The user may have left the confirmation dialog open while a predecessor or the
        // target changed. Never bind a fresh operation to that stale preview.
        return steps.read(entry).thenCompose(latest -> {
            if (latest.status() != Status.OK) return PlanSteps.<PlanContext>failure(latest);
            if (!current.equals(latest.value())) {
                return PlanSteps.<PlanContext>reject("确认期间计划、原页或前置画格已变化，请返回计划核对");
            }
            return steps.verifyPage(latest.value());
        }).thenCompose(verified -> verified.status() == Status.OK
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

    /** A read-time invalidation can project BLOCKED without there ever having been an interrupted save. */
    CompletionStage<Result<PlanContext>> resume(PlanContext context) {
        if (resume == null) return steps.report(context, Fact.READY_TO_ACCEPT, null);
        return resume.verify(new Query(session, UUID.randomUUID()), context.plan().id(), context.step().spec().id(),
                context.plan().revision()).thenCompose(check -> {
            if (check.status() != Status.OK || check.value() != Fact.STARTED && check.value() != Fact.READY_TO_ACCEPT) {
                return reject("无法核实续存依据，请返回计划核对原操作及前置画格");
            }
            return steps.report(context, check.value(), null);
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
                        if (entry == null && item.subject() == null) return Optional.of(item);
                    } else {
                        var origin = tracked.get();
                        if (!matches(item, origin)) continue;
                        // Core closes the plan route on DONE. A normal page tab may then deliver
                        // the saved version. Historical failures require a separate, explicit review.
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

    /** Only a verified BLOCKED result is a successful failure report. History needs separate consent. */
    public CompletionStage<Result<PlanContext>> failed(Location entry, OpKey key, DraftMark mark,
                                                        Result<Receipt> terminal) {
        var review = key == null && mark == null && terminal == null
                ? inspect(entry, null, null, null) : reviewFailure(entry, key, mark, terminal);
        return review.thenCompose(result -> {
            if (result.status() != Status.OK) return failure(result);
            return result.value().historical() ? reject("原计划已变化，请核对并确认历史失败结果")
                    : completedFuture(ok(result.value().current()));
        });
    }

    public record FailureReview(PlanContext current, OpKey key, DraftMark mark, Result<Receipt> terminal,
                                boolean historical) {}

    public CompletionStage<Result<FailureReview>> reviewFailure(Location entry, OpKey key, DraftMark mark,
                                                                 Result<Receipt> terminal) {
        if (key == null || mark == null || terminal == null) return reject("换图依据不完整，请核对原提交");
        return inspect(entry, key, mark, terminal);
    }

    /** DONE closes Core's plan handoff. An ordinary page can inspect a V5-bound historical
     * failure, but cannot report a fact or take ownership of an active step. */
    public CompletionStage<Result<FailureReview>> reviewHistory(AssetId page) {
        return projects.pending(Optional.of(session)).thenCompose(reply -> {
            if (reply.status() != Status.OK) return PlanSteps.<FailureReview>failure(reply);
            var item = reply.value().stream().filter(p -> p.key().action() == Action.REPLACE_SLOTS
                    && session.project().equals(p.key().project()) && page.equals(p.asset())
                    && p.status() == Status.FAILED && p.submitted() != null).findFirst().orElse(null);
            if (item == null) return reject("请从原计划步骤核对换图");
            return tx.read(session, () -> PlanReplacements.find(item.key())).thenCompose(tracked -> {
                var origin = tracked.orElse(null);
                if (origin == null || !matches(item, origin)) {
                    return reject("无法核实换图归属，请核对原提交");
                }
                var entry = page(origin);
                return checkEvidence(entry, item.key(), item.submitted(), null, false).thenCompose(result ->
                        result.status() == Status.OK && !result.value().historical()
                                ? reject("请从原计划步骤核对换图") : completedFuture(result));
            });
        }).exceptionally(TaskResults::storageFailure);
    }

    /** Re-read all evidence after display. This path cannot issue a swap or plan feedback. */
    public CompletionStage<Result<Unit>> confirmHistory(FailureReview review) {
        if (review == null || !review.historical() || review.current() == null || review.key() == null
                || review.mark() == null || review.terminal() == null) return reject("请先核对原换图和计划");
        var entry = review.current().entry();
        if (entry.exact() == null || !valid(entry, entry.exact().asset())
                || !session.project().equals(review.key().project()) || review.key().action() != Action.REPLACE_SLOTS) {
            return reject("请在原项目中核对换图");
        }
        return projects.pending(Optional.of(session)).thenCompose(reply -> {
            if (reply.status() != Status.OK) return PlanSteps.<Unit>failure(reply);
            var pending = reply.value().stream().filter(p -> review.key().equals(p.key())).findFirst();
            if (pending.isPresent() && (pending.get().status() != Status.FAILED
                    || !review.mark().equals(pending.get().submitted())
                    || !entry.step().equals(pending.get().subject())
                    || !entry.exact().asset().equals(pending.get().asset()))) {
                return reject("原换图归属不符，请重新核对");
            }
            return checkEvidence(entry, review.key(), review.mark(), review.terminal(), false).thenCompose(verified -> {
                if (verified.status() != Status.OK) return failure(verified);
                if (!verified.value().historical()) return reject("请重新核对原换图和当前计划");
                // A lost ACK reply or a second tab can leave a verified result already delivered.
                if (pending.isEmpty()) return completedFuture(ok(Unit.DONE));
                return projects.acknowledge(Optional.of(session), review.key(), Status.FAILED);
            });
        }).exceptionally(TaskResults::storageFailure);
    }

    private record FailureEvidence(Origin origin, List<PlanFeedback> bindings) {}

    private CompletionStage<Result<FailureReview>> inspect(Location entry, OpKey key, DraftMark mark,
                                                           Result<Receipt> terminal) {
        if (entry == null || entry.exact() == null || !valid(entry, entry.exact().asset())) {
            return reject("请选择原计划的换图步骤");
        }
        return pending(entry, entry.exact().asset()).thenCompose(reply -> {
            if (reply.status() != Status.OK) return PlanSteps.<FailureReview>failure(reply);
            var item = reply.value().orElse(null);
            if (item == null || item.status() != Status.FAILED
                    || key != null && (!key.equals(item.key()) || !item.submitted().equals(mark))) {
                return reject("未查实原换图失败，保留原提交待核对");
            }
            return checkEvidence(entry, item.key(), item.submitted(), terminal, true);
        }).exceptionally(TaskResults::storageFailure);
    }

    private CompletionStage<Result<FailureReview>> checkEvidence(Location entry, OpKey key, DraftMark mark,
                                                                 Result<Receipt> terminal, boolean mayReport) {
        return commands.receipt(new Query(session, UUID.randomUUID()), key).thenCompose(read -> {
            if (read.status() != Status.OK || !key.equals(read.value().key())
                    || read.value().outcome().status() != Status.FAILED
                    || terminal != null && !terminal.equals(read.value().outcome())) {
                return reject("原换图失败回执尚未核实，请重试核对");
            }
            // Bindings precede their Core transition. A late reviewer must see the binding
            // responsible for a BLOCKED snapshot, even if another tab just committed it.
            return steps.read(entry).thenCompose(current -> {
                if (current.status() != Status.OK) return failure(current);
                return tx.read(session, () -> {
                    var origin = PlanReplacements.find(key).orElseThrow();
                    return new FailureEvidence(origin, PlanReplacements.failures(origin));
                }).thenCompose(evidence -> {
                    if (!matches(entry, evidence.origin()) || !evidence.origin().mark().equals(mark)) {
                        return reject("换图归属不符，请核对原计划");
                    }
                    return resolve(evidence, current.value(), read.value().outcome(), mayReport);
                });
            });
        });
    }

    private CompletionStage<Result<FailureReview>> resolve(FailureEvidence evidence, PlanContext current,
                                                            Result<Receipt> terminal, boolean mayReport) {
        var origin = evidence.origin();
        long revision = current.plan().revision();
        long delta = revision - origin.revision();
        if (delta < 0) return reject("当前计划早于原换图，请重新读取");
        if (history == null) {
            // Standalone integrations only have the public snapshot. Leaving and returning
            // to AWAITING takes two transitions, so retain the conservative B37 rules.
            return resolve(evidence, current, terminal, mayReport,
                    current.step().state() == AWAITING_ACCEPTANCE && delta <= 1, superseded(current, delta));
        }
        return history.latest(new Query(session, UUID.randomUUID()), origin.plan(), origin.step(), revision,
                origin.page(), origin.mark(), origin.key(), origin.revision()).thenCompose(progress -> {
            if (progress.status() != Status.OK || progress.value() < 0 || progress.value() > revision) {
                return reject("原换图和步骤变更记录无法核实，请重新核对，保留原提交");
            }
            boolean advanced = progress.value() > origin.revision();
            return resolve(evidence, current, terminal, mayReport,
                    !advanced && current.step().state() == AWAITING_ACCEPTANCE, advanced);
        });
    }

    private CompletionStage<Result<FailureReview>> resolve(FailureEvidence evidence, PlanContext current,
            Result<Receipt> terminal, boolean mayReport, boolean eligible, boolean advanced) {
        var origin = evidence.origin();
        var bindings = evidence.bindings();
        long revision = current.plan().revision();
        return feedback(evidence, current, mayReport, eligible).thenCompose(found -> {
            if (found.status() != Status.OK) return failure(found);
            if (found.value()) {
                long expected = bindings.getLast().body().expectedRevision();
                return afterReport(origin, current.entry(), terminal, expected);
            }
            if (advanced) {
                return completedFuture(ok(new FailureReview(current, origin.key(), origin.mark(), terminal, true)));
            }
            if (!eligible || !mayReport) {
                return reject("无法确定原步骤是否已处理失败。请返回计划核对该步骤的进展，保留原换图待核对");
            }
            var desired = request(current, revision, Fact.FAILED, origin.key());
            var previous = bindings.isEmpty() ? null : bindings.getLast();
            if (desired.equals(previous)) return reject("原失败反馈未获接受，请返回计划核对该步骤");
            return steps.bindAndSend(desired, previous, null).thenCompose(sent -> sent.status() == Status.OK
                    ? afterReport(origin, current.entry(), terminal, revision) : failure(sent));
        });
    }

    /** A second failure after a resume can look identical to the original BLOCKED state. */
    private CompletionStage<Result<FailureReview>> afterReport(Origin origin, Location entry,
                                                                Result<Receipt> terminal, long expected) {
        return steps.read(entry).thenCompose(latest -> {
            if (latest.status() != Status.OK) return failure(latest);
            var current = latest.value();
            long revision = current.plan().revision();
            if (revision <= expected) return unresolved();
            if (history == null || current.step().state() != BLOCKED) {
                return completedFuture(ok(new FailureReview(current, origin.key(), origin.mark(), terminal,
                        current.step().state() != BLOCKED)));
            }
            return history.latest(new Query(session, UUID.randomUUID()), origin.plan(), origin.step(), revision,
                    origin.page(), origin.mark(), origin.key(), origin.revision()).thenCompose(progress -> {
                if (progress.status() != Status.OK || progress.value() <= expected || progress.value() > revision) {
                    return unresolved();
                }
                return completedFuture(ok(new FailureReview(current, origin.key(), origin.mark(), terminal,
                        progress.value() > expected + 1)));
            });
        });
    }

    /** Every earlier binding must have been rejected. Only the latest may have advanced Core.
     * A missing reply can be recovered by the original key and body only while still eligible. */
    private CompletionStage<Result<Boolean>> feedback(FailureEvidence evidence, PlanContext current,
                                                       boolean mayReport, boolean eligible) {
        var origin = evidence.origin();
        long previous = origin.revision() - 1;
        CompletionStage<Result<Boolean>> chain = completedFuture(ok(false));
        for (var binding : evidence.bindings()) {
            long expected = binding.body().expectedRevision();
            if (expected <= previous || expected > current.plan().revision()
                    || !binding.equals(request(current, expected, Fact.FAILED, origin.key()))) {
                return reject("原计划反馈归属不符，请核对原计划");
            }
            previous = expected;
            chain = chain.thenCompose(prior -> {
                if (prior.status() != Status.OK || prior.value()) return unresolved();
                var key = new OpKey(session.project(), Action.FEEDBACK, binding.id());
                boolean recover = mayReport && eligible && binding.equals(evidence.bindings().getLast());
                // Core arbitrates a missing, non-pending binding under its exact frozen key and
                // body. An outdated revision can only be rejected, never applied to a later step.
                var lookup = recover
                        ? steps.recover(binding.id(), binding.body(), () -> steps.send(binding.id(), binding.body()))
                        : commands.receipt(new Query(session, UUID.randomUUID()), key).thenApply(read ->
                                read.status() == Status.OK && key.equals(read.value().key())
                                        ? read.value().outcome() : PlanSteps.<Receipt>unknown());
                return lookup.thenCompose(result -> {
                    if (result.status() == Status.FAILED) return completedFuture(ok(false));
                    if (result.status() != Status.OK || !result.value().changed()
                            || !result.value().objects().equals(List.of(origin.step()))) return unresolved();
                    if (mayReport && !recover) {
                        return steps.lookup(binding.id(), origin.step()).thenCompose(verified ->
                                verified.equals(result) ? completedFuture(ok(true)) : unresolved());
                    }
                    return completedFuture(ok(true));
                });
            });
        }
        return chain;
    }

    private static boolean superseded(PlanContext current, long delta) {
        return switch (current.step().state()) {
            case DONE -> delta > 0;
            case RUNNING -> delta >= 2;
            // BLOCKED can be a read-time overlay. Require proof of a persisted change too.
            case BLOCKED -> delta > 0 && onlyPageMutable(current);
            case AWAITING_ACCEPTANCE -> delta >= 2 && onlyPageMutable(current);
            default -> false;
        };
    }

    /** DONE is irreversible. All transitive prerequisites were already DONE at admission.
     * A now-completed independent branch is not proof it was completed back then. */
    private static boolean onlyPageMutable(PlanContext current) {
        var required = new HashSet<UUID>();
        required.add(current.step().spec().id());
        for (var step : current.plan().ordered().reversed()) {
            var id = step.spec().id();
            if (!required.contains(id) || !id.equals(current.step().spec().id()) && step.state() != DONE) return false;
            for (var input : step.spec().inputs()) {
                if (input.predecessor() != null) required.add(input.predecessor());
            }
        }
        return required.size() == current.plan().ordered().size();
    }
}
