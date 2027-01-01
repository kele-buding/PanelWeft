package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;

/** Mutable editor model for a SCRIPT asset. Only touched on the UI thread. */
public final class ScriptEditState {
    private DraftId draftId;
    private long sequence;
    private AssetId assetId;
    private Ref base;
    private Long baseLinkRevision;
    private String name = "";
    private String plot = "";
    private String action = "";
    private String dialogue = "";
    private SourceSelection source = SourceSelection.none();
    private boolean sourceVerified;
    private final List<LinkSlot> references = new ArrayList<>();
    private String sourceNote = "";
    private String changeNote = "";
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem pendingProblem;
    private boolean baseChanged;
    private boolean readOnly;
    private boolean loaded;
    private long versionNumber;
    private long currentVersionNumber;
    private long versionCount;

    public DraftId draftId() { return draftId; }
    public void draftId(DraftId value) { this.draftId = value; }
    public long sequence() { return sequence; }
    public void sequence(long value) { this.sequence = value; }
    public AssetId assetId() { return assetId; }
    public void assetId(AssetId value) { this.assetId = value; }
    public Ref base() { return base; }
    public void base(Ref value) { this.base = value; }
    public Long baseLinkRevision() { return baseLinkRevision; }
    public void baseLinkRevision(Long value) { this.baseLinkRevision = value; }
    public String name() { return name; }
    public void name(String value) { this.name = value == null ? "" : value; }
    public String plot() { return plot; }
    public void plot(String value) { this.plot = value == null ? "" : value; }
    public String action() { return action; }
    public void action(String value) { this.action = value == null ? "" : value; }
    public String dialogue() { return dialogue; }
    public void dialogue(String value) { this.dialogue = value == null ? "" : value; }
    public SourceSelection source() { return source; }
    public void source(SourceSelection value) { this.source = value == null ? SourceSelection.none() : value; }
    public boolean sourceVerified() { return sourceVerified; }
    public void sourceVerified(boolean value) { this.sourceVerified = value; }
    public List<LinkSlot> references() { return references; }
    public String sourceNote() { return sourceNote; }
    public void sourceNote(String value) { this.sourceNote = value == null ? "" : value; }
    public String changeNote() { return changeNote; }
    public void changeNote(String value) { this.changeNote = value == null ? "" : value; }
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
}
