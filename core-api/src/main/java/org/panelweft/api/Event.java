package org.panelweft.api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

public record Event(UUID id, Session session, Topic topic, Instant time, OpKey cause,
                    Ref version, UUID subject, TaskId task, CandidateId candidate) {
    public Event {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(time, "time");
        if (cause != null && !session.project().equals(cause.project())) {
            throw new IllegalArgumentException("wrong project");
        }
        switch (topic) {
            case VERSION_CREATED, CURRENT_CHANGED, LINKS_CHANGED -> Objects.requireNonNull(version, "version");
            case ASSET_STATE_CHANGED -> {
                Objects.requireNonNull(version, "version");
                if (cause == null || cause.action() != Action.SET_ACTIVE) {
                    throw new IllegalArgumentException("missing asset state change identity");
                }
            }
            case ISSUES_CHANGED -> {
                Objects.requireNonNull(version, "version");
                Objects.requireNonNull(subject, "issue");
            }
            case STEP_CHANGED -> Objects.requireNonNull(subject, "step");
            case TASK_CHANGED -> Objects.requireNonNull(task, "task");
            case CANDIDATE_CHANGED -> {
                Objects.requireNonNull(task, "task");
                Objects.requireNonNull(candidate, "candidate");
            }
            case ORDER_CHANGED -> {
                if (!session.project().value().equals(subject)) {
                    throw new IllegalArgumentException("order must identify this project");
                }
            }
            case PROJECT_OPENED, PROJECT_CLOSED -> { /* session is sufficient */ }
        }
    }
}
