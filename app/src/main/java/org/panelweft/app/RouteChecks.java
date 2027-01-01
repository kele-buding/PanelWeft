package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import org.panelweft.api.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Validate exact identities before taking focus away from the caller. Never open a substitute version. */
final class RouteChecks {
    private RouteChecks() {}

    static CompletionStage<Code> check(ProjectRuntime runtime, Location at) {
        return check(runtime, at, null);
    }

    static CompletionStage<Code> check(ProjectRuntime runtime, Location at, Long revision) {
        if (at.session() == null || !runtime.session().equals(Optional.of(at.session()))) {
            return completedFuture(Code.SESSION_INVALID);
        }
        if (!validFields(at)) return completedFuture(Code.INVALID_ARGUMENT);
        var query = new Query(at.session(), UUID.randomUUID());
        CompletionStage<Code> checks = completedFuture(null);
        if (at.task() != null && at.plan() == null) checks = checks.thenCompose(ignored -> {
            var port = runtime.generation();
            if (port.isEmpty()) return completedFuture(Code.PROVIDER_UNAVAILABLE);
            return port.get().status(query, at.task()).thenApply(reply -> {
                if (reply.status() != Status.OK) return reply.problem().code();
                return at.task().equals(reply.value().task()) ? null : Code.STATE_CONFLICT;
            });
        });
        if (at.draft() != null && at.plan() == null) checks = checks.thenCompose(code -> code == null
                ? runtime.drafts().read(query, at.draft()).thenApply(draft -> {
                    if (draft.status() != Status.OK) return draft.problem().code();
                    if (draft.value().isEmpty()) return Code.STATE_CONFLICT;
                    var head = draft.value().get().head();
                    if (!head.id().equals(at.draft())
                            || (at.view() == View.PAGE) != (head.kind() == Kind.PAGE)
                            || at.asset() != null && (head.base() == null || !head.base().asset().equals(at.asset()))
                            || at.exact() != null && !at.exact().equals(head.base())) return Code.STATE_CONFLICT;
                    return null;
                })
                : completedFuture(code));
        if (at.exact() == null && at.asset() != null) checks = checks.thenCompose(code -> code == null
                ? runtime.queries().summary(query, at.asset()).thenApply(row -> {
                    if (row.status() != Status.OK) return row.problem().code();
                    if (!at.asset().equals(row.value().id()) || at.view() == View.PAGE && row.value().kind() != Kind.PAGE)
                        return Code.ILLEGAL_REFERENCE;
                    return null;
                }) : completedFuture(code));
        if (at.exact() != null) {
            var refs = new HashSet<Ref>();
            refs.add(at.exact());
            if (at.compareWith() != null) refs.add(at.compareWith());
            checks = checks.thenCompose(code -> code == null ? runtime.display().captions(query, refs).thenApply(reply -> {
                if (reply.status() != Status.OK) return reply.problem().code();
                if (reply.value().size() != refs.size()) return Code.VERSION_MISSING;
                Kind kind = reply.value().get(at.exact()).kind();
                if (at.view() == View.GENERATE && kind != Kind.SHOT || at.view() == View.PAGE && kind != Kind.PAGE
                        || at.view() == View.FRAME && kind != Kind.FRAME) return Code.ILLEGAL_REFERENCE;
                return null;
            }) : completedFuture(code));
        }
        if (at.position() != null || at.linkPosition() != null) {
            if (at.exact() == null) return completedFuture(Code.ILLEGAL_REFERENCE);
            checks = checks.thenCompose(code -> code == null ? runtime.queries().detail(query, at.exact()).thenApply(reply -> {
                if (reply.status() != Status.OK) return reply.problem().code();
                var data = reply.value();
                if (at.position() != null && (!(data.content() instanceof PageLayout page)
                        || page.slots().stream().noneMatch(slot -> slot.position() == at.position()))) return Code.ILLEGAL_REFERENCE;
                if (at.linkPosition() != null && data.effective().stream()
                        .noneMatch(link -> link.position().equals(at.linkPosition()))) return Code.ILLEGAL_REFERENCE;
                return null;
            }) : completedFuture(code));
        }
        if (at.plan() != null) checks = checks.thenCompose(code -> code == null
                ? planned(runtime, query, at, revision) : completedFuture(code));
        if (at.candidate() != null) checks = checks.thenCompose(code -> code == null
                ? candidate(runtime, at) : completedFuture(code));
        return checks.thenApply(code -> runtime.session().equals(Optional.of(at.session())) ? code : Code.SESSION_INVALID)
                .exceptionally(error -> Code.PERSISTENCE_ERROR);
    }

