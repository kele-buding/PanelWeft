package org.panelweft.editor;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Code;
import org.panelweft.api.Filter;
import org.panelweft.api.Kind;
import org.panelweft.api.Purpose;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.service.AssetSearchModel;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class AssetSearchModelTest {
    private static Filter all() {
        return AssetBrowserController.filter(null, null, Purpose.MANAGE, false);
    }

    @Test
    void firstPageUsesOffsetZeroNullRevisionAndStoresCursor() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null, 1);
        model.reload(all());
        var state = model.state();
        assertEquals(LoadPhase.LOADED, state.phase());
        assertEquals(1, state.items().size());
        assertEquals(1, state.nextOffset());
        assertTrue(state.revision() > 0);
        assertNotNull(model.currentQuery());
        assertEquals(session, model.currentQuery().session());
    }

    @Test
    void loadMoreReusesSameRequestFilterRevisionAndAppendsWithoutDuplicates() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null, 1);
        var filter = AssetBrowserController.filter(null, null, Purpose.MANAGE, false);
        model.reload(filter);
        UUID request = model.currentQuery().request();
        long revision = model.revision();
        model.loadMore();
        var state = model.state();
        assertEquals(LoadPhase.LOADED, state.phase());
        assertEquals(2, state.items().size());
        assertNull(state.nextOffset());
        assertEquals(request, model.currentQuery().request(), "翻页沿用同一请求号");
        assertEquals(revision, state.revision());
        assertEquals(2, state.items().stream().map(item -> item.id()).distinct().count());
    }

    @Test
    void emptyResultIsDistinctFromFailure() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        fixture.next("AssetQueryService.search", Injection.EMPTY);
        model.reload(all());
        assertEquals(LoadPhase.EMPTY, model.phase());
        assertTrue(model.items().isEmpty());
        assertNull(model.problem());

        // First load real items, then a read failure keeps them and reports the problem.
        model.reload(all());
        assertEquals(LoadPhase.LOADED, model.phase());
        int before = model.items().size();
        fixture.next("AssetQueryService.search", Injection.READ_FAILURE);
        model.reload(all());
        assertEquals(LoadPhase.FAILED, model.phase());
        assertEquals(Code.PERSISTENCE_ERROR, model.problem().code());
        assertEquals(before, model.items().size(), "查询失败保留已验证的旧列表");
    }

    @Test
    void heldLatePageIsDiscardedAfterConditionChange() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        fixture.next("AssetQueryService.search", Injection.HOLD);
        model.reload(AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.MANAGE, false));
        UUID heldRequest = model.currentQuery().request();
        assertEquals(LoadPhase.LOADING, model.phase());

        model.reload(AssetBrowserController.filter(Kind.SHOT, null, Purpose.MANAGE, false));
        var afterSecond = model.state();
        assertEquals(LoadPhase.LOADED, afterSecond.phase());
        assertEquals(1, afterSecond.items().size());
        assertEquals(Kind.SHOT, afterSecond.items().getFirst().kind());

        fixture.deliver(heldRequest);
        var state = model.state();
        assertEquals(1, state.items().size(), "旧条件的迟到结果不覆盖新结果");
        assertEquals(Kind.SHOT, state.items().getFirst().kind());
    }

    @Test
    void staleRevisionOnLoadMoreRestartsFromFirstPage() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null, 1);
        model.reload(all());
        assertEquals(1, model.nextOffset());
        long oldRevision = model.revision();

        EditorTestKit.createText(fixture, session, Kind.CHARACTER, "新角色", "描述");
        model.loadMore();
        var state = model.state();
        assertEquals(LoadPhase.LOADED, state.phase());
        assertNotEquals(oldRevision, state.revision(), "旧修订从头重读");
        assertEquals(1, state.items().size());
        assertEquals(1, state.nextOffset());
    }

    @Test
    void closeDropsLateCallbacksAndClearInvalidates() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var model = new AssetSearchModel(session, fixture.queries(), new ManualUiScheduler(), () -> true, null);
        model.reload(all());
        int generation = model.generation();
        model.clear();
        assertEquals(LoadPhase.IDLE, model.phase());
        assertTrue(model.items().isEmpty());
        assertTrue(model.generation() > generation);
        model.close();
        assertTrue(model.closed());
        model.reload(all());
        assertEquals(LoadPhase.IDLE, model.phase(), "关闭后不再发起或应用查询");
        assertTrue(model.items().isEmpty());
    }

    @Test
    void dedupeKeepsFirstOccurrenceByIdentity() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var rows = fixture.queries().search(
                new org.panelweft.api.Window(new org.panelweft.api.Query(session, UUID.randomUUID()), 0, 10, null),
                all()).toCompletableFuture().join().value().items();
        var duplicated = List.of(rows.get(0), rows.get(0), rows.get(1));
        assertEquals(2, AssetSearchModel.dedupe(duplicated).size());
    }
}
