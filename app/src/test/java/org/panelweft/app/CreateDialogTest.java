package org.panelweft.app;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.core.Results;
import org.panelweft.ui.ReceiptDelivery;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

final class CreateDialogTest {
    @TempDir Path home;

    @Test void derivesOneChildEvenWhenTheUserAlreadySelectedTheNamedFolder() {
        var path = home.resolve("潮汐 邮局");
        assertEquals(path.toString(), CreateDialog.suggested(home.toString(), "  潮汐 邮局　"));
        assertEquals(path.toString(), CreateDialog.suggested(path.toString(), "潮汐 邮局"));
        assertEquals("", CreateDialog.suggested("relative", "name"));
        for (var unsafe : List.of("  ", ".", "..", "../elsewhere", "子目录\\名称", home.toString())) {
            assertEquals("", CreateDialog.suggested(home.toString(), unsafe));
        }
    }

    @Test void preparesParentsOnlyAndNeverOverwritesUserContent() throws IOException {
        var project = home.resolve("创作/漫画/书名");
        assertNull(CreateDialog.checkDirectory(project));
        assertTrue(Files.isDirectory(project.getParent()));
        assertTrue(Files.notExists(project));
        Files.createDirectory(project);
        assertNull(CreateDialog.checkDirectory(project));
        var original = Files.writeString(project.resolve("我的原稿.txt"), "请保留原稿");
        assertNotNull(CreateDialog.checkDirectory(project));
        assertNotNull(CreateDialog.checkDirectory(original));
        assertNotNull(CreateDialog.checkDirectory(original.resolve("不可用")));
        assertEquals("请保留原稿", Files.readString(original));
        try (var files = Files.list(project)) {
            assertEquals(List.of(original), files.toList());
        }
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private CreateProject request() {
        return new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                home.resolve("project"), "  潮汐邮局 ", "简介第一行\n简介第二行");
    }

    @Test void serviceStillRejectsNonemptyDirectoryAfterPreflight() throws IOException {
        var request = request();
        assertNull(CreateDialog.checkDirectory(request.directory()));
        var original = Files.writeString(Files.createDirectory(request.directory()).resolve("book.txt"), "保留");
        try (var runtime = new ProjectRuntime(home.resolve("state"), List.of())) {
            var attempt = new CreateDialog.Attempt(runtime, request);
            assertEquals(Status.FAILED, await(attempt.resolve()).status());
            assertTrue(await(runtime.recent()).value().isEmpty());
            assertEquals("保留", Files.readString(original));
        }
    }

    @Test void lostCreationReplyRetriesOnlyTheOriginalKeyUntilItsReceiptCanBeTrusted() {
        var request = request();
        var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
        var wrong = new OpKey(request.id(), Action.CREATE_PROJECT, new OperationId(randomUUID()));
        var submitted = new AtomicInteger();
        var checked = new AtomicInteger();
        try (var runtime = new ProjectRuntime(home.resolve("state"), List.of())) {
            var projects = (ProjectService) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[]{ProjectService.class}, (proxy, method, args) -> switch (method.getName()) {
                        case "create" -> {
                            assertSame(request, args[0]);
                            assertEquals(1, submitted.incrementAndGet());
                            assertEquals(Status.OK, await(runtime.create(request)).status());
                            yield CompletableFuture.completedFuture(Results.fail(Code.PENDING));
                        }
                        case "creation" -> {
                            assertEquals(key, args[0]);
                            yield switch (checked.incrementAndGet()) {
                                case 1 -> CompletableFuture.completedFuture(Results.fail(Code.PERSISTENCE_ERROR));
                                case 2 -> CompletableFuture.completedFuture(Results.ok(
                                        new Lookup(wrong, Results.fail(Code.STATE_CONFLICT))));
                                case 3 -> CompletableFuture.completedFuture(Results.ok(
                                        new Lookup(key, Results.fail(Code.PENDING))));
                                default -> runtime.creation(key);
                            };
                        }
                        default -> throw new AssertionError(method);
                    });
            var attempt = new CreateDialog.Attempt(projects, request);
            assertEquals(Status.UNKNOWN, await(attempt.resolve()).status());
            assertNull(await(attempt.resolve()));
            assertNull(await(attempt.resolve()));
            assertEquals(Status.UNKNOWN, await(attempt.resolve()).status());
            assertEquals(key, await(runtime.pending(Optional.empty())).value().getFirst().key());
            var terminal = await(attempt.resolve());
            assertEquals(Status.OK, terminal.status());
            assertEquals(key, ((Receipt) terminal.value()).key());
            assertTrue(await(ReceiptDelivery.confirmDisplayed(runtime, runtime.commands(), Optional.empty(), key, terminal)));
            assertTrue(await(runtime.pending(Optional.empty())).value().isEmpty());
            assertEquals(1, submitted.get());
            assertEquals(4, checked.get());
        }
        try (var runtime = new ProjectRuntime(home.resolve("state"), List.of())) {
            var info = await(runtime.open(null, request.id(), request.directory())).value().project();
            assertEquals("潮汐邮局", info.name());
            assertEquals(request.description(), info.description());
            assertEquals(List.of(info), await(runtime.recent()).value());
        }
    }
}
