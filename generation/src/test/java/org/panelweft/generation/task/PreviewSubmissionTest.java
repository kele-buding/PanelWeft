package org.panelweft.generation.task;

import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialState;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Mode;
import org.panelweft.api.OperationId;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.Parameters;
import org.panelweft.api.PlatformInfo;
import org.panelweft.api.PlatformService;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TaskId;
import org.panelweft.api.TextContent;
import org.panelweft.api.Unit;
import org.panelweft.api.Use;
import org.panelweft.api.Write;
import org.panelweft.api.Window;
import org.panelweft.generation.api.TaskState;
import org.panelweft.generation.api.TaskView;
import org.panelweft.generation.provider.ConnectionService;
import org.panelweft.generation.provider.CredentialGuard;
import org.panelweft.generation.provider.EndpointCapabilityCache;
import org.panelweft.generation.provider.ProviderCapabilities;
import org.panelweft.generation.provider.ProviderProbe;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.GenerationRepository;
import org.panelweft.generation.store.GenerationSchema;
import org.panelweft.generation.store.ProjectTxSupport;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

@Timeout(30)
class PreviewSubmissionTest {
    private static final Instant NOW = Instant.parse("2026-12-27T00:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Migration CORE = new Migration("core", 1, List.of(
            "CREATE TABLE project(singleton INTEGER PRIMARY KEY, id TEXT UNIQUE)",
            "CREATE TABLE core_probe(id INTEGER PRIMARY KEY)"));

    @TempDir Path temp;

    @Test
    void previewFreezesExactInputsAndDoesNotWriteFormalState() {
        Rig rig = new Rig(null);
        var before = rig.fixture.inspect(rig.session.project());
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()),
                List.of(rig.sceneLink(), rig.characterLink()), null, "雨夜电影感",
                new Parameters(1, 1024, 1024, "1:1"), rig.endpoint.id());

        var result = await(rig.contexts.preview(rig.location(rig.shot), draft));

        assertEquals(Status.OK, result.status());
        GenerationPreview preview = result.value();
        assertEquals(draft.taskId(), preview.taskId());
        assertEquals(rig.session, preview.session());
        assertEquals(rig.shot, preview.shot());
        assertEquals(List.of(rig.characterLink(), rig.sceneLink()), preview.selectedLinks());
        assertEquals("车门前的林遥\n\n佩戴袖章\n\n雨夜站台\n\n雨夜电影感", preview.prompt());
        assertEquals(List.of(Use.SOURCE, Use.CHARACTER, Use.SCENE),
                preview.promptSegments().stream().map(PromptSegment::use).toList());
        assertEquals(rig.shot, preview.promptSegments().getFirst().source());
        assertEquals(rig.endpoint, preview.endpoint());
        assertEquals(1, preview.settingRevision());
        assertEquals(1, preview.testedCapabilityRevision());
        assertTrue(preview.costNotice().contains("未知"));
        assertEquals(before, rig.fixture.inspect(rig.session.project()));
        assertEquals(0, rig.probe.calls.get());
        assertTrue(rig.previews.isCurrent(preview));
    }

    @Test
    void previewRejectsMissingExactPlanEntryWrongKindAndInvalidParameters() {
        Rig rig = new Rig(null);
        TaskId task = new TaskId(UUID.randomUUID());
        Parameters single = new Parameters(1, null, null, null);

        var noExact = await(rig.contexts.preview(rig.location(null),
                new GenerationDraft(task, List.of(), null, "补充", single, rig.endpoint.id())));
        assertEquals(Status.FAILED, noExact.status());
        assertEquals(Code.INVALID_ARGUMENT, noExact.problem().code());

        var planned = new Location(View.GENERATE, rig.session, null, rig.shot, null, null,
                null, null, null, null, UUID.randomUUID(), UUID.randomUUID());
        var planContext = await(rig.contexts.preview(planned,
                new GenerationDraft(task, List.of(), null, "补充", single, rig.endpoint.id())));
        assertEquals(Status.FAILED, planContext.status());
        assertEquals(Code.INVALID_ARGUMENT, planContext.problem().code());

        Link wrongKind = new Link(rig.shot, Use.CHARACTER, "character:1", null, null, null);
        var wrong = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(wrongKind), null, "补充", single,
                        rig.endpoint.id())));
        assertEquals(Status.FAILED, wrong.status());
        assertEquals(Code.INVALID_ARGUMENT, wrong.problem().code());

        var twoImages = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(), null, "补充",
                        new Parameters(2, null, null, null), rig.endpoint.id())));
        assertEquals(Status.FAILED, twoImages.status());
        assertEquals(Code.INVALID_ARGUMENT, twoImages.problem().code());

        var unknownEndpoint = await(rig.contexts.preview(rig.location(rig.shot),
                new GenerationDraft(task, List.of(), null, "补充", single, UUID.randomUUID())));
        assertEquals(Status.FAILED, unknownEndpoint.status());
        assertEquals(Code.PROVIDER_UNAVAILABLE, unknownEndpoint.problem().code());
        assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
    }

    @Test
    void knownPromptLimitRejectsWithoutTruncating() {
        Rig rig = new Rig(5);
        var draft = new GenerationDraft(new TaskId(UUID.randomUUID()), List.of(), null,
                "补充一下", new Parameters(1, null, null, null), rig.endpoint.id());

        var result = await(rig.contexts.preview(rig.location(rig.shot), draft));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
        assertEquals("prompt", result.problem().location());
        assertTrue(result.problem().message().contains("不会自动截断"));
        assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
    }

    @Test
    void confirmPersistsQueuedTaskAndRejectsDuplicateMismatchOrBusyWithoutProviderCalls() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "confirm")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            TaskId taskId = new TaskId(UUID.randomUUID());
            OperationId operation = new OperationId(UUID.randomUUID());
            var preview = preview(rig, taskId, rig.location(rig.shot), "雨夜电影感",
                    new Parameters(1, 1024, 1024, "1:1"));

            var first = await(service.confirm(preview, operation));

            assertEquals(Status.OK, first.status());
            assertEquals(TaskState.QUEUED, first.value().state());
            assertEquals(1, first.value().attempt());
            assertEquals(1, first.value().requested());
            assertEquals(Mode.MOCK, first.value().mode());
            assertEquals(1, db.count("gen_task"));
            assertEquals(3, db.count("gen_task_input"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_send_intent"));
            assertEquals(0, db.count("gen_call"));
            assertEquals(0, db.count("gen_candidate"));
            assertTrue(rig.previews.find(rig.session, rig.shot).isEmpty());
            assertEquals(0, rig.probe.calls.get());

            var replay = await(service.confirm(preview, operation));
            assertEquals(Status.OK, replay.status());
            assertEquals(first.value(), replay.value());
            assertEquals(1, db.count("gen_task"));

            var changed = preview(rig, taskId, rig.location(rig.shot), "改过的补充",
                    preview.parameters());
            var mismatch = await(service.confirm(changed, operation));
            assertEquals(Status.FAILED, mismatch.status());
            assertEquals(Code.OPERATION_MISMATCH, mismatch.problem().code());

            var secondOperation = new OperationId(UUID.randomUUID());
            var busy = await(service.confirm(changed, secondOperation));
            assertEquals(Status.FAILED, busy.status());
            assertEquals(Code.RESOURCE_BUSY, busy.problem().code());
            assertEquals(1, db.count("gen_task"));
            assertEquals(1, db.count("gen_attempt"));
            assertEquals(0, db.count("gen_call"));
            assertEquals(0, rig.probe.calls.get());
        }
    }

    @Test
    void newPreviewInvalidatesOldConfirmationButNotByIdempotentOperation() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "invalidate-draft")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "第一版", new Parameters(1, null, null, null));
            var replacement = preview(rig, preview.taskId(), rig.location(rig.shot),
                    "第二版", preview.parameters());

            var stale = await(service.confirm(preview, new OperationId(UUID.randomUUID())));

            assertEquals(Status.FAILED, stale.status());
            assertEquals(Code.STALE_QUERY, stale.problem().code());
            assertEquals(0, db.count("gen_task"));
            assertTrue(rig.previews.isCurrent(replacement));

            var accepted = await(service.confirm(replacement, new OperationId(UUID.randomUUID())));
            assertEquals(Status.OK, accepted.status());
            assertEquals(1, db.count("gen_task"));
        }
    }

    @Test
    void changedSettingRevisionInvalidatesUnconfirmedPreview() {
        Rig rig = new Rig(null);
        try (var db = openDb(rig.session, "invalidate-setting")) {
            SubmissionService service = new SubmissionService(new GenerationRepository(), db.support,
                    rig.contexts, rig.previews, CLOCK);
            var preview = preview(rig, new TaskId(UUID.randomUUID()), rig.location(rig.shot),
                    "电影感", new Parameters(1, null, null, null));
            rig.platform.settings = List.of(new ServiceSetting(rig.endpoint, true, 2));

            var stale = await(service.confirm(preview, new OperationId(UUID.randomUUID())));

            assertEquals(Status.FAILED, stale.status());
            assertEquals(Code.STALE_QUERY, stale.problem().code());
            assertEquals(0, db.count("gen_task"));
            assertEquals(0, db.count("gen_attempt"));
        }
    }

    private GenerationPreview preview(Rig rig, TaskId taskId, Location location, String userPrompt,
                                      Parameters parameters) {
        var draft = new GenerationDraft(taskId,
                List.of(rig.characterLink(), rig.sceneLink()), null, userPrompt, parameters,
                rig.endpoint.id());
        var result = await(rig.contexts.preview(location, draft));
        assertEquals(Status.OK, result.status(), () -> "preview failed: " + result);
        return result.value();
    }

    private Db openDb(Session session, String name) {
        return new Db(session, temp.resolve(name));
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private final class Rig {
        final InMemoryContractFixture fixture = new InMemoryContractFixture();
        final Session session;
        final Ref shot;
        final Ref character;
        final Ref scene;
        final Endpoint endpoint;
        final FakePlatform platform;
        final FakeCredentials credentials = new FakeCredentials();
        final CountingProbe probe = new CountingProbe();
        final EndpointCapabilityCache cache = new EndpointCapabilityCache();
        final PreviewRegistry previews = new PreviewRegistry();
        final ConnectionService connections;
        final ContextDraftService contexts;

        Rig(Integer promptLimit) {
            session = fixture.reset();
            shot = find(Kind.SHOT);
            character = find(Kind.CHARACTER);
            scene = createScene();
            endpoint = new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "mock-image");
            platform = new FakePlatform(new ServiceSetting(endpoint, true, 1));
            connections = new ConnectionService(cache,
                    new CredentialGuard(credentials, cache), probe, CLOCK);
            contexts = new ContextDraftService(fixture.queries(), platform, connections,
                    new PromptComposer(promptLimit), previews);
        }

        Location location(Ref exact) {
            return new Location(View.GENERATE, session, null, exact, null, null, null, null,
                    null, null, null, null);
        }

        Link characterLink() {
            return new Link(character, Use.CHARACTER, "character:1", "主角", null, null);
        }

        Link sceneLink() {
            return new Link(scene, Use.SCENE, "scene:1", "站台", null, null);
        }

        private Ref find(Kind kind) {
            var found = await(fixture.queries().search(
                    new Window(new Query(session, UUID.randomUUID()), 0, 20, null),
                    new Filter(kind, null, Purpose.GENERATE, false)));
            assertEquals(Status.OK, found.status());
            return found.value().items().getFirst().current();
        }

        private Ref createScene() {
            var write = new Write(session, new OperationId(UUID.randomUUID()), null,
                    new DraftMark(new DraftId(UUID.randomUUID()), 1), null);
            var edit = new AssetEdit(Kind.SCENE, null, null, "站台",
                    new TextContent("雨夜站台", "", ""), List.of(), null, null, null);
            var saved = await(fixture.commands().save(write, edit));
            assertEquals(Status.OK, saved.status());
            return saved.value().versions().getFirst().saved();
        }
    }

    private final class Db implements AutoCloseable {
        final Session session;
        final SqliteProjectStorage storage;
        final ProjectTxSupport support;
        final GenerationRepository repository = new GenerationRepository();

        Db(Session session, Path directory) {
            this.session = session;
            var migrations = new ArrayList<Migration>();
            migrations.add(CORE);
            migrations.addAll(GenerationSchema.migrations());
            storage = new SqliteProjectStorage(migrations);
            await(storage.create(session.project().value(), directory, () -> {},
                    () -> sql().update("INSERT INTO project(singleton,id) VALUES(1,?)",
                            session.project().value().toString())));
            await(storage.openExclusive(session.project().value(), directory));
            await(storage.migrate(session.project().value()));
            storage.bind(session.project().value(), session.id().value());
            support = new ProjectTxSupport(storage);
        }

        int count(String table) {
            return await(support.read(session, () -> sql().query(
                    "SELECT count(*) FROM " + table, row -> row.getInt(1)).getFirst()));
        }

        @Override
        public void close() {
            storage.close();
        }
    }

    private static final class FakePlatform implements PlatformService {
        private List<ServiceSetting> settings;

        FakePlatform(ServiceSetting... settings) {
            this.settings = List.of(settings);
        }

        @Override
        public CompletionStage<Result<PlatformInfo>> capabilities() {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<List<ServiceSetting>>> settings() {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, List.copyOf(settings), null));
        }

        @Override
        public CompletionStage<Result<ServiceSetting>> configure(ServiceSetting setting) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Path>> exportDirectory(Session session) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<OutputTarget>> inspectOutput(Session session, Path target) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> publish(Session session, Path temporary,
                                                      OutputTarget seen, boolean overwrite) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> abandon(Session session, OutputTarget seen) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> reveal(Session session, Path authorized) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeCredentials implements CredentialStore {
        @Override
        public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, CredentialState.PRESENT, null));
        }

        @Override
        public CompletionStage<Result<Unit>> set(Endpoint service, char[] secret) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CompletionStage<Result<Unit>> remove(Endpoint service) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class CountingProbe implements ProviderProbe {
        final AtomicInteger calls = new AtomicInteger();

        @Override
        public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
            calls.incrementAndGet();
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, ProviderCapabilities.mock(), null));
        }
    }
}
