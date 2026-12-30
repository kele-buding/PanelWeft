package org.panelweft.app;

import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.ui.ReceiptDelivery;

import static org.junit.jupiter.api.Assertions.*;

final class SamplePathsTest {
    @TempDir Path root;

    private static <T> T await(CompletionStage<T> call) {
        return call.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static <T> T ok(CompletionStage<Result<T>> call) {
        var result = await(call);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    @Test void previewingThenCancellingLeavesNoDirectoriesOrCatalogRecords() throws IOException {
        var home = root.resolve("用户");
        var parent = SamplePaths.defaultParent(home);
        try (var runtime = new ProjectRuntime(root.resolve("catalog"), List.of())) {
            assertEquals(home.resolve("PanelWeft"), parent);
            assertEquals(parent.resolve("潮汐邮局"), SamplePaths.next(parent));
            assertEquals(parent.resolve("潮汐邮局"), SamplePaths.next(parent));
            assertTrue(Files.notExists(home));
            assertTrue(ok(runtime.recentEntries()).isEmpty());
            assertTrue(ok(runtime.pending(Optional.empty())).isEmpty());
        }
    }

    @Test void doesNotReuseAnExistingEmptyFolderFileOrConcurrentlyReservedName() throws IOException {
        var first = Files.createDirectory(root.resolve("潮汐邮局"));
        var original = Files.writeString(root.resolve("潮汐邮局 (2)"), "保留");
        var next = SamplePaths.next(root);
        assertEquals(root.resolve("潮汐邮局 (3)"), next);
        Files.createDirectory(next);
        assertThrows(FileAlreadyExistsException.class, () -> SamplePaths.reserve(next));
        assertEquals(root.resolve("潮汐邮局 (4)"), SamplePaths.next(root));
        assertEquals("保留", Files.readString(original));
        try (var contents = Files.list(first)) { assertEquals(0, contents.count()); }
    }

    @Test void invalidLocationsDoNotChangeTheDirectoryOrFallbackToTheWorkingTree() throws IOException {
        var file = Files.writeString(root.resolve("PanelWeft"), "原稿");
        assertEquals(root, SamplePaths.defaultParent(root));
        assertThrows(NotDirectoryException.class, () -> SamplePaths.next(file));
        assertThrows(IllegalArgumentException.class, () -> SamplePaths.next(Path.of("relative")));
        assertEquals("原稿", Files.readString(file));
    }

    private static SampleProject create(ProjectRuntime catalog, ProjectRuntime owner, Path parent) throws IOException {
        var request = SampleProject.request(SamplePaths.reserve(SamplePaths.next(parent)));
        var attempt = new CreateDialog.Attempt(catalog.projects(), request);
        var result = await(attempt.resolve());
        assertEquals(Status.OK, result.status());
        var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
        assertTrue(await(ReceiptDelivery.confirmDisplayed(catalog, catalog.commands(), Optional.empty(), key, result)));
        var context = ok(owner.open(null, request.id(), request.directory()));
        return SampleProject.populate(owner, context.session(), true);
    }

    private static Path image(ProjectRuntime runtime, SampleProject project, Path directory) {
        var query = new Query(project.session(), UUID.randomUUID());
        var frame = ok(runtime.queries().detail(query, project.frame()));
        var image = assertInstanceOf(ImageContent.class, frame.content());
        return directory.resolve("resources").resolve(image.resource().value().toString());
    }

    @Test void twoCopiesUseIndependentIdentitiesDatabasesAndImages() throws IOException {
        var local = root.resolve("state");
        var parent = root.resolve("新建父目录");
        try (var catalog = new ProjectRuntime(local, List.of());
             var a = new ProjectRuntime(local, List.of());
             var b = new ProjectRuntime(local, List.of())) {
            var first = create(catalog, a, parent);
            var one = ok(a.current()).orElseThrow().project().directory();
            var edited = Files.writeString(one.resolve("exports/用户修改.txt"), "保留");
            var second = create(catalog, b, parent);
            var two = ok(b.current()).orElseThrow().project().directory();
            assertNotEquals(first.session().project(), second.session().project());
            assertNotEquals(first.page(), second.page());
            assertNotEquals(one, two);
            assertFalse(Files.isSameFile(one.resolve("panelweft.sqlite"), two.resolve("panelweft.sqlite")));
            assertFalse(Files.isSameFile(one.resolve("resources"), two.resolve("resources")));
            assertFalse(Files.isSameFile(image(a, first, one), image(b, second, two)));
            assertThrows(IllegalStateException.class, () -> SampleProject.populate(a, first.session(), true));
            assertEquals("保留", Files.readString(edited));
            assertFalse(Files.exists(two.resolve(one.relativize(edited))));
            assertEquals(2, ok(catalog.recentEntries()).size());
            assertTrue(ok(catalog.pending(Optional.empty())).isEmpty());
            ok(a.close(first.session()));
            var reopened = ok(a.open(null, first.session().project(), one));
            assertEquals(first.session().project(), reopened.session().project());
            assertNotEquals(first.session(), reopened.session());
            assertEquals(2, ok(catalog.recentEntries()).size());
        }
    }
}
