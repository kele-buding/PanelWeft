package org.panelweft.generation.store;

import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;

import org.panelweft.api.Session;
import org.panelweft.persistence.ProjectTransactions;

/**
 * The only way generation reaches project storage. Callers supply fixed repository work and
 * never receive a JDBC connection. The persistence layer owns locks, transactions and migration.
 */
public final class ProjectTxSupport {
    private final ProjectTransactions transactions;

    public ProjectTxSupport(ProjectTransactions transactions) {
        this.transactions = Objects.requireNonNull(transactions, "transactions");
    }

    public <T> CompletionStage<T> read(Session session, Supplier<T> work) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(work, "work");
        return transactions.read(session.project().value(), session.id().value(), work);
    }

    public <T> CompletionStage<T> write(Session session, Supplier<T> work, Predicate<T> commitIf) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(work, "work");
        Objects.requireNonNull(commitIf, "commitIf");
        return transactions.write(session.project().value(), session.id().value(), work, commitIf);
    }
}
