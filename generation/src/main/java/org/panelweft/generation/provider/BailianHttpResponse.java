package org.panelweft.generation.provider;

import java.util.Objects;

/** Raw HTTP response data; the body is never logged or copied into a user-facing message. */
public record BailianHttpResponse(int status, String body) {
    public BailianHttpResponse {
        Objects.requireNonNull(body, "body");
        if (status < 100 || status > 599) {
            throw new IllegalArgumentException("invalid HTTP status");
        }
    }

    @Override
    public String toString() {
        return "BailianHttpResponse[status=" + status + ", body=redacted]";
    }
}
