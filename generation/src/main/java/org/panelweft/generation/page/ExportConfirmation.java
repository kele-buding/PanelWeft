package org.panelweft.generation.page;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import org.panelweft.api.ExportSnapshot;

/** Live lease from the second freeze. Transfer exactly once to inspection or releaseConfirmation. */
public final class ExportConfirmation {
    private final ExportSnapshot snapshot;
    private final ExportFingerprint fingerprint;
    private final boolean sampleConfirmed;
    private final AtomicBoolean consumed = new AtomicBoolean();

    ExportConfirmation(ExportSnapshot snapshot, ExportFingerprint fingerprint,
                       boolean sampleConfirmed) {
        this.snapshot = Objects.requireNonNull(snapshot, "snapshot");
        this.fingerprint = Objects.requireNonNull(fingerprint, "fingerprint");
        this.sampleConfirmed = sampleConfirmed;
        if (!fingerprint.equals(ExportFingerprint.of(fingerprint.range(), snapshot))) {
            throw new IllegalArgumentException("confirmation fingerprint does not match snapshot");
        }
        if (snapshot.sampleRequired() && !sampleConfirmed) {
            throw new IllegalArgumentException("sample confirmation is required");
        }
    }

    public ExportSnapshot snapshot() { return snapshot; }
    public ExportFingerprint fingerprint() { return fingerprint; }
    public boolean sampleConfirmed() { return sampleConfirmed; }
    boolean take() { return consumed.compareAndSet(false, true); }
}
