package org.panelweft.editor;

import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Query;
import org.panelweft.api.Status;
import org.panelweft.editor.app.NewDraftIntentCache;
import org.panelweft.editor.service.EditorResults;
import org.panelweft.editor.service.NewDraftOpener;
import org.panelweft.editor.support.EditorTestKit;
import org.panelweft.editor.support.FailingPutDrafts;
import org.panelweft.editor.support.ManualUiScheduler;
import org.panelweft.editor.support.RecordingWorkbench;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.editor.ui.contribution.EditorTabProvider;
import org.panelweft.testing.InMemoryContractFixture;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

import static org.junit.jupiter.api.Assertions.*;

class NewDraftOpenerTest {
    @Test
    void openSettingsStagesSequenceZeroDraftBeforeOpeningEditLocation() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var opener = new NewDraftOpener(fixture.drafts(), workbench, intents);
        var result = opener.openSettings(session, Kind.CHARACTER).toCompletableFuture().join();
        assertEquals(Status.OK, result.status());
        DraftId draft = result.value();

        // The workbench route check reads DraftService before accepting EDIT, so the draft exists first.
        var stored = fixture.drafts().read(new Query(session, UUID.randomUUID()), draft)
                .toCompletableFuture().join().value();
        assertTrue(stored.isPresent());
        assertEquals(0, stored.get().head().sequence());
        assertEquals(Kind.CHARACTER, ((AssetEdit) stored.get().edit()).kind());
        assertEquals("", ((AssetEdit) stored.get().edit()).name());
        assertEquals(Optional.of(Kind.CHARACTER), intents.peek(draft));

        assertEquals(1, workbench.opened.size());
        Location target = workbench.opened.getFirst();
        assertEquals(View.EDIT, target.view());
        assertEquals(session, target.session());
        assertEquals(draft, target.draft());
        assertNull(target.asset());

        // The EDIT tab consumes the same intent and keeps the same draft id.
        var provider = new EditorTabProvider(EditorTestKit.services(fixture), workbench, intents,
                new ManualUiScheduler());
        var tab = (EditTab) provider.create(target);
        assertEquals(draft, tab.controller().draftId());
        assertEquals(Kind.CHARACTER, tab.controller().kind());
        assertEquals(Optional.empty(), intents.peek(draft));
        tab.close();
    }

    @Test
    void failedDraftStageDoesNotOpenAndForgetsIntent() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        var intents = new NewDraftIntentCache();
        var failing = new FailingPutDrafts(fixture.drafts());
        var opener = new NewDraftOpener(failing, workbench, intents);
        var result = opener.openSettings(session, Kind.PROP).toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.PERSISTENCE_ERROR, result.problem().code());
        assertEquals(1, failing.putCalls);
        assertTrue(workbench.opened.isEmpty());
        assertTrue(intents.isEmpty());
    }

    @Test
    void failedOpenCleansStagedDraftAndIntent() {
        var fixture = new InMemoryContractFixture();
        var session = fixture.reset();
        var workbench = new RecordingWorkbench();
        workbench.openResult = EditorResults.failed(Code.STATE_CONFLICT);
        var intents = new NewDraftIntentCache();
        var opener = new NewDraftOpener(fixture.drafts(), workbench, intents);
        var result = opener.openSettings(session, Kind.SCENE).toCompletableFuture().join();
        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.STATE_CONFLICT, result.problem().code());
        assertEquals(1, workbench.opened.size());
        assertTrue(intents.peek(workbench.opened.getFirst().draft()).isEmpty());
        // The empty staged draft is discarded again.
        assertTrue(fixture.drafts().read(new Query(session, UUID.randomUUID()),
                workbench.opened.getFirst().draft()).toCompletableFuture().join().value().isEmpty());
    }
}
