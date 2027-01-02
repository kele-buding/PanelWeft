package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Supplier;
import javafx.application.Platform;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations;
import org.panelweft.core.CandidateTransactions;
import org.panelweft.core.PlanOperations;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.api.GenerationPort;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.generation.store.PlanAttempts;
import org.panelweft.generation.workspace.GenerationWorkspace;
import org.panelweft.generation.workspace.ServiceSession;
import org.panelweft.core.ResourceOperations;
import org.panelweft.core.StructureOperations;
import org.panelweft.core.DraftOperations;
import org.panelweft.core.CoreSchema;
import org.panelweft.core.Results;
import org.panelweft.core.WriteCoordinator;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;

/** App composition root. Only the serial lifecycle worker waits for storage, never JavaFX. */
final class ProjectRuntime implements ProjectService, AutoCloseable {
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("panelweft-projects").factory());
    private final AtomicBoolean changing = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final SessionEventBus events = new SessionEventBus();
    private final SqliteProjectStorage storage;
    private final WriteCoordinator writes;
    private final AssetOperations assets;
    private final ResourceOperations resources;
    private final DraftService drafts;
    private final StructureService structures;
    private final OutputPlatform outputs;
    private final ImageServices images;
    private volatile ServiceSession launcher;
    private final CandidateService candidates;
    private final PlanOperations plans;
    private final GenerationPort generationPort;
    private Supplier<CompletionStage<Result<Boolean>>> confirmDetach;
    private volatile boolean generationReady;
    private final Path home;
    private final UiPreferences layout;
    private ProjectCatalog catalog;
    private volatile Context active;
    private volatile CompletionStage<Void> scan = completedFuture(null);
    CompletionStage<Void> scan() { return scan; }
    private Function<Session, CompletionStage<Result<Unit>>> leave;
    private Runnable refresh;
    private volatile BiConsumer<Session, OpKey> delivered = (session, key) -> {};

    ProjectRuntime() {
        this(userDirectory(), new ProjectGeneration());
    }

    ProjectRuntime(Path home, List<Migration> generation) {
        this(home, generation, null);
    }

    ProjectRuntime(Path home, List<Migration> generation, CandidateParticipant participant) {
        this(home, generation, participant, null);
    }

    ProjectRuntime(Path home, List<Migration> generation, CandidateParticipant participant, GenerationPort port) {
        this(home, generation, participant, port, null);
    }

    static ProjectRuntime production(Path home) {
        return production(home, ImageServices.production());
    }

    static ProjectRuntime production(Path home, ImageServices images) {
        var generation = new ProjectGeneration(images);
        return new ProjectRuntime(home, generation.migrations(), generation.participant(), null, generation, images);
    }

    ProjectRuntime projectWindow() { return production(home, images); }

    ServiceSession launcherServices() {
        if (launcher == null) launcher = ServiceSession.launcher(
                outputs, outputs.credentials(), images.catalog().apply(outputs.credentials()));
        return launcher;
    }

    static ProjectRuntime assemble(Path home, GenerationModule module) {
        return new ProjectRuntime(home, module);
    }

    private ProjectRuntime(Path home, GenerationModule module) {
        this(home, List.copyOf(module.migrations()),
                Objects.requireNonNull(module.participant()), null, module);
    }

    private ProjectRuntime(Path home, List<Migration> generation, CandidateParticipant participant,
                           GenerationPort port, GenerationModule module) {
        this(home, generation, participant, port, module, ImageServices.production());
    }

    private ProjectRuntime(Path home, List<Migration> generation, CandidateParticipant participant,
                           GenerationPort port, GenerationModule module, ImageServices images) {
        this.images = images;
        this.home = home;
        this.layout = UiPreferences.read(home);
        var migrations = new ArrayList<>(CoreSchema.migrations());
        for (var migration : generation) {
            if (!migration.module().equals("generation")) throw new IllegalArgumentException("Unexpected module");
            migrations.add(migration);
        }
        storage = new SqliteProjectStorage(migrations, CoreSchema::verifyExisting);
        resources = new ResourceOperations(storage, () -> Optional.ofNullable(active), events, OutputFiles::identity);
        writes = new WriteCoordinator(storage, this::session, events, resources);
        candidates = new CandidateCoordinator(writes, participant);
        plans = module == null ? new PlanOperations(writes)
                : new PlanOperations(writes, (write, start) -> false, PlanAttempts::confirmReady);
        assets = new AssetOperations(writes, resources);
        drafts = new DraftOperations(writes);
        structures = new StructureOperations(writes);
        outputs = new OutputPlatform(home, () -> Optional.ofNullable(active), images.vault());
        try {
            generationPort = module == null ? port : Objects.requireNonNull(module.connect(
                    new GenerationModule.Services(GenerationModule.transactions(storage), assets, assets, resources,
                            candidates, plans, outputs, outputs.credentials(), events, () -> active,
                            (write, item) -> CandidateTransactions.matchesRetain(writes, write, item))));
            if (generationPort instanceof ProjectGeneration project) {
                outputs.onSettingsChanged(setting -> {
                    project.configurationChanged(setting);
                    var welcome = launcher;
                    if (welcome != null) welcome.configurationChanged(setting);
                });
            }
        } catch (RuntimeException | Error failure) {
            close();
            throw failure;
        }
    }

    UiPreferences layout() { return layout; }
    CompletionStage<Void> remember(UiPreferences next) {
        return CompletableFuture.runAsync(() -> {
            try { next.save(home); }
            catch (IOException failed) { throw new CompletionException(failed); }
        }, worker);
    }

    static Path userDirectory() {
        String os = System.getProperty("os.name");
        String user = System.getProperty("user.home");
        if (os.startsWith("Mac")) return Path.of(user, "Library", "Application Support", "PanelWeft");
        if (os.startsWith("Windows")) {
            var local = System.getenv("LOCALAPPDATA");
            return (local == null ? Path.of(user, "AppData", "Local") : Path.of(local)).resolve("PanelWeft");
        }
        return Path.of(user, ".local", "share", "PanelWeft");
    }

    void onLeave(Function<Session, CompletionStage<Result<Unit>>> prepare, Runnable refresh) {
        this.leave = prepare;
        this.refresh = refresh;
    }

    org.panelweft.editor.app.EditorServices editorServices(TaskManager tasks) {
        return new org.panelweft.editor.app.EditorServices(projects(), queries(), commands(), structures(),
                drafts(), resources(), dependencies(), plans(), tasks, events());
    }

    ProjectService projects() { return this; }
    AssetCommandService commands() { return assets; }
    org.panelweft.core.GraphQuery graph() { return new org.panelweft.core.GraphQuery(writes); }
    org.panelweft.core.OverviewQuery overview() { return new org.panelweft.core.OverviewQuery(writes); }
    AssetOperations display() { return assets; }
    AssetQueryService queries() { return assets; }
    ResourceService resources() { return resources; }
    DraftService drafts() { return drafts; }
    StructureService structures() { return structures; }
    VersionService versions() { return assets; }
    DependencyService dependencies() { return assets; }
    PlanOperations plans() { return plans; }
    CandidateService candidates() { return candidates; }
    boolean hasGenerationPort() { return generationPort != null; }
    Optional<GenerationPort> generation() { return generationReady ? Optional.ofNullable(generationPort) : Optional.empty(); }
    Optional<ProjectGeneration> localGeneration() {
        return generation().filter(ProjectGeneration.class::isInstance).map(ProjectGeneration.class::cast);
    }

    Optional<GenerationWorkspace> workspace(FxWorkbench host) {
        return localGeneration().flatMap(module -> module.workspace(projects(), host));
    }

    void onDelivered(BiConsumer<Session, OpKey> listener) { delivered = Objects.requireNonNull(listener); }

    void confirmDetach(Supplier<CompletionStage<Result<Boolean>>> confirm) { confirmDetach = confirm; }
    PlatformService platform() { return outputs; }
    CompletionStage<Result<Path>> authorizeOutput(Session session, Path directory) {
        return outputs.authorizeDirectory(session, directory);
    }
    CredentialStore credentials() { return outputs.credentials(); }
    EventBus events() { return events; }
    Optional<Session> session() { return Optional.ofNullable(active).map(Context::session); }

    @Override public CompletionStage<Result<Optional<Context>>> current() {
        return completedFuture(ok(Optional.ofNullable(active)));
    }

    private <T> CompletionStage<Result<T>> background(Supplier<Result<T>> task) {
        if (closed.get()) return completedFuture(fail(Code.SESSION_INVALID));
        return CompletableFuture.supplyAsync(() -> {
            if (catalog == null) {
                try {
                    catalog = new ProjectCatalog(home);
                    recoverCreations();
                } catch (IOException | SQLException error) {
                    throw new CompletionException(error);
                }
            }
            return task.get();
        }, worker).handleAsync((value, error) -> error == null ? value : Results.storageFailure(error));
    }

    private void recoverCreations() {
        for (var entry : catalog.pending()) {
            if (entry.status() != Status.UNKNOWN) continue;
            try {
                if (entry.stage().equals("INDEXED")) {
                    SqliteProjectStorage.withEmptyDirectory(entry.directory(),
                            () -> catalog.finish(entry, fail(Code.PERSISTENCE_ERROR).problem()));
                } else {
                    creationOutcome(entry);
                }
            } catch (RuntimeException unavailable) {
                // Missing, busy, changed or inaccessible targets remain discoverable as UNKNOWN.
            }
        }
    }

    static ProjectInfo inspect(Path directory) {
        return SqliteProjectStorage.inspect(directory, () -> CoreSchema.info(directory,
                Files.isWritable(directory) && Files.isWritable(directory.resolve("panelweft.sqlite"))));
    }

    record Recent(ProjectId id, Path directory, String name, java.time.Instant opened, String problem) {
        static final String MISSING = "未找到项目文件夹";
        static final String READ_ONLY = "项目只读，请检查目录权限";
        boolean relocate() { return problem != null && !READ_ONLY.equals(problem); }
    }

    CompletionStage<Result<List<Recent>>> recentEntries() {
        return background(() -> ok(catalog.recent().stream().map(item -> {
            Path directory = item.directory();
            String name = Objects.requireNonNullElse(item.name(), String.valueOf(directory.getFileName()));
            String problem = null;
            try {
                var info = inspect(directory);
                if (!info.id().equals(item.id())) problem = "目录已指向其他项目";
                else {
                    name = info.name();
                    if (!info.writable()) problem = Recent.READ_ONLY;
                }
            } catch (RuntimeException unavailable) {
                problem = Files.notExists(directory) ? Recent.MISSING : "项目不可读，请检查目录或权限";
            }
            return new Recent(item.id(), directory, name, item.opened(), problem);
        }).toList()));
    }

    CompletionStage<Result<Unit>> forget(ProjectId id, Path directory) {
        return background(() -> catalog.forget(id, directory) ? ok(Unit.DONE) : fail(Code.STALE_QUERY));
    }

    @Override public CompletionStage<Result<List<ProjectInfo>>> recent() {
        return background(() -> {
            var list = new ArrayList<ProjectInfo>();
            for (var item : catalog.recent()) {
                try {
                    var info = inspect(item.directory());
                    if (info.id().equals(item.id())) list.add(info);
                } catch (RuntimeException unreadable) {
                    // Keep the locator for a later reconnect. Do not invent a name or trust a replacement.
                }
            }
            return ok(List.copyOf(list));
        });
    }

    @Override public CompletionStage<Result<ProjectInfo>> create(CreateProject request) {
        return background(() -> {
            var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
            Path target = request.directory().toAbsolutePath().normalize();
            String digest = CoreSchema.creationDigest(request);
            var entry = catalog.get(key);
            try {
                if (entry == null) {
                    if (catalog.index(key, target, digest)) {
                        try {
                            storage.create(request.id().value(), target, () -> catalog.entering(key),
                                    () -> CoreSchema.initialize(request, digest)).toCompletableFuture().join();
                        } catch (CompletionException error) {
                            var indexed = catalog.get(key);
                            var failed = storageFailure(error);
                            if (indexed.status() == Status.UNKNOWN && failed.status() != Status.UNKNOWN) {
                                // Storage reports COMMIT_UNKNOWN for any failure at or after commit.
                                catalog.finish(indexed, failed.problem());
                            }
                        }
                    }
                    entry = catalog.get(key);
                    if (entry == null) return fail(Code.STATE_CONFLICT);
                }
            } catch (RuntimeException uncertainIndex) {
                return fail(Code.PENDING);
            }
            if (!entry.digest().equals(digest)) return fail(Code.OPERATION_MISMATCH);
            return creationResult(entry);
        });
    }

    private Result<ProjectInfo> creationResult(ProjectCatalog.Entry entry) {
        try {
            var outcome = creationOutcome(entry);
            if (outcome.status() != Status.OK) return new Result<>(outcome.status(), null, outcome.problem());
            var info = inspect(entry.directory());
            return info.id().equals(entry.key().project()) ? ok(info) : fail(Code.PENDING);
        } catch (RuntimeException unavailable) {
            return fail(Code.PENDING);
        }
    }

    private Result<Receipt> creationOutcome(ProjectCatalog.Entry entry) {
        if (entry == null) return fail(Code.PENDING);
        if (entry.status() == Status.FAILED) return fail(entry.failure(), entry.diagnostic());
        var result = SqliteProjectStorage.inspect(entry.directory(), () -> {
            var info = CoreSchema.info(entry.directory(), false);
            if (!info.id().equals(entry.key().project())) return Results.<Receipt>fail(Code.PENDING);
            return CoreSchema.creation(entry.key(), entry.digest());
        });
        if (result.status() == Status.OK && entry.status() == Status.UNKNOWN) catalog.success(entry);
        return result;
    }

    @Override public CompletionStage<Result<Lookup>> creation(OpKey key) {
        if (key.action() != Action.CREATE_PROJECT) return completedFuture(fail(Code.INVALID_ARGUMENT));
        return background(() -> ok(new Lookup(key, creationOutcome(catalog.get(key)))));
    }

    @Override public CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope) {
        if (scope.isPresent()) return writes.pending(scope.get());
        return background(() -> ok(catalog.pending().stream().map(ProjectCatalog.Entry::pending).toList()));
    }

    @Override public CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen) {
        if (scope.isPresent()) {
            var reply = writes.acknowledge(scope.get(), key, seen);
            reply.thenAccept(result -> {
                if (result.status() == Status.OK) delivered.accept(scope.get(), key);
            });
            return reply;
        }
        if (key.action() != Action.CREATE_PROJECT || seen == Status.UNKNOWN) {
            return completedFuture(fail(Code.STATE_CONFLICT));
        }
        return background(() -> creationOutcome(catalog.get(key)).status() == seen && catalog.acknowledge(key, seen)
                ? ok(Unit.DONE) : fail(Code.STATE_CONFLICT));
    }

    @Override public CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path directory) {
        Path path = directory.toAbsolutePath().normalize();
        if (changing.get()) return completedFuture(fail(Code.STATE_CONFLICT));
        var before = active;
        if (before != null && before.session().equals(previous) && path.equals(before.project().directory())
                && (target == null || target.equals(before.project().id()))) {
            return completedFuture(ok(before));
        }
        return transition(previous, () -> {
            ProjectInfo candidate = inspect(path);
            if (target != null && !candidate.id().equals(target)) return fail(Code.INVALID_ARGUMENT);
            if (!candidate.writable()) return fail(Code.FORBIDDEN);
            return ok(Optional.of(candidate));
        }, preflight -> {
            ProjectInfo candidate = preflight.orElseThrow();
            var id = candidate.id().value();
            var next = new Session(candidate.id(), new SessionId(UUID.randomUUID()));
            storage.openExclusive(id, path).toCompletableFuture().join();
            try {
                storage.migrate(id).toCompletableFuture().join();
                storage.bind(id, next.id().value());
                var suspects = new ArrayList<Ref>();
                ProjectInfo verified = verifyAndRecover(next, path, suspects);
                // A project ID alone cannot establish that this is the copy with the original receipt.
                var receipt = catalog.movedCreation(verified).filter(entry ->
                        storage.read(id, next.id().value(), () -> CoreSchema.creation(entry.key(), entry.digest()))
                                .toCompletableFuture().join().status() == Status.OK);
                catalog.opened(verified, receipt);
                if (previous != null) closeStorage(previous);
                active = new Context(next, verified);
                events.change(next);
                scan = resources.scan(next, suspects);
                return ok(active);
            } catch (RuntimeException failure) {
                storage.close(id).toCompletableFuture().join();
                throw failure;
            }
        });
    }

    @Override public CompletionStage<Result<Unit>> close(Session expected) {
        if (expected == null) return completedFuture(fail(Code.SESSION_INVALID));
        return transition(expected, () -> ok(Optional.empty()), preflight -> {
            closeStorage(expected);
            active = null;
            events.change(null);
            return ok(Unit.DONE);
        });
    }

    private void closeStorage(Session previous) {
        resources.detach(previous, () -> storage.close(previous.project().value()).toCompletableFuture().join());
        outputs.forget(previous);
        if (generationPort instanceof ProjectGeneration module) module.detached(previous);
    }

    private ProjectInfo verifyAndRecover(Session session, Path path, List<Ref> suspects) {
        UUID id = session.project().value();
        var verified = storage.read(id, session.id().value(), () -> {
            suspects.addAll(CoreSchema.verify());
            return CoreSchema.info(path, true);
        }).toCompletableFuture().join();
        if (!verified.id().equals(session.project())) throw new IllegalStateException("Project mismatch");
        storage.write(id, session.id().value(), () -> {
            CoreSchema.recover(session.project());
            ResourceOperations.recover(session);
            return Unit.DONE;
        }, ignored -> true).toCompletableFuture().join();
        return verified;
    }

    /** Manual recovery keeps the original session, lock, editor contents and operation IDs. */
    CompletionStage<Result<Unit>> reconcile(Session expected) {
        if (!changing.compareAndSet(false, true)) return completedFuture(fail(Code.STATE_CONFLICT));
        if (!session().equals(Optional.of(expected))) {
            changing.set(false);
            return completedFuture(fail(Code.SESSION_INVALID));
        }
        // A broken writer may also have failed the resume read after a refused close.
        // Keep using that frozen instance and its response until storage has been refreshed.
        var local = generationPort instanceof ProjectGeneration module && module.bound(expected) ? module : null;
        if (local != null && !local.pauseIfIdle()) {
            changing.set(false);
            return completedFuture(fail(Code.RESOURCE_BUSY));
        }
        return whileIdle(() -> {
            storage.refresh(expected.project().value(), expected.id().value()).toCompletableFuture().join();
            var suspects = new ArrayList<Ref>();
            verifyAndRecover(expected, active.project().directory(), suspects);
            scan = resources.scan(expected, suspects);
            if (local == null) return ok(ProjectGeneration.Recovery.NONE);
            return storage.write(expected.project().value(), expected.id().value(),
                    () -> local.planRecovery(expected, writes), plan -> plan.status() == Status.OK)
                    .toCompletableFuture().join();
        }).thenCompose(plan -> plan.status() == Status.OK ? plan.value().run()
                : completedFuture(new Result<Unit>(plan.status(), null, plan.problem())))
                .exceptionally(error -> fail(Code.PENDING))
                .thenCompose(result -> {
                    if (local != null) {
                        local.unpause();
                        if (!generationReady) return resumeGeneration(result);
                    }
                    return completedFuture(result);
                }).whenComplete((result, error) -> changing.set(false))
                .toCompletableFuture().minimalCompletionStage();
    }

    private <T> CompletionStage<Result<T>> whileIdle(Supplier<Result<T>> task) {
        if (!writes.pauseIfIdle()) return completedFuture(fail(Code.RESOURCE_BUSY));
        if (!outputs.pauseIfIdle()) {
            writes.resume();
            return completedFuture(fail(Code.RESOURCE_BUSY));
        }
        return background(task).whenComplete((result, error) -> {
            outputs.resume();
            writes.resume();
        });
    }

    private CompletionStage<Result<Unit>> quiesce(Session previous) {
        if (previous == null || generationPort == null) return completedFuture(ok(Unit.DONE));
        generationReady = false;
        return generationPort.quiesce(previous, false).thenCompose(reply -> {
            if (confirmDetach == null || !LocalGeneration.needsDetachConfirmation(reply)) return completedFuture(reply);
            // Consent only allows a remote unknown to remain open. B still has to prove local quiescence.
            return confirmDetach.get()
                    .thenCompose(answer -> answer.status() == Status.OK && answer.value()
                            ? generationPort.quiesce(previous, true) : completedFuture(reply));
        });
    }

    private <T> CompletionStage<Result<T>> resumeGeneration(Result<T> result) {
        var scope = session();
        if (generationPort == null || scope.isEmpty()) return completedFuture(result);
        // Storage has already committed the handover. Leave offline tools usable if B cannot resume.
        return completedFuture(scope.get()).thenCompose(generationPort::resume).handle((ready, error) -> {
            generationReady = error == null && ready != null && ready.status() == Status.OK && session().equals(scope);
            return result;
        });
    }

    private <T> CompletionStage<Result<T>> transition(Session previous,
            Supplier<Result<Optional<ProjectInfo>>> preflight, Function<Optional<ProjectInfo>, Result<T>> change) {
        if (!changing.compareAndSet(false, true)) return completedFuture(fail(Code.STATE_CONFLICT));
        if (!session().equals(Optional.ofNullable(previous))) {
            changing.set(false);
            return completedFuture(fail(Code.SESSION_INVALID));
        }
        return background(preflight).thenCompose(check -> {
            if (check.status() != Status.OK) {
                return completedFuture(new Result<T>(check.status(), null, check.problem()));
            }
            // Check local work and any remote risk before asking editors to discard drafts.
            // Only generation admissions are frozen here. Leave-time Core saves are still permitted.
            return completedFuture(previous).thenCompose(this::quiesce)
                    .thenCompose(stopped -> stopped.status() != Status.OK || previous == null || leave == null
                            ? completedFuture(stopped)
                            : completedFuture(previous).thenComposeAsync(leave, Platform::runLater))
                    .thenCompose(permission -> permission.status() == Status.OK
                            ? whileIdle(() -> change.apply(check.value()))
                            : completedFuture(new Result<T>(permission.status(), null, permission.problem())))
                    .exceptionally(Results::storageFailure)
                    .thenCompose(this::resumeGeneration);
        })
                .exceptionally(Results::storageFailure)
                .whenComplete((result, error) -> {
                    changing.set(false);
                    if (refresh != null && !closed.get()) Platform.runLater(refresh);
                }).toCompletableFuture().minimalCompletionStage();
    }

    @Override public void close() {
        if (!closed.compareAndSet(false, true)) return;
        worker.close();
        try {
            try {
                outputs.close();
            } finally {
                try { resources.close(); }
                finally { storage.close(); }
            }
        } finally {
            active = null;
            events.close();
            if (catalog != null) catalog.close();
        }
    }
}
