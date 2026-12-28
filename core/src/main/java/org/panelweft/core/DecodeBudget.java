package org.panelweft.core;

import org.panelweft.api.Code;
import org.panelweft.api.Media;

/** A handle retains its reservation until its owner closes it. No waiting with a partial reservation. */
final class DecodeBudget {
    static final long MIB = 1L << 20;
    static final DecodeBudget SHARED = new DecodeBudget(Math.min(256 * MIB, Runtime.getRuntime().maxMemory() / 4));

    private final long limit;
    private long used;
    private long peak;

    DecodeBudget(long limit) {
        this.limit = limit;
    }

    record Header(Media media, int width, int height, int bytesPerPixel) {
        long estimate(long encoded) {
            if (width <= 0 || height <= 0 || width > 16384 || height > 16384
                    || (long) width * height > 32_000_000 || encoded <= 0 || encoded > Integer.MAX_VALUE) {
                throw new ArithmeticException("Image dimensions or encoded size exceed limits");
            }
            long stride = Math.addExact(Math.multiplyExact((long) width, bytesPerPixel), 7) & ~7L;
            // Source and decoder workspace, converted image and target, compressed bytes and read cache.
            long buffers = Math.multiplyExact(Math.addExact(Math.multiplyExact(2, stride), 8L * width), height);
            return Math.addExact(buffers, Math.addExact(Math.multiplyExact(encoded, 2), 8 * MIB));
        }
    }

    synchronized Reservation reserve(Header header, long encoded, boolean preparing) {
        long bytes;
        try {
            bytes = header.estimate(encoded);
        } catch (ArithmeticException invalid) {
            throw new ResourceFiles.Failure(preparing ? Code.INVALID_ARGUMENT : Code.RESOURCE_BUSY,
                    "图片尺寸或像素数超限，最长边 16384 像素，最多 3200 万像素");
        }
        if (bytes > limit && preparing) {
            throw new ResourceFiles.Failure(Code.INVALID_ARGUMENT, "单张图片所需解码内存超过上限");
        }
        if (bytes > limit - used) {
            throw new ResourceFiles.Failure(Code.RESOURCE_BUSY, "解码内存不足，请关闭预览或稍后重试");
        }
        used += bytes;
        peak = Math.max(peak, used);
        return new Reservation(bytes);
    }

    synchronized long used() { return used; }
    synchronized long peak() { return peak; }

    final class Reservation implements AutoCloseable {
        private long bytes;
        private Reservation(long bytes) { this.bytes = bytes; }

        @Override public void close() {
            synchronized (DecodeBudget.this) {
                used -= bytes;
                bytes = 0;
            }
        }
    }
}
