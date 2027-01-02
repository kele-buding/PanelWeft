package org.panelweft.generation.plan;

import java.util.List;
import org.panelweft.api.*;
import org.panelweft.ui.Location;

/** The exact Core snapshot shown to the user. An outstanding local STARTED may precede Step.task. */
public record PlanContext(Location entry, Plan plan, Step step, Detail target,
                          List<Link> inputs, TaskId task) {
    public PlanContext { inputs = List.copyOf(inputs); }

    @Override public String toString() { return "PlanContext[redacted]"; }

    public Link source() {
        return inputs.stream().filter(link -> link.use() == Use.SOURCE).findFirst().orElseThrow();
    }

    public Ref shot() { return source().input(); }
    public Ref originalFrame() { return step.spec().base(); }

    public List<Link> selectedLinks() {
        return inputs.stream().filter(link -> link.use() != Use.SOURCE)
                .sorted(java.util.Comparator.comparingInt(link -> link.use() == Use.CHARACTER ? 0 : link.use() == Use.SCENE ? 1 : 2))
                .toList();
    }

    public boolean canGenerate() {
        return task == null && step.spec().work() == Work.GENERATE && step.state() == StepState.READY;
    }

    public List<SlotChange> changes() {
        var changes = new java.util.ArrayList<SlotChange>();
        for (int i = 0; i < inputs.size(); i++) {
            var old = target.effective().get(i);
            var next = inputs.get(i).input();
            if (!old.input().equals(next)) {
                changes.add(new SlotChange(Position.valueOf(old.position()), old.input(), next));
            }
        }
        return List.copyOf(changes);
    }
}
