package org.panelweft.api;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

public interface CredentialStore {
    CompletionStage<Result<CredentialState>> status(Endpoint service);
    CompletionStage<Result<Unit>> set(Endpoint service, char[] secret);
    CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized);
    CompletionStage<Result<Unit>> remove(Endpoint service);
}
