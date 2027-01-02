package org.panelweft.generation.store;

import java.util.Objects;
import java.util.Set;

import org.panelweft.api.Ref;
import org.panelweft.api.TaskId;
import org.panelweft.api.Use;

/** One exact input version frozen with a generation confirmation. */
public record TaskInputRecord(TaskId taskId, int ordinal, Ref input, Use useKind,
                              String position, String note) {

    private static final Set<Use> ALLOWED = Set.of(Use.SOURCE, Use.CHARACTER, Use.SCENE, Use.PROP);

    public TaskInputRecord {
        Objects.requireNonNull(taskId, "taskId");
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(useKind, "useKind");
        Objects.requireNonNull(position, "position");
        if (ordinal <= 0) {
            throw new IllegalArgumentException("invalid ordinal");
        }
        if (!ALLOWED.contains(useKind)) {
            throw new IllegalArgumentException("unsupported generation input use");
        }
        if (position.isBlank()) {
            throw new IllegalArgumentException("position cannot be blank");
        }
    }
}
