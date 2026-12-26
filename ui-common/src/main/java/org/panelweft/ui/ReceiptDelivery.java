package org.panelweft.ui;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.panelweft.api.Action;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Write;

/**
 * One confirmation, owned by its editor on the UI thread. Reconstruct from pending()
 * with the new session on reopen and call lookup(), never submit() on a restored key.
 * Apply display and bindings synchronously before acknowledge. A failed acknowledgement
 * can be retried independently of the command and never repeats a successful apply.
 */
public final class ReceiptDelivery {
    private final Optional<Session> scope;
    private final OpKey key;
    private final ProjectService projects;
    private final AssetCommandService commands;
    private final Executor ui;
    private final BooleanSupplier active;
    private CompletionStage<Optional<Result<Receipt>>> attempt;
    private Result<Receipt> terminal;
    private boolean applied;
    private boolean fromLookup;
    private CompletionStage<Boolean> acknowledgement;
    private Write reconfirmed;

    public ReceiptDelivery(Optional<Session> scope, OpKey key, ProjectService projects,
                           AssetCommandService commands, Executor ui, BooleanSupplier active) {
        if (scope.isEmpty() != (key.action() == Action.CREATE_PROJECT)
                || scope.isPresent() && !scope.get().project().equals(key.project())) {
            throw new IllegalArgumentException("wrong operation scope");
        }
        this.scope = scope;
        this.key = key;
        this.projects = projects;
        this.commands = commands;
        this.ui = ui;
        this.active = active;
    }

    /** Empty means no trustworthy terminal result. Keep the original key and input. */
    public CompletionStage<Optional<Result<Receipt>>> submit(Supplier<CompletionStage<Result<Receipt>>> save) {
        if (attempt == null) read(save);
        return attempt;
    }

    public CompletionStage<Optional<Result<Receipt>>> lookup() {
        if (attempt == null || terminal == null && attempt.toCompletableFuture().isDone()) {
            fromLookup = true;
            read(() -> {
                var lookup = scope.isEmpty() ? projects.creation(key)
                        : commands.receipt(new Query(scope.get(), UUID.randomUUID()), key);
                return lookup.thenApply(outer -> outer.status() == Status.OK && key.equals(outer.value().key())
                        ? outer.value().outcome() : null);
            });
        }
        return attempt;
    }

    private void read(Supplier<CompletionStage<Result<Receipt>>> call) {
        var answer = new CompletableFuture<Optional<Result<Receipt>>>();
        attempt = answer.minimalCompletionStage();
        if (!active.getAsBoolean()) {
            answer.complete(Optional.empty());
            return;
        }
        try {
            call.get().whenCompleteAsync((result, error) -> {
                if (!active.getAsBoolean() || error != null || result == null || result.status() == Status.UNKNOWN
                        || result.status() == Status.OK && !key.equals(result.value().key())) {
                    answer.complete(Optional.empty());
                } else {
                    terminal = result;
                    answer.complete(Optional.of(result));
                }
            }, ui);
        } catch (RuntimeException error) {
            answer.complete(Optional.empty());
        }
    }

    /** Caller must retain the editor and block a different submission while this returns true. */
    public boolean unresolved() {
        return !applied;
    }

    public CompletionStage<Boolean> deliver(Consumer<Result<Receipt>> apply) {
        if (!active.getAsBoolean() || terminal == null) return CompletableFuture.completedFuture(false);
        if (!applied) {
            apply.accept(terminal);
            applied = true;
        }
        if (!active.getAsBoolean()) return CompletableFuture.completedFuture(false);
        if (acknowledgement != null) return acknowledgement;
        var answer = new CompletableFuture<Boolean>();
        var stage = answer.minimalCompletionStage();
        acknowledgement = stage;
        try {
            var sent = fromLookup ? acknowledge(projects, scope, key, terminal.status())
                    : confirmDisplayed(projects, commands, scope, key, terminal);
            sent.whenCompleteAsync((result, error) -> {
                boolean ok = error == null && Boolean.TRUE.equals(result);
                if (!ok) acknowledgement = null;
                answer.complete(ok);
            }, ui);
        } catch (RuntimeException error) {
            acknowledgement = null;
            answer.complete(false);
        }
        return stage;
    }

    /**
     * A definitive rejection may precede registration. Only the original durable
     * problem (including its diagnostic id) can authorize a FAILED acknowledgement.
     * A failed lookup is inconclusive and leaves delivery retryable. A different
     * outcome, including PENDING for an absent key, belongs to no such rejection.
     */
    public static CompletionStage<Boolean> confirmDisplayed(ProjectService projects, AssetCommandService commands,
            Optional<Session> scope, OpKey key, Result<?> displayed) {
        if (displayed.status() == Status.UNKNOWN) return CompletableFuture.completedFuture(false);
        if (displayed.status() != Status.FAILED) return acknowledge(projects, scope, key, displayed.status());
        var lookup = scope.isEmpty() ? projects.creation(key)
                : commands.receipt(new Query(scope.get(), UUID.randomUUID()), key);
        return lookup.thenCompose(read -> {
            if (read.status() != Status.OK || !key.equals(read.value().key())) {
                return CompletableFuture.completedFuture(false);
            }
            if (!displayed.equals(read.value().outcome())) return CompletableFuture.completedFuture(true);
            return acknowledge(projects, scope, key, Status.FAILED);
        });
    }

    private static CompletionStage<Boolean> acknowledge(ProjectService projects, Optional<Session> scope,
                                                         OpKey key, Status status) {
        return projects.acknowledge(scope, key, status).thenApply(ack -> ack.status() == Status.OK);
    }

    /** Call only after displaying the CHECK and getting explicit confirmation of the unchanged snapshot. */
    public Write reconfirm(Write original) {
        if (!active.getAsBoolean() || !applied || terminal.status() != Status.CHECK
                || terminal.problem().evidence() == null || !scope.equals(Optional.of(original.session()))
                || !key.id().equals(original.id()) || !key.id().equals(terminal.problem().evidence().prior())) {
            throw new IllegalStateException("no matching confirmation evidence");
        }
        if (reconfirmed == null) {
            reconfirmed = new Write(original.session(), new OperationId(UUID.randomUUID()),
                    terminal.problem().evidence(), original.submitted(), original.step());
        }
        return reconfirmed;
    }
}
