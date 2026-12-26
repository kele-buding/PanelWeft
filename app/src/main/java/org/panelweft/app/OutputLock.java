package org.panelweft.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** Output directories can be shared between projects. Never recover another renderer's live grant. */
final class OutputLock implements AutoCloseable {
    // Closing a second descriptor on POSIX can release all of this process's locks on a file.
    private static final Set<UUID> ACTIVE = ConcurrentHashMap.newKeySet();
    private final UUID stamp;
    private final FileChannel channel;
    private final Path marker;
    private final String identity;

    private OutputLock(UUID stamp, FileChannel channel, Path marker, String identity) {
        this.stamp = stamp;
        this.channel = channel;
        this.marker = marker;
        this.identity = identity;
    }

    static OutputLock acquire(Path journal, UUID stamp, boolean create) throws IOException {
        var marker = journal.resolve(stamp + ".owner");
        if (!ACTIVE.add(stamp)) throw new IOException("Output still active");
        FileChannel channel = null;
        boolean acquired = false;
        try {
            String prior = create ? null : OutputFiles.identity(marker, false);
            channel = create ? FileChannel.open(marker, CREATE_NEW, WRITE, NOFOLLOW_LINKS)
                    : FileChannel.open(marker, WRITE, NOFOLLOW_LINKS);
            if (channel.tryLock() == null) throw new IOException("Output still active");
            var current = OutputFiles.identity(marker, false);
            if (!create && !current.equals(prior)) throw new IOException("Output owner changed");
            acquired = true;
            return new OutputLock(stamp, channel, marker, current);
        } catch (OverlappingFileLockException overlap) {
            throw new IOException("Output still active", overlap);
        } finally {
            if (!acquired) {
                try {
                    if (channel != null) channel.close();
                } finally {
                    ACTIVE.remove(stamp);
                }
            }
        }
    }

    @Override public synchronized void close() {
        if (!channel.isOpen()) return;
        try {
            channel.close();
            if (Files.notExists(marker.resolveSibling(stamp + ".grant"), NOFOLLOW_LINKS)
                    && identity.equals(OutputFiles.identity(marker, false))) {
                Files.delete(marker);
            }
        } catch (IOException | SecurityException ignored) {
            // Keep evidence for the next authorized recovery.
        } finally {
            ACTIVE.remove(stamp);
        }
    }
}
