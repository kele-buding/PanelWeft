package org.panelweft.core;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.persistence.SqliteProjectStorage;

import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.StructureFixture.await;
import static org.panelweft.core.StructureFixture.success;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class LegacyUpgradeTest {
    @Test void migrateV3WithPublishedTextAndUndeliveredReceiptTwice(@TempDir Path directory) {
        var project = new ProjectId(UUID.randomUUID());
        var request = new CreateProject(project, new OperationId(UUID.randomUUID()), directory, "旧项目", null);
        var key = new OpKey(project, Action.SAVE_ASSET, new OperationId(UUID.randomUUID()));
        var saved = new Ref(new AssetId(UUID.randomUUID()), new VersionId(UUID.randomUUID()));
        var mark = new DraftMark(new DraftId(UUID.randomUUID()), 8);
        var receipt = new Receipt(key, Instant.now(), List.of(new Binding(mark.draft(), saved, 1)),
                null, List.of(), 0, true, UUID.randomUUID());
        var text = new TextContent("站台旧稿", "", "");
        try (var old = new SqliteProjectStorage(CoreSchema.migrations().subList(0, 3))) {
            old.create(project.value(), directory, () -> {}, () -> {
                CoreSchema.initialize(request, CoreSchema.creationDigest(request));
                String id = saved.asset().value().toString();
                String version = saved.version().value().toString();
                String timestamp = receipt.recorded().toString();
                long seq = OperationRepository.accept(key, "legacy", "text-v1:legacy", mark, null, null);
                sql().update("UPDATE project SET data_rev=1,graph_rev=1");
                sql().update("INSERT INTO asset VALUES(?,'CHARACTER',1,?,1,1)", id, version);
                sql().update("""
                        INSERT INTO asset_version(id,asset_id,version_number,name,name_key,origin,saved,content)
                        VALUES(?,?,1,'站长','站长','MANUAL',?,?)""", version, id, timestamp, TextSnapshot.encode(text));
                sql().update("""
                        INSERT INTO asset_history(asset_id,op,after_id,subject_id,active,graph_rev,at)
                        VALUES(?,?,?,?,1,1,?)""", id, seq, version, version, timestamp);
                sql().update("INSERT INTO draft_floor VALUES(?,8,?,?)", mark.draft().value().toString(), version, seq);
                sql().update("INSERT INTO receipt VALUES(?,?,NULL,0,1,?)", seq, timestamp, receipt.diagnostic().toString());
                sql().update("INSERT INTO op_binding VALUES(?,0,?,?)", seq, mark.draft().value().toString(), version);
                sql().update("UPDATE operation SET phase='FINAL',status='OK',ended=? WHERE seq=?", timestamp, seq);
            }).toCompletableFuture().join();
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            var id = project.value();
            var session = UUID.randomUUID();
            try (var storage = new SqliteProjectStorage(CoreSchema.migrations(), CoreSchema::verifyExisting)) {
                storage.openExclusive(id, directory).toCompletableFuture().join();
                storage.migrate(id).toCompletableFuture().join();
                storage.bind(id, session);
                storage.read(id, session, () -> {
                    CoreSchema.verify();
                    assertEquals(text, AssetRepository.detail(saved).value().content());
                    assertEquals(receipt, OperationRepository.find(key).result().value());
                    assertEquals(key, OperationRepository.pending(project).getFirst().key());
                    assertEquals(1, AssetRepository.summary(saved.asset()).value().versionCount());
                    return true;
                }).toCompletableFuture().join();
            }
        }
    }

    @Test void migrateV7WithTwoManagedFrameVersionsAndTheirReceiptsThenReopenTwice(@TempDir Path root)
            throws Exception {
        var directory = root.resolve("上一阶段");
        var project = new ProjectId(UUID.randomUUID());
        var create = new CreateProject(project, new OperationId(UUID.randomUUID()), directory, "潮汐邮局", null);
        var bus = new EventBus() {
            @Override public Subscription subscribe(Optional<Session> session, Set<Topic> topics, Consumer<Event> sink) {
                throw new UnsupportedOperationException();
            }
            @Override public void publish(Event event) {}
        };
        var info = new ProjectInfo(project, create.name(), null, directory, true, true);
        var source = root.resolve("原稿.png");
        var image = new BufferedImage(16, 9, BufferedImage.TYPE_INT_RGB);
        assertTrue(ImageIO.write(image, "png", source.toFile()));
        var bytes = Files.readAllBytes(source);
        ImportImage imported;
        Receipt first;
        Receipt second;
        ResourceId revision;
        try (var old = new SqliteProjectStorage(CoreSchema.migrations().subList(0, 7))) {
            await(old.create(project.value(), directory, () -> {},
                    () -> CoreSchema.initialize(create, CoreSchema.creationDigest(create))));
            Session session = open(old, project, directory);
            try (var resources = new ResourceOperations(old, () -> Optional.of(new Context(session, info)), bus)) {
                var writes = new WriteCoordinator(old, () -> Optional.of(session), bus, resources);
                var assets = new AssetOperations(writes, resources);
                var ready = success(resources.prepare(session, source));
                imported = new ImportImage(UUID.randomUUID(), Kind.FRAME, ready.image().id(), ready.preparation(),
                        "远眺", "原稿", null, true);
                var write = new Write(session, new OperationId(UUID.randomUUID()), null, null, null);
                first = success(assets.importImage(write, imported));
                image.setRGB(3, 2, 0x5799AA);
                assertTrue(ImageIO.write(image, "png", source.toFile()));
                var changed = success(resources.prepare(session, source));
                revision = changed.image().id();
                var mark = new DraftMark(new DraftId(UUID.randomUUID()), 4);
                var edit = new AssetEdit(Kind.FRAME, first.versions().getFirst().saved(), 0L, "远眺",
                        new ImageContent(revision), List.of(), changed.preparation(), "手修", "袖章换色");
                second = success(assets.save(new Write(session, new OperationId(UUID.randomUUID()), null, mark, null), edit));
                assertEquals(2, second.versions().getFirst().versionNumber());
                assertEquals(7, schemaVersion(old, session));
            }
        }
        for (int i = 0; i < 2; i++) {
            try (var storage = new SqliteProjectStorage(CoreSchema.migrations(), CoreSchema::verifyExisting)) {
                var session = open(storage, project, directory);
                assertEquals(9, schemaVersion(storage, session));
                await(storage.write(project.value(), session.id().value(), () -> {
                    assertTrue(CoreSchema.verify().isEmpty());
                    CoreSchema.recover(project);
                    ResourceOperations.recover(session);
                    assertTrue(sql().query("SELECT 1 FROM generation_archive UNION ALL SELECT 1 FROM update_plan",
                            row -> true).isEmpty());
                    return true;
                }, Boolean::booleanValue));
                try (var resources = new ResourceOperations(storage, () -> Optional.of(new Context(session, info)), bus)) {
                    var writes = new WriteCoordinator(storage, () -> Optional.of(session), bus, resources);
                    var assets = new AssetOperations(writes, resources);
                    var query = new Query(session, UUID.randomUUID());
                    var v1 = first.versions().getFirst().saved();
                    var v2 = second.versions().getFirst().saved();
                    assertEquals(new ImageContent(imported.ready()), success(assets.detail(query, v1)).content());
                    assertEquals(new ImageContent(revision), success(assets.detail(query, v2)).content());
                    assertEquals(v2, success(assets.summary(query, v1.asset())).current());
                    assertEquals(2, success(assets.summary(query, v1.asset())).versionCount());
                    assertEquals(first, success(assets.importImage(new Write(session, first.key().id(), null, null, null),
                            imported))); // Replays even though its preparation belonged to the original session.
                    assertEquals(second, success(assets.receipt(query, second.key())).outcome().value());
                    assertEquals(Set.of(first.key(), second.key()), Set.copyOf(success(writes.pending(session)).stream()
                            .map(PendingOperation::key).toList()));
                    try (var original = success(resources.acquire(query,
                            new ReadImage(imported.ready(), ReadUse.ORIGINAL, null, null, null)));
                         var stream = original.stream()) {
                        assertArrayEquals(bytes, stream.readAllBytes());
                    }
                    assertEquals(Access.AVAILABLE, success(resources.inspect(query, revision)).access());
                }
            }
        }
    }

    private static Session open(SqliteProjectStorage db, ProjectId project, Path directory) {
        var session = new Session(project, new SessionId(UUID.randomUUID()));
        await(db.openExclusive(project.value(), directory));
        await(db.migrate(project.value()));
        db.bind(project.value(), session.id().value());
        return session;
    }

    private static int schemaVersion(SqliteProjectStorage db, Session session) {
        return await(db.read(session.project().value(), session.id().value(), () -> sql().query(
                "SELECT max(version) FROM schema_version WHERE module='core'", r -> r.getInt(1)).getFirst()));
    }
}
