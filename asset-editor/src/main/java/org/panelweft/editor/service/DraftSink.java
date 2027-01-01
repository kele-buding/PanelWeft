package org.panelweft.editor.service;

import java.util.concurrent.CompletionStage;
import org.panelweft.api.DraftId;
import org.panelweft.api.DraftMark;
import org.panelweft.api.Edit;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.editor.model.DraftRebase;
import org.panelweft.editor.model.DraftReconcile;
import org.panelweft.editor.model.SaveAttempt;

/**
 * The draft-channel operations SaveCoordinator needs. DraftCoordinator is the usual single
 * channel; editors with separate order/content drafts (shots) route these calls to the
 * channel owning the submitted mark.
 */
public interface DraftSink {
    DraftId draftId();
    long sequence();
    boolean dirty();
    boolean conflict();
    Problem lastProblem();
    DraftMark markNewEdit(Edit snapshot);
    void saveStarted();
    void onSaveTerminal(SaveAttempt attempt, Result<Receipt> result);
    void onSaveUnknown(SaveAttempt attempt);
    CompletionStage<DraftRebase> rebindAfterSave(DraftMark submitted, Edit rebound);
    CompletionStage<DraftReconcile> reconcileAfterSave(DraftMark submitted, Receipt receipt, Edit expected);
}
