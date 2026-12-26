package org.panelweft.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.persistence.SqliteProjectStorage;

import static org.junit.jupiter.api.Assertions.*;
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
}
