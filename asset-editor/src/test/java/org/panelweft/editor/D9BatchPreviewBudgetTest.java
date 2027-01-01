package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Batch;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Filter;
import org.panelweft.api.ImageContent;
import org.panelweft.api.Kind;
import org.panelweft.api.PageRange;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Summary;
import org.panelweft.api.Use;
import org.panelweft.api.VersionInfo;
import org.panelweft.api.Window;
import org.panelweft.editor.model.ImportItemInput;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.model.ImportPhase;
import org.panelweft.editor.model.PreviewState;
import org.panelweft.editor.model.PreviewState.Phase;
import org.panelweft.editor.model.TextReadLimits;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.service.ImageImportController;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.editor.service.TxtImportController;
import org.panelweft.editor.service.Utf8TxtReader;
import org.panelweft.editor.support.CapturingCommands;
import org.panelweft.editor.support.ImageCatalogDouble;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.editor.support.StructuredDraftDouble;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A-S4-10 / A-S4-03 / T07-T12/T17-T18/V03/V04: same-image preparations, lost receipts
 * with independent rows, reference picker late filtering and wrong-version rejection,
 * long-text limits, batch budget failures and preview handle accounting.
 */
@Timeout(30)
class D9BatchPreviewBudgetTest {
    @TempDir Path temp;

    private Path png(String name, int rgb) throws Exception {
        Path path = temp.resolve(name);
        BufferedImage image = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, rgb);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private Path png(String name) throws Exception {
        return png(name, 0xFF3366);
    }

