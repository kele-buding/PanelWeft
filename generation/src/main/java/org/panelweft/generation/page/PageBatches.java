package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Supplier;

import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Query;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Window;

import static java.util.concurrent.CompletableFuture.completedFuture;

/** Preserve the request and revision for a whole scan. A stale scan is discarded, never appended. */
public final class PageBatches {
    private PageBatches() {}

    static <T> CompletionStage<Result<T>> scan(Query query,
            Function<Window, CompletionStage<Result<T>>> start) {
        return start.apply(new Window(query, 0, 100, null)).thenCompose(result -> {
            if (result.status() == Status.FAILED && result.problem().code() == Code.STALE_QUERY) {
                return start.apply(new Window(new Query(query.session(), UUID.randomUUID()), 0, 100, null));
            }
            return completedFuture(result);
        });
    }

    static Window next(Window window, Batch<?> batch) {
        return new Window(window.query(), batch.nextOffset(), window.limit(), batch.revision());
    }

    static <T> CompletionStage<Result<Batch<T>>> read(Window window,
            Function<Window, CompletionStage<Result<Batch<T>>>> load, String message) {
        return safe(() -> load.apply(window), message).thenApply(result -> {
            if (result.status() != Status.OK) return result;
            Batch<T> batch = result.value();
            if (!window.query().session().equals(batch.query().session())) {
                return PageResults.failed(Code.SESSION_INVALID, "查询结果不属于当前项目会话");
            }
            if (!window.query().equals(batch.query())
                    || window.revision() != null && window.revision() != batch.revision()) {
                return PageResults.failed(Code.STALE_QUERY, "查询已变化，请重新读取");
            }
            Integer next = batch.nextOffset();
            if (batch.items().size() > window.limit() || next != null
                    && (next <= window.offset() || batch.items().isEmpty())) {
                return PageResults.failed(Code.PERSISTENCE_ERROR, "分页结果无效，无法继续读取");
            }
            return result;
        });
    }

    static <T> CompletionStage<Result<T>> safe(Supplier<CompletionStage<Result<T>>> load,
                                                String message) {
        try {
            return load.get().handle((result, failure) -> failure == null && result != null
                    ? result : PageResults.failed(Code.PERSISTENCE_ERROR, message));
        } catch (RuntimeException failure) {
            return completedFuture(PageResults.failed(Code.PERSISTENCE_ERROR, message));
        }
    }

    public static <T> CompletionStage<Result<List<T>>> collect(Session session,
            Function<Window, CompletionStage<Result<Batch<T>>>> load, String message) {
        return PageBatches.scan(new Query(session, UUID.randomUUID()),
                first -> collect(first, load, message, new ArrayList<>()));
    }

    private static <T> CompletionStage<Result<List<T>>> collect(Window window,
            Function<Window, CompletionStage<Result<Batch<T>>>> load, String message, List<T> items) {
        return PageBatches.read(window, load, message).thenComposeAsync(result -> {
            if (result.status() != Status.OK) return completedFuture(PageResults.copyFailure(result));
            var batch = result.value();
            items.addAll(batch.items());
            if (batch.nextOffset() == null) return completedFuture(PageResults.ok(List.copyOf(items)));
            return collect(PageBatches.next(window, batch), load, message, items);
        });
    }
}
