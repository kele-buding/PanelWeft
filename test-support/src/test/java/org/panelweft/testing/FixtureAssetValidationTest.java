package org.panelweft.testing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class FixtureAssetValidationTest {
    private final ContractFixture fixture = new InMemoryContractFixture();
    private final Session session = fixture.reset();
    private final Query query = new Query(session, randomUUID());

    private Write write(DraftMark mark) {
        return new Write(session, new OperationId(randomUUID()), null, mark, null);
    }

    private Write editor() {
        return write(new DraftMark(new DraftId(randomUUID()), 0));
    }

    private static AssetEdit edit(Kind kind, Ref base, String name, Link... links) {
        return new AssetEdit(kind, base, base == null ? null : 0L, name,
                new TextContent(name, "", ""), List.of(links), null, null, null);
    }

    private static Link link(Ref input, Use use) {
        return new Link(input, use, use.name(), null, null, null);
    }

    private static <T> T success(CompletionStage<Result<T>> response) {
        var result = response.toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        return result.value();
    }

    private Ref current(Kind kind) {
        return success(fixture.queries().search(new Window(query, 0, 8, null),
                new Filter(kind, null, Purpose.MANAGE, false))).items().getFirst().current();
    }

    private Ref save(AssetEdit edit) {
        return success(fixture.commands().save(editor(), edit)).versions().getFirst().saved();
    }

    private void reject(Write write, AssetEdit edit, Code code) {
        Counts before = fixture.inspect(session.project());
        var events = fixture.events(session);
        var result = fixture.commands().save(write, edit).toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(code, result.problem().code());
        var key = new OpKey(session.project(), Action.SAVE_ASSET, write.id());
        assertEquals(result, success(fixture.commands().receipt(query, key)).outcome());
        assertEquals(before, fixture.inspect(session.project()));
        assertEquals(events, fixture.events(session));
    }

    @Test
    void firstSaveNeedsNoPriorStashAndReplayPrecedesSequenceValidation() {
        var write = editor();
        var edit = edit(Kind.PROP, null, "车票");
        Receipt first = success(fixture.commands().save(write, edit));
        var binding = first.versions().getFirst();
        assertEquals(write.submitted().draft(), binding.local());
        assertEquals(1, binding.versionNumber());
        Counts committed = fixture.inspect(session.project());
        var events = fixture.events(session);
        assertEquals(first, success(fixture.commands().save(write, edit)));
        assertEquals(committed, fixture.inspect(session.project()));
        assertEquals(events, fixture.events(session));
        reject(write(write.submitted()), edit, Code.STATE_CONFLICT);
    }

    @Test
    void missingDraftMarkCannotCreateOrAppend() {
        reject(write(null), edit(Kind.PROP, null, "车票"), Code.INVALID_ARGUMENT);
        reject(write(null), edit(Kind.SHOT, current(Kind.SHOT), "车站"), Code.INVALID_ARGUMENT);
    }

    @Test
    void sameDraftSequenceCannotBeReusedForDifferentContent() {
        var write = editor();
        var original = edit(Kind.PROP, null, "车票");
        success(fixture.drafts().put(session, write.submitted(), original));
        reject(write, edit(Kind.PROP, null, "车钥匙"), Code.STATE_CONFLICT);
        assertEquals(original, success(fixture.drafts().read(query, write.submitted().draft()))
                .orElseThrow().edit());
    }

    @Test
    void imageImportNeedsNoDraftAndOnlyReadableImagesCanBeSelected(@TempDir Path directory) throws IOException {
        Path png = directory.resolve("ticket.png");
        assertTrue(ImageIO.write(new BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", png.toFile()));
        PreparedImage ready = success(fixture.resources().prepare(session, png));
        var image = new ImportImage(randomUUID(), Kind.IMAGE, ready.image().id(), ready.preparation(),
                "车票正面", null, null, false);
        Ref ref = success(fixture.commands().importImage(write(null), image)).versions().getFirst().saved();
        Link reference = link(ref, Use.REFERENCE_IMAGE);
        Ref prop = save(edit(Kind.PROP, null, "车票", reference));
        assertEquals(List.of(reference), success(fixture.queries().detail(query, prop)).effective());

        fixture.next("ResourceService.acquire", Injection.MISSING_FILE);
        var read = new ReadImage(image.ready(), ReadUse.ORIGINAL, null, null, null);
        assertEquals(Code.RESOURCE_UNREADABLE, fixture.resources().acquire(query, read)
                .toCompletableFuture().join().problem().code());
        reject(editor(), edit(Kind.SCENE, null, "售票处", reference), Code.RESOURCE_UNREADABLE);
    }

    @Test
    void shotKeepsExactHistoricalScriptAndSettingReferences() {
        Ref old = save(edit(Kind.SCRIPT, null, "进站"));
        Ref latest = save(edit(Kind.SCRIPT, old, "出站"));
        assertNotEquals(latest, old);
        var shot = edit(Kind.SHOT, current(Kind.SHOT), "站台", link(old, Use.SCRIPT),
                link(current(Kind.CHARACTER), Use.CHARACTER),
                link(save(edit(Kind.SCENE, null, "车站")), Use.SCENE),
                link(save(edit(Kind.PROP, null, "行李箱")), Use.PROP));
        Detail saved = success(fixture.queries().detail(query, save(shot)));
        assertEquals(shot.inputs(), saved.original());
        assertEquals(shot.inputs(), saved.effective());
        assertEquals(latest, current(Kind.SCRIPT));
    }

    @Test
    void referenceUseMustMatchBothOwnerAndInputKind() {
        Ref character = current(Kind.CHARACTER);
        Ref shot = current(Kind.SHOT);
        reject(editor(), edit(Kind.PROP, null, "车票", link(character, Use.REFERENCE_IMAGE)),
                Code.ILLEGAL_REFERENCE);
        reject(editor(), edit(Kind.SCENE, null, "车站", link(character, Use.CHARACTER)),
                Code.ILLEGAL_REFERENCE);
        for (Use use : List.of(Use.SCENE, Use.PROP, Use.SCRIPT, Use.MATERIAL, Use.PANEL, Use.SOURCE)) {
            reject(editor(), edit(Kind.SHOT, shot, "站台", link(character, use)), Code.ILLEGAL_REFERENCE);
        }
        var wrongChapter = new Link(character, Use.CHARACTER, "乘客", null, shot, 0);
        reject(editor(), edit(Kind.SHOT, shot, "站台", wrongChapter), Code.ILLEGAL_REFERENCE);
    }

    @Test
    void shotCannotSelectTwoScriptVersions() {
        Ref first = save(edit(Kind.SCRIPT, null, "进站"));
        Ref second = save(edit(Kind.SCRIPT, first, "出站"));
        reject(editor(), edit(Kind.SHOT, current(Kind.SHOT), "站台",
                link(first, Use.SCRIPT), link(second, Use.SCRIPT)), Code.ILLEGAL_REFERENCE);
    }

    @Test
    void chapterMembershipCannotBeCertifiedByTheTextFixture() {
        // Seed a real Ref internally because the fixture has no StructureService implementation.
        var state = new FixtureState();
        Session project = state.reset();
        var assets = new FixtureAssets(state, new ImageServices(state));
        var write = new Write(project, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 0), null);
        Ref chapter = state.register(write, Action.SAVE_NOVEL, null, Kind.CHAPTER, "第一章",
                new TextContent("末班车到了", "", ""), List.of(), Origin.IMPORTED, null, null,
                null, List.of()).versions().getFirst().saved();
        var content = new NovelContent("末班车到了", List.of(new ChapterEntry(chapter, "第一章")));
        Ref novel = state.register(write, Action.SAVE_NOVEL, null, Kind.NOVEL, "原文", content,
                List.of(), Origin.IMPORTED, null, null, null, List.of()).versions().getFirst().saved();
        var source = new Link(chapter, Use.SOURCE, "开头", null, novel, 0);
        var request = new Write(project, new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 0), null);
        int before = state.versions.size();
        assertThrows(UnsupportedOperationException.class,
                () -> assets.save(request, edit(Kind.SCRIPT, null, "进站", source)));
        assertEquals(before, state.versions.size());
        assertEquals(0, state.successes());
    }

    @Test
    void selfReferenceMissingVersionAndMismatchedOwnershipAreRejected() {
        Ref shot = current(Kind.SHOT);
        Ref character = current(Kind.CHARACTER);
        for (Ref invalid : List.of(shot, new Ref(character.asset(), new VersionId(randomUUID())),
                new Ref(character.asset(), shot.version()))) {
            reject(editor(), edit(Kind.SHOT, shot, "站台", link(invalid, Use.CHARACTER)),
                    Code.ILLEGAL_REFERENCE);
        }
    }
}
