package org.panelweft.generation.workspace;

import java.util.*;
import java.util.function.Consumer;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.plan.PlanWorkflow;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.store.*;
import org.panelweft.ui.*;

/** Project-scoped contributions. Share the running module's session, transaction gateway and provider. */
public final class GenerationWorkspace implements TabProvider, ServiceSession, AutoCloseable {
    final Session session;
    final LocalGeneration local;
    final Workbench host;
    final GenerationJobs jobs;
    private Subscription jobEvents;
    final AssetQueryService assets;
    final ResourceService resources;
    final GenerationRepository repository;
    final ProjectTxSupport transactions;
    final CandidateAdoption adoption;
    final PlanWorkflow plans;
    final ServiceConfiguration services;
    final ProjectService projects;
    private final AssetCommandService commands;
    private final Set<Runnable> configurations = new LinkedHashSet<>();
    private ServiceSetting latestSaved;
    public ServiceSetting latestSaved() { return latestSaved; }
    private ServiceSetting selected = LocalGeneration.MOCK;
    private boolean closed;
    private EventBus reviewEvents;
    private final Set<Runnable> sources = new LinkedHashSet<>();
    private final Set<Consumer<AssetId>> inputListeners = new LinkedHashSet<>();
    private final Set<Runnable> observers = new LinkedHashSet<>();

    public GenerationWorkspace(LocalGeneration local, GenerationRepository repository,
            ProjectTxSupport transactions, AssetQueryService assets, AssetCommandService commands,
            ResourceService resources, CandidateService candidates, ProjectService projects,
            UpdatePlanService updates, Workbench host) {
        this.session = local.session();
        this.local = local;
        services = new ServiceConfiguration(local.platform(), local.credentials(), local.connections(), local::invalidate);
        this.repository = repository;
        this.transactions = transactions;
        this.assets = assets;
        this.resources = resources;
        this.host = host;
        jobs = new GenerationJobs(session, host, (id, live) -> transactions.read(session,
                () -> GenerationStatus.Evidence.read(repository, session, id)).thenCompose(evidence -> {
            if (evidence == null) return CompletableFuture.completedFuture(null);
            if (!evidence.needsPlan()) return CompletableFuture.completedFuture(evidence.describe(live, null));
            return updates.get(query(), evidence.task().planId()).handle((plan, error) ->
                    evidence.describe(live, plan == null ? null : plan.value()));
        }), this::runLater, this::refresh);
        this.projects = projects;
        this.commands = commands;
        plans = new PlanWorkflow(session, updates, assets, commands, projects, repository, transactions);
        local.planGuard(plans::beforeSend);
        adoption = new CandidateAdoption(session, repository, transactions, assets, commands, resources,
                candidates, projects);
    }

    public PlanWorkflow plans() { return plans; }

    public CompletionStage<Map<TaskId, PlanCandidate>> planCandidates(Session scope, List<Plan> batch) {
        if (!session.equals(scope)) return CompletableFuture.failedFuture(new IllegalStateException("计划会话已变化"));
        if (batch.stream().flatMap(p -> p.ordered().stream()).noneMatch(s -> s.task() != null && s.result() == null)) {
            return CompletableFuture.completedFuture(Map.of());
        }
        return transactions.read(session, () -> PlanCandidate.read(session, batch));
    }

    /** Core delivers adoption, B publishes rejection. Both invalidate the original job. */
    public void reviewEvents(EventBus events) {
        reviewEvents = Objects.requireNonNull(events);
        if (jobEvents != null) jobEvents.close();
        jobEvents = events.subscribe(Optional.of(session),
                Set.of(Topic.TASK_CHANGED, Topic.CANDIDATE_CHANGED, Topic.STEP_CHANGED),
                event -> runLater(() -> jobs.changed(event)));
    }

    /** The host guards project handover even after the originating tab is gone. */
    public boolean generationRunning() { return jobs.running(); }

    public Optional<Location> jobLocation(JobView job) {
        return jobs.owns(job) ? Optional.of(task(new TaskId(job.job()), null)) : Optional.empty();
    }

    CompletionStage<Result<CandidateView>> reject(CandidateAdoption.Review review) {
        var write = adoption.reject(review);
        write.thenAccept(result -> {
            if (reviewEvents == null || result.status() != Status.OK) return;
            var source = result.value().source();
            reviewEvents.publish(new Event(UUID.randomUUID(), session, Topic.CANDIDATE_CHANGED,
                    java.time.Instant.now(), null, null, null, source.task(), source.candidate()));
        });
        return write;
    }

    /** FX-side decisions and result delivery also span gaps between service calls. */
    public boolean processing(WorkspaceTab tab) {
        return tab instanceof StudioTab page && page.studio == this && page.busy;
    }

    public ServiceSetting selected() { return selected; }

    public void settingsChanged(ServiceSetting setting) {
        selected = Objects.requireNonNull(setting);
        local.invalidatePreviews();
        List.copyOf(configurations).forEach(Runnable::run);
    }

    public Runnable onSettings(Runnable listener) {
        configurations.add(listener);
        return () -> configurations.remove(listener);
    }

