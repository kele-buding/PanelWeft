package org.panelweft.persistence;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.WRITE;
import static org.panelweft.persistence.StorageException.Reason.*;

/** The lock file stays on disk. Only the holder of its OS lock may modify the database. */
final class ProjectDirectory implements AutoCloseable {
    private static final String LOCK = ".panelweft.lock";
    private static final String DATABASE = "panelweft.sqlite";
    private static final List<String> FOLDERS = List.of("resources", "tmp", "quarantine", "cache", "exports");
    // On Unix, closing a second descriptor for a locked file can release the first lock.
    private static final Set<Path> HELD = ConcurrentHashMap.newKeySet();

    private final Path root;
    private final FileChannel channel;
    private final Object lockKey;
    private Object databaseKey;

    private ProjectDirectory(Path root, FileChannel channel) throws IOException {
        this.root = root;
        this.channel = channel;
        this.lockKey = fileKey(root.resolve(LOCK));
    }

    static ProjectDirectory acquire(Path directory, boolean empty, boolean create) throws IOException {
        if (create && Files.notExists(directory, NOFOLLOW_LINKS)) {
            Files.createDirectory(directory);
        }
        Path root = resolve(directory);
        if (!Files.isWritable(root)) {
            throw new StorageException(FORBIDDEN);
        }
        if (!HELD.add(root)) {
            throw new StorageException(BUSY);
        }
        FileChannel channel = null;
        try {
            var lock = root.resolve(LOCK);
            if (Files.exists(lock, NOFOLLOW_LINKS)) {
                fileKey(lock);
            }
            if (empty) {
                requireEmpty(root);
            } else {
                checkedDatabase(root);
            }
            channel = FileChannel.open(lock, CREATE, WRITE, NOFOLLOW_LINKS);
            if (channel.tryLock() == null) {
                throw new StorageException(BUSY);
            }
            ProjectDirectory result = new ProjectDirectory(root, channel);
            if (empty) {
                requireEmpty(root);
            } else {
                result.databaseKey = fileKey(checkedDatabase(root));
                result.verify();
            }
            return result;
        } catch (IOException | RuntimeException e) {
            try {
                if (channel != null) {
                    channel.close();
                }
            } finally {
                HELD.remove(root);
            }
            if (e instanceof OverlappingFileLockException) {
                throw new StorageException(BUSY);
            }
            throw e;
        }
    }

    private static Path resolve(Path path) throws IOException {
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) {
            throw new StorageException(INVALID_PROJECT);
        }
        return path.toRealPath();
    }

    static Path checkedDatabase(Path directory) throws IOException {
        Path root = resolve(directory);
        Path db = root.resolve(DATABASE);
        fileKey(db);
        for (String suffix : List.of("-wal", "-shm", "-journal")) {
            Path sidecar = root.resolve(DATABASE + suffix);
            if (Files.exists(sidecar, NOFOLLOW_LINKS)) {
                fileKey(sidecar);
            }
        }
        for (String name : FOLDERS) {
            Path folder = root.resolve(name);
            if (Files.exists(folder, NOFOLLOW_LINKS) && !Files.isDirectory(folder, NOFOLLOW_LINKS)) {
                throw new StorageException(FORBIDDEN);
            }
        }
        return db;
    }

    private static Object fileKey(Path file) throws IOException {
        var attr = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attr.isRegularFile()) {
            throw new StorageException(FORBIDDEN);
        }
        if (file.getFileSystem().supportedFileAttributeViews().contains("unix")
                && (int) Files.getAttribute(file, "unix:nlink", NOFOLLOW_LINKS) != 1) {
            throw new StorageException(FORBIDDEN);
        }
        // The Windows provider can return no file key. Compare the canonical
        // name and creation time there while holding the project lock.
        return attr.fileKey() != null ? attr.fileKey() : List.of(file.toRealPath(), attr.creationTime());
    }

    private static void requireEmpty(Path root) throws IOException {
        try (var contents = Files.list(root)) {
            if (contents.anyMatch(path -> !path.getFileName().toString().equals(LOCK))) {
                throw new StorageException(INVALID_PROJECT);
            }
        }
    }

    void initialize() throws IOException {
        requireEmpty(root);
        for (String folder : FOLDERS) {
            Files.createDirectory(root.resolve(folder));
        }
        databaseKey = fileKey(Files.createFile(database()));
        verify();
    }

    Path database() {
        return root.resolve(DATABASE);
    }

    void verify() {
        try {
            if (!lockKey.equals(fileKey(root.resolve(LOCK)))
                    || !databaseKey.equals(fileKey(checkedDatabase(root)))
                    || !Files.isWritable(database()) || !Files.isWritable(root)) {
                throw new StorageException(FORBIDDEN);
            }
        } catch (IOException e) {
            throw new StorageException(FORBIDDEN);
        }
    }

    /** All migrations in this release are database-only, with no resource changes. */
    Path backup() throws IOException {
        verify();
        Path backups = root.resolve("backups");
        if (Files.notExists(backups, NOFOLLOW_LINKS)) {
            Files.createDirectory(backups);
        }
        if (!Files.isDirectory(backups, NOFOLLOW_LINKS)) {
            throw new StorageException(FORBIDDEN);
        }
        var copy = Files.createDirectory(backups.resolve(UUID.randomUUID().toString())).resolve(DATABASE);
        Files.copy(database(), copy);
        if (Files.mismatch(database(), copy) != -1) {
            throw new StorageException(PERSISTENCE_ERROR);
        }
        return copy;
    }

    @Override
    public void close() throws IOException {
        try {
            channel.close();
        } finally {
            HELD.remove(root);
        }
    }
}
