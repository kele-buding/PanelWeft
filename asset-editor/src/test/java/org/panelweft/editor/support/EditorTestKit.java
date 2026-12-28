package org.panelweft.editor.support;

import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.BooleanSupplier;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Kind;
import org.panelweft.api.OperationId;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.TextContent;
import org.panelweft.api.Write;
import org.panelweft.editor.app.EditorServices;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.editor.service.SettingsEditorController;
import org.panelweft.testing.ContractFixture;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Shared wiring helpers for module A tests. */
public final class EditorTestKit {
    private EditorTestKit() { }

    public static EditorServices services(ContractFixture fixture) {
        return services(fixture, fixture.commands());
    }

    public static EditorServices services(ContractFixture fixture, AssetCommandService commands) {
        return new EditorServices(fixture.projects(), fixture.queries(), commands, fixture.structures(),
                fixture.drafts(), fixture.resources(), fixture.dependencies(), fixture.plans(),
                fixture.tasks(), fixture.events());
    }

    public static SettingsEditorController newSettings(ContractFixture fixture, Session session, Kind kind,
                                                       DraftId draftId, AssetCommandService commands,
                                                       UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        return SettingsEditorController.newDraft(session, kind, draftId, fixture.queries(), fixture.drafts(),
                commands, fixture.projects(), ui, alive, listener);
    }

    public static SettingsEditorController openSettings(ContractFixture fixture, Session session, AssetId assetId,
                                                        Ref exact, AssetCommandService commands,
                                                        UiScheduler ui, BooleanSupplier alive, Runnable listener) {
        return SettingsEditorController.open(session, assetId, exact, fixture.queries(), fixture.drafts(),
                commands, fixture.projects(), ui, alive, listener);
    }

    public static SettingsEditorController openDraft(ContractFixture fixture, Session session, DraftId draftId,
                                                     AssetCommandService commands, UiScheduler ui,
                                                     BooleanSupplier alive, Runnable listener) {
        return SettingsEditorController.openDraft(session, draftId, fixture.queries(), fixture.drafts(),
                commands, fixture.projects(), ui, alive, listener);
    }

    public static SettingsEditorController forRecovery(ContractFixture fixture, Session session, DraftId draftId,
                                                       AssetCommandService commands, UiScheduler ui,
                                                       BooleanSupplier alive, Runnable listener) {
        return SettingsEditorController.forRecovery(session, draftId, fixture.queries(), fixture.drafts(),
                commands, fixture.projects(), ui, alive, listener);
    }

    /** Creates a new text asset through the fixture's draft+save path and returns its first Ref. */
    public static Ref createText(ContractFixture fixture, Session session, Kind kind, String name, String text) {
        return createText(fixture, session, kind, name, text, false);
    }

    /** Creates a text asset, confirming a DUPLICATE_NAME CHECK when asked (case-insensitive fixture names). */
    public static Ref createText(ContractFixture fixture, Session session, Kind kind, String name, String text,
                                 boolean allowDuplicate) {
        DraftId draft = new DraftId(UUID.randomUUID());
        DraftMark mark = new DraftMark(draft, 1);
        AssetEdit edit = new AssetEdit(kind, null, null, name, new TextContent(text, "", ""),
                java.util.List.of(), null, null, null);
        var put = fixture.drafts().put(session, mark, edit).toCompletableFuture().join();
        assertEquals(Status.OK, put.status());
        var saved = fixture.commands().save(new Write(session, new OperationId(UUID.randomUUID()),
                null, mark, null), edit).toCompletableFuture().join();
        if (allowDuplicate && saved.status() == Status.CHECK) {
            var evidence = saved.problem().evidence();
            saved = fixture.commands().save(new Write(session, new OperationId(UUID.randomUUID()),
                    evidence, mark, null), edit).toCompletableFuture().join();
        }
        assertEquals(Status.OK, saved.status());
        return saved.value().versions().getFirst().saved();
    }

    /** Advances an existing text asset to a new version with a fresh draft mark. */
    public static Ref reviseText(ContractFixture fixture, Session session, Ref base, Kind kind,
                                 String name, String text, long baseLinkRevision) {
        return reviseText(fixture, session, base, kind, name, text, baseLinkRevision, null);
    }

    public static Ref reviseText(ContractFixture fixture, Session session, Ref base, Kind kind,
                                 String name, String text, long baseLinkRevision, String sourceNote) {
        DraftId draft = new DraftId(UUID.randomUUID());
        DraftMark mark = new DraftMark(draft, 1);
        AssetEdit edit = new AssetEdit(kind, base, baseLinkRevision, name, new TextContent(text, "", ""),
                java.util.List.of(), null, sourceNote, null);
        var saved = fixture.commands().save(new Write(session, new OperationId(UUID.randomUUID()),
                null, mark, null), edit).toCompletableFuture().join();
        assertEquals(Status.OK, saved.status());
        return saved.value().versions().getFirst().saved();
    }

    public static <T> T join(CompletionStage<Result<T>> stage) {
        return stage.toCompletableFuture().join().value();
    }
}
