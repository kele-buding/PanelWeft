package org.panelweft.api;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;

public interface PlatformService {
    CompletionStage<Result<PlatformInfo>> capabilities();
    CompletionStage<Result<List<ServiceSetting>>> settings();
    CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting);
    CompletionStage<Result<Path>> exportDirectory(Session session);
    CompletionStage<Result<OutputTarget>> inspectOutput(Session session, Path target);
    CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                          OutputTarget seen, boolean overwrite);
    CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen);
    CompletionStage<Result<Unit>> reveal(Session session, Path authorized);
}
