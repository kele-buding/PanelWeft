package org.panelweft.persistence;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;
import static org.panelweft.persistence.StorageException.Reason.*;

@Timeout(30)
class SqliteProjectStorageTest {
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE item(id INTEGER PRIMARY KEY, owner TEXT NOT NULL REFERENCES project(id))"));
    private static final Migration GENERATION = new Migration("generation", 1, List.of(
            "CREATE TABLE gen_probe(id INTEGER PRIMARY KEY)",
            "INSERT INTO gen_probe VALUES(1)"));

    @TempDir Path temp;
    private final UUID project = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();

    private Path dir() {
        return temp.resolve("测试 project #1");
    }

    private Path database() {
        return dir().resolve("panelweft.sqlite");
    }

    private static SqliteProjectStorage storage() {
        return new SqliteProjectStorage(List.of(CORE));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static StorageException.Reason failure(CompletionStage<?> stage) {
        var error = assertThrows(CompletionException.class, () -> await(stage));
        return assertInstanceOf(StorageException.class, error.getCause()).reason();
    }

    private void create(SqliteProjectStorage storage) {
        var entering = new AtomicBoolean();
        await(storage.create(project, dir(), () -> {
            assertFalse(Files.exists(database()));
            entering.set(true);
        }, () -> {
            assertTrue(entering.get());
            sql().update("INSERT INTO project VALUES(1,?)", project.toString());
        }));
        assertTrue(Files.isDirectory(dir().resolve("resources")));
    }

    private void open(SqliteProjectStorage storage) {
        await(storage.openExclusive(project, dir()));
        await(storage.migrate(project));
        storage.bind(project, session);
    }

    private int add() {
        return sql().update("INSERT INTO item(owner) VALUES(?)", project.toString());
    }

    private static int count() {
        return sql().query("SELECT COUNT(*) FROM item", row -> row.getInt(1)).getFirst();
    }

    @Test
    void createNeverOverwritesOrRecreatesAnExistingProjectOnOpen() throws Exception {
        Files.createDirectory(dir());
        try (var storage = storage()) {
            assertEquals(INVALID_PROJECT, failure(storage.openExclusive(project, dir())));
            assertFalse(Files.exists(database()));
            SqliteProjectStorage.withEmptyDirectory(dir(), () -> {});
            create(storage);
            assertEquals(INVALID_PROJECT, failure(storage.create(project, dir(), () -> fail(), () -> fail())));
            assertEquals(INVALID_PROJECT, failure(storage.openExclusive(UUID.randomUUID(), dir())));
            assertEquals(project.toString(), SqliteProjectStorage.inspect(dir(), () ->
                    sql().query("SELECT id FROM project", row -> row.getString(1)).getFirst()));
            assertThrows(StorageException.class, () -> SqliteProjectStorage.withEmptyDirectory(dir(), () -> fail()));
            open(storage);
            assertEquals(1, await(storage.write(project, session, this::add, result -> true)));
        }
        try (var storage = storage()) {
            open(storage);
            assertEquals(1, await(storage.read(project, session, SqliteProjectStorageTest::count)));
        }
    }

    @Test
    void exceptionsAndVetoRollbackAndScopeCannotEscape() {
        try (var storage = storage()) {
            create(storage);
            open(storage);
            assertEquals(1, await(storage.write(project, session, this::add, value -> false)));
            var thrown = new IllegalStateException("expected");
            var error = assertThrows(CompletionException.class, () -> await(storage.write(project, session, () -> {
                add();
                throw thrown;
            }, value -> true)));
            assertSame(thrown, error.getCause());
            error = assertThrows(CompletionException.class, () -> await(storage.write(project, session,
                    this::add, value -> { throw thrown; })));
            assertSame(thrown, error.getCause());
            assertEquals(PERSISTENCE_ERROR, failure(storage.write(project, session, () ->
                    sql().update("INSERT INTO item(owner) VALUES('bad owner')"), value -> true)));
            assertEquals(FORBIDDEN, failure(storage.read(project, session, this::add)));
            assertEquals(FORBIDDEN, failure(storage.write(project, session, () ->
                    sql().update("COMMIT"), value -> true)));
            assertEquals(SESSION_INVALID, failure(storage.write(project, UUID.randomUUID(), this::add, value -> true)));
            var first = await(storage.read(project, session, SqliteProjectStorage::sql));
            assertThrows(IllegalStateException.class, SqliteProjectStorage::sql);
            assertEquals(0, await(storage.read(project, session, () -> {
                assertThrows(IllegalStateException.class, () -> first.query("SELECT 1", row -> 1));
                assertEquals(SESSION_INVALID, failure(storage.write(project, session, this::add, value -> true)));
                return count();
            })));
            await(storage.close(project));
            await(storage.close(project));
            assertEquals(SESSION_INVALID, failure(storage.read(project, session, () -> fail())));
        }
    }

    @Test
    void readerSeesConsistentSnapshotWhileWriterCommits() throws Exception {
        try (var storage = storage()) {
            create(storage);
            open(storage);
            var started = new CompletableFuture<Void>();
            var committed = new CompletableFuture<Void>();
            var reader = storage.read(project, session, () -> {
                assertEquals(0, count());
                started.complete(null);
                committed.orTimeout(5, TimeUnit.SECONDS).join();
                return count();
            });
            started.get(5, TimeUnit.SECONDS);
            await(storage.write(project, session, this::add, value -> true));
            committed.complete(null);
            assertEquals(0, await(reader));
            assertEquals(1, await(storage.read(project, session, SqliteProjectStorageTest::count)));
        }
    }

    @Test
    void secondInstanceAndSecondJvmCannotTakeOverTheLock() throws Exception {
        try (var first = storage(); var second = storage()) {
            create(first);
            open(first);
            assertEquals(BUSY, failure(second.openExclusive(project, dir())));
            String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
            String java = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
            // The Windows launcher can replace non-ASCII command-line characters in the child JVM.
            String directory = dir().toUri().toASCIIString();
            assertEquals(dir(), Path.of(URI.create(directory)));
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", java).toString(),
                    "-cp", classpath, SqliteProjectStorageTest.class.getName(), project.toString(), directory)
                    .inheritIO().start();
            try {
                assertTrue(process.waitFor(15, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue());
            } finally {
                process.destroyForcibly();
            }
            await(first.write(project, session, this::add, result -> true));
            await(first.close(project));
            open(second);
            assertEquals(1, await(second.read(project, session, SqliteProjectStorageTest::count)));
        }
    }

    public static void main(String[] args) {
        try (var second = storage()) {
            assertEquals(BUSY, failure(second.openExclusive(UUID.fromString(args[0]), Path.of(URI.create(args[1])))));
        }
    }

    @Test
    void failedMigrationReleasesLockAndRollsBackEverythingIncludingVersionRows() throws Exception {
        try (var original = storage()) {
            create(original);
        }
        var broken = new Migration("generation", 2, List.of("INSERT INTO missing_table VALUES(2)"));
        try (var upgrade = new SqliteProjectStorage(List.of(CORE, GENERATION, broken))) {
            await(upgrade.openExclusive(project, dir()));
            assertEquals(PERSISTENCE_ERROR, failure(upgrade.migrate(project)));
            assertThrows(StorageException.class, () -> upgrade.bind(project, session));
            try (var original = storage()) {
                open(original);
                assertEquals(0, await(original.read(project, session, () -> sql().query(
                        "SELECT 1 FROM sqlite_schema WHERE name='gen_probe'", row -> 1).size())));
            }
        }
        try (var upgrade = new SqliteProjectStorage(List.of(CORE, GENERATION))) {
            open(upgrade);
            await(upgrade.close(project));
            open(upgrade);
            assertEquals(List.of(1), await(upgrade.read(project, session, () ->
                    sql().query("SELECT id FROM gen_probe", row -> row.getInt(1)))));
        }
        try (var backups = Files.list(dir().resolve("backups"))) {
            assertEquals(2, backups.count());
        }
        try (var original = storage()) {
            assertEquals(INVALID_PROJECT, failure(original.openExclusive(project, dir())));
        }
    }

    @Test
    void failedCreationRollsBackSchemaAndInitializationTogether() throws Exception {
        try (var store = storage()) {
            assertEquals(PERSISTENCE_ERROR, failure(store.create(project, dir(), () -> {}, () -> {
                sql().update("INSERT INTO project VALUES(1,?)", project.toString());
                sql().update("INSERT INTO item(owner) VALUES('bad owner')");
            })));
            assertEquals(INVALID_PROJECT, failure(store.openExclusive(project, dir())));
        }
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database());
             var query = db.createStatement();
             var rows = query.executeQuery("SELECT COUNT(*) FROM sqlite_schema")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }

