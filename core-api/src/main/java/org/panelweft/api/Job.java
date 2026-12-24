package org.panelweft.api;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface Job<T> {
    UUID id();
    CompletionStage<Result<T>> completion();
}
