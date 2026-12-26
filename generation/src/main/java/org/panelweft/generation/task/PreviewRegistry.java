package org.panelweft.generation.task;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.panelweft.api.Ref;
import org.panelweft.api.Session;

/**
 * Session-local latest-preview registry. A new preview for the same session and shot invalidates
 * the prior confirmations for that draft; no secret or original image byte enters this cache.
 */
public final class PreviewRegistry {
    private final ConcurrentMap<Key, GenerationPreview> current = new ConcurrentHashMap<>();

    public void register(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        current.put(new Key(preview.session(), preview.shot()), preview);
    }

    public boolean isCurrent(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        return preview.equals(current.get(new Key(preview.session(), preview.shot())));
    }

    public Optional<GenerationPreview> find(Session session, Ref shot) {
        return Optional.ofNullable(current.get(new Key(session, shot)));
    }

    public void invalidate(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        current.remove(new Key(preview.session(), preview.shot()), preview);
    }

    public void clear() {
        current.clear();
    }

    private record Key(Session session, Ref shot) {}
}
