package org.panelweft.app;

import java.util.Objects;
import java.util.function.Function;
import java.util.function.Supplier;
import org.panelweft.api.CredentialStore;
import org.panelweft.generation.candidate.JdkRemoteImageFetcher;
import org.panelweft.generation.candidate.RemoteImageFetcher;
import org.panelweft.generation.provider.*;

/** Stateless transports may be shared. Credentials, probes, tasks and drafts are never shared. */
record ImageServices(BailianTransport inference, Function<CredentialStore, ProviderProbe> catalog,
                     RemoteImageFetcher download, Supplier<NativeCredentialStore.Vault> vault) {
    ImageServices {
        Objects.requireNonNull(inference);
        Objects.requireNonNull(catalog);
        Objects.requireNonNull(download);
        Objects.requireNonNull(vault);
    }

    static ImageServices production() { return Defaults.INSTANCE; }

    // No network or vault access on startup, on offline projects or on opening a settings tab.
    private static final class Defaults {
        static final ImageServices INSTANCE = new ImageServices(
                (target, key, json) -> Clients.INFERENCE.post(target, key, json),
                BailianModelProbe::new, (url, media) -> Clients.DOWNLOAD.fetch(url, media), NativeVault::load);
    }

    private static final class Clients {
        static final BailianTransport INFERENCE = new JdkBailianTransport();
        static final RemoteImageFetcher DOWNLOAD = new JdkRemoteImageFetcher();
    }
}
