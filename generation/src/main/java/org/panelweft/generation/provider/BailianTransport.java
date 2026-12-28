package org.panelweft.generation.provider;

import java.net.URI;
import java.util.concurrent.CompletionStage;

/**
 * HTTP boundary for the Bailian adapter. Implementations must consume/copy the borrowed key
 * synchronously while post(...) builds the request; the caller clears the array when the
 * credential callback returns. They must never log the key or the request body.
 */
public interface BailianTransport {
    CompletionStage<BailianHttpResponse> post(URI endpoint, char[] apiKey, String jsonBody);
}
