package org.panelweft.generation;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.api.*;
import org.panelweft.testing.ContractFixture;
import org.panelweft.testing.InMemoryContractFixture;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class GenerationContractTest {
    @Test
    void retainAnOfflineResultWithItsOwnPreparation(@TempDir Path directory) throws IOException {
        ContractFixture fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        ResourceService resources = fixture.resources();
        CandidateService candidates = fixture.candidates();
        var file = directory.resolve("林遥 候选.png");
        var image = new BufferedImage(12, 8, BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image, "png", file.toFile()));

        var prepared = resources.prepare(session, file).toCompletableFuture().join();
        assertEquals(Status.OK, prepared.status());
        var candidate = new CandidateId(randomUUID());
        var input = new Incoming(new TaskId(randomUUID()), 1, 1, candidate,
                prepared.value().image().id(), prepared.value().preparation());
        var write = new Write(session, new OperationId(randomUUID()), null, null, null);
        var result = candidates.retain(write, input).toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertTrue(result.value().objects().contains(candidate.value()));
        assertEquals(1, fixture.inspect(session.project()).candidates());
        assertEquals(0, fixture.inspect(session.project()).calls());
    }

    @Test
    void buildAnOfflineTaskViewForAnExactShot() throws IOException {
        ContractFixture fixture = new InMemoryContractFixture();
        var query = new Query(fixture.reset(), randomUUID());
        AssetQueryService library = fixture.queries();
        var found = library.search(new Window(query, 0, 10, null),
                new Filter(Kind.SHOT, null, Purpose.MANAGE, false)).toCompletableFuture().join();
        assertEquals(Status.OK, found.status());
        Ref shot = found.value().items().getFirst().current();
        var view = new TaskView(new TaskId(randomUUID()), shot, Mode.MOCK, 1,
                TaskState.QUEUED, null, 0, null, Support.UNKNOWN, Support.UNKNOWN, null);
        var json = new ObjectMapper();
        assertEquals(view, json.readValue(json.writeValueAsBytes(view), TaskView.class));
        assertEquals(0, fixture.inspect(query.session().project()).calls());
    }

    @Test
    void pdfboxCanWriteAndReadOneBlankPageInMemory() throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            doc.addPage(new PDPage());
            doc.save(bytes);
        }
        try (var pdf = Loader.loadPDF(bytes.toByteArray())) {
            assertEquals(1, pdf.getNumberOfPages());
        }
    }
}
