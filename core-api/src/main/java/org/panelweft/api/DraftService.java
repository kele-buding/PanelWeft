package org.panelweft.api;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

public interface DraftService {
    CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset);
    CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id);
    CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit);
    CompletionStage<Result<Unit>> discard(Session session, DraftMark through);
}
