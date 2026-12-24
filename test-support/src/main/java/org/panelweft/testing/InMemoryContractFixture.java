package org.panelweft.testing;

import org.panelweft.api.*;

import java.lang.reflect.Proxy;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.IntSupplier;

import static org.panelweft.testing.FixtureState.*;

/**
 * Isolated, single-project test setup. Drive each fixture on one test thread.
 * Use reset() before injecting its production interfaces into the subject under test.
 */
public final class InMemoryContractFixture implements ContractFixture {
    private final IntSupplier calls;
    private final FixtureState state = new FixtureState();
    private final ImageServices images = new ImageServices(state);
    private final FixtureAssets assets = new FixtureAssets(state, images);
    private final ProjectService projects = new Project();
    private final StructureService structures = unavailable(StructureService.class);
    private final VersionService versions = unavailable(VersionService.class);
    private final DependencyService dependencies = unavailable(DependencyService.class);
    private final UpdatePlanService plans = unavailable(UpdatePlanService.class);
    private final CredentialStore credentials = unavailable(CredentialStore.class);
    private final PlatformService platform = unavailable(PlatformService.class);

    public InMemoryContractFixture() {
        this(() -> 0);
    }

    /** Reads the optional B-side simulated provider counter without depending on generation. */
    public InMemoryContractFixture(IntSupplier calls) {
        this.calls = Objects.requireNonNull(calls);
    }

    @Override public ProjectService projects() { return projects; }
    @Override public AssetQueryService queries() { return assets; }
    @Override public AssetCommandService commands() { return assets; }
    @Override public ResourceService resources() { return images; }
    @Override public DraftService drafts() { return assets; }
    @Override public StructureService structures() { return structures; }
    @Override public VersionService versions() { return versions; }
    @Override public DependencyService dependencies() { return dependencies; }
    @Override public UpdatePlanService plans() { return plans; }
    @Override public CandidateService candidates() { return images; }
    @Override public TaskManager tasks() { return state.runtime; }
    @Override public EventBus events() { return state.runtime; }
    @Override public CredentialStore credentials() { return credentials; }
    @Override public PlatformService platform() { return platform; }
    @Override public List<Event> events(Session session) { return state.runtime.events(session); }
    @Override public void next(String method, Injection once) { state.next(method, once); }
    @Override public void deliver(UUID request) { state.deliver(request); }

    /** Test data for the B-side selection step, not a production candidate query. */
    public CandidateView candidateView(CandidateId id) {
        return images.candidateView(id);
    }

    @Override
    public Session reset() {
        state.reset();
        images.reset();
        return state.session;
    }

    @Override
    public Session reopen(ProjectId project) {
        requireProject(project);
        state.reopen();
        images.reopen();
        return state.session;
    }

    @Override
    public Counts inspect(ProjectId project) {
        requireProject(project);
        return new Counts(state.versions.size(), 0, images.adopted(), images.holds(),
                calls.getAsInt(), images.candidates(), state.successes());
    }

    private void requireProject(ProjectId project) {
        if (state.session == null || !state.session.project().equals(project)) {
            throw new IllegalArgumentException("Use the project returned by reset()");
        }
    }

    // Fail on invocation, so an unused dependency can still be injected into an isolated test.
    private static <T> T unavailable(Class<T> type) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, args) -> switch (method.getName()) {
                    case "toString" -> "Unavailable fake for " + type.getSimpleName();
                    case "hashCode" -> System.identityHashCode(proxy);
                    case "equals" -> proxy == args[0];
                    default -> throw unsupported(type.getSimpleName() + "." + method.getName());
                }));
    }

    private final class Project implements ProjectService {
        private ProjectInfo info() {
            return new ProjectInfo(state.session.project(), "末班车的徽记", null,
                    Path.of("fixture-project"), true, true);
        }

        @Override
        public CompletionStage<Result<List<ProjectInfo>>> recent() {
            return done(ok(List.of(info())));
        }

        @Override
        public CompletionStage<Result<Optional<Context>>> current() {
            return done(ok(Optional.of(new Context(state.session, info()))));
        }

        @Override
        public CompletionStage<Result<List<PendingOperation>>> pending(Optional<Session> scope) {
            if (scope.isEmpty()) throw unsupported("ProjectService.pending without a session");
            return done(scope.get().equals(state.session) ? ok(state.pending()) : fail(Code.SESSION_INVALID));
        }

        @Override
        public CompletionStage<Result<Unit>> acknowledge(Optional<Session> scope, OpKey key, Status seen) {
            if (scope.isEmpty()) throw unsupported("ProjectService.acknowledge without a session");
            if (!scope.get().equals(state.session) || !state.session.project().equals(key.project())) {
                return done(fail(Code.SESSION_INVALID));
            }
            return done(state.acknowledge(key, seen));
        }

        @Override public CompletionStage<Result<ProjectInfo>> create(CreateProject request) {
            throw unsupported("ProjectService.create");
        }

        @Override public CompletionStage<Result<Lookup>> creation(OpKey key) {
            throw unsupported("ProjectService.creation");
        }

        @Override public CompletionStage<Result<Context>> open(Session previous, ProjectId target, Path path) {
            throw unsupported("ProjectService.open (use fixture.reopen to simulate restart)");
        }

        @Override public CompletionStage<Result<Unit>> close(Session expected) {
            throw unsupported("ProjectService.close");
        }
    }
}
