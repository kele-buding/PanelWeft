package org.panelweft.app;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CompletionException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.ProjectStorage;
import org.panelweft.persistence.StorageException;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.*;

class GenerationModuleTest {
    private static final class Module implements GenerationModule, GenerationPort {
        private Services wiring;
        private boolean busy;
        private Session active;

        @Override public List<Migration> migrations() { return CandidateFixture.migrations(); }
        @Override public CandidateParticipant participant() { return new CandidateFixture(); }
        @Override public GenerationPort connect(Services services) {
            wiring = services;
            return this;
        }
        @Override public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
            return completedFuture(fail(Code.STATE_CONFLICT));
        }
        @Override public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
            throw new AssertionError("Opening a project must not start another generation");
        }
        @Override public CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed) {
            if (busy) return completedFuture(fail(Code.STATE_CONFLICT));
            active = null;
            return completedFuture(ok(Unit.DONE));
        }
        @Override public CompletionStage<Result<Unit>> resume(Session session) {
            active = session;
            return completedFuture(ok(Unit.DONE));
        }
    }

    @Test void projectScopedTransactionsRejectOldGenerationsAndBusyHandoverRetainsCurrentSession(@TempDir Path root) {
        var module = new Module();
        try (var runtime = ProjectRuntime.assemble(root.resolve("home"), module)) {
            assertFalse(module.wiring.transactions() instanceof ProjectStorage);
            assertSame(runtime.candidates(), module.wiring.candidates());
            assertSame(runtime.queries(), module.wiring.assets());
            assertSame(runtime.plans(), module.wiring.plans());
            assertSame(runtime.platform(), module.wiring.platform());
            assertSame(runtime.credentials(), module.wiring.credentials());
            assertTrue(runtime.generation().isEmpty());
            var a = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                    root.resolve("a"), "A", null);
            var b = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                    root.resolve("b"), "B", null);
            assertEquals(Status.OK, runtime.create(a).toCompletableFuture().join().status());
            assertEquals(Status.OK, runtime.create(b).toCompletableFuture().join().status());
            Session first = runtime.open(null, a.id(), a.directory()).toCompletableFuture().join().value().session();
            assertEquals(first, module.active);
            assertSame(module, runtime.generation().orElseThrow());
            module.busy = true;
            assertEquals(Code.STATE_CONFLICT, runtime.open(first, b.id(), b.directory()).toCompletableFuture().join()
                    .problem().code());
            assertEquals(first, module.active);
            assertEquals(first, runtime.session().orElseThrow());
            module.busy = false;
            Session next = runtime.open(first, b.id(), b.directory()).toCompletableFuture().join().value().session();
            assertEquals(next, module.active);
            var rejected = assertThrows(CompletionException.class, () -> module.wiring.transactions().write(
                    a.id().value(), first.id().value(), () -> true, Boolean::booleanValue).toCompletableFuture().join());
            assertEquals(StorageException.Reason.SESSION_INVALID,
                    assertInstanceOf(StorageException.class, rejected.getCause()).reason());
            assertEquals(Status.OK, runtime.close(next).toCompletableFuture().join().status());
            assertNull(module.active);
        }
    }
}
