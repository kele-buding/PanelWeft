package org.panelweft.generation.task;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

import org.panelweft.api.Ref;
import org.panelweft.api.Session;

/**
 * Session-local latest-preview registry. A preview request takes an ordering ticket before any
 * asynchronous resolution starts, so a slower older request cannot replace a newer preview.
 * Registration, invalidation and final confirmation admission share one lock.
 */
public final class PreviewRegistry {
    private final Map<Key, Slot> slots = new HashMap<>();
    private long globalGeneration;

    public synchronized PreviewRequest begin(Session session, Ref shot) {
        Key key = new Key(session, shot);
        Slot slot = slots.computeIfAbsent(key, ignored -> new Slot());
        slot.generation++;
        slot.preview = null;
        return new PreviewRequest(session, shot, slot.generation, globalGeneration);
    }

    public synchronized boolean register(PreviewRequest request, GenerationPreview preview) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(preview, "preview");
        Key key = new Key(preview.session(), preview.shot());
        Slot slot = slots.get(key);
        if (!request.session().equals(preview.session())
                || !request.shot().equals(preview.shot()) || slot == null
                || globalGeneration != request.globalGeneration()
                || slot.generation != request.generation()) {
            return false;
        }
        slot.preview = preview;
        return true;
    }

    public synchronized boolean isCurrent(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        Slot slot = slots.get(new Key(preview.session(), preview.shot()));
        return slot != null && preview.equals(slot.preview);
    }

    public synchronized Optional<GenerationPreview> find(Session session, Ref shot) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(shot, "shot");
        Slot slot = slots.get(new Key(session, shot));
        return Optional.ofNullable(slot == null ? null : slot.preview);
    }

    public synchronized void invalidate(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        Slot slot = slots.get(new Key(preview.session(), preview.shot()));
        if (slot != null && preview.equals(slot.preview)) {
            slot.generation++;
            slot.preview = null;
        }
    }

    public synchronized void clear() {
        globalGeneration++;
        for (Slot slot : slots.values()) {
            slot.preview = null;
        }
    }

    /** Admission of a final write and preview replacement are mutually exclusive. */
    public synchronized <T> T locked(Supplier<T> work) {
        Objects.requireNonNull(work, "work");
        return work.get();
    }

    public record PreviewRequest(Session session, Ref shot, long generation,
                                 long globalGeneration) {}

    private record Key(Session session, Ref shot) {}

    private static final class Slot {
        private long generation;
        private GenerationPreview preview;
    }
}
