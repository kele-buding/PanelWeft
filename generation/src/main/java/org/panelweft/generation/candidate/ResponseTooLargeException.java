package org.panelweft.generation.candidate;

import java.io.IOException;

public final class ResponseTooLargeException extends IOException {
    private final long actual;
    private final long limit;

    ResponseTooLargeException(long actual, long limit) {
        super("response exceeds limit");
        this.actual = actual;
        this.limit = limit;
    }

    public long actual() {
        return actual;
    }

    public long limit() {
        return limit;
    }
}
