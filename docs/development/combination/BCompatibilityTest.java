package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.api.*;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.*;
import org.panelweft.generation.task.*;
import org.panelweft.persistence.Migration;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static java.util.UUID.randomUUID;
import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.ok;

/**
 * Temporary combination test for B 5abedf7. Copy to app/src/test in an isolated build only.
 * Never edits gen_* records. Settings, lifecycle and candidate participation are test-only.
 */
class BCompatibilityTest implements GenerationModule, GenerationPort {
    private final Endpoint endpoint = new Endpoint(randomUUID(), Mode.MOCK, null, "mock-image");
    private final CandidateFixture participant = new CandidateFixture();
    private final MockImageProvider mock = new MockImageProvider();
    private final GenerationRepository repository = new GenerationRepository();
    private ProjectTxSupport transactions;
    private ContextDraftService contexts;
    private TaskCoordinator tasks;

    @Override public List<Migration> migrations() {
        var migrations = new ArrayList<>(GenerationSchema.migrations());
        migrations.add(new Migration("generation", migrations.size() + 1,
                CandidateFixture.migrations().getFirst().statements()));
        return migrations;
    }

    @Override public CandidateParticipant participant() { return participant; }

    @Override public GenerationPort connect(Services services) {
        var clock = Clock.systemUTC();
        var cache = new EndpointCapabilityCache();
        // Reject any path except reading a single, synthetic, enabled MOCK endpoint.
        PlatformService platform = (PlatformService) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{PlatformService.class}, (proxy, method, arguments) -> {
                    if (!method.getName().equals("settings")) throw new AssertionError(method.getName());
                    return completedFuture(ok(List.of(new ServiceSetting(endpoint, true, 1))));
                });
        var credentials = (CredentialStore) java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(), new Class<?>[]{CredentialStore.class}, (proxy, method, arguments) -> {
                    throw new AssertionError("No real credentials in a mock dispatch");
                });
        var guard = new CredentialGuard(credentials, cache);
        var connections = new ConnectionService(cache, guard,
                setting -> { throw new AssertionError("No network probe"); }, clock);
        var previews = new PreviewRegistry();
        transactions = new ProjectTxSupport(services.transactions());
        contexts = new ContextDraftService(services.assets(), platform, connections, new PromptComposer(null), previews);
        var submissions = new SubmissionService(repository, transactions, contexts, previews, clock);
        var sends = new SendIntentCoordinator(repository, transactions, platform, services.assets(),
                connections, guard, mock, clock);
        tasks = new TaskCoordinator(submissions, sends, repository, transactions);
        return this;
    }

    @Override public CompletionStage<Result<TaskView>> status(Query query, TaskId task) {
        return tasks.status(query.session(), task);
    }

    @Override public CompletionStage<Result<TaskView>> reconcile(Session session, TaskId task, int attempt) {
        throw new AssertionError("No automatic retry or reconciliation");
    }

    @Override public CompletionStage<Result<Unit>> quiesce(Session session, boolean detachConfirmed) {
        return completedFuture(ok(Unit.DONE));
    }

    @Override public CompletionStage<Result<Unit>> resume(Session session) { return completedFuture(ok(Unit.DONE)); }

    private static <T> T value(CompletionStage<Result<T>> call) {
        var result = call.toCompletableFuture().orTimeout(15, java.util.concurrent.TimeUnit.SECONDS).join();
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static OperationId id() { return new OperationId(randomUUID()); }
    private static Write write(Session session) { return new Write(session, id(), null, null, null); }

    @Test void bMockThroughRealCoreAndIsolatedCandidateHandoff(@TempDir Path root) throws Exception {
        try (var app = ProjectRuntime.assemble(root.resolve("index"), this)) {
            var demo = DemoProject.seed(app, root.resolve("project"));
            var session = demo.session();
            var query = new Query(session, randomUUID());
            var frame = value(app.queries().detail(query, demo.frame()));
            var shot = frame.effective().stream().filter(link -> link.use() == Use.SOURCE)
                    .findFirst().orElseThrow().input();
            var role = value(app.queries().summary(query, demo.role().asset())).current();
            var selected = new Link(role, Use.CHARACTER, "character:1", null, null, null);
            var task = new TaskId(randomUUID());
            var location = new Location(View.GENERATE, session, null, shot, null, null, null, null,
                    null, null, null, null);
            var draft = new GenerationDraft(task, List.of(selected), null, "海岸，远景",
                    new Parameters(1, null, null, null), endpoint.id());
            var preview = value(contexts.preview(location, draft));
            var submit = id();
            assertEquals(value(tasks.submit(preview, submit)), value(tasks.submit(preview, submit)));
            var dispatch = value(tasks.dispatch(session, task));
            assertEquals(1, mock.calls());
            assertEquals(0, dispatch.view().available());
            var record = transactions.read(session, () -> repository.findTask(session, task)).toCompletableFuture().join();
            var links = transactions.read(session, () -> repository.findInputs(session, task).stream()
                    .map(link -> new Link(link.input(), link.useKind(), link.position(), link.note(), null, null))
                    .toList()).toCompletableFuture().join();
            var expected = transactions.read(session, () -> repository.findCandidate(session, task, 1, 1))
                    .toCompletableFuture().join();
            assertEquals(CandidateRecord.State.EXPECTED, expected.state());

            // B 5abedf7 stops here. Test-only local handoff of its actual bytes and exact identifiers.
            var file = Files.write(root.resolve("result.png"), dispatch.images().getFirst().bytes());
            var image = value(app.resources().prepare(session, file));
            var source = new GenerationSource(task, 1, expected.candidateId(), record.endpoint(), record.shot(),
                    links, record.originalFrame(), record.prompt(), record.parameters(), record.confirmedAt());
            var view = new CandidateView(source, image.image().id(), 1);
            participant.expect(view);
            var incoming = new Incoming(task, 1, 1, expected.candidateId(), view.image(), image.preparation());
            value(app.candidates().retain(write(session), incoming));
            var choice = new Adoption(view, "风起潮间带", null, links.stream().map(Link::input).toList(), null, null);
            var adopt = write(session);
            var accepted = value(app.candidates().adopt(adopt, choice));
            assertEquals(accepted, value(app.candidates().adopt(adopt, choice)));
            var saved = accepted.versions().getFirst().saved();
            assertEquals(source, value(app.queries().detail(query, saved)).generation());
            assertEquals(1, mock.calls());
            assertEquals(0, value(status(query, task)).available()); // No fake completion in B.
            value(app.close(session));
            var next = value(app.open(null, session.project(), root.resolve("project"))).session();
            assertEquals(source, value(app.queries().detail(new Query(next, randomUUID()), saved)).generation());
            assertEquals(1, mock.calls());
        }
    }
}
