package org.panelweft.persistence;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.sqlite.SQLiteConfig;
import org.sqlite.SQLiteOpenMode;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.panelweft.persistence.StorageException.Reason.*;

/**
 * Narrow offline path for an independently checkpointed copy with broken foreign keys.
 * Normal inspect/open still require every foreign key. Never acquire a lock, repair or migrate here.
 */
public final class ReadOnlyDiagnostic {
    private ReadOnlyDiagnostic() {}

    public static <T> T inspectCopy(Path directory, UUID project, List<Migration> expected, Supplier<T> projection) {
        try {
            Path file = ProjectDirectory.checkedDatabase(directory);
            for (String name : List.of(".panelweft.lock", "panelweft.sqlite-wal", "panelweft.sqlite-journal",
                    "panelweft.sqlite-shm")) {
                if (!Files.notExists(file.resolveSibling(name), NOFOLLOW_LINKS)) throw new StorageException(FORBIDDEN);
            }
            var config = new SQLiteConfig();
            config.setReadOnly(true);
            config.resetOpenMode(SQLiteOpenMode.CREATE);
            config.enforceForeignKeys(true);
            String uri = "jdbc:sqlite:" + file.toUri().toASCIIString() + "?mode=ro&immutable=1";
            try (var db = config.createConnection(uri); var command = db.createStatement()) {
                command.execute("PRAGMA trusted_schema=OFF");
                command.execute("PRAGMA query_only=ON");
                try (var rows = command.executeQuery("PRAGMA integrity_check")) {
                    if (!rows.next() || !"ok".equals(rows.getString(1)) || rows.next()) {
                        throw new StorageException(INVALID_PROJECT);
                    }
                }
                return Sql.transaction(db, false, () -> {
                    var ids = Sql.current().query("SELECT id FROM project WHERE singleton=1", row -> row.getString(1));
                    if (!ids.equals(List.of(project.toString()))) throw new StorageException(INVALID_PROJECT);
                    for (var module : expected.stream().map(Migration::module).distinct().toList()) {
                        var migrations = expected.stream().filter(m -> m.module().equals(module)).toList();
                        var rows = Sql.current().query(
                                "SELECT version,checksum FROM schema_version WHERE module=? ORDER BY version",
                                row -> row.getInt(1) + "/" + row.getString(2), module);
                        if (!rows.equals(migrations.stream().map(m -> m.version() + "/" + m.checksum()).toList())) {
                            throw new StorageException(INVALID_PROJECT);
                        }
                    }
                    return projection.get();
                }, ignored -> false);
            }
        } catch (IOException | SQLException failure) {
            throw new StorageException(INVALID_PROJECT);
        }
    }
}
