package org.panelweft.core;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class CandidateRecoveryTest extends StructureFixture {
    @Test void j14HistoricalCleanOnlyReplaysAnExactKeyAndKeepsUnknownResults() {
        var item = new Cleanup(new CandidateId(randomUUID()), new ResourceId(randomUUID()), 5);
        var committed = plain();
        var unresolved = plain();
        var original = await(db.write(project.value(), session.id().value(), () -> {
            var basis = "text-v1:" + OperationRepository.digest(Action.CLEAN, null, item, null, null);
            var digest = OperationRepository.digest(basis, null);
            var key = new OpKey(project, Action.CLEAN, committed.id());
            var receipt = new Receipt(key, Instant.now(), List.of(), null, List.of(item.candidate().value()),
                    0, true, randomUUID());
            for (var write : List.of(committed, unresolved)) {
                var seq = OperationRepository.accept(new OpKey(project, Action.CLEAN, write.id()), digest, basis,
                        null, null, null);
                sql().update("UPDATE operation SET candidate_id=?,resource_id=? WHERE seq=?",
                        item.candidate().value().toString(), item.image().value().toString(), seq);
                if (write.equals(committed)) OperationRepository.commit(seq, receipt);
                else sql().update("""
                        INSERT INTO resource(id,sha256,rel_path,media,width,height,access)
                        VALUES(?,?,?,'PNG',1,1,'MISSING')""", item.image().value().toString(),
                        "a".repeat(64), "resources/" + item.image().value());
                if (write.equals(unresolved)) sql().update("""
                        INSERT INTO resource_hold(resource_id,purpose,holder,op) VALUES(?,'PENDING',?,?)""",
                        item.image().value().toString(), randomUUID().toString(), seq);
            }
            return receipt;
        }, receipt -> true));
        reopen();
        var replay = new Write(session, committed.id(), null, null, null);
        assertEquals(original, success(CandidateTransactions.submit(writes, replay, item, null, null)));
        problem(Code.OPERATION_MISMATCH, CandidateTransactions.submit(writes, replay,
                new Cleanup(item.candidate(), item.image(), 6), null, null));
        problem(Code.PENDING, CandidateTransactions.submit(writes,
                new Write(session, unresolved.id(), null, null, null), item, null, null));
        problem(Code.STATE_CONFLICT, CandidateTransactions.submit(writes, plain(), item, null, null));
        assertEquals(2, success(writes.pending(session)).size());
        assertEquals(1, await(db.read(project.value(), session.id().value(), () ->
                sql().query("SELECT count(*) FROM resource_hold WHERE purpose='PENDING'",
                        r -> r.getInt(1)).getFirst())).intValue());
    }
}
