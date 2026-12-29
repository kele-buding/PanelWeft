package org.panelweft.editor.model;

import java.util.Objects;
import org.panelweft.api.Ref;

/**
 * Exact source selection of a script: none, a whole novel version, or one chapter of a
 * specific novel version. The chapter index is the zero-based position in that novel version.
 */
public record SourceSelection(Mode mode, Ref novelRef, Ref chapterRef, Integer chapterIndex,
                              String novelName, String chapterTitle) {
    public enum Mode { NONE, WHOLE_NOVEL, CHAPTER }

    public SourceSelection {
        Objects.requireNonNull(mode, "mode");
        if (mode == Mode.WHOLE_NOVEL && novelRef == null) {
            throw new IllegalArgumentException("whole novel source requires a novel ref");
        }
        if (mode == Mode.CHAPTER && (novelRef == null || chapterRef == null || chapterIndex == null
                || chapterIndex < 0)) {
            throw new IllegalArgumentException("chapter source requires novel, chapter and index");
        }
        novelName = novelName == null ? "" : novelName;
        chapterTitle = chapterTitle == null ? "" : chapterTitle;
    }

    public static SourceSelection none() {
        return new SourceSelection(Mode.NONE, null, null, null, "", "");
    }

    public static SourceSelection whole(Ref novelRef, String novelName) {
        return new SourceSelection(Mode.WHOLE_NOVEL, novelRef, null, null, novelName, "");
    }

    public static SourceSelection chapter(Ref novelRef, Ref chapterRef, int chapterIndex,
                                          String novelName, String chapterTitle) {
        return new SourceSelection(Mode.CHAPTER, novelRef, chapterRef, chapterIndex, novelName, chapterTitle);
    }

    public boolean isNone() { return mode == Mode.NONE; }
}
