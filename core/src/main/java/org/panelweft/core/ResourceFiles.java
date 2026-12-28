package org.panelweft.core;

import org.panelweft.api.*;
import org.panelweft.core.DecodeBudget.Header;
import org.panelweft.core.ResourceLedger.Stored;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.UUID;
import java.util.zip.CRC32;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;

/** File operations and decoding run off both the UI and project transaction threads. */
final class ResourceFiles {
    static final class Failure extends RuntimeException {
        final Code code;
        Failure(Code code, String message) { super(message); this.code = code; }
    }

    record Image(Header header, String digest, byte[] bytes, DecodeBudget.Reservation reservation)
            implements AutoCloseable {
        @Override public void close() { reservation.close(); }
    }

    record Staged(Path temporary, Header header, String digest, boolean mismatch, String key,
                  ResourceOperations.FileIdentity identity) implements AutoCloseable {
        @Override public void close() throws IOException {
            if (Files.exists(temporary, NOFOLLOW_LINKS) && identity.identify(temporary, false).equals(key)) {
                Files.delete(temporary);
            }
        }
    }

    private final Path root;
    private final DecodeBudget budget;
    private final ResourceOperations.FileIdentity identity;

    ResourceFiles(Path root, DecodeBudget budget, ResourceOperations.FileIdentity identity) throws IOException {
        if (Files.isSymbolicLink(root)) throw new AccessDeniedException("project directory");
        this.root = root.toRealPath();
        this.budget = budget;
        this.identity = identity;
    }

