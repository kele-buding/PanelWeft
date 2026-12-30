package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

/** Real unacknowledged creation results and filesystem failures. No launcher or session needed. */
class CreationCheckTest {
    @TempDir Path root;

    private CreateProject request(String directory) {
        return new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                root.resolve(directory), "长安夜雨", null);
    }

    private static <T> T await(CompletionStage<T> task) {
        return task.toCompletableFuture().orTimeout(20, TimeUnit.SECONDS).join();
    }

    private static List<OpKey> keys(ProjectRuntime runtime) {
        return await(CreationCheck.pending(runtime)).orElseThrow().stream().map(PendingOperation::key).toList();
    }

    @Test void unreadableCatalogIsNotAnEmptyInboxAndCanBeRetried() throws IOException {
        var home = Files.writeString(root.resolve("local"), "occupied");
        try (var runtime = new ProjectRuntime(home, List.of())) {
            assertTrue(await(CreationCheck.pending(runtime)).isEmpty());
            Files.move(home, root.resolve("original"));
            assertEquals(List.of(), keys(runtime));
        }
    }

    @Test void checksOnlyOriginalOperationsAndAcknowledgesTheDisplayedOutcomeIndividually() throws IOException {
        var home = root.resolve("local");
        var one = request("a");
        var two = request("b");
        var intact = Files.writeString(Files.createDirectory(two.directory()).resolve("readme"), "keep");
        var original = new OpKey(one.id(), Action.CREATE_PROJECT, one.operation());
        var rejected = new OpKey(two.id(), Action.CREATE_PROJECT, two.operation());
        try (var runtime = new ProjectRuntime(home, List.of())) {
            assertEquals(Status.OK, await(runtime.create(one)).status());
            assertEquals(List.of(original), keys(runtime));
            assertEquals(Status.FAILED, await(runtime.create(two)).status());
        }
        try (var runtime = new ProjectRuntime(home, List.of())) {
            var success = await(CreationCheck.lookup(runtime, original));
            var failure = await(CreationCheck.lookup(runtime, rejected));
            assertEquals(Status.OK, success.seen());
            assertEquals(Status.FAILED, failure.seen());
            assertEquals(2, keys(runtime).size(), "Viewing a result must not dismiss it");
            assertTrue(await(failure.acknowledge(runtime)));
            assertEquals(List.of(original), keys(runtime));
            assertTrue(await(success.acknowledge(runtime)));
            assertTrue(keys(runtime).isEmpty());
            assertEquals("keep", Files.readString(intact));
            assertEquals(List.of(one.id()), await(runtime.recent()).value().stream().map(ProjectInfo::id).toList());
        }
    }

    @Test void missingOrReplacedDirectoryNeverReplaysTheWriteOrConfirmsAnUnknownResult() throws IOException {
        var request = request("target");
        var replacement = request("other");
        try (var runtime = new ProjectRuntime(root.resolve("local"), List.of())) {
            assertEquals(Status.OK, await(runtime.create(request)).status());
            var key = keys(runtime).getFirst();
            var original = await(CreationCheck.lookup(runtime, key));
            var actual = Files.move(request.directory(), root.resolve("moved"));
            var unavailable = await(CreationCheck.lookup(runtime, key));
            assertFalse(unavailable.confirmedResult());
            assertTrue(unavailable.message().contains("无法读取"));
            assertFalse(await(original.acknowledge(runtime)), "An earlier success cannot bypass a failed recheck");
            assertTrue(Files.notExists(request.directory()));
            assertEquals(List.of(key), keys(runtime));
            assertEquals(Status.OK, await(runtime.create(replacement)).status());
            Files.move(replacement.directory(), request.directory());
            var uncertain = await(CreationCheck.lookup(runtime, key));
            assertFalse(uncertain.confirmedResult());
            assertTrue(uncertain.message().contains("仍未确定"));
            assertFalse(await(uncertain.acknowledge(runtime)));
            assertEquals(2, keys(runtime).size());
            Files.move(request.directory(), replacement.directory());
            Files.move(actual, request.directory());
            assertTrue(await(original.acknowledge(runtime)));
            assertEquals(List.of(new OpKey(replacement.id(), Action.CREATE_PROJECT, replacement.operation())), keys(runtime));
        }
    }
}
