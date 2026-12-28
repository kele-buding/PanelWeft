package org.panelweft.core;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.*;
import org.panelweft.persistence.ReadOnlyDiagnostic;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Support-only read of a detached copy. The original project cannot acquire a session through this path. */
final class DependencyDiagnostic {
    private DependencyDiagnostic() {}

    static CompletionStage<Result<Batch<Trace>>> trace(Path copy, Window window, Ref start, Direction direction) {
        return CompletableFuture.supplyAsync(() -> {
            var project = window.query().session().project();
            var graph = ReadOnlyDiagnostic.inspectCopy(copy, project.value(), CoreSchema.migrations(), () -> {
                DependencySchema.verifyRevisions();
                if (!sql().query("""
                        SELECT 1 FROM version_link l JOIN asset_version v ON l.output_id=v.id
                        WHERE l.revision>v.link_rev OR length(trim(l.position))=0
                            OR (l.source_novel IS NULL)<>(l.chapter_index IS NULL)
                            OR (l.source_novel IS NULL)<>(l.source_novel_asset_id IS NULL) LIMIT 1
                        """, row -> true).isEmpty()) throw new IllegalStateException("Untrusted position");
                return LinkRepository.snapshot();
            });
            if (graph.cycle() != null) return Results.<Batch<Trace>>fail(Code.PERSISTENCE_ERROR);
            return new TraceCursor(graph, direction).page(window, start, () -> true);
        }).exceptionally(Results::storageFailure);
    }
}
