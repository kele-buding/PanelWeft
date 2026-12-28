package org.panelweft.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.panelweft.persistence.StorageException.Reason.*;

/** Scoped repository access. Statements are module constants, all user values are bound. */
public final class Sql {
    private static final ThreadLocal<Sql> CURRENT = new ThreadLocal<>();
    private static final Pattern QUERY = Pattern.compile("(?i)^(SELECT|WITH)\\b");
    private static final Pattern CHANGE = Pattern.compile("(?i)^(INSERT|UPDATE|DELETE|REPLACE)\\b");

    private final Connection db;
    private final boolean writable;

    private Sql(Connection db, boolean writable) {
        this.db = db;
        this.writable = writable;
    }

    static boolean inTransaction() {
        return CURRENT.get() != null;
    }

    static Sql current() {
        Sql sql = CURRENT.get();
        if (sql == null) {
            throw new IllegalStateException("no active project transaction");
        }
        return sql;
    }

    private void check(String statement, Pattern allowed) {
        if (current() != this) {
            throw new IllegalStateException("expired transaction");
        }
        if (!allowed.matcher(statement.stripLeading()).find()) {
            throw new StorageException(FORBIDDEN);
        }
    }

    public int update(String statement, Object... parameters) {
        check(statement, CHANGE);
        if (!writable) {
            throw new StorageException(FORBIDDEN);
        }
        try (var command = db.prepareStatement(statement)) {
            bind(command, parameters);
            return command.executeUpdate();
        } catch (SQLException e) {
            throw new StorageException(PERSISTENCE_ERROR);
        }
    }

    public <T> List<T> query(String statement, RowMapper<T> mapper, Object... parameters) {
        check(statement, QUERY);
        try (var command = db.prepareStatement(statement)) {
            bind(command, parameters);
            try (var rows = command.executeQuery()) {
                List<T> result = new ArrayList<>();
                while (rows.next()) {
                    result.add(mapper.map(rows));
                }
                return Collections.unmodifiableList(result);
            }
        } catch (SQLException e) {
            throw new StorageException(PERSISTENCE_ERROR);
        }
    }

    private static void bind(PreparedStatement command, Object[] parameters) throws SQLException {
        for (int i = 0; i < parameters.length; i++) {
            command.setObject(i + 1, parameters[i]);
        }
    }

    static <T> T transaction(Connection db, boolean writable, Supplier<T> work, Predicate<T> commitIf) {
        if (inTransaction()) {
            throw new IllegalStateException("nested transaction");
        }
        try {
            db.setAutoCommit(false);
        } catch (SQLException e) {
            throw new StorageException(PERSISTENCE_ERROR);
        }

        T result;
        boolean commit;
        CURRENT.set(new Sql(db, writable));
        try {
            result = work.get();
            commit = writable && commitIf.test(result);
        } catch (RuntimeException | Error failure) {
            finish(db, false);
            throw failure;
        } finally {
            CURRENT.remove();
        }
        finish(db, commit);
        return result;
    }

    private static void finish(Connection db, boolean commit) {
        try {
            if (!commit) {
                db.rollback();
            }
            // JDBC commits when switching back to auto-commit. Do not retry on failure.
            db.setAutoCommit(true);
        } catch (SQLException e) {
            // Never put an uncertain connection back into service.
            try {
                db.close();
            } catch (SQLException ignored) {
                // Preserve the more important unknown outcome.
            }
            throw new StorageException(COMMIT_UNKNOWN);
        }
    }
}
