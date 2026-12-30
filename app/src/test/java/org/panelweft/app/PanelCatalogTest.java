package org.panelweft.app;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class PanelCatalogTest {
    private final Session scope = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
    private final EvidenceViews core = new EvidenceViews(null, null);
    private final ViewRegistry registry = new ViewRegistry();

    @Test void realAssemblyExposesSixIndependentSlotsAndOnlyFourEnabledDestinations() {
        registry.register(core.navigation(), core.panels(), List.of(core, new StartViews(null, null)));
        var slots = PanelCatalog.resolve(registry, scope);
        assertEquals(List.of("资产库", "依赖", "变更", "计划", "AI 生成", "排版"),
                slots.stream().map(PanelCatalog::label).toList());
        assertEquals(List.of("资产库", "依赖关系", "变更管理", "更新计划"),
                slots.stream().filter(PanelCatalog::enabled).map(PanelCatalog::title).toList());
        assertEquals(List.of(View.LIBRARY, View.TRACE, View.IMPACT, View.PLAN),
                slots.stream().filter(PanelCatalog::enabled).map(p -> p.provider().activity()).toList());
        assertTrue(slots.stream().noneMatch(PanelCatalog::link));
        var other = new Session(scope.project(), new SessionId(randomUUID()));
        assertTrue(PanelCatalog.resolve(registry, other).stream().allMatch(p -> other.equals(p.destination().session())));
        assertTrue(slots.stream().allMatch(p -> scope.equals(p.destination().session())));
    }

    @Test void duplicateActivityRejectedBeforeRegistrationAndModulePanelsAreLazy() {
        var tools = new ArrayList<>(core.panels());
        tools.add(new Provider("duplicate-library", View.LIBRARY));
        assertThrows(IllegalArgumentException.class, () -> registry.register(core.navigation(), tools, List.of(core)));
        tools.removeLast();
        tools.add(new Provider("generation.tools", View.TASK));
        tools.add(new Provider("generation.layout", View.PAGE));
        registry.register(core.navigation(), tools, List.of(core));
        var slots = PanelCatalog.resolve(registry, scope);
        assertEquals(6, slots.stream().filter(PanelCatalog::enabled).count());
        assertEquals("generation.tools", slots.get(4).provider().key());
        assertEquals("generation.layout", slots.get(5).provider().key());
    }

    @Test void oldTaskRouteGetsAnExplicitPanelCommandAndCannotOpenAnotherSession() {
        var tab = new TabProvider() {
            public Set<View> views() { return Set.of(View.TASK); }
            public WorkspaceTab create(Location at) { throw new AssertionError("eager tab"); }
        };
        var nav = new StartViews.Entry("generation.tasks", "任务", EvidenceViews.at(View.TASK, scope, null));
        registry.register(List.of(nav), List.of(), List.of(tab));
        assertTrue(PanelCatalog.resolve(registry, scope).get(4).link());
        var other = new Session(scope.project(), new SessionId(randomUUID()));
        assertFalse(PanelCatalog.resolve(registry, other).get(4).enabled());
    }

    private record Provider(String key, View activity) implements SidePanelProvider {
        public boolean supports(Location at) { return at.view() == activity && at.session() != null; }
        public SidePanelHandle create(Location at) { throw new AssertionError("eager panel"); }
    }
}