    private static boolean validFields(Location at) {
        if ((at.view() == View.CANDIDATE) != (at.candidate() != null)) return false;
        if (at.task() != null && at.view() != View.TASK && at.view() != View.CANDIDATE) return false;
        return switch (at.view()) {
            case TASK, CANDIDATE -> at.asset() == null && at.exact() == null && at.draft() == null
                    && at.position() == null && at.linkPosition() == null && at.compareWith() == null;
            case GENERATE, FRAME -> at.exact() != null && at.compareWith() == null && at.draft() == null
                    && at.position() == null && (at.view() == View.GENERATE ? at.linkPosition() == null : at.plan() == null);
            case PAGE -> at.compareWith() == null && at.linkPosition() == null
                    && (at.plan() == null || at.exact() != null && at.step() != null && at.draft() == null);
            default -> true;
        };
    }

    private static CompletionStage<Code> candidate(ProjectRuntime runtime, Location at) {
        // GenerationPort has no candidate lookup. Other providers still check ownership on display.
        var module = runtime.localGeneration();
        if (module.isEmpty()) return completedFuture(null);
        return module.get().execute(at.session(), local -> local.view(at.candidate())).thenApply(result -> {
            if (result.status() != Status.OK) return result.problem().code();
            var source = result.value().source();
            return at.task().equals(source.task()) && at.candidate().equals(source.candidate())
                    ? null : Code.STATE_CONFLICT;
        });
    }

    private static CompletionStage<Code> planned(ProjectRuntime runtime, Query query, Location at, Long revision) {
        if (at.view() == View.PLAN && at.task() == null && at.draft() == null
                && at.asset() == null && at.exact() == null) {
            return runtime.plans().get(query, at.plan()).thenApply(result -> {
                if (result.status() != Status.OK) return result.problem().code();
                return at.step() == null || result.value().ordered().stream()
                        .anyMatch(s -> s.spec().id().equals(at.step())) ? null : Code.STATE_CONFLICT;
            });
        }
        if (at.step() == null || at.compareWith() != null) return completedFuture(Code.INVALID_ARGUMENT);
        if (at.view() == View.TASK || at.view() == View.CANDIDATE) {
            if (at.task() == null || at.asset() != null || at.exact() != null || at.draft() != null) {
                return completedFuture(Code.INVALID_ARGUMENT);
            }
            return originalTask(runtime, query, at, revision);
        }
        var work = switch (at.view()) {
            case EDIT -> Work.MANUAL;
            case PAGE -> Work.REPLACE;
            case GENERATE -> Work.GENERATE;
            default -> null;
        };
        if (work == null || at.task() != null || at.exact() == null && at.asset() == null) {
            return completedFuture(Code.INVALID_ARGUMENT);
        }
        if (at.draft() == null) return target(runtime, query, at, revision, work, null);
        return runtime.drafts().read(query, at.draft()).thenCompose(read -> {
            if (read.status() != Status.OK) return completedFuture(read.problem().code());
            var base = read.value().map(d -> d.head().base());
            if (base.isEmpty()) return completedFuture(Code.STATE_CONFLICT);
            return target(runtime, query, at, revision, work, base.get());
        });
    }

    private static CompletionStage<Code> target(ProjectRuntime runtime, Query query, Location at, Long revision,
                                                Work work, Ref draftBase) {
        return runtime.plans().handoff(query, at.plan(), at.step(), revision, work, null, null).thenApply(result -> {
            if (result.status() != Status.OK) return result.problem().code();
            var expected = result.value();
            if (draftBase != null && !expected.equals(draftBase)) return Code.STATE_CONFLICT;
            boolean matches = at.exact() != null ? expected.equals(at.exact()) : expected.asset().equals(at.asset());
            return matches ? null : Code.STATE_CONFLICT;
        });
    }

    private static CompletionStage<Code> originalTask(ProjectRuntime runtime, Query query, Location at, Long revision) {
        // Check ownership before asking B about a task. Recheck the revision after the asynchronous status read.
        return runtime.plans().get(query, at.plan()).thenCompose(result -> {
            if (result.status() != Status.OK) return completedFuture(result.problem().code());
            Plan plan = result.value();
            if (revision != null && revision != plan.revision()) return completedFuture(Code.STALE_QUERY);
            if (plan.ordered().stream().noneMatch(s -> s.spec().id().equals(at.step())
                    && s.spec().work() == Work.GENERATE && at.task().equals(s.task()))) {
                return completedFuture(Code.STATE_CONFLICT);
            }
            var port = runtime.generation();
            if (port.isEmpty()) return completedFuture(Code.PROVIDER_UNAVAILABLE);
            return port.get().status(query, at.task()).thenCompose(reply -> {
                if (reply.status() != Status.OK) return completedFuture(reply.problem().code());
                var task = reply.value();
                if (!at.task().equals(task.task())) return completedFuture(Code.STATE_CONFLICT);
                return runtime.plans().handoff(query, plan.id(), at.step(), plan.revision(), Work.GENERATE,
                        task.task(), task.attempt()).thenApply(shot -> {
                    if (shot.status() != Status.OK) return shot.problem().code();
                    return shot.value().equals(task.shot()) ? null : Code.STATE_CONFLICT;
                });
            });
        });
    }
}
