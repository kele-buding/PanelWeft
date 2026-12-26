package org.panelweft.persistence;

/** Transport-safe failure. JDBC messages can contain project paths or user data. */
public final class StorageException extends RuntimeException {
    public enum Reason { BUSY, SESSION_INVALID, FORBIDDEN, INVALID_PROJECT, PERSISTENCE_ERROR, COMMIT_UNKNOWN }

    private final Reason reason;

    StorageException(Reason reason) {
        super(reason.name());
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }
}
