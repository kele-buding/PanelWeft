package org.panelweft.testing;

import java.util.List;
import java.util.UUID;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.CandidateService;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.DependencyService;
import org.panelweft.api.DraftService;
import org.panelweft.api.Event;
import org.panelweft.api.EventBus;
import org.panelweft.api.PlatformService;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ProjectService;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Session;
import org.panelweft.api.StructureService;
import org.panelweft.api.TaskManager;
import org.panelweft.api.UpdatePlanService;
import org.panelweft.api.VersionService;

public interface ContractFixture {
    ProjectService projects();
    AssetQueryService queries();
    AssetCommandService commands();
    ResourceService resources();
    DraftService drafts();
    StructureService structures();
    VersionService versions();
    DependencyService dependencies();
    UpdatePlanService plans();
    CandidateService candidates();
    TaskManager tasks();
    EventBus events();
    CredentialStore credentials();
    PlatformService platform();
    Session reset();
    void next(String method, Injection once);
    void deliver(UUID request);
    Session reopen(ProjectId project);
    Counts inspect(ProjectId project);
    List<Event> events(Session session);
}
