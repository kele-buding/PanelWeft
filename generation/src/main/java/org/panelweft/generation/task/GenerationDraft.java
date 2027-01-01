package org.panelweft.generation.task;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Link;
import org.panelweft.generation.plan.PlanContext;
import org.panelweft.api.Parameters;
import org.panelweft.api.Ref;
import org.panelweft.api.TaskId;

/**
 * User-editable preview input, not persisted. The TaskId is allocated once for this draft and
 * reused by a dashboard double click; editing the draft generates a new preview identity.
 */
public record GenerationDraft(TaskId taskId, List<Link> selectedLinks, Ref originalFrame,
                              String userPrompt, Parameters parameters, UUID endpointId, PlanContext plan,
                              Link source) {
    public GenerationDraft(TaskId taskId, List<Link> selectedLinks, Ref originalFrame,
                           String userPrompt, Parameters parameters, UUID endpointId, PlanContext plan) {
        this(taskId, selectedLinks, originalFrame, userPrompt, parameters, endpointId, plan,
                plan == null ? null : plan.source());
    }

    public GenerationDraft(TaskId taskId, List<Link> selectedLinks, Ref originalFrame,
                           String userPrompt, Parameters parameters, UUID endpointId) {
        this(taskId, selectedLinks, originalFrame, userPrompt, parameters, endpointId, null);
    }

    public GenerationDraft {
        Objects.requireNonNull(taskId, "taskId");
        selectedLinks = List.copyOf(selectedLinks);
        Objects.requireNonNull(userPrompt, "userPrompt");
        Objects.requireNonNull(parameters, "parameters");
        Objects.requireNonNull(endpointId, "endpointId");
    }
}
