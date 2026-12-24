package org.panelweft.api;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

public interface ResourceService {
    CompletionStage<Result<PreparedImage>> prepare(Session session, Path authorizedFile);
    CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id);
    CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request);
    CompletionStage<Result<Unit>> release(Session session, PreparationId preparation);
    CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease);
}
