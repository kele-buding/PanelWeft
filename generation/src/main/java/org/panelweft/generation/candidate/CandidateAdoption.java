package org.panelweft.generation.candidate;

import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import org.panelweft.api.*;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.ui.ReceiptDelivery;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.generation.candidate.CandidateResults.*;

/**
 * Share one instance across all views of a project session. The local guard covers the interval before
 * Core has accepted the command. After acceptance ProjectService.pending owns restart discovery.
 * No query, retry of an acknowledgement or reconciliation submits an adoption.
 */
public final class CandidateAdoption {
    public record Comparison(Ref original, Ref current, boolean target, String name,
                             String before, String now, String state, boolean blocked) {}

    public record Review(Session session, CandidateView view, CandidateRecord row, List<Comparison> comparisons,
                         UUID plan, UUID step, OpKey pending, String blocked) {
        public Review { comparisons = List.copyOf(comparisons); }
        public Ref adopted() {
            return row.adoptedAssetId() == null ? null : new Ref(row.adoptedAssetId(), row.adoptedVersionId());
        }
    }

    private record Selection(CandidateView view, CandidateRecord row, UUID plan, UUID step) {}
    private record Submission(OpKey key, Adoption command) {}

    /** Keep the exact immutable command for a possible CHECK, without leaking creative content in logs. */
    public static final class Delivery {
        private final Review review;
        private final Submission submission;
        private final Result<Receipt> outcome;
        private final List<Comparison> comparisons;
        private volatile boolean acknowledged;

        private Delivery(Review review, Submission submission, Result<Receipt> outcome, List<Comparison> comparisons) {
            this.review = review;
            this.submission = submission;
            this.outcome = outcome;
            this.comparisons = comparisons;
        }

        public OpKey key() { return submission == null ? null : submission.key(); }
        public Result<Receipt> outcome() { return outcome; }
        public List<Comparison> comparisons() { return comparisons; }

        public boolean canReconfirm() {
            if (outcome.status() != Status.CHECK || submission == null || submission.command() == null
                    || comparisons.isEmpty() || comparisons.stream().anyMatch(Comparison::blocked)) return false;
            var problem = outcome.problem();
            if (problem.evidence() == null || !key().id().equals(problem.evidence().prior())
                    || problem.code() != Code.VERSION_CONFLICT && problem.code() != Code.DUPLICATE_NAME) return false;
            var source = submission.command().selected().source();
            Set<AssetId> ids = new HashSet<>();
            source.inputs().forEach(link -> ids.add(link.input().asset()));
            if (source.originalFrame() != null) ids.add(source.originalFrame().asset());
            return problem.differences().stream().allMatch(change -> change.current() != null
                    && ids.contains(change.seen().asset()) && change.current().asset().equals(change.seen().asset()));
        }
    }

    private final Session session;
    private final GenerationRepository repository;
    private final ProjectTxSupport transactions;
    private final AssetCommandService commands;
    private final ResourceService resources;
    private final CandidateService candidates;
    private final ProjectService projects;
    private final AdoptionComparisons comparisons;
    private final CandidateWorkflow workflow;
    private final Set<CandidateId> busy = ConcurrentHashMap.newKeySet();
    private final Map<CandidateId, Submission> pending = new ConcurrentHashMap<>();

    public CandidateAdoption(Session session, GenerationRepository repository, ProjectTxSupport transactions,
                             AssetQueryService assets, AssetCommandService commands, ResourceService resources,
                             CandidateService candidates, ProjectService projects) {
        this.session = Objects.requireNonNull(session);
        this.repository = Objects.requireNonNull(repository);
        this.transactions = Objects.requireNonNull(transactions);
        this.commands = Objects.requireNonNull(commands);
        this.resources = Objects.requireNonNull(resources);
        this.candidates = Objects.requireNonNull(candidates);
        this.projects = Objects.requireNonNull(projects);
        this.comparisons = new AdoptionComparisons(Objects.requireNonNull(assets), session);
        this.workflow = new CandidateWorkflow(repository, transactions, candidates, Clock.systemUTC());
    }

    private Query query() { return new Query(session, UUID.randomUUID()); }

    private Result<Selection> selection(CandidateId id) {
        var row = repository.findCandidate(session, id);
        if (row == null) return failed(Code.INVALID_ARGUMENT, "找不到当前项目中的候选");
        var view = new CandidateViewAssembler(repository).assemble(session, row);
        if (view.status() != Status.OK) return copyFailure(view);
        var task = repository.findTask(session, row.taskId());
        return ok(new Selection(view.value(), row, task.planId(), task.planStepId()));
    }

