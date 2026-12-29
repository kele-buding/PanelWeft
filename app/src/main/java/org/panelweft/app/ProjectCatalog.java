package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.panelweft.api.*;

/** Machine-local locator. Names, descriptions and creation receipts live in the project. */
final class ProjectCatalog implements AutoCloseable {
    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final Connection db;

    record Entry(OpKey key, Path directory, String digest, String stage, Status status,
                 Instant recorded, Code failure, UUID diagnostic) {
        PendingOperation pending() {
            return new PendingOperation(key, null, null, null, null, null, null, directory, status, recorded);
        }
    }

    record Recent(ProjectId id, Path directory, String name, Instant opened) {}

    ProjectCatalog(Path root) throws IOException, SQLException {
        Files.createDirectories(root);
        Path file = root.resolve("catalog.sqlite");
        if (Files.isSymbolicLink(file)) throw new IOException("Invalid catalog");
        db = DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString());
        try (var statement = db.createStatement()) {
            statement.execute("PRAGMA busy_timeout=5000");
            statement.execute("PRAGMA synchronous=FULL");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS creation_index(
                        project_id TEXT NOT NULL, operation_id TEXT NOT NULL, directory TEXT NOT NULL,
                        digest TEXT NOT NULL, recorded TEXT NOT NULL, stage TEXT NOT NULL DEFAULT 'INDEXED',
                        status TEXT NOT NULL DEFAULT 'UNKNOWN', delivered INTEGER NOT NULL DEFAULT 0,
                        failure TEXT, diagnostic TEXT, PRIMARY KEY(project_id,operation_id)
                    ) STRICT""");
            statement.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS creation_owner ON creation_index(project_id)
                    WHERE status<>'FAILED'""");
            statement.execute("""
                    CREATE UNIQUE INDEX IF NOT EXISTS unresolved_directory ON creation_index(directory)
                    WHERE status='UNKNOWN'""");
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS recent_project(
                        project_id TEXT PRIMARY KEY, directory TEXT NOT NULL, opened TEXT NOT NULL
                    ) STRICT""");
            // Legacy recent_project.opened also includes creation times. Only a successful
            // exclusive open supplies reliable display metadata.
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS recent_display(
                        project_id TEXT PRIMARY KEY REFERENCES recent_project(project_id) ON DELETE CASCADE,
                        name TEXT NOT NULL, opened TEXT NOT NULL
                    ) STRICT""");
            statement.execute("PRAGMA foreign_keys=ON");
        } catch (SQLException e) {
            db.close();
            throw e;
        }
    }

    private static String project(OpKey key) { return key.project().value().toString(); }
    private static String operation(OpKey key) { return key.id().value().toString(); }

    boolean index(OpKey key, Path path, String digest) {
        return update("""
                INSERT OR IGNORE INTO creation_index(project_id,operation_id,directory,digest,recorded)
                SELECT ?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM recent_project WHERE project_id=?)""",
                project(key), operation(key), path.toString(), digest, TIME.format(Instant.now()), project(key)) == 1;
    }

    void entering(OpKey key) {
        int count = update("""
                UPDATE creation_index SET stage='ENTERING'
                WHERE project_id=? AND operation_id=? AND stage='INDEXED'""", project(key), operation(key));
        if (count != 1) throw new IllegalStateException("Initialization no longer owns directory");
    }

    void finish(Entry entry, Problem failure) {
        int count = update("""
                UPDATE creation_index SET stage='FINAL', status=?, failure=?, diagnostic=?
                WHERE project_id=? AND operation_id=? AND stage=?""",
                failure == null ? "OK" : "FAILED", failure == null ? null : failure.code().name(),
                failure == null ? null : failure.diagnostic().toString(),
                project(entry.key()), operation(entry.key()), entry.stage());
        if (count != 1) throw new IllegalStateException("Creation state changed");
    }

    void success(Entry entry) {
        transaction(() -> {
            finish(entry, null);
            remember(entry.key().project(), entry.directory());
        });
    }

    private void transaction(Runnable work) {
        try {
            db.setAutoCommit(false);
            try {
                work.run();
                db.commit();
            } catch (RuntimeException | SQLException failure) {
                db.rollback();
                throw failure;
            } finally {
                db.setAutoCommit(true);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Catalog update failed");
        }
    }

    boolean acknowledge(OpKey key, Status seen) {
        return update("""
                UPDATE creation_index SET delivered=1
                WHERE project_id=? AND operation_id=? AND stage='FINAL' AND status=? AND status<>'UNKNOWN'""",
                project(key), operation(key), seen.name()) == 1;
    }

    Entry get(OpKey key) {
        var entries = query("SELECT * FROM creation_index WHERE project_id=? AND operation_id=?",
                ProjectCatalog::entry, project(key), operation(key));
        return entries.isEmpty() ? null : entries.getFirst();
    }

    List<Entry> pending() {
        return query("SELECT * FROM creation_index WHERE delivered=0 ORDER BY recorded,operation_id",
                ProjectCatalog::entry);
    }

    private static Entry entry(ResultSet r) throws SQLException {
        var key = new OpKey(new ProjectId(UUID.fromString(r.getString("project_id"))), Action.CREATE_PROJECT,
                new OperationId(UUID.fromString(r.getString("operation_id"))));
        return new Entry(key, Path.of(r.getString("directory")), r.getString("digest"), r.getString("stage"),
                Status.valueOf(r.getString("status")), Instant.parse(r.getString("recorded")),
                r.getString("failure") == null ? null : Code.valueOf(r.getString("failure")),
                r.getString("diagnostic") == null ? null : UUID.fromString(r.getString("diagnostic")));
    }

    void remember(ProjectId id, Path path) {
        update("""
                INSERT INTO recent_project(project_id,directory,opened) VALUES(?,?,?)
                ON CONFLICT(project_id) DO UPDATE SET directory=excluded.directory,opened=excluded.opened""",
                id.value().toString(), path.toString(), TIME.format(Instant.now()));
    }

    /** Only a known success may follow a move. An uncertain initialization stays at its authorized path. */
    Optional<Entry> movedCreation(ProjectInfo info) {
        return query("""
                SELECT * FROM creation_index WHERE project_id=? AND directory<>?
                AND stage='FINAL' AND status='OK' AND delivered=0""",
                ProjectCatalog::entry, info.id().value().toString(), info.directory().toString()).stream().findFirst();
    }

    void opened(ProjectInfo info, Optional<Entry> verifiedReceipt) {
        transaction(() -> {
            remember(info.id(), info.directory());
            verifiedReceipt.ifPresent(entry -> update("""
                    UPDATE creation_index SET directory=?
                    WHERE project_id=? AND operation_id=? AND digest=? AND directory=?
                    AND stage='FINAL' AND status='OK' AND delivered=0""",
                    info.directory().toString(), info.id().value().toString(), operation(entry.key()),
                    entry.digest(), entry.directory().toString()));
            update("""
                    INSERT INTO recent_display(project_id,name,opened)
                    SELECT project_id,?,opened FROM recent_project WHERE project_id=? AND directory=?
                    ON CONFLICT(project_id) DO UPDATE SET name=excluded.name, opened=excluded.opened""",
                    info.name(), info.id().value().toString(), info.directory().toString());
        });
    }

    boolean forget(ProjectId id, Path directory) {
        return update("DELETE FROM recent_project WHERE project_id=? AND directory=?",
                id.value().toString(), directory.toString()) == 1;
    }

    List<Recent> recent() {
        return query("""
                SELECT p.project_id,p.directory,d.name,d.opened FROM recent_project p
                LEFT JOIN recent_display d ON d.project_id=p.project_id ORDER BY p.opened DESC,p.project_id""",
                r -> new Recent(new ProjectId(UUID.fromString(r.getString(1))), Path.of(r.getString(2)),
                        r.getString(3), r.getString(4) == null ? null : Instant.parse(r.getString(4))));
    }

    @FunctionalInterface
    private interface Mapper<T> { T read(ResultSet row) throws SQLException; }

    private static void bind(PreparedStatement statement, String[] args) throws SQLException {
        for (int i = 0; i < args.length; i++) statement.setString(i + 1, args[i]);
    }

    private <T> List<T> query(String sql, Mapper<T> mapper, String... args) {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, args);
            try (var rows = statement.executeQuery()) {
                List<T> list = new ArrayList<>();
                while (rows.next()) list.add(mapper.read(rows));
                return List.copyOf(list);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Catalog read failed");
        }
    }

    private int update(String sql, String... args) {
        try (var statement = db.prepareStatement(sql)) {
            bind(statement, args);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Catalog write failed");
        }
    }

    @Override public void close() {
        try {
            db.close();
        } catch (SQLException e) {
            throw new IllegalStateException("Catalog close failed");
        }
    }
}
