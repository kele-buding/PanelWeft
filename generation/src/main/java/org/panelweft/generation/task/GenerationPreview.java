package org.panelweft.generation.task;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.Endpoint;
import org.panelweft.api.Link;
import org.panelweft.generation.plan.PlanContext;
import org.panelweft.api.Parameters;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.TaskId;
import org.panelweft.api.Use;
import org.panelweft.generation.provider.ProbeView;

/**
 * Frozen confirmation snapshot. It is not a task and creates no formal asset. Every exact Ref,
 * the final prompt, endpoint, parameters, configuration revision and verified capability
 * revision are retained so dispatch cannot drift to a later current version.
 */
public record GenerationPreview(
        TaskId taskId,
        UUID previewId,
        Session session,
        Ref shot,
        List<Link> selectedLinks,
        Ref originalFrame,
        String prompt,
        List<PromptSegment> promptSegments,
        String userPrompt,
        Endpoint endpoint,
        Parameters parameters,
        long settingRevision,
        long testedCapabilityRevision,
        String costNotice,
        ProbeView capability,
        PlanContext plan,
        Link source) {

    public GenerationPreview(TaskId taskId, UUID previewId, Session session, Ref shot,
                             List<Link> selectedLinks, Ref originalFrame, String prompt,
                             List<PromptSegment> promptSegments, String userPrompt, Endpoint endpoint,
                             Parameters parameters, long settingRevision, long testedCapabilityRevision,
                             String costNotice, ProbeView capability, PlanContext plan) {
        this(taskId, previewId, session, shot, selectedLinks, originalFrame, prompt, promptSegments,
                userPrompt, endpoint, parameters, settingRevision, testedCapabilityRevision,
                costNotice, capability, plan, plan == null
                        ? new Link(shot, Use.SOURCE, "shot", null, null, null) : plan.source());
    }

    public GenerationPreview(TaskId taskId, UUID previewId, Session session, Ref shot,
                             List<Link> selectedLinks, Ref originalFrame, String prompt,
                             List<PromptSegment> promptSegments, String userPrompt, Endpoint endpoint,
                             Parameters parameters, long settingRevision, long testedCapabilityRevision,
                             String costNotice, ProbeView capability) {
        this(taskId, previewId, session, shot, selectedLinks, originalFrame, prompt, promptSegments,
                userPrompt, endpoint, parameters, settingRevision, testedCapabilityRevision,
                costNotice, capability, null);
    }

    public GenerationPreview {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(previewId, "previewId");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(shot, "shot");
        if (source.use() != Use.SOURCE || !source.input().equals(shot) || source.position().isBlank()
                || source.sourceNovel() != null || plan != null && !source.equals(plan.source()))
            throw new IllegalArgumentException("invalid generation source");
        selectedLinks = List.copyOf(selectedLinks);
        promptSegments = List.copyOf(promptSegments);
        Objects.requireNonNull(prompt, "prompt");
        Objects.requireNonNull(userPrompt, "userPrompt");
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(parameters, "parameters");
        Objects.requireNonNull(costNotice, "costNotice");
        Objects.requireNonNull(capability, "capability");
        if (prompt.isBlank() || promptSegments.isEmpty()) {
            throw new IllegalArgumentException("empty preview");
        }
        if (settingRevision < 0 || testedCapabilityRevision < 0) {
            throw new IllegalArgumentException("invalid revision");
        }
    }

    @Override
    public String toString() {
        return "GenerationPreview[redacted]";
    }
}