    @Test
    void domainPreflightRejectsUnknownFormatBeforeAnyUpgradeOrBackup() {
        try (var original = storage()) {
            create(original);
        }
        var rejected = new IllegalArgumentException("unknown format");
        try (var store = new SqliteProjectStorage(List.of(CORE, GENERATION), versions -> {
            assertEquals(Map.of("core", 1), versions);
            assertEquals(0, count());
            assertEquals(FORBIDDEN, assertThrows(StorageException.class, this::add).reason());
            throw rejected;
        })) {
            await(store.openExclusive(project, dir()));
            var error = assertThrows(CompletionException.class, () -> await(store.migrate(project)));
            assertSame(rejected, error.getCause());
            assertFalse(Files.exists(dir().resolve("backups")));
            try (var original = storage()) {
                open(original);
            }
        }
    }

    @Test
    void readOnlyDatabaseAndRedirectedProjectPathsCannotBeOpenedForWrites() throws Exception {
        try (var store = storage()) {
            create(store);
            assertTrue(database().toFile().setReadOnly());
            try {
                if (!Files.isWritable(database())) {
                    assertEquals(FORBIDDEN, failure(store.openExclusive(project, dir())));
                }
            } finally {
                assertTrue(database().toFile().setWritable(true));
            }
            if (Files.getFileStore(dir()).supportsFileAttributeView("posix")) {
                Path real = Files.move(database(), temp.resolve("outside"));
                Files.createSymbolicLink(database(), real);
                assertEquals(FORBIDDEN, failure(store.openExclusive(project, dir())));
                assertThrows(StorageException.class, () -> SqliteProjectStorage.inspect(dir(), () -> fail()));
                Files.delete(database());
                Files.move(real, database());
            }
            open(store);
        }
    }