    private static <T> T ok(CompletionStage<Result<T>> stage) {
        var result = stage.toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.OK, result.status(), String.valueOf(result.problem()));
        return result.value();
    }

    @Test
    void sameImagePreparedTwiceSharesResourceWithDistinctPreparations() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var resources = new RecordingResources(fixture.resources());
        var commands = new CapturingCommands(fixture.commands());
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, resources, commands, fixture.tasks(),
                fixture.projects(), ui, () -> true, null);
        Path same = png("same.png");
        int before = fixture.inspect(session.project()).versions();
        assertEquals(org.panelweft.api.Status.OK, controller.startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(same, "同图一"), ImportItemInput.of(same, "同图二"))).status());
        var batch = controller.batch();
        assertTrue(batch.summaryBalanced());
        assertEquals(2, batch.successCount());
        ImportItemState first = batch.items().get(0);
        ImportItemState second = batch.items().get(1);
        assertEquals(ImportPhase.SUCCESS, first.phase());
        assertEquals(ImportPhase.SUCCESS, second.phase());
        assertNotEquals(first.prepared().preparation(), second.prepared().preparation(),
                "每次准备独立 PreparationId");
        assertEquals(first.prepared().image().id(), second.prepared().image().id(),
                "同内容共享 ResourceId");
        assertNotEquals(first.savedRef(), second.savedRef(), "两个独立素材");
        assertEquals(2, resources.prepared().size());
        assertTrue(resources.released().isEmpty(), "成功项的准备由提交消费，不误释放");
        var d1 = ok(fixture.queries().detail(new Query(session, UUID.randomUUID()), first.savedRef()));
        var d2 = ok(fixture.queries().detail(new Query(session, UUID.randomUUID()), second.savedRef()));
        assertEquals(((ImageContent) d1.content()).resource(), ((ImageContent) d2.content()).resource());
        assertEquals(before + 2, fixture.inspect(session.project()).versions());
        controller.close();
    }

    @Test
    void abandoningMidRowReleasesOnlyItsOwnPreparationAndNextItemSucceeds() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var resources = new RecordingResources(fixture.resources());
        var commands = new CapturingCommands(fixture.commands());
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, resources, commands, fixture.tasks(),
                fixture.projects(), ui, () -> true, null);
        Path one = png("one.png");
        Path renamed = temp.resolve("two.jpg");
        Files.copy(one, renamed);
        Path three = png("three.png", 0x00AAFF);
        controller.startBatch(Kind.IMAGE, List.of(ImportItemInput.of(one, "一"),
                ImportItemInput.of(renamed, "二"), ImportItemInput.of(three, "三")));
        var batch = controller.batch();
        ImportItemState first = batch.items().get(0);
        ImportItemState middle = batch.items().get(1);
        ImportItemState last = batch.items().get(2);
        assertEquals(ImportPhase.SUCCESS, first.phase());
        assertEquals(ImportPhase.WAITING_FORMAT, middle.phase());
        assertEquals(ImportPhase.WAITING, last.phase());
        var prep = middle.prepared().preparation();
        assertEquals(org.panelweft.api.Status.OK, controller.abandonItem(middle).status());
        assertTrue(middle.abandoned());
        assertTrue(middle.preparationReleased());
        assertEquals(List.of(prep), resources.released(), "只释放本项准备");
        assertEquals(ImportPhase.SUCCESS, last.phase(), "放弃不影响下一项");
        assertNotNull(first.savedRef());
        assertNotNull(last.savedRef());
        assertTrue(batch.summaryBalanced());
        assertEquals(2, batch.successCount());
        assertEquals(1, batch.failureCount());
        assertEquals(2, commands.importWrites.size());
        controller.close();
    }

    @Test
    void lostReceiptOnOneRowDoesNotBlockOtherRowsAndOnlyVerifiesOriginalKey() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var resources = new RecordingResources(fixture.resources());
        var commands = new CapturingCommands(fixture.commands());
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, resources, commands, fixture.tasks(),
                fixture.projects(), ui, () -> true, null);
        Path a = png("a.png", 0xAA0000);
        Path b = png("b.png", 0x00AA00);
        Path c = png("c.png", 0x0000AA);
        int before = fixture.inspect(session.project()).versions();
        resources.holdPrepareAtCall(2);
        assertEquals(org.panelweft.api.Status.OK, controller.startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(a, "甲"), ImportItemInput.of(b, "乙"),
                ImportItemInput.of(c, "丙"))).status());
        var batch = controller.batch();
        assertEquals(ImportPhase.SUCCESS, batch.items().get(0).phase());
        assertEquals(ImportPhase.PREPARING, batch.items().get(1).phase());
        assertEquals(ImportPhase.WAITING, batch.items().get(2).phase());

        fixture.next("AssetCommandService.importImage", Injection.LOST_REPLY);
        resources.releaseHeldPrepare(session, b);
        ImportItemState lost = batch.items().get(1);
        ImportItemState last = batch.items().get(2);
        assertEquals(ImportPhase.UNKNOWN, lost.phase());
        assertEquals(ImportPhase.SUCCESS, last.phase(), "未决项不阻塞后续独立项");
        assertEquals(3, commands.importWrites.size());
        var original = lost.currentKey();
        assertNotNull(original);
        assertTrue(batch.summaryBalanced());
        assertEquals(1, batch.pendingCount());

        fixture.next("AssetCommandService.receipt", Injection.NO_RECORD);
        controller.verifyItem(lost).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, lost.phase());
        fixture.next("AssetCommandService.receipt", Injection.READ_FAILURE);
        controller.verifyItem(lost).toCompletableFuture().join();
        assertEquals(ImportPhase.UNKNOWN, lost.phase());
        assertEquals(3, commands.importWrites.size(), "核对只查原键，不重提");

        var verified = controller.verifyItem(lost).toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.OK, verified.status());
        assertEquals(original, lost.receipt().key());
        assertEquals(ImportPhase.SUCCESS, lost.phase());
        assertEquals(3, commands.importWrites.size());
        assertEquals(before + 3, fixture.inspect(session.project()).versions());
        assertFalse(controller.dirty());
        assertEquals(Code.STATE_CONFLICT, controller.verifyItem(lost).toCompletableFuture().join().problem().code());
        controller.close();
    }

    @Test
    void referencePickerRejectsMismatchedVersionAndDropsLateSearchAndDetail() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var catalog = new ImageCatalogDouble(fixture.queries());
        var gated = new GatedQueries(catalog);
        var resources = new RecordingResources(fixture.resources());
        var ui = new ManualUiScheduler();
        var loader = new PreviewLoader(session, resources, ui, () -> true,
                (bytes, info, w, h) -> "decoded:" + info.id().value());
        var picker = new ReferencePickerController(session, gated, new StructureFlowDouble(), loader, ui,
                () -> true, null);
        Ref a = catalog.seedImage("甲图", resource(fixture, session, "a.png", 0x111111).id(), true);
        Ref b = catalog.seedImage("乙图", resource(fixture, session, "b.png", 0x222222).id(), true);
        Ref wrong = catalog.seedImage("错配图",
                resource(fixture, session, "wrong1.png", 0x333333).id(), true);
        Ref wrongV2 = catalog.addVersion(wrong,
                resource(fixture, session, "wrong2.png", 0x444444).id(), true);

        // Initial slow search is superseded by the newer query; its late result is dropped.
        gated.holdNextSearch();
        picker.start(Set.of(Kind.IMAGE), Use.REFERENCE_IMAGE);
        assertTrue(picker.assets().isEmpty());
        picker.search("甲图");
        assertEquals(1, picker.assets().size());
        gated.releaseSearch();
        assertEquals(1, picker.assets().size(), "迟到的旧搜索不覆盖新条件");
        assertNotNull(picker.assets().stream().filter(s -> "甲图".equals(s.name())).findFirst().orElse(null));

        // Late detail for the previously selected asset cannot replace the newer selection.
        picker.search("图");
        picker.selectAsset(asset(picker, "甲图"));
        VersionInfo aVersion = picker.versions().getFirst();
        gated.holdNextDetail();
        picker.selectVersion(aVersion);
        assertTrue(picker.verifying());
        picker.selectAsset(asset(picker, "乙图"));
        picker.selectVersion(picker.versions().getFirst());
        assertTrue(picker.verified());
        assertEquals(b, picker.selectedRef());
        gated.releaseDetail();
        assertTrue(picker.verified());
        assertEquals(b, picker.selectedRef(), "迟到详情不覆盖新选择");
        assertEquals(b, picker.confirm().value());

        // A detail whose ref differs from the requested version is rejected.
        picker.selectAsset(asset(picker, "错配图"));
        var v2 = picker.versions().stream().filter(v -> v.ref().equals(wrongV2)).findFirst().orElseThrow();
        var v1 = picker.versions().stream().filter(v -> v.ref().equals(wrong)).findFirst().orElseThrow();
        gated.mismatch(v1.ref(), v2.ref());
        picker.selectVersion(v1);
        assertFalse(picker.verified());
        assertFalse(picker.canConfirm());
        assertEquals(Code.INVALID_ARGUMENT, picker.confirmProblem().code());
        assertEquals(org.panelweft.api.Status.FAILED, picker.confirm().status());

        // Missing file shows a damaged placeholder, then recovers on retry.
        gated.clearMismatch();
        var missing = catalog.seedImage("缺图",
                resource(fixture, session, "missing.png", 0x555555).id(), true);
        picker.start(Set.of(Kind.IMAGE), Use.REFERENCE_IMAGE);
        picker.selectAsset(asset(picker, "缺图"));
        fixture.next("ResourceService.acquire", Injection.MISSING_FILE);
        picker.selectVersion(picker.versions().getFirst());
        assertEquals(Phase.FAILED, picker.previewState().phase());
        assertTrue(picker.previewState().isDamaged());
        fixture.next("ResourceService.acquire", Injection.RESTORED_FILE);
        picker.retryPreview();
        assertTrue(picker.verified());
        assertEquals(missing, picker.confirm().value());
        picker.close();
        loader.close();
    }

    private org.panelweft.api.ImageInfo resource(InMemoryContractFixture fixture,
                                                 org.panelweft.api.Session session,
                                                 String name, int rgb) throws Exception {
        Path file = png(name, rgb);
        var prepared = ok(fixture.resources().prepare(session, file));
        ok(fixture.resources().release(session, prepared.preparation()));
        return prepared.image();
    }

    private static Summary asset(ReferencePickerController picker, String name) {
        return picker.assets().stream().filter(s -> name.equals(s.name())).findFirst().orElseThrow();
    }

    @Test
    void longTextStressIsExactOrFailsExplicitlyWithoutTruncation() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        Path file = temp.resolve("长文 样本.txt");
        StringBuilder builder = new StringBuilder(1_500_000);
        for (int i = 0; i < 40_000; i++) builder.append("海边的信使🌊第").append(i)
                .append("行\r\n第二段落——永不停歇。\n");
        String expected = builder.toString();
        byte[] bytes = expected.getBytes(StandardCharsets.UTF_8);
        Files.write(file, bytes);

        long started = System.nanoTime();
        var readResult = Utf8TxtReader.read(file, null, TextReadLimits.DEFAULT);
        assertEquals(org.panelweft.api.Status.OK, readResult.status(),
                String.valueOf(readResult.problem()));
        String read = readResult.value();
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertEquals(expected.length(), read.length(), "超限/大文不得截断或改写");
        assertEquals(expected, read);
        System.out.println("MEASURE longText bytes=" + bytes.length + " chars=" + read.length()
                + " elapsedMs=" + elapsedMs);

        var byteLimited = Utf8TxtReader.read(file, null,
                new TextReadLimits(bytes.length - 1L, Long.MAX_VALUE));
        assertEquals(org.panelweft.api.Status.FAILED, byteLimited.status());
        assertEquals(Code.INVALID_ARGUMENT, byteLimited.problem().code());
        var charLimited = Utf8TxtReader.read(file, null,
                new TextReadLimits(bytes.length + 1L, read.length() - 1L));
        assertEquals(org.panelweft.api.Status.FAILED, charLimited.status());
        assertEquals(Code.INVALID_ARGUMENT, charLimited.problem().code());
        assertNull(charLimited.value(), "超限明确失败，绝不返回截断文本");

        var structures = new StructureFlowDouble();
        var controller = new TxtImportController(session, fixture.commands(), structures,
                new StructuredDraftDouble(), fixture.projects(), fixture.tasks(), new ManualUiScheduler(),
                () -> true, null, new TextReadLimits(1024, 1024));
        controller.chooseFile(file);
        var oversized = controller.readSource().toCompletableFuture().join();
        assertEquals(org.panelweft.api.Status.FAILED, oversized.status());
        assertFalse(controller.previewing());
        assertNull(controller.source());
        assertTrue(structures.writes.isEmpty(), "超限零写入");
        controller.close();
    }

    @Test
    void budgetFailureKeepsOtherItemsAndPreviewHandlesReturnToBaseline() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var resources = new RecordingResources(fixture.resources());
        var commands = new CapturingCommands(fixture.commands());
        var ui = new ManualUiScheduler();
        var controller = new ImageImportController(session, resources, commands, fixture.tasks(),
                fixture.projects(), ui, () -> true, null);
        Path a = png("good-a.png", 0xAA00AA);
        Path b = png("over-budget.png", 0xBB00BB);
        Path c = png("good-c.png", 0xCC00CC);
        resources.holdPrepareAtCall(1);
        assertEquals(org.panelweft.api.Status.OK, controller.startBatch(Kind.IMAGE, List.of(
                ImportItemInput.of(a, "甲"), ImportItemInput.of(b, "超限"),
                ImportItemInput.of(c, "丙"))).status());
        var batch = controller.batch();
        assertEquals(ImportPhase.PREPARING, batch.items().get(0).phase());
        resources.failNextPrepare(Code.INVALID_ARGUMENT);
        resources.releaseHeldPrepare(session, a);
        ImportItemState first = batch.items().get(0);
        ImportItemState over = batch.items().get(1);
        ImportItemState last = batch.items().get(2);
        assertEquals(ImportPhase.SUCCESS, first.phase());
        assertEquals(ImportPhase.FAILED, over.phase());
        assertEquals(Code.INVALID_ARGUMENT, over.problem().code());
        assertEquals(ImportPhase.SUCCESS, last.phase());
        assertNotNull(first.savedRef());
        assertNotNull(last.savedRef());
        assertTrue(resources.inspected().isEmpty(), "预算超限不登记损坏");
        assertTrue(batch.summaryBalanced());
        assertEquals(2, batch.successCount());
        assertEquals(1, batch.failureCount());

        // Preview budget/limit failures are retryable without marking the original damaged.
        Ref firstRef = first.savedRef();
        Ref lastRef = last.savedRef();
        var firstResource = ((ImageContent) ok(fixture.queries().detail(
                new Query(session, UUID.randomUUID()), firstRef)).content()).resource();
        var lastResource = ((ImageContent) ok(fixture.queries().detail(
                new Query(session, UUID.randomUUID()), lastRef)).content()).resource();
        int holdsBaseline = fixture.inspect(session.project()).holds();
        var previewResources = new RecordingResources(fixture.resources());
        var loader = new PreviewLoader(session, previewResources, ui, () -> true,
                (bytes, info, w, h) -> "decoded:" + info.id().value());
        var states = new ArrayList<PreviewState>();
        previewResources.holdAcquireAtCall(1);
        var cancelled = loader.requestPreview(firstResource, states::add);
        assertEquals(Phase.LOADING, states.getFirst().phase());
        cancelled.close();
        previewResources.releaseHeldAcquire();
        assertEquals(1, states.size(), "取消后迟到结果不回调");
        assertEquals(holdsBaseline, fixture.inspect(session.project()).holds(), "迟到句柄已关闭");

        states.clear();
        previewResources.failNextAcquire(Code.RESOURCE_BUSY);
        loader.requestPreview(lastResource, states::add);
        assertEquals(Phase.BUSY, states.getLast().phase());
        assertTrue(states.getLast().isRetryable());
        assertFalse(states.getLast().isDamaged());
        assertTrue(previewResources.inspected().isEmpty(), "预算忙不报原件损坏");
        states.clear();
        loader.requestPreview(lastResource, states::add);
        assertEquals(Phase.READY, states.getLast().phase());
        loader.close();
        assertEquals(holdsBaseline, fixture.inspect(session.project()).holds(), "收尾后读取句柄归零");
        System.out.println("MEASURE budgetBatch success=" + batch.successCount() + " failed="
                + batch.failureCount() + " holdsBaseline=" + holdsBaseline + " holdsAfter="
                + fixture.inspect(session.project()).holds() + " acquireCalls="
                + previewResources.acquireCalls() + " inspected=" + previewResources.inspected().size());
        controller.close();
    }

    /** Query wrapper that holds search/detail replies and can return a mismatched version detail. */
    private static final class GatedQueries implements AssetQueryService {
        private final AssetQueryService delegate;
        private boolean holdSearch;
        private Window heldWindow;
        private Filter heldFilter;
        private CompletableFuture<Result<Batch<Summary>>> heldSearch;
        private boolean holdDetail;
        private Ref heldRef;
        private Query heldQuery;
        private CompletableFuture<Result<Detail>> heldDetail;
        private Ref mismatchFrom;
        private Ref mismatchTo;

        GatedQueries(AssetQueryService delegate) { this.delegate = delegate; }
        void holdNextSearch() { holdSearch = true; }
        void releaseSearch() {
            var answer = heldSearch;
            heldSearch = null;
            delegate.search(heldWindow, heldFilter).whenComplete((result, error) -> {
                if (error != null) answer.completeExceptionally(error);
                else answer.complete(result);
            });
        }
        void holdNextDetail() { holdDetail = true; }
        void releaseDetail() {
            var answer = heldDetail;
            var ref = heldRef;
            var query = heldQuery;
            heldDetail = null;
            delegate.detail(new Query(query.session(), UUID.randomUUID()), ref)
                    .whenComplete((result, error) -> {
                        if (error != null) answer.completeExceptionally(error);
                        else answer.complete(result);
                    });
        }
        void mismatch(Ref from, Ref to) { mismatchFrom = from; mismatchTo = to; }
        void clearMismatch() { mismatchFrom = null; mismatchTo = null; }

        @Override public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
            if (holdSearch) {
                holdSearch = false;
                heldWindow = window;
                heldFilter = filter;
                heldSearch = new CompletableFuture<>();
                return heldSearch;
            }
            return delegate.search(window, filter);
        }
        @Override public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
            return delegate.summary(query, asset);
        }
        @Override public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
            if (holdDetail) {
                holdDetail = false;
                heldRef = exact;
                heldQuery = query;
                heldDetail = new CompletableFuture<>();
                return heldDetail;
            }
            if (mismatchFrom != null && mismatchFrom.equals(exact)) {
                return delegate.detail(query, mismatchTo);
            }
            return delegate.detail(query, exact);
        }
        @Override public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window,
                                                                              AssetId asset, Purpose purpose) {
            return delegate.versions(window, asset, purpose);
        }
        @Override public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
            return delegate.freezeExport(query, range);
        }
    }
}
