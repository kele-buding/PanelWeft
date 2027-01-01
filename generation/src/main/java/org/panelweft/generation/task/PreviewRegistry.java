package org.panelweft.generation.task;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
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
        return begin(session, shot, null);
    }

    public synchronized PreviewRequest begin(Session session, Ref shot, UUID step) {
        Key key = new Key(session, shot, step);
        Slot slot = slots.computeIfAbsent(key, ignored -> new Slot());
        slot.generation++;
        slot.preview = null;
        return new PreviewRequest(session, shot, slot.generation, globalGeneration, step);
    }

    public synchronized boolean register(PreviewRequest request, GenerationPreview preview) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(preview, "preview");
        Key key = key(preview);
        Slot slot = slots.get(key);
        if (!Objects.equals(request.step(), key.step()) || !request.session().equals(preview.session())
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
        Slot slot = slots.get(key(preview));
        return slot != null && preview.equals(slot.preview);
    }

    public synchronized Optional<GenerationPreview> find(Session session, Ref shot) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(shot, "shot");
        Slot slot = slots.get(new Key(session, shot, null));
        return Optional.ofNullable(slot == null ? null : slot.preview);
    }

    public synchronized void invalidate(GenerationPreview preview) {
        Objects.requireNonNull(preview, "preview");
        Slot slot = slots.get(key(preview));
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
                                 long globalGeneration, UUID step) {}

    private static Key key(GenerationPreview preview) {
        return new Key(preview.session(), preview.shot(),
                preview.plan() == null ? null : preview.plan().step().spec().id());
    }

    private record Key(Session session, Ref shot, UUID step) {}

    private static final class Slot {
        private long generation;
        private GenerationPreview preview;
    }
}
