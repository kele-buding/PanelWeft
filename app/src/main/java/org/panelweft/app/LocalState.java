package org.panelweft.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.Properties;

/** Only local preferences and navigation coordinates. Readers see one complete snapshot. */
final class LocalState {
    private LocalState() {}

    static Properties read(Path file) {
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            Properties properties = new Properties();
            properties.load(stream);
            return properties;
        } catch (IOException | IllegalArgumentException | SecurityException unavailable) {
            return new Properties();
        }
    }

    /** Shared preferences may also be changed by a separately launched process.
     * Lock a stable sibling because the destination itself is replaced atomically. */
    static synchronized void update(Path file, Properties changes) throws IOException {
        var home = Files.createDirectories(file.getParent());
        try (var channel = FileChannel.open(home.resolve(".preferences.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.lock()) {
            var values = read(file);
            values.putAll(changes);
            write(file, values);
        }
    }

    static void write(Path file, Properties data) throws IOException {
        var home = Files.createDirectories(file.getParent());
        var temp = Files.createTempFile(home, ".layout-", ".tmp");
        try {
            try (var stream = Files.newOutputStream(temp)) { data.store(stream, "PanelWeft"); }
            try {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException unavailable) {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
