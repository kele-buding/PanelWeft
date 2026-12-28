package org.panelweft.generation.candidate;

import java.util.Objects;

import org.panelweft.api.Access;
import org.panelweft.api.CandidateCommand;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Cleanup;
import org.panelweft.api.Code;
import org.panelweft.api.Incoming;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;

/**
 * B's side of the Core candidate transaction. attach and the later lock/link callbacks run
 * synchronously inside the app's project transaction; this class never opens another transaction
 * and never waits on a future.
 */
public final class CandidateParticipantImpl
        implements org.panelweft.generation.spi.CandidateParticipant {
    private final GenerationRepository repository;
    private final CandidateViewAssembler views;

    public CandidateParticipantImpl(GenerationRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
        this.views = new CandidateViewAssembler(repository);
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
            AttemptRecord attempt = repository.findAttempt(write.session(), item.task(),
                    item.attempt());
            if (attempt == null) {
                return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选任务尝试缺失");
            }
            if (attempt.remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED) {
                return CandidateResults.failed(Code.STATE_CONFLICT, "候选没有可信的生成成功证据");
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
            // The candidate row already exists with its preallocated identity. attach only
            // verifies it inside Core's transaction; the B workflow marks AVAILABLE after OK.
            return CandidateResults.ok(Unit.DONE);
        } catch (RuntimeException failure) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选登记核对失败");
        }
    }

    @Override
    public Result<Unit> lock(Write write, CandidateCommand expected) {
        // B-S3-02 supplies the real adoption lock. Until then deny adoption.
        return CandidateResults.failed(Code.STATE_CONFLICT, "候选采用锁定尚未接入");
    }

    @Override
    public Result<Unit> link(Write write, CandidateId candidate, Ref frame) {
        // B-S3-03 supplies the formal adoption link. Until then do not write an association.
        return CandidateResults.failed(Code.STATE_CONFLICT, "候选采用关联尚未接入");
    }

    @Override
    public Result<Unit> markCleaned(Write write, Cleanup item) {
        return CandidateResults.failed(Code.STATE_CONFLICT, "首版不提供候选清理");
    }
}
