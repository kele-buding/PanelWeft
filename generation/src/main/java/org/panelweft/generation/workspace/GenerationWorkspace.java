package org.panelweft.generation.workspace;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.candidate.CandidateAdoption;
import org.panelweft.generation.store.*;
import org.panelweft.ui.*;

/** Project-scoped contributions. Share the running module's session, transaction gateway and provider. */
public final class GenerationWorkspace implements TabProvider {
    final Session session;
    final LocalGeneration local;
    final Workbench host;
    final AssetQueryService assets;
    final ResourceService resources;
    final GenerationRepository repository;
    final ProjectTxSupport transactions;
    final CandidateAdoption adoption;
    private final Set<Runnable> observers = new LinkedHashSet<>();

    public GenerationWorkspace(LocalGeneration local, GenerationRepository repository,
            ProjectTxSupport transactions, AssetQueryService assets, AssetCommandService commands,
            ResourceService resources, CandidateService candidates, ProjectService projects, Workbench host) {
        this.session = local.session();
        this.local = local;
        this.repository = repository;
        this.transactions = transactions;
        this.assets = assets;
        this.resources = resources;
        this.host = host;
        adoption = new CandidateAdoption(session, repository, transactions, assets, commands, resources,
                candidates, projects);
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

    /** FX thread, for task/candidate event forwarding as well as local completions. */
    public void refresh() { List.copyOf(observers).forEach(Runnable::run); }
}