    @Test
    void busyCheckpointKeepsOldWriterAndLockUntilItCanDrain() throws Exception {
        try (var first = storage(); var second = storage()) {
            create(first);
            open(first);
            try (var reader = ProjectDatabase.connect(database(), true)) {
                reader.setAutoCommit(false);
                try (var query = reader.createStatement(); var rows = query.executeQuery("SELECT * FROM project")) {
                    assertTrue(rows.next());
                    await(first.write(project, session, this::add, result -> true));
                    assertEquals(BUSY, failure(first.close(project)));
                    assertEquals(BUSY, failure(second.openExclusive(project, dir())));
                    await(first.write(project, session, this::add, result -> true));
                }
            }
            await(first.close(project));
            open(second);
            assertEquals(2, await(second.read(project, session, SqliteProjectStorageTest::count)));
        }
    }

    @Test
    void refreshAfterLostWriterKeepsLockAndRejectsOldSessionOrChangedSchema() throws Exception {
        var valid = new AtomicBoolean();
        try (var first = new SqliteProjectStorage(List.of(CORE), versions -> {
            if (!valid.get()) throw new IllegalStateException("invalid snapshots");
        }); var second = storage()) {
            create(first);
            open(first);
            assertEquals(SESSION_INVALID, failure(first.refresh(project, UUID.randomUUID())));
            await(first.write(project, session, this::add, value -> true));
            assertEquals(COMMIT_UNKNOWN, failure(first.write(project, session, () -> {
                add();
                return sql().query("SELECT 1", row -> {
                    // Fault injection after writing, before JDBC can confirm the outcome.
                    row.getStatement().getConnection().close();
                    return true;
                });
            }, value -> true)));
            assertEquals(SESSION_INVALID, failure(first.write(project, session, this::add, value -> true)));
            try (var db = ProjectDatabase.connect(database(), false); var s = db.createStatement()) {
                s.executeUpdate("UPDATE schema_version SET checksum='invalid'");
                assertEquals(INVALID_PROJECT, failure(first.refresh(project, session)));
                assertEquals(SESSION_INVALID, failure(first.write(project, session, this::add, value -> true)));
                assertEquals(BUSY, failure(second.openExclusive(project, dir())));
                try (var repair = db.prepareStatement("UPDATE schema_version SET checksum=?")) {
                    repair.setString(1, CORE.checksum());
                    repair.executeUpdate();
                }
            }
            var rejected = assertThrows(CompletionException.class, () -> await(first.refresh(project, session)));
            assertInstanceOf(IllegalStateException.class, rejected.getCause());
            assertEquals(SESSION_INVALID, failure(first.write(project, session, this::add, value -> true)));
            valid.set(true);
            await(first.refresh(project, session));
            assertEquals(BUSY, failure(second.openExclusive(project, dir())));
            assertEquals(1, await(first.read(project, session, SqliteProjectStorageTest::count)));
            await(first.write(project, session, this::add, result -> true));
        }
    }

    @Test
    void refusesChangedChecksumsAndCorruptionWithoutWritingRepairs() throws Exception {
        try (var original = storage()) {
            create(original);
        }
        var changed = new Migration("core", 1, List.of("SELECT 2"));
        try (var upgrade = new SqliteProjectStorage(List.of(changed))) {
            assertEquals(INVALID_PROJECT, failure(upgrade.openExclusive(project, dir())));
        }
        // A valid SQLite file with a dangling reference must also fail closed.
        try (var db = DriverManager.getConnection("jdbc:sqlite:" + database()); var s = db.createStatement()) {
            s.execute("PRAGMA foreign_keys=OFF");
            s.execute("INSERT INTO item(owner) VALUES('not a project')");
        }
        try (var storage = storage()) {
            var before = Files.readAllBytes(database());
            assertEquals(INVALID_PROJECT, failure(storage.openExclusive(project, dir())));
            assertArrayEquals(before, Files.readAllBytes(database()));
            Files.writeString(database(), "not a database");
            assertEquals(INVALID_PROJECT, failure(storage.openExclusive(project, dir())));
            assertEquals("not a database", Files.readString(database()));
        }
    }
}