    // Isolated core tests have no platform adapter. The app additionally uses a native NTFS file ID.
    static String basicIdentity(Path path, boolean directory) throws IOException {
        var attr = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!path.equals(path.toRealPath()) || (directory ? !attr.isDirectory() : !attr.isRegularFile())
                || (!directory && path.getFileSystem().supportedFileAttributeViews().contains("unix")
                && (int) Files.getAttribute(path, "unix:nlink", NOFOLLOW_LINKS) != 1)) {
            throw new AccessDeniedException("managed object");
        }
        return attr.fileKey() == null ? attr.creationTime().toString() : attr.fileKey().toString();
    }

    private Path folder(String name) throws IOException {
        Path path = root.resolve(name);
        if (!Files.isDirectory(path, NOFOLLOW_LINKS) || !path.equals(path.toRealPath())) {
            throw new AccessDeniedException("managed directory");
        }
        identity.identify(path, true);
        return path;
    }

    private static BasicFileAttributes regular(Path file) throws IOException {
        var attr = Files.readAttributes(file, BasicFileAttributes.class, NOFOLLOW_LINKS);
        if (!attr.isRegularFile() || !Files.isReadable(file)) throw new AccessDeniedException("image");
        return attr;
    }

    Path original(ResourceId id) throws IOException {
        Path path = folder("resources").resolve(id.value().toString());
        regular(path);
        identity.identify(path, false);
        return path;
    }

    Staged stage(Path authorized) throws IOException {
        var source = regular(authorized);
        var tmp = folder("tmp").resolve(UUID.randomUUID().toString());
        if (source.size() > Integer.MAX_VALUE || source.size() > 128 * DecodeBudget.MIB) {
            throw new Failure(Code.INVALID_ARGUMENT, "单张编码文件超过 128 MiB");
        }
        if (Files.getFileStore(tmp.getParent()).getUsableSpace() < source.size()) {
            throw new Failure(Code.PERSISTENCE_ERROR, "项目空间不足");
        }
        String key = null;
        try {
            try (var in = FileChannel.open(authorized, READ, NOFOLLOW_LINKS);
                 var out = FileChannel.open(tmp, WRITE, CREATE_NEW, NOFOLLOW_LINKS)) {
                key = identity.identify(tmp, false);
                var buffer = ByteBuffer.allocate(64 * 1024);
                while (in.read(buffer) != -1) {
                    if (in.position() > source.size()) throw new IOException("input changed");
                    buffer.flip();
                    while (buffer.hasRemaining()) out.write(buffer);
                    buffer.clear();
                }
                if (out.position() != source.size()) throw new IOException("input changed");
                out.force(true);
            }
            try (var image = decode(tmp, null, null)) {
                String file = authorized.getFileName().toString().toLowerCase(Locale.ROOT);
                boolean matches = image.header.media() == Media.PNG ? file.endsWith(".png")
                        : file.endsWith(".jpeg") || file.endsWith(".jpg");
                if (!key.equals(identity.identify(tmp, false))) throw new AccessDeniedException("staging changed");
                return new Staged(tmp, image.header, image.digest, !matches, key, identity);
            }
        } catch (IOException | RuntimeException | Error failure) {
            if (key != null && Files.exists(tmp, NOFOLLOW_LINKS) && key.equals(identity.identify(tmp, false))) {
                Files.delete(tmp);
            }
            throw failure;
        }
    }

    private void checkStage(Staged staged) throws IOException {
        if (!folder("tmp").equals(staged.temporary.getParent())
                || !staged.key.equals(identity.identify(staged.temporary, false))) {
            throw new AccessDeniedException("staging");
        }
    }

    boolean sameBytes(Staged staged, ResourceId id) throws IOException {
        checkStage(staged);
        var existing = original(id);
        String before = identity.identify(existing, false);
        try (var first = Files.newInputStream(staged.temporary, NOFOLLOW_LINKS);
             var second = Files.newInputStream(existing, NOFOLLOW_LINKS)) {
            var left = new byte[64 * 1024];
            var right = new byte[left.length];
            for (int n; (n = first.readNBytes(left, 0, left.length)) != 0;) {
                if (second.readNBytes(right, 0, n) != n || !Arrays.equals(left, 0, n, right, 0, n)) return false;
            }
            return second.read() == -1 && before.equals(identity.identify(existing, false));
        }
    }

    Stored publish(Staged staged) throws IOException {
        ResourceId id = new ResourceId(UUID.randomUUID());
        Path target = folder("resources").resolve(id.value().toString());
        checkStage(staged);
        // Same volume and a fresh UUID. Never pass REPLACE_EXISTING, even for identical bytes.
        Files.move(staged.temporary, target);
        var header = staged.header;
        var stored = new Stored(new ImageInfo(id, header.media(), header.width(), header.height(), Access.AVAILABLE),
                staged.digest, 0);
        try (var in = Files.newInputStream(original(id), READ, NOFOLLOW_LINKS)) {
            MessageDigest digest = sha();
            byte[] buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) >= 0;) digest.update(buffer, 0, n);
            if (!HexFormat.of().formatHex(digest.digest()).equals(staged.digest)) {
                throw new IOException("publication mismatch");
            }
        }
        return stored;
    }

    Image read(Stored stored, ReadImage request) throws IOException {
        var path = original(stored.info().id());
        var key = identity.identify(path, false);
        var before = regular(path);
        var image = decode(path, stored, request);
        try {
            var after = regular(path);
            if (!key.equals(identity.identify(path, false)) || before.size() != after.size()
                    || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
                throw new Failure(Code.RESOURCE_BUSY, "原件正在变化，请稍后核实");
            }
            return image;
        } catch (IOException | RuntimeException changed) {
            image.close();
            throw changed;
        }
    }

    // A second, independent read distinguishes actual damage from transient file and decoder errors.
    Access verify(Stored expected) {
        try (var ignored = read(expected, null)) {
            return Access.AVAILABLE;
        } catch (NoSuchFileException missing) {
            return Access.MISSING;
        } catch (AccessDeniedException denied) {
            return Access.DENIED;
        } catch (IOException failed) {
            // Corruption needs evidence. A transient read error alone cannot change the durable state.
            try {
                var file = original(expected.info().id());
                var key = identity.identify(file, false);
                var before = regular(file);
                if (before.size() > 128 * DecodeBudget.MIB) return Access.UNCHECKED;
                var digest = sha();
                try (var input = new java.security.DigestInputStream(Files.newInputStream(file, READ,
                        NOFOLLOW_LINKS), digest)) {
                    input.transferTo(OutputStream.nullOutputStream());
                }
                var after = regular(file);
                if (!key.equals(identity.identify(file, false)) || before.size() != after.size()
                        || !before.lastModifiedTime().equals(after.lastModifiedTime())) return Access.UNCHECKED;
                if (!expected.digest().equals(HexFormat.of().formatHex(digest.digest()))) return Access.CORRUPT;
            } catch (IOException transientFailure) {
                return Access.UNCHECKED;
            }
            return Access.UNCHECKED;
        }
    }

    private static MessageDigest sha() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private Image decode(Path file, Stored expected, ReadImage request) throws IOException {
        DecodeBudget.Reservation reservation = null;
        try (var channel = FileChannel.open(file, READ, NOFOLLOW_LINKS)) {
            long size = channel.size();
            if (size < 8) throw new EOFException();
            Header header = header(new DataInputStream(Channels.newInputStream(channel)));
            if (expected != null && (expected.info().format() != header.media()
                    || expected.info().width() != header.width() || expected.info().height() != header.height())) {
                throw new IOException("image metadata mismatch");
            }
            reservation = budget.reserve(header, size, expected == null);
            channel.position(0);
            var bytes = new byte[Math.toIntExact(size)];
            var data = new DataInputStream(Channels.newInputStream(channel));
            data.readFully(bytes);
            if (data.read() != -1 || !header.equals(header(new DataInputStream(new ByteArrayInputStream(bytes))))) {
                throw new IOException("input changed");
            }
            String digest = HexFormat.of().formatHex(sha().digest(bytes));
            if (expected != null && !digest.equals(expected.digest())) throw new IOException("digest mismatch");
            checkEncoding(header.media(), bytes);
            byte[] result = decodePixels(header, bytes, request);
            return new Image(header, digest, result, reservation);
        } catch (IOException | RuntimeException | Error failure) {
            if (reservation != null) reservation.close();
            throw failure;
        }
    }

    /** Read a bounded PNG IHDR or JPEG SOF without asking an ImageReader to allocate pixels. */
    static Header header(DataInputStream in) throws IOException {
        int prefix = in.readUnsignedShort();
        if (prefix == 0x8950) {
            if (in.readUnsignedShort() != 0x4e47 || in.readInt() != 0x0d0a1a0a
                    || in.readInt() != 13 || in.readInt() != 0x49484452) throw new IOException("PNG header");
            int width = in.readInt(), height = in.readInt(), depth = in.readUnsignedByte();
            int type = in.readUnsignedByte();
            boolean validDepth = switch (type) {
                case 0 -> depth == 1 || depth == 2 || depth == 4 || depth == 8 || depth == 16;
                case 3 -> depth == 1 || depth == 2 || depth == 4 || depth == 8;
                case 2, 4, 6 -> depth == 8 || depth == 16;
                default -> false;
            };
            if (!validDepth || in.readUnsignedShort() != 0 || in.readUnsignedByte() > 1) {
                throw new IOException("PNG layout");
            }
            return new Header(Media.PNG, width, height, depth == 16 ? 8 : 4);
        }
        if (prefix == 0xffd8) {
            for (int remaining = 1 << 20; remaining > 4;) {
                if (in.readUnsignedByte() != 0xff) break;
                int marker = in.readUnsignedByte();
                if (marker == 0xff) { // JPEG permits fill bytes between segments.
                    while (marker == 0xff && --remaining > 4) marker = in.readUnsignedByte();
                }
                int length = in.readUnsignedShort();
                remaining -= length + 2;
                if (length < 2 || remaining < 0) break;
                if (marker >= 0xc0 && marker <= 0xc2) {
                    if (in.readUnsignedByte() != 8) break;
                    int height = in.readUnsignedShort(), width = in.readUnsignedShort();
                    int components = in.readUnsignedByte();
                    if ((components != 1 && components != 3 && components != 4)
                            || length != 8 + 3 * components) break;
                    return new Header(Media.JPEG, width, height, 4);
                }
                if (marker == 0xda || marker == 0xd9) break;
                in.skipNBytes(length - 2L);
            }
        }
        throw new IOException("invalid or unsupported header");
    }

    private static void checkEncoding(Media media, byte[] bytes) throws IOException {
        int end = bytes.length;
        if (media == Media.JPEG) {
            if (bytes[end-2] != (byte) 0xff || bytes[end-1] != (byte) 0xd9) throw new EOFException();
            return;
        }
        // ImageIO can decode the pixels of a truncated PNG without noticing a missing IEND or bad CRC.
        var chunks = ByteBuffer.wrap(bytes).position(8);
        var crc = new CRC32();
        while (chunks.remaining() >= 12) {
            int count = chunks.getInt(), start = chunks.position(), type = chunks.getInt();
            if (count < 0 || count > chunks.remaining() - 4) throw new IOException("invalid chunk");
            crc.reset();
            crc.update(bytes, start, count + 4);
            chunks.position(chunks.position() + count);
            if (chunks.getInt() != (int) crc.getValue()) throw new IOException("CRC mismatch");
            if (type == 0x49454e44 && count == 0 && !chunks.hasRemaining()) return;
        }
        throw new EOFException();
    }

    private static byte[] decodePixels(Header header, byte[] bytes, ReadImage request) throws IOException {
        var reader = ImageIO.getImageReadersByFormatName(header.media().name()).next();
        try (var in = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            reader.setInput(in, true, true);
            boolean[] warning = {false};
            reader.addIIOReadWarningListener((source, message) -> warning[0] = true);
            if (reader.getWidth(0) != header.width() || reader.getHeight(0) != header.height()) {
                throw new IOException("image dimensions changed");
            }
            var decoded = reader.read(0);
            if (warning[0] || decoded == null) throw new IOException("invalid pixels");
            if (request == null || request.use() != ReadUse.THUMBNAIL) return bytes;
            double scale = Math.min(1, Math.min((double) request.width() / header.width(),
                    (double) request.height() / header.height()));
            if (scale == 1) return bytes;
            int width = Math.max(1, (int) Math.round(header.width() * scale));
            int height = Math.max(1, (int) Math.round(header.height() * scale));
            var target = new BufferedImage(width, height,
                    header.media() == Media.PNG ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB);
            var g = target.createGraphics();
            try {
                g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                g.drawImage(decoded, 0, 0, width, height, null);
            } finally {
                g.dispose();
            }
            var buffer = new ByteArrayOutputStream();
            try (var out = new MemoryCacheImageOutputStream(buffer)) {
                if (!ImageIO.write(target, header.media().name(), out)) throw new IOException("thumbnail encoder");
            }
            return buffer.toByteArray();
        } catch (RuntimeException failure) {
            throw new IOException("decoder error");
        } finally {
            reader.dispose();
        }
    }
}
