package org.panelweft.app;

import java.util.List;
import java.util.UUID;
import javafx.beans.property.SimpleStringProperty;
import javafx.scene.control.TreeItem;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class DependencyPresentationTest {
    @Test void renamingTheProjectUpdatesBothRootsWithoutRebuildingChildrenOrExpansion() {
        var project = new SimpleStringProperty("");
        var library = AssetSearch.projectRoot(project, value -> value);
        var browser = AssetSearch.projectRoot(project, value -> value);
        var category = new TreeItem<>("道具");
        browser.getChildren().add(category);
        assertEquals("项目", browser.getValue());
        project.set("灯塔");
        assertEquals("灯塔", browser.getValue());
        browser.setExpanded(false);
        project.set("灯塔与船");
        assertEquals("灯塔与船", library.getValue());
        assertEquals(library.getValue(), browser.getValue());
        assertFalse(browser.isExpanded());
        assertTrue(library.isExpanded());
        assertSame(category, browser.getChildren().getFirst());
        browser.valueProperty().unbind();
        project.set("星海");
        assertEquals("灯塔与船", browser.getValue());
        assertEquals("星海", library.getValue());
    }

    @Test void noResultsDependOnDirectionFilterAndWhetherMorePagesExist() {
        assertEquals("该资产没有上游来源", TraceScope.ALL.empty(Direction.INPUTS, false));
        assertEquals("暂无其他资产使用此版本", TraceScope.ALL.empty(Direction.USERS, false));
        for (var direction : Direction.values()) {
            for (var scope : List.of(TraceScope.DIRECT, TraceScope.INDIRECT)) {
                assertEquals("当前筛选条件下没有匹配的依赖关系", scope.empty(direction, false));
                assertTrue(scope.empty(direction, true).contains("已加载"));
            }
        }
        assertTrue(TraceScope.failure(Code.ASSET_MISSING).contains("不可用"));
        assertTrue(TraceScope.failure(Code.VERSION_MISSING).contains("不可用"));
        assertTrue(TraceScope.failure(Code.PERSISTENCE_ERROR).contains("查询失败"));
    }

    @Test void localScopeDoesNotChangeThePathOrCollapseDistinctVersionsOfTheSameAsset() {
        var session = new Session(new ProjectId(UUID.randomUUID()), new SessionId(UUID.randomUUID()));
        var source = ref();
        var next = new Ref(source.asset(), new VersionId(UUID.randomUUID()));
        var frame = ref();
        var page = ref();
        var first = edge(frame, source);
        var second = edge(page, frame);
        var direct = new Trace(List.of(first), false);
        var indirect = new Trace(List.of(first, second), false);
        assertTrue(TraceScope.DIRECT.matches(direct));
        assertFalse(TraceScope.DIRECT.matches(indirect));
        assertTrue(TraceScope.INDIRECT.matches(indirect));
        assertFalse(TraceScope.INDIRECT.matches(direct));
        assertEquals(List.of(first, second), indirect.path());
        var oldRoute = EvidenceViews.at(View.TRACE, session, first.link().input());
        assertTrue(ViewRegistry.sameTab(oldRoute, EvidenceViews.at(View.TRACE, session, source)));
        assertFalse(ViewRegistry.sameTab(oldRoute, EvidenceViews.at(View.TRACE, session, next)));
    }

    @Test void statusUsesTheEntireProductionPathIndependentlyOfInputEligibility() {
        var prop = ref();
        var frame = ref();
        var page = ref();
        var first = edge(frame, prop);
        var last = edge(page, frame);
        var archived = new Edge(page, last.link(), 1L, frame, 1L, false, Access.AVAILABLE);
        var unchecked = new Edge(frame, first.link(), 1L, prop, 1L, true, Access.UNCHECKED);
        assertEquals("仍在引用", TraceScope.status(new Trace(List.of(first), false)));
        assertEquals("间接使用中", TraceScope.status(new Trace(List.of(first, last), false)));
        assertEquals("历史引用", TraceScope.status(new Trace(List.of(archived, first), false)));
        assertEquals("历史引用", TraceScope.status(new Trace(List.of(first, archived), false)));
        assertEquals("待核实", TraceScope.status(new Trace(List.of(unchecked, last), false)));
        assertEquals("不可读", TraceScope.status(new Trace(List.of(first, last), true)));
    }

    private static Ref ref() {
        return new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
    }

    private static Edge edge(Ref output, Ref input) {
        return new Edge(output, new Link(input, Use.PROP, "信封", null, null, null), 1L, input, 1L,
                true, Access.AVAILABLE);
    }
}
