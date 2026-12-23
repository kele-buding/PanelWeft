package org.panelweft.editor;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.testing.ContractFixture;
import org.panelweft.testing.InMemoryContractFixture;

import java.util.List;
import java.util.concurrent.CompletionStage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class EditorContractTest {
    // The editor receives only the interfaces it needs, never a project store or a fixture.
    private record Editor(DraftService drafts, AssetCommandService commands, AssetQueryService queries) {
        CompletionStage<Result<Detail>> saveFirstVersion(Session session, DraftMark mark, AssetEdit edit) {
            var write = new Write(session, new OperationId(randomUUID()), null, mark, null);
            return drafts.put(session, mark, edit).thenCompose(draft -> {
                assertEquals(Status.OK, draft.status());
                return commands.save(write, edit);
            }).thenCompose(result -> {
                assertEquals(Status.OK, result.status());
                var binding = result.value().versions().getFirst();
                assertEquals(mark.draft(), binding.local());
                assertEquals(1, binding.versionNumber());
                return queries.detail(new Query(session, randomUUID()), binding.saved());
            });
        }
    }

    @Test
    void firstSaveResolvesDraftToExactVersion() {
        ContractFixture fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var editor = new Editor(fixture.drafts(), fixture.commands(), fixture.queries());
        var mark = new DraftMark(new DraftId(randomUUID()), 1);
        var edit = new AssetEdit(Kind.CHARACTER, null, null, "检票员",
                new TextContent("检票时佩戴铜质胸章", "", ""), List.of(), null, "人物小传", "首稿");

        var result = editor.saveFirstVersion(session, mark, edit).toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        assertEquals(edit.content(), result.value().content());
        assertEquals("人物小传", result.value().info().sourceNote());
        assertEquals("首稿", result.value().info().changeNote());
    }
}
