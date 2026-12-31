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
            Files.createDirectories(authorizedDirectory);
            this.root = authorizedDirectory.toRealPath();
            if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("response directory is not a directory");
            }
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
        try (var channel = FileChannel.open(part, StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            ByteBuffer buffer = ByteBuffer.wrap(bytes);
            while (buffer.hasRemaining()) {
                channel.write(buffer);
            }
            channel.force(true);
        }
        if (!matches(part, digest, bytes.length)) {
            throw new IOException("staged response did not verify");
        }
        return new StagedResponse(part, target, finalRef, digest, bytes.length);
    }

    public void publish(StagedResponse staged) throws IOException {
        Objects.requireNonNull(staged, "staged");
        if (!Files.exists(staged.part(), LinkOption.NOFOLLOW_LINKS)) {
            if (Files.exists(staged.finalPath(), LinkOption.NOFOLLOW_LINKS)) {
                return;
            }
            throw new IOException("staged response is missing");
        }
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
        return sha256(Files.readAllBytes(file)).equals(expectedSha256);
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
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
