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
        var query = new Query(at.session(), UUID.randomUUID());
        CompletionStage<Code> checks = completedFuture(null);
        if (at.plan() != null) {
            checks = runtime.plans().get(query, at.plan()).thenApply(result -> {
                if (result.status() != Status.OK) return result.problem().code();
                if (at.step() == null) return null;
                var step = result.value().ordered().stream().filter(s -> s.spec().id().equals(at.step()))
                        .findFirst().orElse(null);
                if (step == null || at.task() != null && !at.task().equals(step.task())) return Code.STATE_CONFLICT;
                if (at.view() == View.EDIT || at.view() == View.PAGE) {
                    if (at.asset() == null || !at.asset().equals(step.spec().base().asset())
                            || at.exact() != null && !at.exact().equals(step.spec().base())) return Code.STATE_CONFLICT;
                }
                return null;
            });
        }
        if (at.task() != null) checks = checks.thenCompose(code -> {
            if (code != null) return completedFuture(code);
            var port = runtime.generation();
            if (port.isEmpty()) return completedFuture(Code.PROVIDER_UNAVAILABLE);
            return port.get().status(query, at.task()).thenApply(reply -> {
                if (reply.status() != Status.OK) return reply.problem().code();
                return at.task().equals(reply.value().task()) ? null : Code.STATE_CONFLICT;
            });
        });
        if (at.draft() != null) checks = checks.thenCompose(code -> code == null
                ? runtime.drafts().read(query, at.draft()).thenApply(draft -> draft.status() != Status.OK
                        ? draft.problem().code() : draft.value().isEmpty() ? Code.STATE_CONFLICT : null)
                : completedFuture(code));
        if (at.exact() == null && at.asset() != null) checks = checks.thenCompose(code -> code == null
                ? runtime.queries().summary(query, at.asset()).thenApply(row -> row.status() == Status.OK
                        ? null : row.problem().code()) : completedFuture(code));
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
        return checks.exceptionally(error -> Code.PERSISTENCE_ERROR);
    }
}
