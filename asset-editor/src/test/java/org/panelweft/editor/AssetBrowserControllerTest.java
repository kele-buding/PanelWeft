package org.panelweft.editor;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Kind;
import org.panelweft.api.Purpose;
import org.panelweft.api.TextContent;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.support.DelayedDetailQueries;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

class AssetBrowserControllerTest {
    @Test
    void searchByNameFragmentIsCaseInsensitiveAndClearingRestoresAll() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var controller = new AssetBrowserController(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        var an1 = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "An", "第一个");
        var an2 = EditorTestKit.createText(fixture, session, Kind.CHARACTER, "an", "第二个", true);

        controller.reload(AssetBrowserController.filter(null, " an ", Purpose.MANAGE, false));
        var state = controller.search().state();
        assertEquals(LoadPhase.LOADED, state.phase());
        assertEquals(2, state.items().size());
        assertEquals("an", state.filter().fragment());
        assertTrue(state.items().stream().anyMatch(item -> item.id().equals(an1.asset())));
        assertTrue(state.items().stream().anyMatch(item -> item.id().equals(an2.asset())));

        controller.reload(AssetBrowserController.filter(null, "   ", Purpose.MANAGE, true));
        var cleared = controller.search().state();
        assertNull(cleared.filter().fragment(), "空白片段取消名称过滤");
        assertTrue(cleared.filter().includeDisabled());
        assertEquals(4, cleared.items().size());
    }

    @Test
    void selectReadsSummaryThenExactCurrentDetail() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var controller = new AssetBrowserController(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        controller.reload(AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false));
        var summary = controller.search().items().getFirst();
        controller.select(summary.id());
        var detail = controller.detail();
        assertEquals(LoadPhase.LOADED, detail.phase());
        assertNotNull(detail.detail());
        assertEquals(summary.current(), detail.shownRef());
        assertEquals(summary.id(), detail.asset());
        assertEquals("林遥", detail.detail().name());
        assertEquals("佩戴袖章", ((TextContent) detail.detail().content()).text());
    }

    @Test
    void pinHistoricalRefDoesNotSubstituteCurrentAndVersionsListHistory() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var controller = new AssetBrowserController(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        controller.reload(AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false));
        var summary = controller.search().items().getFirst();
        var v1 = summary.current();
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);

        controller.pin(v1);
        assertEquals(LoadPhase.LOADED, controller.detail().phase());
        assertEquals(v1, controller.detail().shownRef());
        assertEquals(1, controller.detail().detail().info().versionNumber());
        assertEquals(2, controller.detail().detail().info().currentVersionNumber());
        assertEquals("佩戴袖章", ((TextContent) controller.detail().detail().content()).text());

        controller.loadVersions(summary.id(), Purpose.MANAGE);
        assertEquals(2, controller.versions().size());
        assertEquals(v2, controller.versions().get(0).ref());
        assertEquals(v1, controller.versions().get(1).ref());
        assertEquals(2, controller.versions().get(0).versionNumber());
        assertEquals(1, controller.versions().get(1).versionNumber());

        controller.select(summary.id());
        assertEquals(v2, controller.detail().shownRef());
        assertEquals("菱形", ((TextContent) controller.detail().detail().content()).text());
    }

    @Test
    void lateDetailForOldSelectionDoesNotOverwriteNewSelection() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var delayed = new DelayedDetailQueries(fixture.queries());
        var controller = new AssetBrowserController(session, delayed, new ManualUiScheduler(), () -> true, null);
        controller.reload(AssetBrowserController.filter(null, null, Purpose.MANAGE, false));
        var first = controller.search().items().get(0);
        var second = controller.search().items().get(1);

        delayed.holdNextDetail();
        controller.select(first.id());
        assertEquals(1, delayed.heldCount());
        controller.select(second.id());
        assertEquals(LoadPhase.LOADED, controller.detail().phase());
        assertEquals(second.id(), controller.detail().asset());

        delayed.releaseNext();
        assertEquals(second.id(), controller.detail().asset(), "旧选择的迟到详情被丢弃");
        assertEquals(second.name(), controller.detail().detail().name());
    }

    @Test
    void closedControllerIgnoresLateDetail() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var delayed = new DelayedDetailQueries(fixture.queries());
        var controller = new AssetBrowserController(session, delayed, new ManualUiScheduler(), () -> true, null);
        controller.reload(AssetBrowserController.filter(null, null, Purpose.MANAGE, false));
        var first = controller.search().items().getFirst();
        delayed.holdNextDetail();
        controller.select(first.id());
        controller.close();
        delayed.releaseNext();
        assertEquals(LoadPhase.LOADING, controller.detail().phase(), "关闭后迟到回调不再更新状态");
    }
}
