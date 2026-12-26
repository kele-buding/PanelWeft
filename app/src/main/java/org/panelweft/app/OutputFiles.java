package org.panelweft.app;

import com.sun.jna.*;
import com.sun.jna.win32.StdCallLibrary;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

/** Compare the actual objects the user authorized, including directory identity and hard-link aliases. */
final class OutputFiles {
    private OutputFiles() {}

    record Evidence(String identity, long length, String digest) {}
    private static final String TEMPORARY_STAMP = "org.panelweft.output-stamp";

    /** A Unix inode can be reused after a crash. Only recognize unfinished files with a matching stamp. */
    static void tagTemporary(Path path, UUID stamp) {
        if (Platform.isWindows()) return;
        try {
            var attributes = Files.getFileAttributeView(path, UserDefinedFileAttributeView.class, NOFOLLOW_LINKS);
            if (attributes != null) attributes.write(TEMPORARY_STAMP, StandardCharsets.US_ASCII.encode(stamp.toString()));
        } catch (IOException | UnsupportedOperationException unsupported) {
            // Without tags, publication still works. Unsealed files are retained on restart.
        }
    }

    static boolean tagged(Path path, UUID stamp, boolean remove) throws IOException {
        if (Platform.isWindows()) return true; // NTFS file IDs include the record sequence.
        var attributes = Files.getFileAttributeView(path, UserDefinedFileAttributeView.class, NOFOLLOW_LINKS);
        if (attributes == null) return false;
        try {
            if (attributes.size(TEMPORARY_STAMP) != 36) return false;
            var value = ByteBuffer.allocate(36);
            attributes.read(TEMPORARY_STAMP, value);
            if (!StandardCharsets.US_ASCII.decode(value.flip()).toString().equals(stamp.toString())) return false;
        } catch (IOException | UnsupportedOperationException unavailable) {
            return false;
        }
        if (remove) attributes.delete(TEMPORARY_STAMP);
        return true;
    }

    static String spelling(Path path) {
        String name = path.toString();
        return Platform.isMac() ? Normalizer.normalize(name, Normalizer.Form.NFC) : name;
    }

    static boolean validName(String value) {
        if (value == null || value.startsWith(".") || value.contains(":") || value.contains("/")
                || value.contains("\\") || !value.toLowerCase(Locale.ROOT).endsWith(".png")) return false;
        return !Platform.isWindows() || !value.matches("(?i)(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])\\..*");
    }

    static Path publicationMarker(Path target, String directoryId) {
        // Equivalent spellings on case-insensitive and normalization-insensitive volumes must contend.
        String name = Normalizer.normalize(target.getFileName().toString(), Normalizer.Form.NFC)
                .toUpperCase(Locale.ROOT);
        try {
            var bytes = (directoryId + "\n" + name).getBytes(StandardCharsets.UTF_8);
            var key = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            return target.resolveSibling(".panelweft-" + key + ".publishing");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    static String identity(Path path, boolean directory) throws IOException {
        return identity(path, directory, false);
    }

    static String identity(Path path, boolean directory, boolean publishedPair) throws IOException {
        var info = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if ((directory ? !info.isDirectory() : !info.isRegularFile()) || info.isSymbolicLink()
                || !spelling(path.toRealPath()).equals(spelling(path))) {
            throw new AccessDeniedException("unverified file type or alias");
        }
        int links = publishedPair ? 2 : 1;
        if (Platform.isWindows()) return windowsIdentity(path, directory, links);
        if (info.fileKey() == null || (!directory
                && (int) Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) != links)) {
            throw new AccessDeniedException("unverified identity or link count");
        }
        // Linux can report mtime as creationTime(), and macOS can adjust birth time on backdating.
        // Live grants additionally keep their files open to prevent reuse of a deleted inode.
        return info.fileKey().toString();
    }

    static Evidence evidence(Path path) throws IOException { return evidence(path, false); }

    static Evidence evidence(Path path, boolean publishedPair) throws IOException {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return null;
        String id = identity(path, false, publishedPair);
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = new DigestInputStream(Files.newInputStream(path, NOFOLLOW_LINKS), digest)) {
                long size = input.transferTo(OutputStream.nullOutputStream());
                if (!identity(path, false, publishedPair).equals(id)) throw new AccessDeniedException("changed");
                return new Evidence(id, size, HexFormat.of().formatHex(digest.digest()));
            }
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private interface Kernel extends StdCallLibrary {
        Kernel INSTANCE = Native.load("kernel32", Kernel.class);
        Pointer CreateFileW(WString name, int access, int share, Pointer attributes, int disposition,
                            int flags, Pointer template);
        boolean GetFileInformationByHandle(Pointer handle, FileInfo info);
        boolean CloseHandle(Pointer handle);
    }

    @Structure.FieldOrder({"attributes","created","accessed","written","volume","size","links","indexHigh","indexLow"})
    public static class FileInfo extends Structure {
        public int attributes;
        public int[] created = new int[2], accessed = new int[2], written = new int[2];
        public int volume;
        public int[] size = new int[2];
        public int links, indexHigh, indexLow;
    }

    private static String windowsIdentity(Path path, boolean directory, int links) throws IOException {
        try {
            // Open the reparse point itself, including directories. Never use creation time as a file ID.
            int backupSemantics = 0x02000000, openReparsePoint = 0x00200000;
            var api = Kernel.INSTANCE;
            var handle = api.CreateFileW(new WString(path.toString()), 0x80, 7, null, 3,
                    backupSemantics | openReparsePoint, null);
            if (handle == null || Pointer.nativeValue(handle) == -1L) throw new AccessDeniedException("handle");
            try {
                var info = new FileInfo();
                if (!api.GetFileInformationByHandle(handle, info) || (info.attributes & 0x400) != 0
                        || directory != ((info.attributes & 0x10) != 0) || (!directory && info.links != links)
                        || (info.indexHigh == 0 && info.indexLow == 0)) {
                    throw new AccessDeniedException("Windows file identity");
                }
                return info.volume + ":" + info.indexHigh + ":" + info.indexLow;
            } finally {
                api.CloseHandle(handle);
            }
        } catch (LinkageError unavailable) {
            throw new AccessDeniedException("native file identity unavailable");
        }
    }
}
