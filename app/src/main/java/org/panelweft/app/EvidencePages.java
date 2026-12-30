package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import javafx.application.Platform;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;

/** Keep the cursor until both the data and its captions have arrived. Retry the same page on failure. */
final class EvidencePages<T> {
    private static final int SIZE = 40;
    private final EvidenceRead rows;
    private final EvidenceRead captions;
    private final BiFunction<Query, Set<Ref>, CompletionStage<Result<Map<Ref, Caption>>>> names;
    private final Consumer<Boolean> disable;
    private Window cursor;
    private boolean busy;
    private boolean stale;

    EvidencePages(EvidenceTab owner, Consumer<Boolean> disable) {
        this(owner.session, owner.runtime::session, Platform::runLater, owner.runtime.display()::captions, disable);
    }

    EvidencePages(Session session, Supplier<Optional<Session>> current, Executor ui,
                  BiFunction<Query, Set<Ref>, CompletionStage<Result<Map<Ref, Caption>>>> names,
                  Consumer<Boolean> disable) {
        rows = new EvidenceRead(session, current, ui);
        captions = new EvidenceRead(session, current, ui);
        this.names = names;
        this.disable = disable;
        disable.accept(true);
    }

    void clear() {
        rows.invalidate();
        captions.invalidate();
        busy = false;
        stale = false;
        cursor = null;
        disable.accept(true);
    }

    boolean stale() { return stale; }
    boolean more() { return cursor != null; }

    void read(boolean reset, Function<Window, CompletionStage<Result<Batch<T>>>> fetch,
              Function<List<T>, Set<Ref>> refs, BiConsumer<Batch<T>, Map<Ref, Caption>> render, Consumer<Code> error) {
        if (reset) clear();
        else if (busy || cursor == null || stale) return;
        busy = true;
        disable.accept(true);
        Consumer<Code> failed = code -> {
            stale = code == Code.STALE_QUERY;
            busy = false;
            disable.accept(false);
            error.accept(code);
        };
        rows.start(query -> {
            if (reset) cursor = new Window(query, 0, SIZE, null);
            return fetch.apply(cursor);
        }, batch -> {
            if (!batch.query().equals(cursor.query())
                    || cursor.revision() != null && cursor.revision() != batch.revision()) {
                failed.accept(Code.STALE_QUERY);
                return;
            }
            Consumer<Map<Ref, Caption>> finish = labels -> {
                cursor = batch.nextOffset() == null ? null
                        : new Window(batch.query(), batch.nextOffset(), SIZE, batch.revision());
                busy = false;
                disable.accept(cursor == null);
                render.accept(batch, labels);
            };
            var requested = refs.apply(batch.items());
            if (requested.isEmpty()) finish.accept(Map.of());
            else captions.start(query -> names.apply(query, requested), finish, failed);
        }, failed);
    }
}
