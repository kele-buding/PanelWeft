package org.panelweft.persistence;

import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.panelweft.persistence.StorageException.Reason.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Only the migration coordinator can change the schema or set connection properties. */
final class ProjectDatabase {
    private static final String BOOTSTRAP = """
            CREATE TABLE schema_version(
                module TEXT NOT NULL, version INTEGER NOT NULL CHECK(version>0),
                checksum TEXT NOT NULL, applied TEXT NOT NULL,
                PRIMARY KEY(module,version)
            ) STRICT""";
    private final List<Migration> migrations;
    private final Consumer<Map<String, Integer>> verifyExisting;

    ProjectDatabase(List<Migration> migrations, Consumer<Map<String, Integer>> verifyExisting) {
        this.migrations = List.copyOf(migrations);
        this.verifyExisting = verifyExisting;
        var versions = new HashMap<String, Integer>();
        for (var migration : migrations) {
            if (versions.merge(migration.module(), 1, Integer::sum) != migration.version()) {
                throw new IllegalArgumentException("non-contiguous migration");
            }
        }
    }

    static Connection connect(Path file, boolean readOnly) throws SQLException {
        var config = new SQLiteConfig();
        config.setReadOnly(readOnly);
        config.resetOpenMode(SQLiteOpenMode.CREATE);
        config.enforceForeignKeys(true);
        config.setBusyTimeout(3000);
        Connection db = config.createConnection("jdbc:sqlite:" + file.toUri().toASCIIString());
        try (var s = db.createStatement()) {
            s.execute("PRAGMA trusted_schema=OFF");
            s.execute(readOnly ? "PRAGMA query_only=ON" : "PRAGMA synchronous=FULL");
            if (!"1".equals(pragma(db, "PRAGMA foreign_keys"))
                    || (readOnly && !"1".equals(pragma(db, "PRAGMA query_only")))) {
                throw new StorageException(FORBIDDEN);
            }
            return db;
        } catch (SQLException | RuntimeException e) {
            db.close();
            throw e;
        }
    }

    private static String pragma(Connection db, String command) throws SQLException {
        try (var s = db.createStatement(); var rows = s.executeQuery(command)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    static void wal(Connection db) throws SQLException {
        if (!"wal".equalsIgnoreCase(pragma(db, "PRAGMA journal_mode=WAL"))) {
            throw new StorageException(FORBIDDEN);
        }
    }

    static void checkpoint(Connection db) throws SQLException {
        if (!"0".equals(pragma(db, "PRAGMA wal_checkpoint(TRUNCATE)"))) {
            throw new StorageException(BUSY);
        }
    }

    static void validate(Connection db, UUID project) {
        try {
            if (!"ok".equals(pragma(db, "PRAGMA integrity_check"))
                    || pragma(db, "PRAGMA foreign_key_check") != null) {
                throw new StorageException(INVALID_PROJECT);
            }
            try (var s = db.createStatement(); var rows = s.executeQuery("SELECT singleton,id FROM project")) {
                if (!rows.next() || rows.getLong(1) != 1
                        || (project != null && !project.toString().equals(rows.getString(2))) || rows.next()) {
                    throw new StorageException(INVALID_PROJECT);
                }
            }
        } catch (SQLException e) {
            throw new StorageException(INVALID_PROJECT);
        }
    }

    private Map<String, Integer> history(Connection db, UUID project) {
        validate(db, project);
        Map<String, Integer> versions = new HashMap<>();
        try (var s = db.createStatement();
             var rows = s.executeQuery("SELECT module,version,checksum FROM schema_version ORDER BY module,version")) {
            while (rows.next()) {
                String module = rows.getString(1);
                int version = versions.merge(module, 1, Integer::sum);
                String checksum = rows.getString(3);
                if (rows.getLong(2) != version || migrations.stream().noneMatch(m ->
                        m.module().equals(module) && m.version() == version && m.checksum().equals(checksum))) {
                    throw new StorageException(INVALID_PROJECT);
                }
            }
        } catch (SQLException e) {
            throw new StorageException(INVALID_PROJECT);
        }
        if (versions.isEmpty()) {
            throw new StorageException(INVALID_PROJECT);
        }
        return Map.copyOf(versions);
    }

    private List<Migration> missing(Map<String, Integer> versions) {
        return migrations.stream().filter(m -> m.version() > versions.getOrDefault(m.module(), 0)).toList();
    }

    void check(ProjectDirectory dir, UUID project, boolean requireCurrent) throws SQLException {
        try (var db = connect(dir.database(), false)) {
            history(db, project);
        }
        if (requireCurrent) {
            checkSnapshots(dir, project, true);
        }
    }

    void create(Connection db, ProjectDirectory dir, UUID project, Runnable initialize) throws SQLException {
        wal(db);
        apply(db, dir, project, migrations, initialize);
    }

    private List<Migration> checkSnapshots(ProjectDirectory dir, UUID project, boolean requireCurrent)
            throws SQLException {
        try (var db = connect(dir.database(), true)) {
            return Sql.transaction(db, false, () -> {
                var versions = history(db, project);
                var changes = missing(versions);
                if (requireCurrent && !changes.isEmpty()) {
                    throw new StorageException(INVALID_PROJECT);
                }
                if (requireCurrent || !changes.isEmpty()) {
                    verifyExisting.accept(versions);
                }
                return changes;
            }, value -> false);
        }
    }

    void migrate(ProjectDirectory dir, UUID project) throws IOException, SQLException {
        dir.verify();
        List<Migration> pending = checkSnapshots(dir, project, false);
        if (pending.isEmpty()) {
            return;
        }
        try (var db = connect(dir.database(), false)) {
            checkpoint(db);
        }
        // Close every project connection before making the checkpointed database copy.
        try (var backup = connect(dir.backup(), true)) {
            if (!pending.equals(missing(history(backup, project)))) {
                throw new StorageException(INVALID_PROJECT);
            }
        }
        dir.verify();
        try (var db = connect(dir.database(), false)) {
            wal(db);
            apply(db, dir, project, pending, null);
        }
    }

    private void apply(Connection db, ProjectDirectory dir, UUID project, List<Migration> pending,
                       Runnable initialize) {
        Sql.transaction(db, true, () -> {
            try (var s = db.createStatement()) {
                if (initialize != null) {
                    s.execute(BOOTSTRAP);
                }
                for (var migration : pending) {
                    for (var statement : migration.statements()) {
                        s.execute(statement);
                    }
                    sql().update("INSERT INTO schema_version(module,version,checksum,applied) VALUES(?,?,?,?)",
                            migration.module(), migration.version(), migration.checksum(), Instant.now().toString());
                }
            } catch (SQLException e) {
                throw new StorageException(PERSISTENCE_ERROR);
            }
            if (initialize != null) {
                initialize.run();
            }
            if (!missing(history(db, project)).isEmpty()) {
                throw new StorageException(INVALID_PROJECT);
            }
            dir.verify();
            return null;
        }, result -> true);
    }
}
