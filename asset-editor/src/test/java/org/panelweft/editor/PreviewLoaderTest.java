package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.Code;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.ResourceId;
import org.panelweft.api.Session;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

class PreviewLoaderTest {
    @TempDir Path tempDir;

    private record Wiring(InMemoryContractFixture fixture, Session session, RecordingResources resources,
                          PreviewLoader loader, ManualUiScheduler ui) { }

    private Wiring wiring(PreviewLoader.PreviewDecoder decoder) {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var resources = new RecordingResources(fixture.resources());
        var ui = new ManualUiScheduler();
        var loader = new PreviewLoader(session, resources, ui, () -> true, decoder);
        return new Wiring(fixture, session, resources, loader, ui);
    }

    private Path png(String name) throws Exception {
        Path path = tempDir.resolve(name);
        BufferedImage image = new BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF00FF);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private ResourceId resource(Wiring w, String name) throws Exception {
        var prepared = w.fixture().resources().prepare(w.session(), png(name)).toCompletableFuture().join().value();
        // Release the preparation; the immutable original remains readable through acquire.
        w.fixture().resources().release(w.session(), prepared.preparation()).toCompletableFuture().join();
        return prepared.image().id();
    }

    @Test
    void previewsOffThreadClosesHandleAndUsesBoundedCache() throws Exception {
        var w = wiring((bytes, info, maxW, maxH) -> "decoded:" + info.id().value());
        ResourceId id = resource(w, "a.png");
        List<PreviewState> states = new ArrayList<>();
        var request = w.loader().requestPreview(id, states::add);
        assertEquals(2, states.size());
        assertEquals(PreviewState.Phase.LOADING, states.get(0).phase());
        PreviewState ready = states.get(1);
        assertEquals(PreviewState.Phase.READY, ready.phase());
        assertEquals("decoded:" + id.value(), ready.image());
        assertEquals(2, ready.info().width());
        assertEquals(3, ready.info().height());
        assertEquals(0, w.fixture().inspect(w.session().project()).holds(), "句柄和流已关闭");

        ReadImage read = w.resources().acquired().getFirst();
        assertEquals(ReadUse.PREVIEW, read.use());
        assertNull(read.width());
        assertEquals(id, read.id());

        states.clear();
        w.loader().requestPreview(id, states::add);
        assertEquals(1, states.size(), "缓存命中直接交付 READY");
        assertEquals(PreviewState.Phase.READY, states.getFirst().phase());
        assertEquals(1, w.resources().acquireCalls(), "命中缓存不再 acquire");
        request.close();

        w.loader().invalidateCache();
        states.clear();
        w.loader().requestPreview(id, states::add);
        assertEquals(2, w.resources().acquireCalls(), "清缓存后重新读取原件");
        assertEquals(PreviewState.Phase.READY, states.getLast().phase());
    }

    @Test
    void decodeFailureCallsInspectAndNeverFallsBackToCache() throws Exception {
        var fail = new AtomicBoolean(false);
        var w = wiring((bytes, info, maxW, maxH) -> {
            if (fail.get()) throw new java.io.IOException("bad pixels");
            return "decoded";
        });
        ResourceId id = resource(w, "decode.png");
        List<PreviewState> states = new ArrayList<>();
        w.loader().requestPreview(id, states::add);
        assertEquals(PreviewState.Phase.READY, states.getLast().phase());

        fail.set(true);
        w.loader().invalidateCache();
        states.clear();
        w.loader().requestPreview(id, states::add);
        PreviewState failed = states.getLast();
        assertEquals(PreviewState.Phase.FAILED, failed.phase());
        assertTrue(failed.isDamaged());
        assertTrue(failed.isRetryable());
        assertEquals(List.of(id), w.resources().inspected(), "解码失败必须调用 inspect 报告资源号");
        assertNull(failed.image());
        assertEquals(0, w.fixture().inspect(w.session().project()).holds(), "失败路径也关闭句柄");

        fail.set(false);
        states.clear();
        w.loader().requestPreview(id, states::add);
        assertEquals(PreviewState.Phase.READY, states.getLast().phase());
        assertEquals(3, w.resources().acquireCalls(), "失败后不保留可遮蔽原件的缓存");
    }

