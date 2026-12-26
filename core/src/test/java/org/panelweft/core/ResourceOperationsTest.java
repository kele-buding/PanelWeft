package org.panelweft.core;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class ResourceOperationsTest {
    @TempDir Path temp;
    private final ProjectId project = new ProjectId(randomUUID());
    private final DecodeBudget budget = new DecodeBudget(20 * DecodeBudget.MIB);
    private Path directory;
    private SqliteProjectStorage storage;
    private ResourceOperations resources;
    private WriteCoordinator writes;
    private AssetOperations assets;
    private DraftOperations drafts;
    private Context context;

    private static <T> T await(CompletionStage<T> step) {
        return step.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static <T> T success(CompletionStage<Result<T>> step) {
        var result = await(step);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static void fails(Code expected, CompletionStage<? extends Result<?>> step) {
        var result = await(step);
        assertNotNull(result.problem());
        assertEquals(expected, result.problem().code());
    }

    private Session session() { return context.session(); }
    private Query query() { return new Query(session(), randomUUID()); }
    private Write write() { return new Write(session(), new OperationId(randomUUID()), null, null, null); }
    private Write write(DraftMark mark) {
        return new Write(session(), new OperationId(randomUUID()), null, mark, null);
    }

    private <T> T transact(Supplier<T> test) {
        return await(storage.write(project.value(), session().id().value(), test, value -> true));
    }

    private long count(String query) {
        return transact(() -> sql().query(query, row -> row.getLong(1)).getFirst());
    }

    @BeforeEach void setup() {
        directory = temp.resolve("海边来信 #1");
        var migrations = new ArrayList<>(CoreSchema.migrations());
        migrations.add(new Migration("test", 1, List.of("CREATE TABLE faults(id INTEGER PRIMARY KEY)",
                """
                CREATE TRIGGER fail_binding AFTER INSERT ON op_binding WHEN EXISTS(SELECT 1 FROM faults)
                BEGIN SELECT RAISE(ABORT,'binding failure'); END""")));
        storage = new SqliteProjectStorage(migrations);
        var create = new CreateProject(project, new OperationId(randomUUID()), directory, "测试", null);
        await(storage.create(project.value(), directory, () -> {},
                () -> CoreSchema.initialize(create, CoreSchema.creationDigest(create))));
        var bus = new EventBus() {
            public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> sink) {
                throw new UnsupportedOperationException();
            }
            public void publish(Event event) {}
        };
        resources = new ResourceOperations(storage, () -> Optional.ofNullable(context), bus, budget);
        writes = new WriteCoordinator(storage, () -> Optional.of(session()), bus, resources);
        assets = new AssetOperations(writes, resources);
        drafts = new DraftOperations(writes);
        reopen();
    }

    private void reopen() {
        if (context != null) {
            resources.detach(session());
            await(storage.close(project.value()));
        }
        await(storage.openExclusive(project.value(), directory));
        await(storage.migrate(project.value()));
        var session = new Session(project, new SessionId(randomUUID()));
        storage.bind(project.value(), session.id().value());
        context = new Context(session, new ProjectInfo(project, "测试", null, directory, true, true));
        transact(() -> {
            CoreSchema.verify();
            CoreSchema.recover(project);
            ResourceOperations.recover(session);
            return true;
        });
    }

    @AfterEach void shutdown() {
        try {
            if (resources != null) resources.close();
        } finally {
            if (storage != null) storage.close();
        }
        assertEquals(0, budget.used());
    }

    private Path picture(String label, int rgb) throws IOException {
        var path = temp.resolve(label);
        var picture = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);
        picture.setRGB(0, 0, rgb);
        assertTrue(ImageIO.write(picture, label.endsWith(".jpg") ? "jpeg" : "png", path.toFile()));
        return path;
    }

    private Path owned(ResourceId id) {
        return directory.resolve("resources").resolve(id.value().toString());
    }

    private PreparedImage ready(Path source) { return success(resources.prepare(session(), source)); }
    private ImportImage item(PreparedImage image, UUID batch, Kind kind, boolean seen) {
        return new ImportImage(batch, kind, image.image().id(), image.preparation(), "画格甲", null, null, seen);
    }

    private Ref first(PreparedImage image) {
        var receipt = success(assets.importImage(write(), item(image, randomUUID(), Kind.FRAME, false)));
        return receipt.versions().getFirst().saved();
    }

    private AssetEdit repair(Ref base, PreparedImage image) {
        return new AssetEdit(Kind.FRAME, base, 0L, "画格甲", new ImageContent(image.image().id()),
                List.of(), image.preparation(), "外部手修", null);
    }

    private byte[] original(ResourceId id) throws IOException {
        var read = new ReadImage(id, ReadUse.ORIGINAL, null, null, null);
        try (var handle = success(resources.acquire(query(), read)); var stream = handle.stream()) {
            return stream.readAllBytes();
        }
    }

    @Test void concurrentPreparationIndependentReleaseAndReplaySurviveReopen() throws Exception {
        Path source = picture("海岸 甲.png", 0x227799);
        Path copy = Files.copy(source, temp.resolve("另一份.png"));
        var left = resources.prepare(session(), source);
        var right = resources.prepare(session(), copy);
        var a = success(left);
        var b = success(right);
        assertEquals(a.image().id(), b.image().id());
        assertNotEquals(a.preparation(), b.preparation());
        assertEquals(1, count("SELECT count(*) FROM resource"));
        success(resources.release(session(), a.preparation()));
        success(resources.release(session(), a.preparation()));
        fails(Code.STATE_CONFLICT, assets.importImage(write(), item(a, randomUUID(), Kind.FRAME, false)));
        var request = write();
        var command = item(b, randomUUID(), Kind.FRAME, false);
        var saved = success(assets.importImage(request, command));
        assertEquals(saved, success(assets.importImage(request, command)));
        success(resources.release(session(), b.preparation()));
        assertEquals(1, count("SELECT count(*) FROM asset_version"));
        assertEquals(1, count("SELECT count(*) FROM preparation WHERE state='CONSUMED'"));
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
        var entry = success(writes.pending(session())).stream().filter(p -> p.key().id().equals(request.id()))
                .findFirst().orElseThrow();
        assertEquals(command.batch(), entry.batch());
        assertEquals(command.ready(), entry.resource());
        reopen();
        fails(Code.SESSION_INVALID, resources.release(session(), b.preparation()));
        var replay = new Write(session(), request.id(), null, null, null);
        assertEquals(saved, success(assets.importImage(replay, command)));
        assertArrayEquals(Files.readAllBytes(source), original(command.ready()));
    }

    @Test void actualFormatBatchIdentityAndFailedBindingAreIndependent() throws Exception {
        UUID batch = randomUUID();
        var jpeg = picture("甲.jpg", 0xbb2288);
        var image = ready(Files.copy(jpeg, temp.resolve("甲.png")));
        assertTrue(image.extensionMismatch());
        assertEquals(Media.JPEG, image.image().format());
        fails(Code.INVALID_ARGUMENT, assets.importImage(write(), item(image, batch, Kind.IMAGE, false)));
        transact(() -> sql().update("INSERT INTO faults VALUES(1)"));
        var request = item(image, batch, Kind.IMAGE, true);
        var failed = write();
        fails(Code.PERSISTENCE_ERROR, assets.importImage(failed, request));
        assertEquals(0, count("SELECT count(*) FROM asset_version"));
        assertEquals(1, count("SELECT count(*) FROM preparation WHERE state='HELD' AND locked_op IS NULL"));
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
        transact(() -> sql().update("DELETE FROM faults"));
        fails(Code.PERSISTENCE_ERROR, assets.importImage(failed, request));
        fails(Code.STATE_CONFLICT, assets.importImage(write(), item(image, batch, Kind.FRAME, true)));
        assertEquals(1, success(assets.importImage(write(), request)).versions().getFirst().versionNumber());
        assertArrayEquals(Files.readAllBytes(jpeg), original(request.ready()));
    }

    @Test void interruptedAcceptanceOwnsItsPreparationUntilRollbackCanBeProven() throws Exception {
        var source = picture("原图.png", 77);
        var waiting = ready(source);
        var unrelated = ready(source);
        var command = item(waiting, randomUUID(), Kind.IMAGE, true);
        var request = write();
        var key = new OpKey(project, Action.IMPORT_IMAGE, request.id());
        transact(() -> {
            String basis = "text-v1:" + OperationRepository.digest(Action.IMPORT_IMAGE, null, command, null, null);
            long seq = OperationRepository.accept(key, OperationRepository.digest(basis, null), basis, null, null, null);
            assertNull(ResourceOperations.reserve(seq, request, command));
            return seq;
        });
        fails(Code.RESOURCE_BUSY, resources.release(session(), waiting.preparation()));
        success(resources.release(session(), unrelated.preparation()));
        assertEquals(Status.UNKNOWN, success(assets.receipt(query(), key)).outcome().status());
        assertEquals(1, count("SELECT count(*) FROM resource_hold WHERE purpose='PENDING'"));
        reopen();
        assertEquals(Status.FAILED, success(assets.receipt(query(), key)).outcome().status());
        assertEquals(0, count("SELECT count(*) FROM asset_version"));
        assertEquals(2, count("SELECT count(*) FROM preparation WHERE state='RELEASED'"));
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
        assertArrayEquals(Files.readAllBytes(source), original(command.ready()));
    }

    @Test void fiftyImageBatchCreatesIndependentVersionsAndDeduplicatesOnlyTheFiles() throws Exception {
        var batch = randomUUID();
        var images = new ArrayList<Path>();
        for (int i = 0; i < 50; i++) images.add(picture("参考图 " + i + ".png", i % 10 + 1));
        long start = System.nanoTime();
        for (int i = 0; i < images.size(); i++) {
            var prepared = ready(images.get(i));
            var command = new ImportImage(batch, Kind.IMAGE, prepared.image().id(), prepared.preparation(),
                    "参考图 " + i, null, null, false);
            assertEquals(1, success(assets.importImage(write(), command)).versions().getFirst().versionNumber());
        }
        long elapsed = System.nanoTime() - start;
        assertEquals(10, count("SELECT count(*) FROM resource"));
        assertEquals(50, count("SELECT count(*) FROM asset_version WHERE resource_id IS NOT NULL"));
        assertEquals(50, count("SELECT count(*) FROM preparation WHERE state='CONSUMED'"));
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
        try (var list = Files.list(directory.resolve("tmp"))) { assertEquals(0, list.count()); }
        System.out.printf(Locale.ROOT, "50 PNG imports: %.2f ms, peak reservation: %d bytes%n", elapsed / 1e6, budget.peak());
    }

    @Test void protectedDraftSurvivesReleaseAndCannotBeUsedByAnotherEditor() throws Exception {
        Path source = picture("v1.png", 0x123456);
        var frame = first(ready(source));
        var same = ready(source);
        var noChange = success(assets.save(write(new DraftMark(new DraftId(randomUUID()), 1)), repair(frame, same)));
        assertFalse(noChange.changed());
        assertEquals(frame, noChange.versions().getFirst().saved());
        var path = picture("v2.png", 0x654321);
        var second = ready(path);
        var mark = new DraftMark(new DraftId(randomUUID()), 8);
        success(drafts.put(session(), mark, repair(frame, second)));
        success(resources.release(session(), second.preparation()));
        reopen();
        var draft = success(drafts.read(query(), mark.draft())).orElseThrow();
        var edit = assertInstanceOf(AssetEdit.class, draft.edit());
        assertNull(edit.preparation());
        fails(Code.STATE_CONFLICT, assets.save(write(new DraftMark(new DraftId(randomUUID()), 8)), edit));
        var saved = success(assets.save(write(mark), edit));
        assertEquals(2, saved.versions().getFirst().versionNumber());
        assertEquals(0, count("SELECT count(*) FROM resource_hold WHERE purpose='DRAFT'"));
        reopen();
        var old = success(assets.detail(query(), frame));
        var fresh = success(assets.detail(query(), saved.versions().getFirst().saved()));
        assertEquals(Origin.IMPORTED, fresh.info().origin());
        assertArrayEquals(Files.readAllBytes(source), original(((ImageContent) old.content()).resource()));
        assertArrayEquals(Files.readAllBytes(path), original(((ImageContent) fresh.content()).resource()));
    }

    @Test void budgetIsSharedWithReadsAndExportAndReturnedExactlyOnce() throws Exception {
        Path source = picture("画格.png", 5);
        var prepared = ready(source);
        var id = prepared.image().id();
        UUID lease = randomUUID();
        assertNull(transact(() -> ResourceOperations.holdExport(session(), lease, List.of(id, id))));
        var handle = success(resources.acquire(query(), new ReadImage(id, ReadUse.PREVIEW, null, null, null)));
        var stream = handle.stream();
        var other = success(resources.acquire(query(), new ReadImage(id, ReadUse.ORIGINAL, null, null, null)));
        var export = new ReadImage(id, ReadUse.EXPORT, null, null, lease);
        fails(Code.RESOURCE_BUSY, resources.acquire(query(), export));
        fails(Code.RESOURCE_BUSY, resources.inspect(query(), id));
        fails(Code.RESOURCE_BUSY, resources.prepare(session(), source));
        assertEquals(0, count("SELECT failure_round FROM resource"));
        assertEquals(2, count("SELECT count(*) FROM resource_hold WHERE purpose='READ'"));
        assertTrue(budget.used() > 0 && budget.peak() <= 20 * DecodeBudget.MIB);
        handle.close();
        handle.close();
        assertTrue(budget.used() > 0);
        other.close();
        assertThrows(IOException.class, stream::read);
        assertThrows(IOException.class, handle::stream);
        assertEquals(0, budget.used());
        try (var read = success(resources.acquire(query(), export)); var in = read.stream()) {
            assertArrayEquals(Files.readAllBytes(source), in.readAllBytes());
        }
        success(resources.releaseExport(session(), lease));
        success(resources.releaseExport(session(), lease));
        fails(Code.FORBIDDEN, resources.acquire(query(), export));
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
        try (var thumb = success(resources.acquire(query(), new ReadImage(id, ReadUse.THUMBNAIL, 12, 12, null)));
             var in = thumb.stream()) {
            var image = ImageIO.read(in);
            assertEquals(12, image.getWidth());
            assertEquals(6, image.getHeight());
        }
        var late = success(resources.acquire(query(), new ReadImage(id, ReadUse.ORIGINAL, null, null, null)));
        reopen();
        assertThrows(IOException.class, late::stream);
        assertEquals(0, budget.used());
        assertEquals(0, count("SELECT count(*) FROM resource_hold"));
    }

    @Test void badHeadersOverflowTruncationAndDisguisedContentNeverCreatePreparations() throws Exception {
        var good = picture("合法.png", 12);
        var bad = temp.resolve("伪装.png");
        fails(Code.RESOURCE_UNREADABLE, resources.prepare(session(), Files.writeString(bad, "script: not an image")));
        var bytes = Files.readAllBytes(good);
        fails(Code.RESOURCE_UNREADABLE, resources.prepare(session(), Files.write(bad, Arrays.copyOf(bytes, 35))));
        for (var dims : List.of(new int[]{0,1}, new int[]{16385,10}, new int[]{8000,5000},
                new int[]{4096,2048}, new int[]{Integer.MAX_VALUE,Integer.MAX_VALUE})) {
            var modified = bytes.clone();
            ByteBuffer.wrap(modified).putInt(16, dims[0]).putInt(20, dims[1]);
            fails(Code.INVALID_ARGUMENT, resources.prepare(session(), Files.write(bad, modified)));
        }
        assertEquals(0, count("SELECT count(*) FROM preparation"));
        assertEquals(0, count("SELECT count(*) FROM resource"));
        var header = new DecodeBudget.Header(Media.PNG, 40, 20, 4);
        long required = header.estimate(bytes.length);
        var exact = new DecodeBudget(required);
        try (var ignored = exact.reserve(header, bytes.length, true)) {
            assertEquals(required, exact.used());
        }
        assertEquals(0, exact.used());
        assertNotNull(ready(good));
    }

    @Test void missingCorruptAndLinkedOriginalsAreNeverSubstitutedOrSilentlyRepaired() throws Exception {
        var input = picture("原图.png", 7);
        var id = ready(input).image().id();
        var path = owned(id);
        Files.delete(path);
        assertEquals(Access.MISSING, success(resources.inspect(query(), id)).access());
        assertEquals(Access.MISSING, success(resources.inspect(query(), id)).access());
        assertEquals(1, count("SELECT failure_round FROM resource"));
        Files.copy(picture("另一图.png", 2), path);
        assertEquals(Access.CORRUPT, success(resources.inspect(query(), id)).access());
        assertEquals(1, count("SELECT failure_round FROM resource"));
        Files.delete(path);
        if (Files.getFileStore(temp).supportsFileAttributeView("posix")) {
            Files.createSymbolicLink(path, input);
            assertEquals(Access.DENIED, success(resources.inspect(query(), id)).access());
            fails(Code.FORBIDDEN, resources.prepare(session(), path));
            Files.delete(path);
        }
        Files.copy(input, path);
        assertEquals(Access.AVAILABLE, success(resources.inspect(query(), id)).access());
        assertArrayEquals(Files.readAllBytes(input), original(id));
    }
}