    public CompletionStage<Result<Review>> review(CandidateId id) {
        return completedFuture(id).thenCompose(key -> transactions.read(session, () -> selection(key)))
                .thenCompose(read -> {
                    if (read.status() != Status.OK) return completedFuture(CandidateResults.<Review>copyFailure(read));
                    var selected = read.value();
                    return projects.pending(Optional.of(session)).thenCompose(index -> {
                        if (index.status() != Status.OK) return completedFuture(CandidateResults.<Review>copyFailure(index));
                        Submission local = pending.get(id);
                        OpKey key = local == null ? null : local.key();
                        for (var item : index.value()) {
                            if (item.key().action() != Action.ADOPT || !id.equals(item.candidate())) continue;
                            if (!session.project().equals(item.key().project())
                                    || !selected.row().taskId().value().equals(item.subject())) {
                                return completedFuture(CandidateResults.<Review>failed(Code.STATE_CONFLICT,
                                        "采用记录与生成任务不一致，请先核对项目记录"));
                            }
                            if (key == null) key = item.key();
                        }
                        return inspect(selected, key);
                    });
                }).exceptionally(error -> failed(Code.PERSISTENCE_ERROR, "候选核对暂时失败，请重新读取"));
    }

    private CompletionStage<Result<Review>> inspect(Selection selected, OpKey key) {
        var view = selected.view();
        return comparisons.inspect(view.source()).thenCompose(rows ->
                resources.inspect(query(), view.image()).thenApply(image -> {
                    String reason = null;
                    if (key != null) reason = "请先核对原采用操作";
                    else if (selected.row().state() != CandidateRecord.State.AVAILABLE) {
                        reason = switch (selected.row().state()) {
                            case ADOPTED -> "已采用，请查看正式画格";
                            case REJECTED -> "已标记不采用，原图和来源已保留";
                            default -> "候选尚不可用，请先核对任务";
                        };
                    } else if (image.status() != Status.OK || !view.image().equals(image.value().id())
                            || image.value().access() != Access.AVAILABLE) {
                        reason = "候选原图缺失、损坏或无法读取，请检查资源后重试";
                    } else {
                        for (var row : rows) if (row.blocked()) {
                            reason = row.name() + " · " + row.state() + "，请先处理再采用";
                            break;
                        }
                    }
                    return ok(new Review(session, view, selected.row(), rows, selected.plan(), selected.step(), key, reason));
                }));
    }

    /** First confirmation always uses actual generation inputs. Only a Core CHECK can change observations. */
    public CompletionStage<Delivery> adopt(Review review, String name, String changeNote) {
        if (name == null || name.isBlank()) return declined(review, "请填写正式画格名称");
        var source = review.view().source();
        var command = new Adoption(review.view(), name, source.originalFrame(),
                source.inputs().stream().map(Link::input).toList(), "采用生成候选", changeNote);
        return submit(review, command, null);
    }

    /** Call only on another explicit user confirmation of the displayed immutable CHECK. */
    public CompletionStage<Delivery> reconfirm(Delivery prior) {
        if (!prior.acknowledged || !prior.canReconfirm()) return declined(prior.review, "请先核对并确认原结果");
        var command = prior.submission.command();
        var problem = prior.outcome.problem();
        var source = command.selected().source();
        Map<AssetId, Ref> changed = new HashMap<>();
        for (var difference : problem.differences()) changed.put(difference.seen().asset(), difference.current());
        Ref original = source.originalFrame();
        var expected = original == null ? null : changed.getOrDefault(original.asset(), original);
        var inputs = source.inputs().stream().map(Link::input)
                .map(ref -> changed.getOrDefault(ref.asset(), ref)).toList();
        var next = new Adoption(command.selected(), command.name(), expected, inputs,
                command.sourceNote(), command.changeNote());
        return submit(prior.review, next, problem.evidence());
    }

    private CompletionStage<Delivery> submit(Review review, Adoption command, Evidence evidence) {
        if (!session.equals(review.session())) return declined(review, "项目已切换，请重新打开候选");
        if (review.blocked() != null && evidence == null) return declined(review, review.blocked());
        var id = review.view().source().candidate();
        if (!busy.add(id)) return declined(review, "正在处理此候选，请勿重复提交");
        return review(id).thenCompose(fresh -> {
            if (fresh.status() != Status.OK) return declined(review, fresh.problem().message());
            var current = fresh.value();
            if (current.blocked() != null) return declined(current, current.blocked());
            if (!current.view().equals(command.selected()) || !Objects.equals(current.plan(), review.plan())
                    || !Objects.equals(current.step(), review.step())) {
                return declined(current, "候选修订、来源或计划已变化，请重新核对");
            }
            var write = new Write(session, new OperationId(UUID.randomUUID()), evidence, null, current.step());
            var submission = new Submission(new OpKey(session.project(), Action.ADOPT, write.id()), command);
            pending.put(id, submission);
            return completedFuture(write).thenCompose(request -> candidates.adopt(request, command))
                    .thenCompose(reply -> verify(current, submission, reply))
                    .exceptionally(error -> unresolved(current, submission));
        }).whenComplete((result, error) -> busy.remove(id)).toCompletableFuture().minimalCompletionStage();
    }

