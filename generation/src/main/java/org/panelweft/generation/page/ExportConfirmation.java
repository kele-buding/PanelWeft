package org.panelweft.generation.page;

import java.util.Objects;

import org.panelweft.api.ExportSnapshot;

/** A matching second freeze plus the user's sample confirmation; its lease is still live. */
public record ExportConfirmation(ExportSnapshot snapshot, ExportFingerprint fingerprint,
                                 boolean sampleConfirmed) {
    public ExportConfirmation {
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(fingerprint, "fingerprint");
        if (!fingerprint.equals(ExportFingerprint.of(fingerprint.range(), snapshot))) {
            throw new IllegalArgumentException("confirmation fingerprint does not match snapshot");
        }
        if (snapshot.sampleRequired() && !sampleConfirmed) {
            throw new IllegalArgumentException("sample confirmation is required");
        }
    }
}
