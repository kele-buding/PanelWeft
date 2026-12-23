package org.panelweft.core;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.testing.ContractFixture;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.testing.Injection;

import java.util.List;
import java.util.Optional;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class CoreContractTest {
    @Test
    void rediscoverALostReplyByDraftAndAcknowledgeOnlyAfterReadingTheReceipt() {
        ContractFixture fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        var intent = new Write(session, new OperationId(randomUUID()), null, mark, null);
        var edit = new AssetEdit(Kind.CHARACTER, null, null, "站长",
                new TextContent("保管车站钥匙", "", ""), List.of(), null, null, null);
        fixture.next("AssetCommandService.save", Injection.LOST_REPLY);
        var lost = fixture.commands().save(intent, edit).toCompletableFuture().join();
        assertEquals(Status.UNKNOWN, lost.status());

        var reopened = fixture.reopen(session.project());
        assertNotEquals(session.id(), reopened.id());
        var scope = Optional.of(reopened);
        ProjectService projects = fixture.projects();
        AssetCommandService commands = fixture.commands();
        var pending = projects.pending(scope).toCompletableFuture().join().value().stream()
                .filter(item -> mark.equals(item.submitted())).findFirst().orElseThrow();
        assertEquals(intent.id(), pending.key().id());
        var query = new Query(reopened, randomUUID());
        var receipt = commands.receipt(query, pending.key()).toCompletableFuture().join().value().outcome();
        assertEquals(Status.OK, receipt.status());
        assertEquals(1, receipt.value().versions().size());
        var ack = projects.acknowledge(scope, pending.key(), receipt.status()).toCompletableFuture().join();
        assertEquals(Status.OK, ack.status());
        assertTrue(projects.pending(scope).toCompletableFuture().join().value().isEmpty());
        assertEquals(receipt, commands.receipt(query, pending.key()).toCompletableFuture().join().value().outcome());
    }
}
