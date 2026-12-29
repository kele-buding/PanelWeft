package org.panelweft.editor.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import org.panelweft.api.Action;
import org.panelweft.api.AssetId;
import org.panelweft.api.Binding;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.NovelEdit;
import org.panelweft.api.Receipt;
import org.panelweft.editor.model.SaveAttempt;

/** SAVE_NOVEL binds the root even for a no-op. Only new or changed chapters get a binding. */
record NovelBindings(Binding root, Map<DraftId, Binding> chapters) {
    static NovelBindings validate(Receipt receipt, SaveAttempt attempt) {
        if (attempt.action() != Action.SAVE_NOVEL || !attempt.key().equals(receipt.key())) throw mismatch();
        var members = new HashMap<DraftId, Binding>();
        var assets = new HashSet<AssetId>();
        for (Binding item : receipt.versions()) {
            if (item.local() == null || members.put(item.local(), item) != null
                    || !assets.add(item.saved().asset())) throw mismatch();
        }
        DraftId draft = attempt.submitted().draft();
        Binding root = members.remove(draft);
        if (root == null || !receipt.changed() && !members.isEmpty()) throw mismatch();
        // Restart recovery has only the DraftMark. The editor verifies against the exact saved book.
        if (attempt.snapshot() != null) {
            if (!(attempt.snapshot() instanceof NovelEdit book)) throw mismatch();
            if (book.base() == null) {
                if (!receipt.changed() || root.versionNumber() != 1) throw mismatch();
            } else if (!book.base().asset().equals(root.saved().asset())
                    || receipt.changed() == book.base().equals(root.saved())) {
                throw mismatch();
            }
            var submitted = new HashSet<DraftId>();
            for (var chapter : book.chapters()) {
                if (draft.equals(chapter.local()) || !submitted.add(chapter.local())) throw mismatch();
                Binding binding = members.get(chapter.local());
                if (chapter.base() == null) {
                    if (binding == null || binding.versionNumber() != 1) throw mismatch();
                } else if (binding != null && !chapter.base().asset().equals(binding.saved().asset())) {
                    throw mismatch();
                }
            }
            if (!submitted.containsAll(members.keySet())) throw mismatch();
        }
        return new NovelBindings(root, Map.copyOf(members));
    }

    static EditorApplyException mismatch() {
        return new EditorApplyException(EditorResults.problem(Code.PENDING,
                "原文回执与整书或章节身份不符，请核对原操作", null));
    }
}
