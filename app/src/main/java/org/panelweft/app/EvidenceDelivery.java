package org.panelweft.app;

import org.panelweft.api.*;
import org.panelweft.ui.ReceiptDelivery;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/** UI-thread state of one write. Displaying its result does not yet release the editor. */
final class EvidenceDelivery {
    enum Phase { IDLE, SUBMITTING, UNKNOWN, CHECKING, ACKNOWLEDGING, ACK_FAILED }

    private final Session session;
    private final ProjectService projects;
    private final AssetCommandService commands;
    private final Executor ui;
    private final BooleanSupplier active;
    private final Consumer<Phase> changed;
    private Phase phase = Phase.IDLE;
    private ReceiptDelivery delivery;
    private Consumer<Result<Receipt>> feedback;

    EvidenceDelivery(Session session, ProjectService projects, AssetCommandService commands,
                     Executor ui, BooleanSupplier active, Consumer<Phase> changed) {
        this.session = session;
        this.projects = projects;
        this.commands = commands;
        this.ui = ui;
        this.active = active;
        this.changed = changed;
    }

    Phase phase() { return phase; }
    boolean busy() { return phase != Phase.IDLE; }

    private void enter(Phase next) {
        phase = next;
        changed.accept(next);
    }

    boolean submit(Action action, Function<Write, CompletionStage<Result<Receipt>>> command,
                   Consumer<Result<Receipt>> feedback) {
        if (busy() || !active.getAsBoolean()) return false;
        this.feedback = feedback;
        var request = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
        var key = new OpKey(session.project(), action, request.id());
        delivery = new ReceiptDelivery(Optional.of(session), key, projects, commands, ui, active);
        enter(Phase.SUBMITTING);
        receive(delivery.submit(() -> command.apply(request)));
        return true;
    }

    void retry() {
        if (!active.getAsBoolean()) return;
        if (phase == Phase.UNKNOWN) {
            enter(Phase.CHECKING);
            receive(delivery.lookup());
        } else if (phase == Phase.ACK_FAILED) {
            acknowledge();
        }
    }

    private void receive(CompletionStage<Optional<Result<Receipt>>> operation) {
        operation.whenCompleteAsync((answer, error) -> {
            if (!active.getAsBoolean()) return;
            if (error != null || answer == null || answer.isEmpty()) enter(Phase.UNKNOWN);
            else acknowledge();
        }, ui);
    }

    private void acknowledge() {
        enter(Phase.ACKNOWLEDGING);
        try {
            delivery.deliver(feedback).whenCompleteAsync((ok, error) -> {
                if (!active.getAsBoolean()) return;
                if (error == null && Boolean.TRUE.equals(ok)) {
                    feedback = null;
                    delivery = null;
                    enter(Phase.IDLE);
                } else enter(Phase.ACK_FAILED);
            }, ui);
        } catch (RuntimeException applyFailed) {
            enter(Phase.ACK_FAILED);
        }
    }
}