    /** Resolve the key from this session or Core's project-scoped ADOPT index. Never trust a caller-supplied id. */
    public CompletionStage<Delivery> reconcile(Review review) {
        if (!session.equals(review.session())) return declined(review, "项目已切换，请重新打开候选");
        var id = review.view().source().candidate();
        return review(id).thenCompose(fresh -> {
            if (fresh.status() != Status.OK) return declined(review, fresh.problem().message());
            var current = fresh.value();
            var key = current.pending();
            if (key == null || review.pending() != null && !review.pending().equals(key)) {
                return declined(current, "未找到匹配的待核对操作，请重新读取候选");
            }
            var local = pending.get(id);
            var original = local != null && key.equals(local.key()) ? local : new Submission(key, null);
            return completedFuture(key).thenCompose(k -> commands.receipt(query(), k))
                    .thenCompose(found -> found.status() == Status.OK && key.equals(found.value().key())
                            ? verify(current, original, found.value().outcome())
                            : completedFuture(unresolved(current, original)))
                    .exceptionally(error -> unresolved(current, original));
        });
    }

    private CompletionStage<Delivery> verify(Review review, Submission original, Result<Receipt> reply) {
        if (reply == null || reply.status() == Status.UNKNOWN) return completedFuture(unresolved(review, original));
        if (reply.status() == Status.CHECK) {
            return comparisons.check(review.view().source(), reply.problem())
                    .thenApply(rows -> new Delivery(review, original, reply, rows));
        }
        if (reply.status() == Status.FAILED) {
            return completedFuture(new Delivery(review, original, reply, review.comparisons()));
        }
        var receipt = reply.value();
        var id = review.view().source().candidate();
        if (!original.key().equals(receipt.key()) || !receipt.objects().equals(List.of(id.value()))
                || receipt.versions().size() != 1) return completedFuture(unresolved(review, original));
        var frame = receipt.versions().getFirst().saved();
        return transactions.read(session, () -> {
            var row = repository.findCandidate(session, id);
            if (row == null || row.state() != CandidateRecord.State.ADOPTED
                    || !original.key().id().equals(row.adoptOperationId())
                    || !frame.asset().equals(row.adoptedAssetId()) || !frame.version().equals(row.adoptedVersionId())) {
                return unresolved(review, original);
            }
            return new Delivery(review, original, reply, List.of());
        });
    }

    /** Invoke after the visible owner has displayed the terminal status and bound the saved version. */
    public CompletionStage<Boolean> acknowledge(Delivery delivery) {
        if (!session.equals(delivery.review.session()) || delivery.outcome.status() == Status.UNKNOWN) {
            return completedFuture(false);
        }
        if (delivery.key() == null || delivery.acknowledged) return completedFuture(true);
        return completedFuture(delivery).thenCompose(item -> ReceiptDelivery.confirmDisplayed(projects, commands,
                Optional.of(session), item.key(), item.outcome())).thenApply(done -> {
            if (done) {
                pending.remove(delivery.review.view().source().candidate(), delivery.submission);
                delivery.acknowledged = true;
            }
            return done;
        }).exceptionally(error -> false).toCompletableFuture().minimalCompletionStage();
    }

    /** Only change the review mark. A pending adoption may still be using the original. */
    public CompletionStage<Result<CandidateView>> reject(Review review) {
        var id = review.view().source().candidate();
        if (!session.equals(review.session()) || !busy.add(id)) {
            return completedFuture(failed(Code.STATE_CONFLICT, "会话已变化或正在处理候选"));
        }
        return review(id).thenCompose(fresh -> {
            if (fresh.status() != Status.OK) return completedFuture(CandidateResults.<CandidateView>copyFailure(fresh));
            if (fresh.value().pending() != null || !fresh.value().view().equals(review.view())) {
                return completedFuture(CandidateResults.<CandidateView>failed(Code.STATE_CONFLICT,
                        "候选已变化或有未决采用，请先核对"));
            }
            return workflow.reject(session, id, review.view().revision());
        }).whenComplete((result, error) -> busy.remove(id)).toCompletableFuture().minimalCompletionStage();
    }

    private static CompletionStage<Delivery> declined(Review review, String message) {
        return completedFuture(new Delivery(review, null, failed(Code.STATE_CONFLICT, message), review.comparisons()));
    }

    private static Delivery unresolved(Review review, Submission submission) {
        return new Delivery(review, submission, unknown("采用结果尚未确认，请按原操作核对，切勿重新生成"), List.of());
    }
}
