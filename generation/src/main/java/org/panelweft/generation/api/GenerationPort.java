package org.panelweft.generation.api;

import java.util.concurrent.CompletionStage;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.TaskId;
import org.panelweft.api.Unit;

public interface GenerationPort {
    CompletionStage<Result<TaskView>> status(Query query, TaskId task);
    CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt);
    CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed);
    CompletionStage<Result<Unit>> resume(Session session);
}
