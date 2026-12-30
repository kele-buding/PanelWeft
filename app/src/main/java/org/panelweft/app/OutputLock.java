package org.panelweft.app;

import com.sun.jna.Platform;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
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
    private final List<FileChannel> retained = new ArrayList<>();

    private OutputLock(UUID stamp, FileChannel channel, Path marker, String identity) {
        this.stamp = stamp;
        this.channel = channel;
        this.marker = marker;
        this.identity = identity;
    }

    void retain(Path path, String expected) throws IOException {
        if (Platform.isWindows()) return;
        retained.add(FileChannel.open(path, READ, NOFOLLOW_LINKS));
        if (!expected.equals(OutputFiles.identity(path, false))) throw new IOException("Output changed");
    }

    /** CREATE_NEW is the mutex. An existing marker is never opened for writing or reused. */
    record Publication(Path marker, String identity, UUID stamp, FileChannel channel) implements AutoCloseable {
        static Publication acquire(Path target, String directory, UUID stamp) throws IOException {
            var marker = OutputFiles.publicationMarker(target, directory);
            var channel = FileChannel.open(marker, CREATE_NEW, WRITE, NOFOLLOW_LINKS);
            try {
                var id = OutputFiles.identity(marker, false);
                var bytes = ByteBuffer.wrap(token(stamp));
                while (bytes.hasRemaining()) channel.write(bytes);
                channel.force(true);
                return new Publication(marker, id, stamp, channel);
            } catch (IOException | RuntimeException error) {
                channel.close();
                throw error;
            }
        }

        private static byte[] token(UUID stamp) {
            return ("PanelWeft output " + stamp).getBytes(StandardCharsets.US_ASCII);
        }

        boolean owned() throws IOException { return owned(marker, identity, stamp); }

        private static boolean owned(Path marker, String expected, UUID stamp) throws IOException {
            if (expected == null || Files.notExists(marker, NOFOLLOW_LINKS)
                    || !expected.equals(OutputFiles.identity(marker, false))) return false;
            var token = token(stamp);
            try (var in = Files.newInputStream(marker, NOFOLLOW_LINKS)) {
                if (!Arrays.equals(token, in.readNBytes(token.length + 1))) return false;
            }
            return expected.equals(OutputFiles.identity(marker, false));
        }

        static void removeOwned(Path marker, String expected, UUID stamp) throws IOException {
            if (owned(marker, expected, stamp)) Files.delete(marker);
        }

        @Override public void close() throws IOException {
            try (channel) {
                removeOwned(marker, identity, stamp);
            }
        }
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
        for (var held : retained) {
            try { held.close(); } catch (IOException ignored) {}
        }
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
