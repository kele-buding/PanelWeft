package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;

/** All filesystem checks run on a worker. Nothing is created until the user confirms. */
final class SamplePaths {
    private SamplePaths() {}

    static Path defaultParent(Path home) {
        var suggested = home.resolve("PanelWeft");
        if (Files.notExists(suggested) || Files.isDirectory(suggested) && Files.isWritable(suggested)
                && !Files.exists(suggested.resolve("panelweft.sqlite"))) return suggested;
        return home;
    }

    static Path next(Path parent) throws IOException {
        if (!parent.isAbsolute()) throw new IllegalArgumentException("需要完整路径");
        var base = parent.normalize();
        if (Files.exists(base, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(base)) throw new NotDirectoryException(base.toString());
        for (int copy = 1; ; copy++) {
            String title = SampleProject.NAME + (copy == 1 ? "" : " (" + copy + ")");
            Path target = base.resolve(title);
            try {
                // Files, empty directories and dangling links all belong to someone else.
                Files.readAttributes(target, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException free) {
                return target;
            }
        }
    }

    /** Atomically reserve the exact preview. A race must not redirect the user's submission. */
    static Path reserve(Path target) throws IOException {
        Files.createDirectories(target.getParent());
        return Files.createDirectory(target);
    }
}