    public ServiceConfiguration config() { return services; }
    public boolean supportsReal() { return local.supportsReal(); }
    public org.panelweft.generation.provider.ConnectionService connections() { return local.connections(); }
    public void invalidate(Endpoint endpoint) { local.invalidate(endpoint); }
    public boolean verified(ServiceSetting setting) { return local.verified(setting); }

    /** An edit in another window never opts an offline workspace into a paid service. */
    public void configurationChanged(ServiceSetting saved) {
        runLater(() -> {
            if (ServiceSession.newer(latestSaved, saved)) return;
            latestSaved = saved;
            if (selected.equals(saved) || ServiceSession.newer(selected, saved)) return;
            settingsChanged(selected.endpoint().mode() == Mode.REAL && saved.enabled() ? saved : LocalGeneration.MOCK);
        });
    }

    /** Only after the registered candidate and source have been displayed to the user. */
    CompletionStage<Boolean> received(CandidateRecord row) {
        if (row.retainOperationId() == null || row.resourceId() == null) return CompletableFuture.completedFuture(false);
        var key = new OpKey(session.project(), Action.RETAIN, row.retainOperationId());
        return commands.receipt(query(), key).thenCompose(found -> {
            if (found.status() != Status.OK || !key.equals(found.value().key())
                    || found.value().outcome().status() != Status.OK
                    || !List.of(row.candidateId().value()).equals(found.value().outcome().value().objects()))
                return CompletableFuture.completedFuture(false);
            return local.reconcileRetained(row.candidateId()).thenCompose(current -> {
                if (current.status() != Status.OK || !current.value().image().equals(row.resourceId())
                        || !current.value().source().task().equals(row.taskId())) return CompletableFuture.completedFuture(false);
                return ReceiptDelivery.confirmDisplayed(projects, commands, Optional.of(session), key, found.value().outcome());
            });
        }).exceptionally(error -> false);
    }

    @Override public Set<View> views() {
        return Set.of(View.GENERATE, View.FRAME, View.CANDIDATE, View.TASK);
    }

    @Override public WorkspaceTab create(Location target) {
        if (!session.equals(target.session())) throw new IllegalArgumentException("项目会话不匹配");
        return switch (target.view()) {
            case GENERATE, FRAME -> new GenerationTab(this, target);
            case CANDIDATE -> new CandidateTab(this, target);
            case TASK -> new TasksTab(this, target);
            default -> throw new IllegalArgumentException("此入口不属于生成工作区");
        };
    }

    public NavigationContribution navigation() {
        return new NavigationContribution() {
            public String key() { return "generation.tasks"; }
            public String label() { return "AI 生成"; }
            public boolean visible(Optional<Session> current) { return current.filter(session::equals).isPresent(); }
            public Location destination(Optional<Session> current) {
                return task(null, null);
            }
        };
    }

    public SidePanelProvider panel() {
        return new SidePanelProvider() {
            public String key() { return "generation.browser"; }
            public View activity() { return View.TASK; }
            public boolean supports(Location at) { return session.equals(at.session()) && views().contains(at.view()); }
            public SidePanelHandle create(Location at) {
                if (!supports(at)) throw new IllegalArgumentException("项目会话不匹配");
                return new GenerationPanel(GenerationWorkspace.this);
            }
        };
    }

    /** Terminal UI callbacks only. Check the live project at FX delivery, even if the read succeeded. */
    public void runLater(Runnable update) {
        javafx.application.Platform.runLater(() -> projects.current().thenAccept(current -> {
            if (current.status() != Status.OK || current.value().map(Context::session).filter(session::equals).isEmpty())
                return;
            if (javafx.application.Platform.isFxApplicationThread()) {
                if (!closed) update.run();
            } else javafx.application.Platform.runLater(() -> { if (!closed) update.run(); });
        }));
    }

    Query query() { return new Query(session, UUID.randomUUID()); }
    Location at(View view, Ref ref) {
        return new Location(view, session, ref == null ? null : ref.asset(), ref, null,
                null, null, null, null, null, null, null);
    }
    Location task(TaskId task, CandidateId candidate) {
        return new Location(candidate == null ? View.TASK : View.CANDIDATE, session, null, null,
                null, null, null, null, task, candidate, null, null);
    }

    Runnable listen(Runnable refresh) {
        observers.add(refresh);
        return () -> observers.remove(refresh);
    }

    Runnable onInputChange(Consumer<AssetId> listener) {
        inputListeners.add(listener);
        return () -> inputListeners.remove(listener);
    }

    /** Revoke affected previews before the coalesced refresh of lists, reviews and plans. */
    public void inputChanged(Ref version) {
        List.copyOf(inputListeners).forEach(listener -> listener.accept(version.asset()));
    }

    Runnable onSources(Runnable refresh) {
        sources.add(refresh);
        return () -> sources.remove(refresh);
    }

    public void refreshSources() { List.copyOf(sources).forEach(Runnable::run); }

    @Override public void close() {
        closed = true;
        if (jobEvents != null) jobEvents.close();
        jobs.close();
        observers.clear();
        sources.clear();
        inputListeners.clear();
        configurations.clear();
    }

    /** FX thread, for task/candidate event forwarding as well as local completions. */
    public void refresh() { List.copyOf(observers).forEach(Runnable::run); }
}
