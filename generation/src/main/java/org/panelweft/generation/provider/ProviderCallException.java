package org.panelweft.generation.provider;

import org.panelweft.api.Code;

/**
 * A provider-boundary exception. {@code maybeAccepted} is true whenever the request may have
 * crossed the transport boundary; only a proven pre-transport failure sets it false.
 */
public final class ProviderCallException extends RuntimeException {
    private final boolean maybeAccepted;
    private final Code code;
    private final Integer httpStatus;
    private final String errorCode;

    public ProviderCallException(boolean maybeAccepted, Code code, Integer httpStatus,
                                 String errorCode, String message) {
        super(message == null ? code.name() : message);
        this.maybeAccepted = maybeAccepted;
        this.code = code == null ? Code.PROVIDER_UNAVAILABLE : code;
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
    }

    public boolean maybeAccepted() {
        return maybeAccepted;
    }

    public Code code() {
        return code;
    }

    public Integer httpStatus() {
        return httpStatus;
    }

    public String errorCode() {
        return errorCode;
    }
}
