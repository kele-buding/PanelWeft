package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import javafx.geometry.Rectangle2D;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.junit.jupiter.api.Assertions.*;
import static java.util.UUID.randomUUID;

class WorkspaceHistoryTest {
    @TempDir Path home;
    private final ProjectId id = new ProjectId(randomUUID());
    private final Session old = new Session(id, new SessionId(randomUUID()));
    private final Session next = new Session(id, new SessionId(randomUUID()));
    private final Ref first = new Ref(new AssetId(randomUUID()), new VersionId(randomUUID()));
    private final Ref second = new Ref(first.asset(), new VersionId(randomUUID()));

    private static WorkspaceHistory.Entry entry(Location at) { return new WorkspaceHistory.Entry(at, false); }

    @Test void roundTripKeepsBothModesAndComparisonDirectionButNeverPersistsSession() throws Exception {
        var trace = new Location(View.TRACE, old, first.asset(), first, null, null,
                Position.TOP, "上格", null, null, null, null);
        var comparison = new Location(View.COMPARE, old, first.asset(), first, second,
                null, null, null, null, null, null, null);
        var plan = EvidenceViews.plan(old, randomUUID(), randomUUID());
        var original = List.of(entry(StartViews.overview(old)), entry(trace), new WorkspaceHistory.Entry(trace, true),
                entry(comparison), entry(plan), entry(StartViews.SETTINGS));
        var preferences = new UiPreferences(Theme.DARK, 215, 340, 125, false, true, false, false);
        var data = preferences.properties();
        WorkspaceHistory.encode(data, id, original, 2);
        assertFalse(data.toString().contains(old.id().value().toString()));
        var file = WorkspaceHistory.file(home, id);
        LocalState.write(file, data);
        var restored = WorkspaceHistory.decode(LocalState.read(file), next);
        assertEquals(preferences, restored.panes());
        assertEquals(2, restored.active());
        assertEquals(0, restored.skipped());
        assertEquals(original.size(), restored.tabs().size());
        assertFalse(restored.tabs().get(1).graph());
        assertTrue(restored.tabs().get(2).graph());
        assertEquals(Position.TOP, restored.tabs().get(2).location().position());
        assertEquals("上格", restored.tabs().get(1).location().linkPosition());
        assertEquals(first, restored.tabs().get(3).location().exact());
        assertEquals(second, restored.tabs().get(3).location().compareWith());
        assertEquals(EvidenceViews.plan(next, plan.plan(), plan.step()), restored.tabs().get(4).location());
        assertEquals(StartViews.SETTINGS, restored.tabs().getLast().location());
        for (var tab : restored.tabs().subList(0, 5)) assertEquals(next, tab.location().session());
    }

    @Test void invalidVersionNeverFallsBackToCurrentAndWrongProjectCannotReuseHistory() {
        var data = new Properties();
        WorkspaceHistory.encode(data, id, List.of(entry(EvidenceViews.at(View.HISTORY, old, first)),
                entry(EvidenceViews.at(View.TRACE, old, second)), entry(StartViews.overview(old))), 2);
        data.remove("0.version");
        data.setProperty("1.version", "broken");
        var restored = WorkspaceHistory.decode(data, next);
        assertEquals(2, restored.skipped());
        assertEquals(0, restored.active());
        assertEquals(List.of(entry(StartViews.overview(next))), restored.tabs());
        var wrong = new Session(new ProjectId(randomUUID()), next.id());
        assertTrue(WorkspaceHistory.decode(data, wrong).tabs().isEmpty());
        assertNotEquals(WorkspaceHistory.file(home, wrong.project()), WorkspaceHistory.file(home, id));
    }

    @Test void malformedOrUntrustedHistoryCannotLaunchWrites() {
        for (String route : List.of("EXPORT", "GENERATE", "EDIT", "PAGE", "CANDIDATE", "REPLAY", "GRAPH")) {
            var p = new Properties();
            p.setProperty("project", id.value().toString());
            p.setProperty("count", "1");
            p.setProperty("0.view", route);
            assertEquals(1, WorkspaceHistory.decode(p, next).skipped());
            assertTrue(WorkspaceHistory.decode(p, next).tabs().isEmpty());
        }
    }

