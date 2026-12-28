package org.panelweft.editor;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Query;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.editor.model.SaveStatus;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

class SettingsEditorControllerTest {
    private static final org.panelweft.api.Filter CHARACTERS = org.panelweft.editor.service.AssetBrowserController
            .filter(Kind.CHARACTER, null, org.panelweft.api.Purpose.MANAGE, false);

    private static org.panelweft.api.Summary linYao(InMemoryContractFixture fixture, org.panelweft.api.Session session) {
        var batch = fixture.queries().search(
                new org.panelweft.api.Window(new Query(session, UUID.randomUUID()), 0, 10, null), CHARACTERS)
                .toCompletableFuture().join().value();
        return batch.items().getFirst();
    }

    private static SettingsEditorController open(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                                                 org.panelweft.api.AssetId assetId, org.panelweft.api.Ref exact,
                                                 ManualUiScheduler ui) {
        var controller = EditorTestKit.openSettings(fixture, session, assetId, exact, fixture.commands(),
                ui, () -> true, null);
        controller.loading().toCompletableFuture().join();
        return controller;
    }

    @Test
    void emptyNameBlocksSaveWithoutCoreCall() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        var result = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.INVALID_ARGUMENT, result.problem().code());
        assertEquals("name", result.problem().location());
        assertEquals(2, fixture.inspect(session.project()).versions(), "空名称零提交");
        assertFalse(controller.hasPendingUnknown());
        assertTrue(fixture.events(session).isEmpty());
    }

    @Test
    void firstSaveCreatesVersionBindsBaseAndReportsVersionNumbers() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged(" 小安 ");
        controller.onDescriptionChanged("圆形袖章");
        assertTrue(controller.dirty());
        var result = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        var binding = result.value().versions().getFirst();
        assertEquals(controller.draftId(), binding.local());
        assertEquals(binding.saved(), controller.base());
        assertEquals(binding.saved().asset(), controller.assetId());
        assertEquals(1, controller.state().versionNumber());
        assertEquals(1, controller.state().currentVersionNumber());
        assertEquals(1, controller.state().versionCount());
        assertFalse(controller.dirty());
        assertEquals(SaveStatus.SAVED, controller.saveStatus());
        var detail = fixture.queries().detail(new Query(session, UUID.randomUUID()), controller.base())
                .toCompletableFuture().join().value();
        assertEquals("小安", detail.name());
        assertEquals("圆形袖章", ((TextContent) detail.content()).text());
        assertEquals(1, fixture.events(session).stream()
                .filter(e -> e.topic() == org.panelweft.api.Topic.VERSION_CREATED).count());
    }

    @Test
    void duplicateNameCheckThenConfirmCreatesIndependentAsset() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("林遥");
        controller.onDescriptionChanged("另一个描述");

        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.DUPLICATE_NAME, check.problem().code());
        assertEquals(1, check.problem().matches().size());
        assertEquals(original.current(), check.problem().matches().getFirst());
        assertNotNull(controller.pendingCheck());
        assertEquals(2, fixture.inspect(session.project()).versions(), "CHECK 不写入新版本");
        assertEquals("林遥", controller.state().name());
        assertEquals("另一个描述", controller.state().description());

        controller.cancelCheck();
        assertNull(controller.pendingCheck());
        assertEquals(SaveStatus.DIRTY, controller.saveStatus());
        var again = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, again.status());
        assertNotEquals(check.problem().evidence().token(), again.problem().evidence().token());

        var confirmed = controller.confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.OK, confirmed.status());
        assertEquals(3, fixture.inspect(session.project()).versions(), "同名确认只新增一版");
        assertNotEquals(original.id(), controller.assetId(), "两份同名档案相互独立");
        assertFalse(controller.dirty());
        var originalDetail = fixture.queries().detail(new Query(session, UUID.randomUUID()), original.current())
                .toCompletableFuture().join().value();
        assertEquals("佩戴袖章", ((TextContent) originalDetail.content()).text());
        var newDetail = fixture.queries().detail(new Query(session, UUID.randomUUID()), controller.base())
                .toCompletableFuture().join().value();
        assertEquals("林遥", newDetail.name());
        assertEquals("另一个描述", ((TextContent) newDetail.content()).text());
        assertEquals(1, newDetail.info().versionNumber());
    }

    @Test
    void editingAfterCheckInvalidatesOldEvidence() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("林遥");
        controller.onDescriptionChanged("第一稿");
        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());

        controller.onDescriptionChanged("改过的稿");
        assertNull(controller.pendingCheck(), "编辑变化使旧确认失效");
        var staleConfirm = controller.confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.FAILED, staleConfirm.status());
        assertEquals(Code.STATE_CONFLICT, staleConfirm.problem().code());
        assertEquals(2, fixture.inspect(session.project()).versions(), "旧确认零新增写");

        var freshCheck = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, freshCheck.status());
        assertNotEquals(check.problem().evidence().token(), freshCheck.problem().evidence().token());
        var ok = controller.confirmDuplicate().toCompletableFuture().join();
        assertEquals(Status.OK, ok.status());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals("改过的稿", ((TextContent) fixture.queries().detail(
                new Query(session, UUID.randomUUID()), controller.base()).toCompletableFuture().join().value().content()).text());
    }

    @Test
    void versionConflictShowsDifferencesCancelKeepsInputAndRebaseCreatesNextVersion() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), null, ui);
        assertEquals("林遥", controller.state().name());
        assertEquals("佩戴袖章", controller.state().description());
        assertEquals(v1, controller.base());

        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        controller.onDescriptionChanged("圆形改菱形");
        var check = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, check.status());
        assertEquals(Code.VERSION_CONFLICT, check.problem().code());
        assertEquals(1, check.problem().differences().size());
        assertEquals(v1, check.problem().differences().getFirst().seen());
        assertEquals(v2, check.problem().differences().getFirst().current());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals("圆形改菱形", controller.state().description(), "冲突保留本地输入");

        controller.cancelCheck();
        assertNull(controller.pendingCheck());
        assertEquals(SaveStatus.DIRTY, controller.saveStatus());
        assertEquals(3, fixture.inspect(session.project()).versions());

        var again = controller.save().toCompletableFuture().join();
        assertEquals(Status.CHECK, again.status());
        assertEquals(3, fixture.inspect(session.project()).versions());

        // Rebase requires showing the current official version first; zero writes before confirmation.
        var blocked = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals(Code.STATE_CONFLICT, blocked.problem().code());
        assertEquals(3, fixture.inspect(session.project()).versions());
        var preview = controller.loadRebasePreview().toCompletableFuture().join();
        assertEquals(Status.OK, preview.status());
        assertEquals(v2, preview.value().info().ref());
        assertTrue(controller.rebaseReady());
        assertTrue(controller.rebaseComparisonText().contains("当前正式稿"));
        assertTrue(controller.rebaseComparisonText().contains("本地稿"));

        var rebased = controller.rebaseAndSave().toCompletableFuture().join();
        assertEquals(Status.OK, rebased.status());
        assertEquals(4, fixture.inspect(session.project()).versions());
        assertEquals(3, controller.state().versionNumber());
        assertEquals(3, controller.state().currentVersionNumber());
        assertEquals(3, controller.state().versionCount());
        assertEquals("圆形改菱形", controller.state().description());
        var v3 = controller.base();
        assertNotEquals(v2, v3);
        assertEquals("圆形改菱形", ((TextContent) fixture.queries().detail(
                new Query(session, UUID.randomUUID()), v3).toCompletableFuture().join().value().content()).text());
        assertEquals("菱形", ((TextContent) fixture.queries().detail(
                new Query(session, UUID.randomUUID()), v2).toCompletableFuture().join().value().content()).text(),
                "v2 历史保持原样");
    }

    @Test
    void reloadFromCurrentDiscardsLocalInputAndClearsCheck() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), null, ui);
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        controller.onDescriptionChanged("本地改");
        assertEquals(Status.CHECK, controller.save().toCompletableFuture().join().status());

        var reloaded = controller.reloadFrom(v2).toCompletableFuture().join();
        assertEquals(Status.OK, reloaded.status());
        assertNull(controller.pendingCheck());
        assertFalse(controller.dirty());
        assertEquals("菱形", controller.state().description());
        assertEquals(v2, controller.base());
        assertEquals(2, controller.state().versionNumber());
        assertEquals(2, controller.state().currentVersionNumber());
        assertEquals(SaveStatus.CLEAN, controller.saveStatus());
    }

    @Test
    void openDraftRestoresInputSequenceAndFlagsChangedBase() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), null, ui);
        controller.onDescriptionChanged("草稿里的改动");
        var draftId = controller.draftId();
        ui.fireAll(); // stage seq 1
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);

        var restored = EditorTestKit.openDraft(fixture, session, draftId, fixture.commands(),
                ui, () -> true, null);
        restored.loading().toCompletableFuture().join();
        assertTrue(restored.dirty(), "恢复草稿仍标未保存");
        assertEquals("草稿里的改动", restored.state().description());
        assertEquals(1, restored.sequence());
        assertEquals(v1, restored.base());
        assertTrue(restored.state().baseChanged(), "基准已变提示对照，不自动覆盖");
        assertEquals(SaveStatus.DIRTY, restored.saveStatus());
        assertEquals(3, fixture.inspect(session.project()).versions(), "恢复草稿不增版");
        assertEquals(v2, fixture.queries().summary(new Query(session, UUID.randomUUID()), original.id())
                .toCompletableFuture().join().value().current());
    }

    @Test
    void exactHistoricalRefOpensReadOnlyWithoutSubstitutingCurrent() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), v1, ui);
        assertTrue(controller.readOnly());
        assertEquals(1, controller.state().versionNumber());
        assertEquals(2, controller.state().currentVersionNumber());
        assertEquals("佩戴袖章", controller.state().description());
        controller.onDescriptionChanged("不应修改");
        assertEquals("佩戴袖章", controller.state().description(), "只读历史版不进入编辑");
        var result = controller.save().toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STATE_CONFLICT, result.problem().code());
        assertEquals(3, fixture.inspect(session.project()).versions());
        assertEquals(v2, fixture.queries().summary(new Query(session, UUID.randomUUID()), original.id())
                .toCompletableFuture().join().value().current());
    }

    @Test
    void blankNotesBecomeNullOnSave() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        var controller = EditorTestKit.newSettings(fixture, session, Kind.SCENE,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged("雨夜车站");
        controller.onDescriptionChanged("站台与雨棚");
        controller.onSourceNoteChanged("   ");
        controller.onChangeNoteChanged(" 首稿 ");
        var result = controller.save().toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        var detail = fixture.queries().detail(new Query(session, UUID.randomUUID()), controller.base())
                .toCompletableFuture().join().value();
        assertEquals(Kind.SCENE, detail.kind());
        assertEquals("站台与雨棚", ((TextContent) detail.content()).text());
        assertNull(detail.info().sourceNote());
        assertEquals("首稿", detail.info().changeNote());
    }

    @Test
    void refreshFromCurrentOnlyAppliesWhenNotDirty() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var original = linYao(fixture, session);
        var v1 = original.current();
        var ui = new ManualUiScheduler();
        var controller = open(fixture, session, original.id(), null, ui);
        var v2 = EditorTestKit.reviseText(fixture, session, v1, Kind.CHARACTER, "林遥", "菱形", 0);
        var refreshed = controller.refreshFromCurrent().toCompletableFuture().join();
        assertEquals(Status.OK, refreshed.status());
        assertEquals("菱形", controller.state().description());
        assertEquals(v2, controller.base());

        controller.onDescriptionChanged("本地新输入");
        EditorTestKit.reviseText(fixture, session, v2, Kind.CHARACTER, "林遥", "三角", 0);
        var blocked = controller.refreshFromCurrent().toCompletableFuture().join();
        assertEquals(Status.FAILED, blocked.status());
        assertEquals("本地新输入", controller.state().description(), "有脏输入时不覆盖本地内容");
    }
}
