package org.panelweft.generation.provider;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import org.panelweft.api.*;

/** App host extension to PI-22. Check revision under the same lock as the native operation. */
public interface RevisionedCredentialStore extends CredentialStore {
    CompletionStage<Result<Unit>> set(ServiceSetting expected, char[] secret);
    CompletionStage<Result<Unit>> remove(ServiceSetting expected);
    CompletionStage<Result<Unit>> use(ServiceSetting expected, Consumer<char[]> authorized);
}
