package org.panelweft.generation.page;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.*;
import org.panelweft.generation.plan.PlanPageWrites.FailureReview;
import org.panelweft.generation.plan.PlanPageWrites;
import org.panelweft.ui.Location;
import org.panelweft.ui.ReceiptDelivery;

/**
 * Owned by the page tab before opening the modal. All state transitions run on the FX thread.
 * A query is side-effect free until the currently visible owner accepts its result.
 */
final class PageCommandDelivery {
    final Session session;
    final PageTools tools;
    private final PlanPageWrites writes;
    private final Location planEntry;
    private PageCommand command;
    private PageDraftCoordinator drafts;
    private Result<Receipt> terminal;
    private boolean displayed;
    private boolean fromLookup;
    private CompletionStage<Boolean> confirming;

    PageCommandDelivery(Session session, PageTools tools) {
        this(session, tools, null, null);
    }

    PageCommandDelivery(Session session, PageTools tools, PlanPageWrites writes, Location planEntry) {
        this.writes = writes;
        this.planEntry = planEntry;
        this.session = session;
        this.tools = tools;
    }

    boolean pending() { return command != null; }
    boolean displayed() { return displayed; }
    Result<Receipt> terminal() { return terminal; }
    boolean restored() { return drafts == null; }
    boolean swap() { return command.key().action() == Action.REPLACE_SLOTS; }

    /** A live editor has the exact payload. On reopen use only the new session's durable index. */
    CompletionStage<Result<Optional<PageCommand>>> discover(AssetId asset) {
        var detached = PageCommand.detached(session, asset);
        if (asset != null && writes != null) {
            if (detached != null && planEntry == null && detached.step() == null) {
                return CompletableFuture.completedFuture(PageResults.ok(Optional.of(detached)));
            }
            return writes.pending(planEntry, asset).thenApply(reply -> {
                if (reply.status() != Status.OK) return PageResults.copyFailure(reply);
                return PageResults.ok(reply.value().map(item -> new PageCommand(item.key(), item.submitted(), asset,
                        null, planEntry == null ? null : planEntry.step(), null)));
            });
        }
        return detached != null ? CompletableFuture.completedFuture(PageResults.ok(Optional.of(detached)))
                : recordedCommand(asset, null);
    }

    private CompletionStage<Result<Optional<PageCommand>>> recordedCommand(AssetId asset, OpKey expected) {
        if (tools.projects() == null) return CompletableFuture.completedFuture(PageResults.ok(Optional.empty()));
        return PageBatches.safe(() -> tools.projects().pending(Optional.of(session)), "无法读取项目待核对操作")
                .thenApply(result -> {
                    if (result.status() != Status.OK) return PageResults.copyFailure(result);
                    Action action = asset == null ? Action.ORDER_PAGES : Action.REPLACE_SLOTS;
                    for (var item : result.value()) {
                        if (expected != null && !expected.equals(item.key())) continue;
                        if (item.key().action() != action || !Objects.equals(item.asset(), asset)) continue;
                        if (!session.project().equals(item.key().project()) || item.submitted() == null
                                || asset == null && !session.project().value().equals(item.subject())) {
                            return PageResults.failed(Code.STATE_CONFLICT, "无法核实操作身份，请先核对项目记录");
                        }
                        return PageResults.ok(Optional.of(new PageCommand(item.key(), item.submitted(), asset, null, null, null)));
                    }
                    return PageResults.ok(Optional.empty());
                });
    }

    boolean restore(PageCommand recorded) {
        if (!session.project().equals(recorded.key().project())) return false;
        command = PageCommand.attach(session, recorded);
        return command != null;
    }

    /** Invoked only once the service has acquired the write guard, before calling Core. */
    void start(PageCommand original, PageDraftCoordinator coordinator) {
        drafts = coordinator;
        command = original;
    }

    CompletionStage<Result<FailureReview>> reviewFailure() {
        return writes.reviewFailure(planEntry, command.key(), command.mark(), terminal);
    }

    boolean sameDraft(Draft draft) {
        return draft == null || command.mark().draft().equals(draft.head().id())
                && command.mark().sequence() == draft.head().sequence();
    }

    CompletionStage<Boolean> recorded() {
        var original = command;
        return recordedCommand(original.asset(), original.key()).thenApply(result -> result.status() == Status.OK
                && result.value().filter(original::sameIdentity).isPresent());
    }

    void detach() {
        if (pending()) command.detach(session);
    }

    CompletionStage<Result<Receipt>> lookup() {
        return command.lookup(session, tools.commands());
    }

    Result<Receipt> accept(Result<Receipt> reply, boolean lookup) {
        if (terminal != null) return terminal;
        var result = lookup ? command.finish(session, drafts, reply) : command.verified(reply);
        if (result.status() != Status.UNKNOWN) {
            terminal = result;
            fromLookup = lookup;
        }
        return result;
    }

    /** Called after binding and display. Retrying an ACK must not rebind or reread the command. */
    CompletionStage<Boolean> acknowledge() {
        if (terminal == null) return CompletableFuture.completedFuture(false);
        if (confirming == null || confirming.toCompletableFuture().isDone()
                && !Boolean.TRUE.equals(confirming.toCompletableFuture().getNow(false))) {
            confirming = confirm();
        }
        return confirming;
    }

    private CompletionStage<Boolean> confirm() {
        displayed = true;
        if (tools.projects() == null) return CompletableFuture.completedFuture(true);
        try {
            if (fromLookup) {
                return tools.projects().acknowledge(Optional.of(session), command.key(), terminal.status())
                        .thenApply(ack -> ack.status() == Status.OK).exceptionally(error -> false);
            }
            return ReceiptDelivery.confirmDisplayed(tools.projects(), tools.commands(),
                    Optional.of(session), command.key(), terminal).exceptionally(error -> false);
        } catch (RuntimeException failure) {
            return CompletableFuture.completedFuture(false);
        }
    }

    void clear() {
        command = null;
        drafts = null;
        terminal = null;
        displayed = false;
        fromLookup = false;
        confirming = null;
    }
}