    @Test
    void budgetAndLimitFailuresAreRetryableWithoutInspect() throws Exception {
        var w = wiring((bytes, info, maxW, maxH) -> "decoded");
        ResourceId id = resource(w, "budget.png");
        List<PreviewState> states = new ArrayList<>();

        w.resources().failNextAcquire(Code.RESOURCE_BUSY);
        w.loader().requestPreview(id, states::add);
        PreviewState busy = states.getLast();
        assertEquals(PreviewState.Phase.BUSY, busy.phase());
        assertTrue(busy.isRetryable());
        assertFalse(busy.isDamaged());
        assertTrue(w.resources().inspected().isEmpty(), "预算忙不报损坏、不登记问题");

        states.clear();
        w.resources().failNextAcquire(Code.INVALID_ARGUMENT);
        w.loader().requestPreview(id, states::add);
        PreviewState limit = states.getLast();
        assertEquals(PreviewState.Phase.BUSY, limit.phase());
        assertTrue(limit.isRetryable());
        assertFalse(limit.isDamaged());
        assertTrue(w.resources().inspected().isEmpty());

        states.clear();
        w.loader().requestPreview(id, states::add);
        assertEquals(PreviewState.Phase.READY, states.getLast().phase(), "临时失败后可重试成功");
    }

    @Test
    void missingFileShowsPlaceholderAndRestoresAfterRetry() throws Exception {
        var w = wiring((bytes, info, maxW, maxH) -> "decoded");
        ResourceId id = resource(w, "missing.png");
        List<PreviewState> states = new ArrayList<>();
        w.fixture().next("ResourceService.acquire", Injection.MISSING_FILE);
        w.loader().requestPreview(id, states::add);
        PreviewState failed = states.getLast();
        assertEquals(PreviewState.Phase.FAILED, failed.phase());
        assertTrue(failed.isDamaged());
        assertNull(failed.image());

        w.fixture().next("ResourceService.acquire", Injection.RESTORED_FILE);
        states.clear();
        w.loader().requestPreview(id, states::add);
        assertEquals(PreviewState.Phase.READY, states.getLast().phase());
        assertEquals(0, w.fixture().inspect(w.session().project()).holds());
    }

    @Test
    void cancelAndCloseDropLateResultsAndCloseLateHandles() throws Exception {
        var w = wiring((bytes, info, maxW, maxH) -> "decoded");
        ResourceId id = resource(w, "late.png");
        w.resources().holdAcquireAtCall(1);
        List<PreviewState> states = new ArrayList<>();
        var request = w.loader().requestPreview(id, states::add);
        assertEquals(PreviewState.Phase.LOADING, states.getFirst().phase());
        assertTrue(w.resources().hasHeldAcquire());
        assertEquals(1, w.fixture().inspect(w.session().project()).holds(), "挂起读取持有句柄");
        request.close();
        w.resources().releaseHeldAcquire();
        assertEquals(1, states.size(), "取消后不再回调");
        assertEquals(0, w.fixture().inspect(w.session().project()).holds(), "迟到句柄已关闭");

        // Closing the loader behaves the same way for an active request.
        w.resources().holdAcquireAtCall(2);
        states.clear();
        var second = new PreviewLoader(w.session(), w.resources(), w.ui(), () -> true,
                (bytes, info, maxW, maxH) -> "decoded");
        second.requestPreview(id, states::add);
        assertTrue(w.resources().hasHeldAcquire());
        second.close();
        w.resources().releaseHeldAcquire();
        assertEquals(1, states.size(), "关闭后迟到结果不回调");
        assertEquals(0, w.fixture().inspect(w.session().project()).holds());
    }
}
