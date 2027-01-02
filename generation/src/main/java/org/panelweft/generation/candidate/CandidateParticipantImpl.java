package org.panelweft.generation.candidate;

import java.time.Clock;
import java.util.Objects;
import java.util.function.BiPredicate;

import org.panelweft.api.Access;
import org.panelweft.api.Adoption;
import org.panelweft.api.CandidateCommand;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Cleanup;
import org.panelweft.api.Code;
import org.panelweft.api.Incoming;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.TaskRecord;

/**
 * B's side of the Core candidate transaction. attach and the later lock/link callbacks run
 * synchronously inside the app's project transaction; this class never opens another transaction
 * and never waits on a future.
 */
public final class CandidateParticipantImpl
        implements org.panelweft.generation.spi.CandidateParticipant {
    private final GenerationRepository repository;
    private final CandidateViewAssembler views;
    private final Clock clock;
    private final BiPredicate<ResourceId, String> matchesImage;

    public CandidateParticipantImpl(GenerationRepository repository) {
        this(repository, Clock.systemUTC());
    }

    public CandidateParticipantImpl(GenerationRepository repository, Clock clock) {
        this(repository, clock, null);
    }

    public CandidateParticipantImpl(GenerationRepository repository, Clock clock,
                                    BiPredicate<ResourceId, String> matchesImage) {
        this.matchesImage = matchesImage;
        this.repository = Objects.requireNonNull(repository, "repository");
        this.views = new CandidateViewAssembler(repository);
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @Override
    public Result<Unit> attach(Write write, Incoming item) {
        if (write == null || item == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "候选登记请求不完整");
        }
        try {
            if (write.confirmed() != null || write.submitted() != null || write.step() != null) {
                return CandidateResults.failed(Code.INVALID_ARGUMENT,
                        "候选登记不是带附加证据的写入");
            }
            CandidateRecord candidate = repository.findCandidate(write.session(), item.candidate());
            if (candidate == null) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选不存在或不属于当前项目");
            }
            if (candidate.state() != CandidateRecord.State.RETAIN_PENDING) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选不在待登记状态");
            }
            if (!Objects.equals(candidate.retainOperationId(), write.id())) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选登记操作号不匹配");
            }
            if (!candidate.taskId().equals(item.task())
                    || candidate.attemptNo() != item.attempt()
                    || candidate.ordinal() != item.ordinal()
                    || !Objects.equals(candidate.resourceId(), item.image())
                    || !Objects.equals(candidate.preparationId(), item.preparation())) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选身份、资源或准备占用不匹配");
            }
            if (candidate.access() != Access.AVAILABLE) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选原图当前不可读");
            }
            if (matchesImage != null && !matchesImage.test(item.image(), candidate.downloadedSha256())) {
                return CandidateResults.failed(Code.RESOURCE_UNREADABLE, "准备的原图与已保存的响应摘要不一致");
            }
            AttemptRecord attempt = repository.findAttempt(write.session(), item.task(),
                    item.attempt());
            if (attempt == null) {
                return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选任务尝试缺失");
            }
            if (attempt.phase() != AttemptRecord.Phase.DELIVERING
                    || attempt.deliveryState() != AttemptRecord.DeliveryState.READY) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选登记时任务尝试已结束或原图尚未准备就绪");
            }
            if (repository.preparationUsedByOtherCandidate(write.session(), item.candidate(),
                    item.preparation())) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "本次准备占用已关联其他候选");
            }
            Result<org.panelweft.api.CandidateView> view = views.assemble(write.session(),
                    candidate);
            if (view.status() != org.panelweft.api.Status.OK) {
                return CandidateResults.copyFailure(view);
            }
            TaskRecord task = repository.findTask(write.session(), item.task());
            if (task == null || task.currentAttemptNo() != item.attempt()
                    || task.state() != TaskState.RUNNING) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选登记时任务已取消、结束或已切换尝试");
            }
            // Landing and retain are separate transactions. Recheck the exact confirmed
            // intent and successful call here, before publishing any B-side changes.
            if (!repository.hasSuccessfulResponseEvidence(write.session(), item.task(),
                    item.attempt())) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选没有可信的生成成功证据");
            }
            java.time.Instant now = clock.instant();
            if (!repository.markCandidateAvailable(write.session(), item.candidate(),
                    write.id(), now, "候选已登记，可预览与采用")) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选登记状态已变化");
            }
            if (!repository.updateDelivery(write.session(), item.task(), item.attempt(),
                    attempt.phase(), AttemptRecord.Phase.CLOSED,
                    AttemptRecord.DeliveryState.READY, now, null, "候选已登记")) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选登记时任务尝试无法收尾");
            }
            if (!repository.markTaskSucceeded(write.session(), item.task(), task.state(),
                    now, 1, 100, "候选已登记")) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选登记时任务无法完成");
            }
            // Only remote tasks own download records. V1/V2 local projects have no such table.
            if (task.endpoint().mode() == org.panelweft.api.Mode.REAL)
                repository.retireDownloadQuery(write.session(), item.candidate());
            return CandidateResults.ok(Unit.DONE);
        } catch (RuntimeException failure) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选登记核对失败");
        }
    }

    @Override
    public Result<Unit> lock(Write write, CandidateCommand expected) {
        if (write == null || expected == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "候选采用请求不完整");
        }
        if (!(expected instanceof Adoption adoption)) {
            return CandidateResults.failed(Code.STATE_CONFLICT,
                    "首版只允许候选采用，不允许候选清理");
        }
        try {
            if (write.submitted() != null) {
                return CandidateResults.failed(Code.INVALID_ARGUMENT,
                        "候选采用不是草稿提交");
            }
            var selected = adoption.selected();
            var source = selected.source();
            CandidateRecord candidate = repository.findCandidate(write.session(),
                    source.candidate());
            if (candidate == null) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选不存在或不属于当前项目");
            }
            if (candidate.state() != CandidateRecord.State.AVAILABLE) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选当前状态不可采用");
            }
            TaskRecord task = repository.findTask(write.session(), candidate.taskId());
            AttemptRecord attempt = repository.findAttempt(write.session(), candidate.taskId(), candidate.attemptNo());
            if (task == null || task.state() != TaskState.SUCCEEDED
                    || task.currentAttemptNo() != candidate.attemptNo()
                    || attempt == null || attempt.phase() != AttemptRecord.Phase.CLOSED
                    || attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED
                    || attempt.deliveryState() != AttemptRecord.DeliveryState.READY
                    || !Objects.equals(task.planId(), attempt.planId())
                    || !Objects.equals(task.planStepId(), attempt.planStepId())
                    || !Objects.equals(task.planStepId(), write.step())) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选任务、尝试或计划步骤已变化");
            }
            if (candidate.revision() != selected.revision()) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选修订已变化，请重新预览");
            }
            if (candidate.resourceId() == null || candidate.access() != Access.AVAILABLE
                    || !candidate.resourceId().equals(selected.image())) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选原图不可用或与选中的原图不一致");
            }
            Result<org.panelweft.api.CandidateView> view = views.assemble(write.session(),
                    candidate);
            if (view.status() != org.panelweft.api.Status.OK) {
                return CandidateResults.copyFailure(view);
            }
            if (!view.value().equals(selected)) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选生成来源已变化，必须重新预览");
            }
            if (matchesImage != null
                    && !matchesImage.test(candidate.resourceId(), candidate.downloadedSha256())) {
                return CandidateResults.failed(Code.RESOURCE_UNREADABLE,
                        "准备的原图与已保存的响应摘要不一致");
            }
            if (!repository.lockCandidateAdoption(write.session(), candidate.candidateId(),
                    candidate.revision(), write.id())) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选修订或采用状态已变化");
            }
            return CandidateResults.ok(Unit.DONE);
        } catch (RuntimeException failure) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选采用核对失败");
        }
    }

    @Override
    public Result<Unit> link(Write write, CandidateId candidate, Ref frame) {
        if (write == null || candidate == null || frame == null) {
            return CandidateResults.failed(Code.INVALID_ARGUMENT, "候选采用关联请求不完整");
        }
        try {
            if (!repository.linkCandidateAdoption(write.session(), candidate, write.id(), frame,
                    clock.instant(), "候选已采用")) {
                return CandidateResults.failed(Code.STATE_CONFLICT,
                        "候选采用关联失败或状态已变化");
            }
            return CandidateResults.ok(Unit.DONE);
        } catch (RuntimeException failure) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选采用关联失败");
        }
    }

    @Override
    public Result<Unit> markCleaned(Write write, Cleanup item) {
        return CandidateResults.failed(Code.STATE_CONFLICT, "首版不提供候选清理");
    }
}
