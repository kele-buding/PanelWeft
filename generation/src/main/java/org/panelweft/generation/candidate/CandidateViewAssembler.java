package org.panelweft.generation.candidate;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.panelweft.api.CandidateView;
import org.panelweft.api.Code;
import org.panelweft.api.GenerationSource;
import org.panelweft.api.Link;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.CandidateRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.TaskInputRecord;
import org.panelweft.generation.store.TaskRecord;

/**
 * Builds the frozen candidate preview from B's own immutable task snapshot. It never queries
 * current asset versions and never writes a formal frame.
 */
public final class CandidateViewAssembler {
    private final GenerationRepository repository;

    public CandidateViewAssembler(GenerationRepository repository) {
        this.repository = Objects.requireNonNull(repository, "repository");
    }

    public Result<CandidateView> assemble(Session session, CandidateRecord candidate) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(candidate, "candidate");
        if (candidate.resourceId() == null) {
            return CandidateResults.failed(Code.STATE_CONFLICT, "候选尚未登记可读原图");
        }
        TaskRecord task = repository.findTask(session, candidate.taskId());
        AttemptRecord attempt = repository.findAttempt(session, candidate.taskId(),
                candidate.attemptNo());
        List<TaskInputRecord> storedInputs = repository.findInputs(session, candidate.taskId());
        if (task == null || attempt == null || storedInputs.isEmpty()) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选来源不完整");
        }
        TaskInputRecord first = storedInputs.getFirst();
        if (first.useKind() != org.panelweft.api.Use.SOURCE
                || (task.planId() == null && !first.position().equals("shot"))
                || !first.input().equals(task.shot())) {
            return CandidateResults.failed(Code.PERSISTENCE_ERROR, "候选来源分镜不一致");
        }
        List<Link> inputs = new ArrayList<>(storedInputs.size());
        for (TaskInputRecord input : storedInputs) {
            inputs.add(new Link(input.input(), input.useKind(), input.position(), input.note(),
                    null, null));
        }
        GenerationSource source = new GenerationSource(task.taskId(), candidate.attemptNo(),
                candidate.candidateId(), task.endpoint(), task.shot(), inputs,
                task.originalFrame(), task.prompt(), task.parameters(), task.confirmedAt());
        return CandidateResults.ok(new CandidateView(source, candidate.resourceId(),
                candidate.revision()));
    }
}
