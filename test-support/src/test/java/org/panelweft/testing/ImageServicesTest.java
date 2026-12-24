package org.panelweft.testing;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class ImageServicesTest {
    private final InMemoryContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final Query query = new Query(session, randomUUID());
    private Path png;

    @BeforeEach
    void createImage(@TempDir Path directory) throws IOException {
        png = directory.resolve("fixture.png");
        assertTrue(ImageIO.write(new BufferedImage(3, 5, BufferedImage.TYPE_INT_RGB), "png", png.toFile()));
    }

    private Write write() {
        return new Write(session, new OperationId(randomUUID()), null, null, null);
    }

    private Counts counts() {
        return fixture.inspect(session.project());
    }

    private static <T> T success(CompletionStage<Result<T>> response) {
        var result = response.toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        return result.value();
    }

    @Test
    void twoPreparationsShareBytesButCancelAndCommitIndependently() throws IOException {
        ResourceService images = fixture.resources();
        PreparedImage first = success(images.prepare(session, png));
        PreparedImage second = success(images.prepare(session, png));
        Files.delete(png);
        assertEquals(first.image(), second.image());
        assertNotEquals(first.preparation(), second.preparation());
        assertEquals(2, counts().holds());
        success(images.release(session, first.preparation()));
        success(images.release(session, first.preparation()));
        assertEquals(1, counts().holds());

        var input = new ImportImage(randomUUID(), Kind.IMAGE, second.image().id(),
                second.preparation(), "车门", "图稿", "初版", false);
        Write operation = write();
        Receipt saved = success(fixture.commands().importImage(operation, input));
        assertEquals(saved, success(fixture.commands().importImage(operation, input)));
        success(images.release(session, second.preparation()));
        assertEquals(1, counts().holds());
        Detail detail = success(fixture.queries().detail(query, saved.versions().getFirst().saved()));
        assertEquals(Origin.IMPORTED, detail.info().origin());
        assertEquals("图稿", detail.info().sourceNote());
        assertEquals("初版", detail.info().changeNote());

        var request = new ReadImage(input.ready(), ReadUse.ORIGINAL, null, null, null);
        fixture.next("ResourceService.acquire", Injection.MISSING_FILE);
        assertEquals(Code.RESOURCE_UNREADABLE, images.acquire(query, request)
                .toCompletableFuture().join().problem().code());
        assertEquals(Access.MISSING, success(images.inspect(query, input.ready())).access());
        Ref version = detail.info().ref();
        Summary missing = success(fixture.queries().summary(query, version.asset()));
        assertEquals(Access.MISSING, missing.content());
        assertFalse(missing.ability().selectable());
        assertEquals(Access.MISSING, success(fixture.queries().detail(query, version)).info().content());
        assertEquals(1, counts().holds());
        fixture.next("ResourceService.acquire", Injection.RESTORED_FILE);
        ImageHandle handle = success(images.acquire(query, request));
        assertEquals(Access.AVAILABLE, success(fixture.queries().summary(query, version.asset())).content());
        assertEquals(2, counts().holds());
        try (handle; var stream = handle.stream()) {
            assertEquals(5, ImageIO.read(stream).getHeight());
        }
        handle.close();
        assertEquals(1, counts().holds());
        assertThrows(IOException.class, handle::stream);
    }

    @Test
    void cancelledJpegCannotBeRetainedAndUnconfiguredReadsDoNotFakeSuccess() throws IOException {
        Path jpeg = png.resolveSibling("shot.JpG");
        assertTrue(ImageIO.write(new BufferedImage(7, 4, BufferedImage.TYPE_INT_RGB), "jpeg", jpeg.toFile()));
        var ready = success(fixture.resources().prepare(session, jpeg));
        assertFalse(ready.extensionMismatch());
        assertEquals(Media.JPEG, ready.image().format());
        var thumbnail = new ReadImage(ready.image().id(), ReadUse.THUMBNAIL, 10, 10, null);
        assertThrows(UnsupportedOperationException.class, () -> fixture.resources().acquire(query, thumbnail));
        success(fixture.resources().release(session, ready.preparation()));
        var item = new Incoming(new TaskId(randomUUID()), 1, 1, new CandidateId(randomUUID()),
                ready.image().id(), ready.preparation());
        assertEquals(Code.STATE_CONFLICT, fixture.candidates().retain(write(), item)
                .toCompletableFuture().join().problem().code());
        assertEquals(0, counts().candidates());
        assertEquals(0, counts().holds());
    }

    @Test
    void mismatchedExtensionRequiresConfirmationAndBrokenInputHasNoHold() throws IOException {
        var bad = Files.writeString(png.resolveSibling("bad.png"), "Not a picture");
        assertEquals(Code.RESOURCE_UNREADABLE, fixture.resources().prepare(session, bad)
                .toCompletableFuture().join().problem().code());
        assertEquals(0, counts().holds());
        Path wrongName = Files.copy(png, png.resolveSibling("fixture.jpg"));
        var ready = success(fixture.resources().prepare(session, wrongName));
        assertTrue(ready.extensionMismatch());
        assertEquals(Media.PNG, ready.image().format());
        var input = new ImportImage(randomUUID(), Kind.IMAGE, ready.image().id(),
                ready.preparation(), "车窗", null, null, false);
        assertEquals(Code.INVALID_ARGUMENT, fixture.commands().importImage(write(), input)
                .toCompletableFuture().join().problem().code());
        success(fixture.commands().importImage(write(), new ImportImage(input.batch(), input.kind(),
                input.ready(), input.preparation(), input.name(), null, null, true)));
        assertEquals(1, counts().holds());
    }

    @Test
    void trustedRecoveryReleasesAbortedPreparationAndInvalidatesOldSession() {
        var ready = success(fixture.resources().prepare(session, png));
        var input = new Incoming(new TaskId(randomUUID()), 1, 1, new CandidateId(randomUUID()),
                ready.image().id(), ready.preparation());
        fixture.next("CandidateService.retain", Injection.CRASH_BEFORE_COMMIT);
        assertEquals(Status.UNKNOWN, fixture.candidates().retain(write(), input)
                .toCompletableFuture().join().status());
        assertEquals(Code.RESOURCE_BUSY, fixture.resources().release(session, ready.preparation())
                .toCompletableFuture().join().problem().code());
        fixture.next("ProjectService.open", Injection.UNTRUSTED);
        fixture.reopen(session.project());
        assertEquals(1, counts().holds());
        fixture.reopen(session.project());
        assertEquals(0, counts().holds());
        assertEquals(0, counts().candidates());
        assertEquals(Code.SESSION_INVALID, fixture.resources().release(session, ready.preparation())
                .toCompletableFuture().join().problem().code());
    }

    @Test
    void candidateAdoptionUsesRetainedSourceAndRecoversOneReceiptAfterLostReply() {
        var task = new TaskId(randomUUID());
        for (int ordinal = 1; ordinal <= 2; ordinal++) {
            var ready = success(fixture.resources().prepare(session, png));
            var incoming = new Incoming(task, 1, ordinal, new CandidateId(randomUUID()),
                    ready.image().id(), ready.preparation());
            var save = write();
            var retained = success(fixture.candidates().retain(save, incoming));
            assertEquals(retained, success(fixture.candidates().retain(save, incoming)));
        }
        assertEquals(2, counts().candidates());
        assertEquals(2, counts().holds());
        var selected = fixture.candidateView(fixture.events(session).getFirst().candidate());
        var observed = List.of(selected.source().shot());
        var adoption = new Adoption(selected, "车门", null, observed, "图稿", "初版");
        var wrong = new CandidateView(selected.source(), selected.image(), selected.revision() + 1);
        var invalid = new Adoption(wrong, "车门", null, observed, null, null);
        assertEquals(Code.STATE_CONFLICT, fixture.candidates().adopt(write(), invalid)
                .toCompletableFuture().join().problem().code());

        Counts before = counts();
        int eventCount = fixture.events(session).size();
        for (Injection fault : List.of(Injection.FAIL_B_LINK, Injection.FAIL_CORE_COMMIT)) {
            fixture.next("CandidateService.adopt", fault);
            assertEquals(Status.FAILED, fixture.candidates().adopt(write(), adoption)
                    .toCompletableFuture().join().status());
            assertEquals(before, counts());
            assertEquals(eventCount, fixture.events(session).size());
        }

        Write original = write();
        fixture.next("CandidateService.adopt", Injection.LOST_REPLY);
        assertEquals(Status.UNKNOWN, fixture.candidates().adopt(original, adoption)
                .toCompletableFuture().join().status());
        assertEquals(1, counts().adopted());
        assertEquals(before.versions() + 1, counts().versions());
        assertEquals(before.holds(), counts().holds());
        assertEquals(0, counts().calls());
        assertTrue(fixture.events(session).stream().anyMatch(event ->
                event.topic() == Topic.CANDIDATE_CHANGED && event.version() != null));

        Session reopened = fixture.reopen(session.project());
        Query after = new Query(reopened, randomUUID());
        var key = new OpKey(session.project(), Action.ADOPT, original.id());
        Receipt receipt = success(fixture.commands().receipt(after, key)).outcome().value();
        var replay = new Write(reopened, original.id(), null, null, null);
        assertEquals(receipt, success(fixture.candidates().adopt(replay, adoption)));
        var detail = success(fixture.queries().detail(after, receipt.versions().getFirst().saved()));
        assertEquals(Kind.FRAME, detail.kind());
        assertEquals(Origin.GENERATED, detail.info().origin());
        assertEquals(selected.source(), detail.generation());
        assertEquals(selected.source().inputs(), detail.original());
        assertEquals(1, counts().adopted());
        assertEquals(before.versions() + 1, counts().versions());
        assertEquals(before.successReceipts() + 1, counts().successReceipts());
    }
}
