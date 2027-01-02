package org.panelweft.generation.workspace;

import java.time.Clock;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import javafx.application.Platform;
import javafx.stage.Window;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.*;

/** Shared settings dialog. The welcome window has no project, task repository or inference port. */
public interface ServiceSession {
    ServiceConfiguration config();
    ServiceSetting selected();
    ServiceSetting latestSaved();
    static boolean newer(ServiceSetting current, ServiceSetting next) {
        return current != null && current.endpoint().id().equals(next.endpoint().id())
                && current.revision() > next.revision();
    }
    void configurationChanged(ServiceSetting setting);
    void settingsChanged(ServiceSetting setting);
    Runnable onSettings(Runnable listener);
    boolean supportsReal();
    ConnectionService connections();
    void invalidate(Endpoint endpoint);
    boolean verified(ServiceSetting setting);
    void runLater(Runnable update);

    default void settings(Window owner) { ServiceSettings.show(this, owner); }

    static ServiceSession launcher(PlatformService platform, CredentialStore store, ProviderProbe probe) {
        return new ServiceSession() {
            private final EndpointCapabilityCache cache = new EndpointCapabilityCache();
            private final CredentialGuard guard = new CredentialGuard(store, cache);
            private final ConnectionService checks = new ConnectionService(cache, guard, probe, Clock.systemUTC());
            private final ServiceConfiguration services = new ServiceConfiguration(platform, guard, checks, cache::invalidate);
            private final Set<Runnable> listeners = new LinkedHashSet<>();
            private ServiceSetting choice = LocalGeneration.MOCK;

            private ServiceSetting saved;
            public ServiceSetting latestSaved() { return saved; }
            public void configurationChanged(ServiceSetting next) {
                cache.clear();
                runLater(() -> {
                    if (ServiceSession.newer(saved, next)) return;
                    saved = next;
                    if (choice.equals(next) || ServiceSession.newer(choice, next)) return;
                    settingsChanged(choice.endpoint().mode() == Mode.REAL && next.enabled() ? next : LocalGeneration.MOCK);
                });
            }
            public ServiceConfiguration config() { return services; }
            public ServiceSetting selected() { return choice; }
            public boolean supportsReal() { return true; }
            public ConnectionService connections() { return checks; }
            public void invalidate(Endpoint endpoint) { cache.invalidate(endpoint); }
            public boolean verified(ServiceSetting setting) { return false; }
            public void runLater(Runnable action) { Platform.runLater(action); }
            public void settingsChanged(ServiceSetting next) {
                choice = next;
                List.copyOf(listeners).forEach(Runnable::run);
            }
            public Runnable onSettings(Runnable listener) {
                listeners.add(listener);
                return () -> listeners.remove(listener);
            }
        };
    }
}
