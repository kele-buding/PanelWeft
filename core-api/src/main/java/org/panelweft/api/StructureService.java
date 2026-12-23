package org.panelweft.api;

import java.util.List;
import java.util.concurrent.CompletionStage;

public interface StructureService {
    CompletionStage<Result<List<ChapterEntry>>> chapters(Query query, Ref novel);
    CompletionStage<Result<Receipt>> saveNovel(Write write, NovelEdit edit);
    CompletionStage<Result<Order>> order(Query query, OrderKind kind);
    CompletionStage<Result<Receipt>> saveShots(Write write, ShotOrder order);
    CompletionStage<Result<Receipt>> reorderPages(Write write, PageOrder order);
}
