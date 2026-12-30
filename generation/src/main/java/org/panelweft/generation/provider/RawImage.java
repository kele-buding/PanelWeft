package org.panelweft.generation.provider;

import java.util.Arrays;
import java.util.Objects;

import org.panelweft.api.Media;

/** One response image kept in memory only; B-S2-01 owns durable response handling. */
public record RawImage(Media media, byte[] bytes) {
    public RawImage {
        Objects.requireNonNull(media, "media");
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length == 0) {
            throw new IllegalArgumentException("empty image");
        }
        bytes = bytes.clone();
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RawImage image && media == image.media
                && Arrays.equals(bytes, image.bytes);
    }

    @Override
    public int hashCode() {
        return 31 * media.hashCode() + Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "RawImage[" + media + "," + bytes.length + " bytes]";
    }
}
