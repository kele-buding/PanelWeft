package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Code;
import org.panelweft.api.Kind;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Summary;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.editor.model.LoadPhase;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.editor.support.ImageCatalogDouble;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class ReferencePickerControllerTest {
    @TempDir Path tempDir;

    private record Wiring(InMemoryContractFixture fixture, Session session, ImageCatalogDouble catalog,
                          RecordingResources resources, PreviewLoader loader, ManualUiScheduler ui,
                          ReferencePickerController picker) { }

    private Wiring wiring() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var catalog = new ImageCatalogDouble(fixture.queries());
        var resources = new RecordingResources(fixture.resources());
        var ui = new ManualUiScheduler();
        var loader = new PreviewLoader(session, resources, ui, () -> true,
                (bytes, info, maxW, maxH) -> "decoded:" + info.id().value());
        var picker = new ReferencePickerController(session, catalog, new StructureFlowDouble(), loader, ui,
                () -> true, null);
        return new Wiring(fixture, session, catalog, resources, loader, ui, picker);
    }

    private Path png(String name) throws Exception {
        Path path = tempDir.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF000000 | (name.hashCode() & 0x00FFFFFF));
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private org.panelweft.api.ImageInfo resource(Wiring w, String name) throws Exception {
        var prepared = w.fixture().resources().prepare(w.session(), png(name)).toCompletableFuture().join().value();
        w.fixture().resources().release(w.session(), prepared.preparation()).toCompletableFuture().join();
        return prepared.image();
    }

    private Summary asset(Wiring w, String name) {
        return w.picker().assets().stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void picksExactHistoricalVersionAndVerifiesPreviewBeforeConfirm() throws Exception {
        var w = wiring();
        var r1 = resource(w, "v1.png");
        var r2 = resource(w, "v2.png");
        Ref v1 = w.catalog().seedImage("校服参考图", r1.id(), true);
        Ref v2 = w.catalog().addVersion(v1, r2.id(), true);
        Ref other = w.catalog().seedImage("车站参考图", resource(w, "other.png").id(), true);

        assertEquals(Status.OK, w.picker().start(Set.of(Kind.IMAGE), org.panelweft.api.Use.REFERENCE_IMAGE).status());
        assertEquals(Purpose.SELECT, w.picker().searchModel().filter().purpose());
        assertEquals(LoadPhase.LOADED, w.picker().searchPhase());
        assertEquals(2, w.picker().assets().size());

        w.picker().selectAsset(asset(w, "校服参考图"));
        assertEquals(2, w.picker().versions().size());
        VersionInfo newest = w.picker().versions().get(0);
        VersionInfo oldest = w.picker().versions().get(1);
        assertEquals(v2, newest.ref());
        assertEquals(v1, oldest.ref());
        assertTrue(newest.ref().equals(newest.current()));
        assertFalse(oldest.ref().equals(oldest.current()), "旧版仍显示为历史版");

        w.picker().selectVersion(oldest);
        assertTrue(w.picker().verified());
        assertTrue(w.picker().canConfirm());
        assertEquals(PreviewState.Phase.READY, w.picker().previewState().phase());
        ReadImage read = w.resources().acquired().getLast();
        assertEquals(ReadUse.PREVIEW, read.use());
        assertEquals(r1.id(), read.id(), "预览读取旧版的资源号而不是最新版");

        Result<Ref> confirmed = w.picker().confirm();
        assertEquals(Status.OK, confirmed.status());
        assertEquals(v1, confirmed.value());
        assertNotEquals(v2, confirmed.value(), "绝不自动返回当前最新版");
        assertEquals(0, w.fixture().inspect(w.session().project()).holds());
    }

    @Test
    void unselectableBudgetBusyAndMissingFileBlockConfirmUntilRetry() throws Exception {
        var w = wiring();
        Ref hidden = w.catalog().seedImage("不可选图", resource(w, "hidden.png").id(), false);
        Ref budget = w.catalog().seedImage("预算图", resource(w, "budget.png").id(), true);
        Ref missing = w.catalog().seedImage("缺图", resource(w, "missing.png").id(), true);
        w.picker().start(Set.of(Kind.IMAGE), org.panelweft.api.Use.REFERENCE_IMAGE);

        w.picker().selectAsset(asset(w, "不可选图"));
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertFalse(w.picker().verified());
        assertEquals(Code.INVALID_ARGUMENT, w.picker().confirmProblem().code());
        assertEquals(Status.FAILED, w.picker().confirm().status());
        assertTrue(w.resources().acquired().isEmpty(), "不可选版本不请求预览");

        w.picker().selectAsset(asset(w, "预算图"));
        w.resources().failNextAcquire(Code.RESOURCE_BUSY);
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertEquals(PreviewState.Phase.BUSY, w.picker().previewState().phase());
        assertEquals(Code.RESOURCE_BUSY, w.picker().confirmProblem().code());
        assertFalse(w.picker().verified());
        assertTrue(w.resources().inspected().isEmpty(), "预算忙不报原件损坏");
        assertEquals(Status.FAILED, w.picker().confirm().status());
        w.picker().retryPreview();
        assertTrue(w.picker().verified());
        assertEquals(budget, w.picker().confirm().value());

        w.picker().selectAsset(asset(w, "缺图"));
        w.fixture().next("ResourceService.acquire", Injection.MISSING_FILE);
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertFalse(w.picker().verified());
        assertTrue(w.picker().previewState().isDamaged());
        assertEquals(Code.RESOURCE_UNREADABLE, w.picker().confirmProblem().code());
        assertEquals(Status.FAILED, w.picker().confirm().status());
        w.fixture().next("ResourceService.acquire", Injection.RESTORED_FILE);
        w.picker().retryPreview();
        assertTrue(w.picker().verified());
        assertEquals(missing, w.picker().confirm().value());
        assertEquals(0, w.fixture().inspect(w.session().project()).holds());
    }

    @Test
    void latePreviewDoesNotReplaceNewSelectionAndCancelClosesHandle() throws Exception {
        var w = wiring();
        Ref a = w.catalog().seedImage("甲图", resource(w, "a.png").id(), true);
        Ref b = w.catalog().seedImage("乙图", resource(w, "b.png").id(), true);
        w.picker().start(Set.of(Kind.IMAGE), org.panelweft.api.Use.REFERENCE_IMAGE);
        w.resources().holdAcquireAtCall(1);

        w.picker().selectAsset(asset(w, "甲图"));
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertTrue(w.picker().verifying());
        assertEquals(PreviewState.Phase.LOADING, w.picker().previewState().phase());
        assertTrue(w.resources().hasHeldAcquire());
        assertEquals(1, w.fixture().inspect(w.session().project()).holds());

        w.picker().selectAsset(asset(w, "乙图"));
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertTrue(w.picker().verified());
        assertEquals(b, w.picker().selectedRef());
        String bResource = ((org.panelweft.api.ImageContent) w.picker().selectedDetail().content()).resource().value().toString();

        w.resources().releaseHeldAcquire();
        assertEquals(b, w.picker().selectedRef(), "迟到旧预览不覆盖新选择");
        assertTrue(w.picker().verified());
        assertEquals(bResource, w.picker().previewState().info().id().value().toString());
        assertEquals(b, w.picker().confirm().value());
        assertEquals(0, w.fixture().inspect(w.session().project()).holds(), "取消的迟到句柄已关闭");
    }

    @Test
    void rejectsWrongAssetKindAndConfirmWithoutSelection() throws Exception {
        var w = wiring();
        w.catalog().seedImage("参考图", resource(w, "ref.png").id(), true);
        w.picker().start(Set.of(Kind.IMAGE), org.panelweft.api.Use.REFERENCE_IMAGE);
        assertEquals(Status.FAILED, w.picker().confirm().status(),
                "未选版本时 confirm 返回失败");
        assertEquals(Code.INVALID_ARGUMENT, w.picker().confirm().problem().code());

        var chars = w.fixture().queries().search(
                new Window(new Query(w.session(), UUID.randomUUID()), 0, 10, null),
                AssetBrowserController.filter(Kind.CHARACTER, null, Purpose.SELECT, false))
                .toCompletableFuture().join().value();
        Summary character = chars.items().getFirst();
        w.picker().selectAsset(character);
        assertNotNull(w.picker().versionsProblem());
        assertEquals(Code.INVALID_ARGUMENT, w.picker().versionsProblem().code());
        assertTrue(w.picker().versions().isEmpty());
        assertFalse(w.picker().canConfirm());

        w.picker().selectAsset(asset(w, "参考图"));
        w.picker().selectVersion(w.picker().versions().getFirst());
        assertTrue(w.picker().canConfirm());
        w.picker().cancel();
        assertNull(w.picker().selectedRef());
        assertFalse(w.picker().canConfirm());
        assertEquals(Status.FAILED, w.picker().confirm().status());
    }
}
