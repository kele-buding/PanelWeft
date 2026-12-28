package org.panelweft.core;

import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import java.util.*;
import java.util.concurrent.CompletionStage;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Layout edits preserve existing artwork. Only an explicit Swap may change a retained position. */
final class PageOperations {
    private final WriteCoordinator writes;
    private final ResourceOperations resources;

    PageOperations(WriteCoordinator writes, ResourceOperations resources) {
        this.writes = writes;
        this.resources = resources;
    }

    CompletionStage<Result<Receipt>> save(Write write, PageEdit page) {
        return writes.execute(write, Action.SAVE_PAGE, page.base() == null ? null : page.base().asset(), page,
                op -> save(op, write, page));
    }

    static boolean valid(PageLayout layout) {
        var positions = layout.layout() == Layout.SINGLE ? List.of(Position.FULL)
                : List.of(Position.TOP, Position.BOTTOM);
        var slots = layout.slots();
        return slots.stream().map(Slot::position).toList().equals(positions)
                && slots.stream().allMatch(slot -> slot.frame() != null);
    }

    private static boolean preserves(PageLayout before, PageLayout after, Position keep) {
        if (before.layout() == after.layout()) return keep == null && before.equals(after);
        if (before.layout() == Layout.SINGLE) {
            return keep == null && after.slots().stream()
                    .anyMatch(slot -> slot.frame().equals(before.slots().getFirst().frame()));
        }
        return before.slots().stream().anyMatch(slot -> slot.position() == keep
                && slot.frame().equals(after.slots().getFirst().frame()));
    }

    private static Result<Receipt> save(Operation op, Write write, PageEdit page) {
        if (write.submitted() == null || page.name().isBlank() || !valid(page.layout())) {
            return fail(Code.INVALID_ARGUMENT);
        }
        if (page.base() == null) {
            if (page.keepFrom() != null) return fail(Code.INVALID_ARGUMENT);
            if (page.orderRevision() != StructureOperations.pages().revision()) return fail(Code.STRUCTURE_CONFLICT);
        } else {
            var read = AssetRepository.detail(page.base());
            if (read.value() == null) return fail(read.problem().code());
            if (!(read.value().content() instanceof PageLayout before)) return fail(Code.INVALID_ARGUMENT);
            if (!page.base().equals(read.value().info().current()) || page.linkRevision() != read.value().linkRevision()) {
                return VersionWriter.conflict(page.base(), read.value().info().current());
            }
            if (!preserves(before, page.layout(), page.keepFrom())) return fail(Code.INVALID_ARGUMENT);
        }
        var saved = store(op, write, page.base(), page.linkRevision(), page.name(), page.layout(),
                page.sourceNote(), page.changeNote());
        if (saved.status() != Status.OK || page.base() != null) return saved;
        var receipt = saved.value();
        long revision = StructureOperations.addPage(receipt.versions().getFirst().saved().asset());
        return ok(VersionWriter.withOrder(receipt, revision));
    }

    CompletionStage<Result<Receipt>> replace(Write write, Swap swap) {
        return writes.execute(write, Action.REPLACE_SLOTS, swap.page().asset(), swap, op -> {
            if (write.submitted() == null || swap.selected().isEmpty()) return fail(Code.INVALID_ARGUMENT);
            var read = AssetRepository.detail(swap.page());
            if (read.value() == null) return fail(read.problem().code());
            var page = read.value();
            if (!(page.content() instanceof PageLayout layout)) return fail(Code.INVALID_ARGUMENT);
            if (!page.info().current().equals(swap.page()) || page.linkRevision() != swap.linkRevision()) {
                return VersionWriter.conflict(swap.page(), page.info().current());
            }
            var changes = new EnumMap<Position, SlotChange>(Position.class);
            for (var change : swap.selected()) {
                if (changes.put(change.position(), change) != null) return fail(Code.INVALID_ARGUMENT);
            }
            var slots = new ArrayList<Slot>();
            for (var slot : layout.slots()) {
                var change = changes.remove(slot.position());
                if (change != null && !slot.frame().equals(change.original())) {
                    return VersionWriter.conflict(swap.page(), page.info().current());
                }
                slots.add(change == null ? slot : new Slot(slot.position(), change.replacement()));
            }
            if (!changes.isEmpty()) return fail(Code.INVALID_ARGUMENT);
            return store(op, write, swap.page(), swap.linkRevision(), page.name(),
                    new PageLayout(layout.layout(), slots), swap.sourceNote(), swap.changeNote());
        });
    }

    private static Result<Receipt> store(Operation op, Write write, Ref base, Long revision, String name,
                                          PageLayout layout, String source, String change) {
        var edit = new AssetEdit(Kind.PAGE, base, revision, name, layout, LinkRepository.panels(layout),
                null, source, change);
        return VersionWriter.store(op, write, edit, Origin.MANUAL);
    }

    private record Selection(ExportSnapshot snapshot, long graph, Map<ResourceId, String> locations) {}

