package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.panelweft.api.AssetId;
import org.panelweft.api.ChapterEntry;
import org.panelweft.api.DraftId;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;

/** Mutable editor model for a novel's chapter order, text and whole-book draft. */
public final class NovelEditState {
    private DraftId draftId;
    private long sequence;
    private boolean firstImport;
    private String name = "";
    private String source;
    private Ref baseN;
    private Ref currentNovel;
    private AssetId assetId;
    private String sourceNote = "";
    private String changeNote = "";
    private List<ChapterDraft> chapters = new ArrayList<>();
    private List<ChapterEntry> lockedEntries = List.of();
    private Set<AssetId> removed = new LinkedHashSet<>();
    private DraftId selectedLocal;
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem pendingProblem;
    private boolean baseChanged;
    private boolean readOnly;
    private boolean loaded;
    private long versionNumber;
    private long currentVersionNumber;
    private long versionCount;
    private Ref savedRef;
    private boolean unchanged;

    public DraftId draftId() { return draftId; }
    public void draftId(DraftId value) { this.draftId = value; }
    public long sequence() { return sequence; }
    public void sequence(long value) { this.sequence = value; }
    public boolean firstImport() { return firstImport; }
    public void firstImport(boolean value) { this.firstImport = value; }
    public String name() { return name; }
    public void name(String value) { this.name = value == null ? "" : value; }
    public String source() { return source; }
    public void source(String value) { this.source = value; }
    public Ref baseN() { return baseN; }
    public void baseN(Ref value) { this.baseN = value; }
    public Ref currentNovel() { return currentNovel; }
    public void currentNovel(Ref value) { this.currentNovel = value; }
    public AssetId assetId() { return assetId; }
    public void assetId(AssetId value) { this.assetId = value; }
    public String sourceNote() { return sourceNote; }
    public void sourceNote(String value) { this.sourceNote = value == null ? "" : value; }
    public String changeNote() { return changeNote; }
    public void changeNote(String value) { this.changeNote = value == null ? "" : value; }
    public List<ChapterDraft> chapters() { return chapters; }
    public void chapters(List<ChapterDraft> value) { this.chapters = new ArrayList<>(value); }
    public List<ChapterEntry> lockedEntries() { return lockedEntries; }
    public void lockedEntries(List<ChapterEntry> value) { this.lockedEntries = List.copyOf(value); }
    public Set<AssetId> removed() { return removed; }
    public void removed(Set<AssetId> value) { this.removed = new LinkedHashSet<>(value); }
    public DraftId selectedLocal() { return selectedLocal; }
    public void selectedLocal(DraftId value) { this.selectedLocal = value; }
    public SaveStatus saveStatus() { return saveStatus; }
    public void saveStatus(SaveStatus value) { this.saveStatus = value; }
    public Problem pendingProblem() { return pendingProblem; }
    public void pendingProblem(Problem value) { this.pendingProblem = value; }
    public boolean baseChanged() { return baseChanged; }
    public void baseChanged(boolean value) { this.baseChanged = value; }
    public boolean readOnly() { return readOnly; }
    public void readOnly(boolean value) { this.readOnly = value; }
    public boolean loaded() { return loaded; }
    public void loaded(boolean value) { this.loaded = value; }
    public long versionNumber() { return versionNumber; }
    public void versionNumber(long value) { this.versionNumber = value; }
    public long currentVersionNumber() { return currentVersionNumber; }
    public void currentVersionNumber(long value) { this.currentVersionNumber = value; }
    public long versionCount() { return versionCount; }
    public void versionCount(long value) { this.versionCount = value; }
    public Ref savedRef() { return savedRef; }
    public void savedRef(Ref value) { this.savedRef = value; }
    public boolean unchanged() { return unchanged; }
    public void unchanged(boolean value) { this.unchanged = value; }

    public int indexOf(DraftId local) {
        if (local == null) return -1;
        for (int i = 0; i < chapters.size(); i++) {
            if (chapters.get(i).local().equals(local)) return i;
        }
        return -1;
    }

    public ChapterDraft chapter(DraftId local) {
        int index = indexOf(local);
        return index < 0 ? null : chapters.get(index);
    }

    public void replaceChapter(ChapterDraft chapter) {
        int index = indexOf(chapter.local());
        if (index >= 0) chapters.set(index, chapter);
    }

    public ChapterDraft selectedChapter() {
        return chapter(selectedLocal);
    }
}
