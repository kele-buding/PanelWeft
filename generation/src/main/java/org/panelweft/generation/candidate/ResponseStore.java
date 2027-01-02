package org.panelweft.generation.candidate;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

import org.panelweft.api.Media;
import org.panelweft.generation.provider.RawImage;

/**
 * B-private response staging under an app-authorized project directory. It keeps the original
 * encoded bytes, never decodes an image, and never accepts a client-supplied path component.
 */
public final class ResponseStore {
    public static final long DEFAULT_MAX_BYTES = 128L * 1024 * 1024;

    private final Path root;
    private final long maxBytes;

    public ResponseStore(Path authorizedDirectory) {
        this(authorizedDirectory, DEFAULT_MAX_BYTES);
    }

    public ResponseStore(Path authorizedDirectory, long maxBytes) {
        Objects.requireNonNull(authorizedDirectory, "authorizedDirectory");
        if (maxBytes <= 0) {
            throw new IllegalArgumentException("invalid response limit");
        }
        try {
            Path folder = authorizedDirectory.toAbsolutePath().normalize();
            if (folder.getParent() == null) throw new IllegalArgumentException("invalid response directory");
            Files.createDirectories(folder);
            // Ancestors may be aliases (e.g. /var on macOS). The project-owned leaf itself
            // must never redirect response files through a symlink or a directory junction.
            this.root = folder.getParent().toRealPath().resolve(folder.getFileName());
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS) || !root.equals(root.toRealPath()))
                throw new IllegalArgumentException("invalid response directory");
        } catch (IOException failure) {
            throw new IllegalArgumentException("cannot prepare response directory", failure);
        }
        this.maxBytes = maxBytes;
    }

    public long maxBytes() {
        return maxBytes;
    }

    public String finalRef(String partRef, Media media) {
        Objects.requireNonNull(media, "media");
        if (!partRef.endsWith(".part") || !safeName(partRef)) {
            throw new IllegalArgumentException("invalid part reference");
        }
        return partRef.substring(0, partRef.length() - ".part".length())
                + (media == Media.PNG ? ".png" : ".jpg");
    }

    public String partRefForFinal(String tempRef) {
        if (tempRef.endsWith(".png") || tempRef.endsWith(".jpg")) {
            return tempRef.substring(0, tempRef.length() - 4) + ".part";
        }
        throw new IllegalArgumentException("not a completed response reference");
    }

    public Path path(String ref) {
        if (!safeName(ref)) {
            throw new IllegalArgumentException("invalid response reference");
        }
        Path candidate = root.resolve(ref).normalize();
        if (!root.equals(candidate.getParent())) {
            throw new IllegalArgumentException("response reference escapes store");
        }
        return candidate;
    }

    public StagedResponse stage(RawImage image, String partRef) throws IOException {
        Objects.requireNonNull(image, "image");
        Objects.requireNonNull(partRef, "partRef");
        byte[] bytes = image.bytes();
        if (bytes.length > maxBytes) {
            throw new ResponseTooLargeException(bytes.length, maxBytes);
        }
        String finalRef = finalRef(partRef, image.media());
        Path part = path(partRef);
        Path target = path(finalRef);
        if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new FileAlreadyExistsException(target.toString());
        }
        String digest = sha256(bytes);
        if (!root.equals(root.toRealPath())) throw new IOException("response directory changed");
        Object created = null;
        try {
            try (var channel = FileChannel.open(part, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                created = identity(part);
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            if (!matches(part, digest, bytes.length)) {
                throw new IOException("staged response did not verify");
            }
        } catch (IOException failure) {
            // Only this writer can prove a failed, unpublished transfer. A previous partial file,
            // a replacement or an unidentifiable file must survive for explicit reconciliation.
            try {
                if (created != null && root.equals(root.toRealPath()) && created.equals(identity(part))) {
                    Files.deleteIfExists(part);
                }
            } catch (IOException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        return new StagedResponse(part, target, finalRef, digest, bytes.length);
    }

    private static Object identity(Path file) throws IOException {
        var attributes = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!attributes.isRegularFile()) return null;
        // Windows JDK 21 has no BasicFileAttributes.fileKey(). Keep the creation timestamp of
        // the name we exclusively created instead; a replacement is not ours to remove.
        return attributes.fileKey() != null ? attributes.fileKey() : attributes.creationTime();
    }

    public void publish(StagedResponse staged) throws IOException {
        Objects.requireNonNull(staged, "staged");
        if (Files.exists(staged.finalPath(), LinkOption.NOFOLLOW_LINKS)) {
            if (matches(staged.finalPath(), staged.sha256(), staged.byteSize())) return;
            throw new FileAlreadyExistsException(staged.finalPath().toString());
        }
        if (!root.equals(staged.finalPath().getParent())
                || !matches(staged.part(), staged.sha256(), staged.byteSize()))
            throw new IOException("staged response changed");
        Files.move(staged.part(), staged.finalPath(), StandardCopyOption.ATOMIC_MOVE);
    }

    public boolean matches(String ref, String expectedSha256, long expectedSize) throws IOException {
        return matches(path(ref), expectedSha256, expectedSize);
    }

    public boolean matches(Path file, String expectedSha256, long expectedSize) throws IOException {
        if (!root.equals(file.getParent()) || !root.equals(root.toRealPath())
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                || Files.size(file) != expectedSize || expectedSize > maxBytes) {
            return false;
        }
        try (var input = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var hash = digest();
            var block = new byte[64 * 1024];
            long total = 0;
            for (int n; (n = input.read(block)) != -1;) {
                if ((total += n) > expectedSize) return false;
                hash.update(block, 0, n);
            }
            return total == expectedSize && HexFormat.of().formatHex(hash.digest()).equals(expectedSha256);
        }
    }

    public static String sha256(byte[] bytes) {
        return HexFormat.of().formatHex(digest().digest(bytes));
    }

    private static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static boolean safeName(String ref) {
        if (ref == null || ref.isBlank() || ref.equals(".") || ref.equals("..")
                || ref.contains("/") || ref.contains("\\") || ref.indexOf('\0') >= 0) {
            return false;
        }
        try {
            return Path.of(ref).getNameCount() == 1;
        } catch (RuntimeException invalid) {
            return false;
        }
    }
}