    CompletionStage<Result<ExportSnapshot>> freeze(Query query, PageRange range) {
        Session session = query.session();
        if (resources == null) return completedFuture(fail(Code.RESOURCE_UNREADABLE));
        var answer = new java.util.concurrent.CompletableFuture<Result<ExportSnapshot>>();
        // Keep the ownership chain live if the consumer cancels before its lease is delivered.
        writes.read(query, () -> select(session, range)).thenCompose(result -> {
            if (result.status() != Status.OK) return completedFuture(new Result<>(result.status(), null, result.problem()));
            var selection = result.value();
            var snapshot = selection.snapshot();
            return writes.mutate(session, () -> {
                if (AssetRepository.graphRevision() != selection.graph()
                        || StructureOperations.pages().revision() != snapshot.orderRevision()) {
                    return Results.<Unit>fail(Code.STALE_QUERY);
                }
                var code = ResourceOperations.holdExport(session, snapshot.lease(), selection.locations().keySet());
                return code == null ? ok(Unit.DONE) : Results.<Unit>fail(code);
            }).thenCompose(held -> {
                if (held.status() != Status.OK) return completedFuture(Results.<ExportSnapshot>fail(held.problem().code()));
                return verify(selection);
            });
        }).whenComplete((result, error) -> {
            if (error != null) answer.complete(Results.storageFailure(error));
            else if (!answer.complete(result) && result.status() == Status.OK) {
                resources.releaseExport(session, result.value().lease());
            }
        });
        return answer;
    }

    private CompletionStage<Result<ExportSnapshot>> verify(Selection selection) {
        var snapshot = selection.snapshot();
        CompletionStage<Result<ExportSnapshot>> stage = completedFuture(ok(snapshot));
        for (var entry : selection.locations().entrySet()) {
            stage = stage.thenCompose(previous -> {
                if (previous.status() != Status.OK) return completedFuture(previous);
                return resources.preflight(snapshot.session(), List.of(entry.getKey()))
                        .thenApply(check -> check.status() == Status.OK ? previous
                                : located(check.problem().code(), entry.getValue()));
            });
        }
        return stage.exceptionally(Results::storageFailure).thenCompose(result -> {
            if (result.status() == Status.OK) return completedFuture(result);
            return resources.releaseExport(snapshot.session(), snapshot.lease())
                    .thenApply(released -> released.status() == Status.OK
                            ? result : fail(released.problem().code()));
        });
    }

    private static <T> Result<T> located(Code code, String position) {
        var result = fail(code);
        return new Result<>(result.status(), null, new Problem(code, result.problem().message(), position,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private static Result<Selection> select(Session session, PageRange range) {
        var order = StructureOperations.pages();
        int first = range.first() == null ? 1 : range.first();
        int last = range.last() == null ? order.members().size() : range.last();
        if (last > order.members().size() || first > last) return fail(Code.INVALID_ARGUMENT);
        var pages = new ArrayList<ExportPage>();
        var locations = new LinkedHashMap<ResourceId, String>();
        boolean sample = false;
        for (int number = first; number <= last; number++) {
            var asset = order.members().get(number - 1);
            var pageLocation = "page[" + number + "]";
            var current = sql().query("""
                    SELECT a.current_id,v.content FROM asset a JOIN asset_version v ON v.id=a.current_id
                    WHERE a.id=? AND a.kind='PAGE' AND v.content_access='AVAILABLE'
                    """, row -> Map.entry(AssetRepository.ref(asset, row.getString(1)),
                    row.getString(2)), asset.value().toString()).stream().findFirst().orElse(null);
            if (current == null) return located(Code.RESOURCE_UNREADABLE, pageLocation);
            // The admission scan may still be running. Decode exact snapshots in this same read view.
            PageLayout layout;
            try {
                layout = VersionContent.layout(current.getValue());
            } catch (IllegalStateException unreadable) {
                return located(Code.RESOURCE_UNREADABLE, pageLocation);
            }
            var originals = new ArrayList<ResourceId>();
            var issues = new LinkedHashMap<UUID, Issue>();
            IssueRepository.unresolved(current.getKey()).forEach(i -> issues.put(i.id(), i));
            for (var slot : layout.slots()) {
                var ref = slot.frame();
                String location = pageLocation + "." + slot.position();
                var frame = ContentCheck.read(ref);
                if (frame == null || frame.kind() != Kind.FRAME || frame.previous() != Access.AVAILABLE
                        || frame.resource() == null) return located(Code.RESOURCE_UNREADABLE, location);
                try {
                    var image = (ImageContent) VersionContent.read(Kind.FRAME, ref, frame.json(), frame.resource());
                    originals.add(image.resource());
                    locations.putIfAbsent(image.resource(), location);
                } catch (IllegalStateException | IllegalArgumentException unreadable) {
                    return located(Code.RESOURCE_UNREADABLE, location);
                }
                IssueRepository.unresolved(ref).forEach(i -> issues.put(i.id(), i));
            }
            sample |= !issues.isEmpty();
            pages.add(new ExportPage(number, current.getKey(), layout, originals, List.copyOf(issues.values())));
        }
        return ok(new Selection(new ExportSnapshot(UUID.randomUUID(), session, order.revision(), pages, sample),
                AssetRepository.graphRevision(), locations));
    }
}
