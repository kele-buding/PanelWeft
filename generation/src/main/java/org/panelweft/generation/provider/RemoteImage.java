package org.panelweft.generation.provider;

import java.net.URI;
import java.util.Objects;

import org.panelweft.api.Media;

/**
 * A provider-returned image reference. It is not a local candidate and its URL is never logged,
 * shown in a task message or treated as image bytes.
 */
public record RemoteImage(String url, Media media) {
    public RemoteImage {
        Objects.requireNonNull(url, "url");
        Objects.requireNonNull(media, "media");
        URI parsed = URI.create(url);
        if (!"https".equalsIgnoreCase(parsed.getScheme()) || parsed.getHost() == null
                || parsed.getUserInfo() != null) {
            throw new IllegalArgumentException("invalid provider image reference");
        }
    }

    @Override
    public String toString() {
        return "RemoteImage[redacted]";
    }
}