    @Test void monitorRemovalAndDpiChangesKeepTitleAndCornersOnOneScreen() {
        var primary = new Rectangle2D(0, 25, 1022, 664);
        var other = new Rectangle2D(-1440, 0, 1440, 900);
        var wide = new WindowPlacement(-1420, 40, 1280, 800, true);
        assertEquals(wide, wide.fit(List.of(primary, other), primary));
        assertEquals(new WindowPlacement(0, 25, 1022, 664, true), wide.fit(List.of(primary), primary));
        var partial = new WindowPlacement(960, 680, 720, 480, false);
        assertEquals(new WindowPlacement(302, 209, 720, 480, false), partial.fit(List.of(primary), primary));
        var tiny = new Rectangle2D(0, 0, 600, 420);
        assertEquals(new WindowPlacement(0, 0, 600, 420, false), WindowPlacement.initial(true).fit(List.of(tiny), tiny));
    }

    @Test void corruptedSizesFallbackAndMaximizedRetainsNormalBounds() {
        var values = new Properties();
        var normal = new WindowPlacement(10, 20, 865, 592, true);
        normal.put(values);
        assertEquals(normal, WindowPlacement.read(values));
        values.setProperty("width", "NaN");
        values.setProperty("y", "Infinity");
        var screen = new Rectangle2D(0, 0, 1430, 780);
        var safe = WindowPlacement.read(values).fit(List.of(screen), screen);
        assertEquals(1280, safe.width());
        assertTrue(screen.contains(safe.x(), safe.y()));
    }

    @Test void blankWorkspaceAndHiddenPanelSurviveButMalformedAndForeignRecentRefsDoNot() {
        var data = new UiPreferences(Theme.LIGHT, 290, 260, 163, false, true, true, true).properties();
        WorkspaceHistory.encode(data, id, List.of(), -1);
        WorkspaceHistory.encodePanels(data, "graph", List.of(first, second, first));
        data.setProperty("blank", "true");
        data.setProperty("recent.3.asset", "damaged");
        var restored = WorkspaceHistory.decode(data, next);
        assertTrue(restored.blank());
        assertFalse(restored.panes().explorer());
        assertEquals(290, restored.panes().left());
        assertEquals("graph", restored.panel());
        assertEquals(List.of(first, second), restored.recent());
        var other = WorkspaceHistory.decode(data, new Session(new ProjectId(randomUUID()), next.id()));
        assertFalse(other.blank());
        assertTrue(other.recent().isEmpty());
        assertFalse(WorkspaceHistory.decode(new Properties(), next).blank());
        data.setProperty("count", "1");
        assertFalse(WorkspaceHistory.decode(data, next).blank());
    }

    @Test void recentCentersAreBoundedOrderedByVisitAndSessionLocal() {
        var recent = new RecentGraphs();
        recent.visit(first);
        recent.visit(second);
        recent.visit(first);
        assertEquals(List.of(first, second), recent.snapshot());
        assertEquals(List.of(), new RecentGraphs().snapshot());
        for (int i = 0; i < 20; i++) recent.visit(new Ref(first.asset(), new VersionId(randomUUID())));
        assertEquals(RecentGraphs.LIMIT, recent.snapshot().size());
        assertFalse(recent.snapshot().contains(first));
        recent.restore(List.of(second, first));
        assertEquals(List.of(second, first), recent.snapshot());
    }

    @Test void exactLibraryDestinationRetainsVersionInNewSession() {
        var data = new Properties();
        WorkspaceHistory.encode(data, id, List.of(entry(EvidenceViews.at(View.LIBRARY, old, first))), 0);
        assertEquals(EvidenceViews.at(View.LIBRARY, next, first),
                WorkspaceHistory.decode(data, next).tabs().getFirst().location());
    }
}
