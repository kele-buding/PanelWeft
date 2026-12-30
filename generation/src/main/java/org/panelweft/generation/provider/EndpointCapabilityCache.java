package org.panelweft.generation.provider;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.panelweft.api.Endpoint;
import org.panelweft.api.ServiceSetting;

/**
 * In-memory, session-scoped capability cache. A hit requires the complete tested setting to
 * still match, including revision, address, model and enabled flag. Secret values are never keys.
 *
 * A probe ticket binds one result to the attempt that started it. Starting a probe, changing a
 * credential or clearing the cache invalidates older tickets, so late callbacks cannot publish
 * a result that is newer probes or credential events have already superseded.
 */
public final class EndpointCapabilityCache {
    private final Map<Endpoint, Slot> slots = new HashMap<>();
    private long globalGeneration;

    public synchronized Optional<ProbeView> find(ServiceSetting setting) {
        Objects.requireNonNull(setting, "setting");
        Slot slot = slots.get(setting.endpoint());
        ProbeView view = slot == null ? null : slot.view;
        return view != null && view.setting().equals(setting)
                ? Optional.of(view) : Optional.empty();
    }

    synchronized ProbeAttempt beginProbe(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        Slot slot = slots.computeIfAbsent(endpoint, ignored -> new Slot());
        slot.generation++;
        slot.view = null;
        return new ProbeAttempt(endpoint, slot.generation, globalGeneration);
    }

    synchronized boolean publish(ProbeAttempt attempt, ProbeView view) {
        Objects.requireNonNull(attempt, "attempt");
        Objects.requireNonNull(view, "view");
        if (!view.setting().endpoint().equals(attempt.endpoint())) {
            throw new IllegalArgumentException("probe result belongs to another endpoint");
        }
        Slot slot = slots.get(attempt.endpoint());
        if (slot == null || globalGeneration != attempt.globalGeneration()
                || slot.generation != attempt.generation()) {
            return false;
        }
        slot.view = view;
        return true;
    }

    synchronized boolean failProbe(ProbeAttempt attempt) {
        Objects.requireNonNull(attempt, "attempt");
        Slot slot = slots.get(attempt.endpoint());
        if (slot == null || globalGeneration != attempt.globalGeneration()
                || slot.generation != attempt.generation()) {
            return false;
        }
        slot.view = null;
        return true;
    }

    /** Key rotation or deletion must make the previous result unreadable. */
    public synchronized void invalidate(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        Slot slot = slots.computeIfAbsent(endpoint, ignored -> new Slot());
        slot.generation++;
        slot.view = null;
    }

    /** Project/session switch or an explicit reconfiguration checkpoint. */
    public synchronized void clear() {
        globalGeneration++;
        for (Slot slot : slots.values()) {
            slot.view = null;
        }
    }

    record ProbeAttempt(Endpoint endpoint, long generation, long globalGeneration) {
        ProbeAttempt {
            Objects.requireNonNull(endpoint, "endpoint");
        }
    }

    private static final class Slot {
        private long generation;
        private ProbeView view;
    }
}
