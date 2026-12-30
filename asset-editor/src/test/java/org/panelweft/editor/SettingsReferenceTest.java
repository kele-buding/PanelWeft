package org.panelweft.editor;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.DraftId;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.OperationId;
import org.panelweft.api.Purpose;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Use;
import org.panelweft.api.Write;
import org.panelweft.editor.model.ReferenceSlot;
import org.panelweft.editor.runtime.PreviewLoader;
import org.panelweft.editor.service.AssetBrowserController;
import org.panelweft.editor.service.ReferencePickerController;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingResources;
import org.panelweft.editor.support.StructureFlowDouble;
import org.panelweft.testing.InMemoryContractFixture;

import static org.junit.jupiter.api.Assertions.*;

class SettingsReferenceTest {
    @TempDir Path tempDir;

    private Path png(String name) throws Exception {
        Path path = tempDir.resolve(name);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0xFF3366);
        ImageIO.write(image, "png", path.toFile());
        return path;
    }

    private Ref importImage(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                            Path file, String name) {
        var prepared = fixture.resources().prepare(session, file).toCompletableFuture().join().value();
        var write = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
        var image = new ImportImage(UUID.randomUUID(), Kind.IMAGE, prepared.image().id(),
                prepared.preparation(), name, null, null, false);
        var saved = fixture.commands().importImage(write, image).toCompletableFuture().join();
        assertEquals(Status.OK, saved.status(), String.valueOf(saved.problem()));
        return saved.value().versions().getFirst().saved();
    }

    private SettingsEditorController newSetting(InMemoryContractFixture fixture, org.panelweft.api.Session session,
                                                ManualUiScheduler ui, String name, Ref imageRef) {
        var controller = EditorTestKit.newSettings(fixture, session, Kind.CHARACTER,
                new DraftId(UUID.randomUUID()), fixture.commands(), ui, () -> true, null);
        controller.onNameChanged(name);
        controller.onDescriptionChanged("设定描述");
        assertTrue(controller.addReference(imageRef, "参考图", 1));
        assertEquals(1, controller.state().references().size());
        return controller;
    }

    @Test
    void twoSettingsShareOldImageRemovingOneKeepsTheOtherAndPreviewStillReadsIt() throws Exception {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var ui = new ManualUiScheduler();
        Ref imageRef = importImage(fixture, session, png("shared.png"), "共享参考图");

        var s1 = newSetting(fixture, session, ui, "角色甲", imageRef);
        var save1 = s1.save().toCompletableFuture().join();
        assertEquals(Status.OK, save1.status(), String.valueOf(save1.problem()));
        Ref s1v1 = s1.base();
        Detail s1detail = fixture.queries().detail(new Query(session, UUID.randomUUID()), s1v1)
                .toCompletableFuture().join().value();
        assertEquals(1, s1detail.effective().size());
        Link link = s1detail.effective().getFirst();
        assertEquals(imageRef, link.input());
        assertEquals(Use.REFERENCE_IMAGE, link.use());
        assertEquals("ref-1", link.position());

        var s2 = newSetting(fixture, session, ui, "角色乙", imageRef);
        assertEquals(Status.OK, s2.save().toCompletableFuture().join().status());
        Ref s2v1 = s2.base();
        assertNotEquals(s1v1.asset(), s2v1.asset());
        // Adding the same exact ref twice to one setting is rejected locally.
        assertFalse(s2.addReference(imageRef, "重复", 1));

        // First toggle marks removal pending; cancelling it keeps the link and creates no version.
        ReferenceSlot slot1 = s1.state().references().getFirst();
        s1.toggleReferenceRemoval(slot1);
        assertTrue(slot1.removalPending());
        s1.toggleReferenceRemoval(slot1);
        assertFalse(slot1.removalPending());
        var unchanged = s1.save().toCompletableFuture().join();
        assertEquals(Status.OK, unchanged.status());
        assertFalse(unchanged.value().changed());
        assertEquals(s1v1, s1.base());

        // Confirm removal: only S1 gets a new version without the link; S2 and the image stay.
        s1.toggleReferenceRemoval(slot1);
        var removed = s1.save().toCompletableFuture().join();
        assertEquals(Status.OK, removed.status(), String.valueOf(removed.problem()));
        assertTrue(removed.value().changed());
        assertTrue(s1.state().references().isEmpty(), "解除已提交，编辑器不再显示待解除");
        assertNotEquals(s1v1, s1.base());
        Detail s1v2 = fixture.queries().detail(new Query(session, UUID.randomUUID()), s1.base())
                .toCompletableFuture().join().value();
        assertEquals(2, s1v2.info().versionNumber());
        assertTrue(s1v2.effective().isEmpty());
        Detail s1old = fixture.queries().detail(new Query(session, UUID.randomUUID()), s1v1)
                .toCompletableFuture().join().value();
        assertEquals(1, s1old.effective().size(), "旧版本引用保持不变");

        Detail s2still = fixture.queries().detail(new Query(session, UUID.randomUUID()), s2v1)
                .toCompletableFuture().join().value();
        assertEquals(List.of(imageRef), s2still.effective().stream().map(Link::input).toList());
        assertEquals(1, fixture.queries().summary(new Query(session, UUID.randomUUID()),
                imageRef.asset()).toCompletableFuture().join().value().versionCount());

        // Reopen preview of the old image through the shared picker: still readable, handles closed.
        var resources = new RecordingResources(fixture.resources());
        var loader = new PreviewLoader(session, resources, ui, () -> true,
                (bytes, info, maxW, maxH) -> "ok");
        var picker = new ReferencePickerController(session, fixture.queries(), new StructureFlowDouble(),
                loader, ui, () -> true, null);
        picker.start(Set.of(Kind.IMAGE), Use.REFERENCE_IMAGE);
        var summary = picker.assets().stream().filter(s -> s.id().equals(imageRef.asset())).findFirst().orElseThrow();
        picker.selectAsset(summary);
        assertEquals(1, picker.versions().size());
        picker.selectVersion(picker.versions().getFirst());
        assertTrue(picker.verified());
        assertEquals(imageRef, picker.confirm().value());
        assertEquals(1, fixture.inspect(session.project()).holds(), "仅剩图片版本的持有，预览句柄已释放");
        picker.close();
    }
}
