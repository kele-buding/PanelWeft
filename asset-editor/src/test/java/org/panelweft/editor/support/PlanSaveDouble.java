package org.panelweft.editor.support;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetCommandService;
import org.panelweft.api.AssetEdit;
import org.panelweft.api.Code;
import org.panelweft.api.ImportImage;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.PageEdit;
import org.panelweft.api.Query;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.Swap;
import org.panelweft.api.Write;
import org.panelweft.editor.service.EditorResults;

/**
 * Wraps the fixture's AssetCommandService so a successful stepped save advances the
 * PlanFlowDouble step in the same "transaction" (Core does this in its writer). It can
 * also drop the reply of the next save after committing, or answer a definite failure.
 */
public final class PlanSaveDouble implements AssetCommandService {
    private final AssetCommandService delegate;
    private final PlanFlowDouble plan;
    private final Map<OpKey, Receipt> receipts = new LinkedHashMap<>();
    private final Deque<Code> failNext = new ArrayDeque<>();
    private boolean loseNextReply;
    public int saveCalls;
    public final List<Write> saveWrites = new ArrayList<>();

    public PlanSaveDouble(AssetCommandService delegate, PlanFlowDouble plan) {
        this.delegate = delegate;
        this.plan = plan;
    }

    public void failNextSave(Code code) { failNext.add(code); }

    public void loseNextSaveReply() { loseNextReply = true; }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        saveCalls++;
        saveWrites.add(write);
        if (!failNext.isEmpty()) {
            Code code = failNext.poll();
            return EditorResults.completed(EditorResults.failed(code, code.name()));
        }
        boolean lose = loseNextReply;
        loseNextReply = false;
        // The shared fixture does not accept Write.step; this double records the real step
        // and advances the PlanFlowDouble itself, mirroring Core's transactional writer.
        Write delegated = write.step() == null ? write
                : new Write(write.session(), write.id(), write.confirmed(), write.submitted(), null);
        return delegate.save(delegated, edit).thenApply(result -> {
            if (result.status() == Status.OK) {
                Receipt receipt = result.value();
                receipts.put(receipt.key(), receipt);
                if (write.step() != null && !receipt.versions().isEmpty()) {
                    plan.completeStep(write.step(), receipt.versions().getFirst().saved());
                }
                if (lose) {
                    return new Result<Receipt>(Status.UNKNOWN, null,
                            EditorResults.problem(Code.PENDING, "保存结果待核对", null));
                }
            }
            return result;
        });
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        Receipt stored = receipts.get(original);
        if (stored != null) {
            return EditorResults.completed(EditorResults.ok(new Lookup(original, EditorResults.ok(stored))));
        }
        Result<Receipt> feedback = plan.receipts.get(original);
        if (feedback != null) {
            return EditorResults.completed(EditorResults.ok(new Lookup(original, feedback)));
        }
        return delegate.receipt(query, original);
    }

    @Override
    public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return delegate.importImage(write, image);
    }

    @Override
    public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
        return delegate.savePage(write, page);
    }

    @Override
    public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
        return delegate.replaceSlots(write, change);
    }
}
