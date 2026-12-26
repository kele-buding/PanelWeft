package org.panelweft.generation.provider;

import java.util.List;
import java.util.UUID;

import org.panelweft.api.Code;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Status;

/** Small result factory for the provider boundary; codes here always map to FAILED. */
final class ProviderResults {
    private ProviderResults() {}

    static <T> Result<T> failed(Code code, String message) {
        return new Result<>(Status.FAILED, null, new Problem(code, message, null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null));
    }
}
