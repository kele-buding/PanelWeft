package org.panelweft.generation.provider;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.panelweft.api.Endpoint;
import org.panelweft.api.ServiceSetting;

/**
 * In-memory, session-scoped capability cache. A hit requires the complete tested setting to
 * still match, including revision, address, model and enabled flag. Secret values are never keys.
 */
public final class EndpointCapabilityCache {
    private final ConcurrentMap<Endpoint, ProbeView> views = new ConcurrentHashMap<>();

    public Optional<ProbeView> find(ServiceSetting setting) {
        Objects.requireNonNull(setting, "setting");
        ProbeView view = views.get(setting.endpoint());
        return view != null && view.setting().equals(setting)
                ? Optional.of(view) : Optional.empty();
    }

    public void put(ProbeView view) {
        Objects.requireNonNull(view, "view");
        views.put(view.setting().endpoint(), view);
    }

    /** Key rotation or deletion must make the previous result unreadable. */
    public void invalidate(Endpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        views.remove(endpoint);
    }

    /** Project/session switch or an explicit reconfiguration checkpoint. */
    public void clear() {
        views.clear();
    }
}
