package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;

/** Mutable editor model for CHARACTER/SCENE/PROP settings. Only touched on the UI thread. */
public final class SettingsEditState {
    private DraftId draftId;
    private long sequence;
    private Kind kind;
    private AssetId assetId;
    private Ref base;
    private Long baseLinkRevision;
    private String name = "";
    private String description = "";
    private String sourceNote = "";
    private String changeNote = "";
    private final List<ReferenceSlot> references = new ArrayList<>();
    private final List<Link> preservedLinks = new ArrayList<>();
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem pendingProblem;
    private boolean baseChanged;
    private boolean readOnly;
    private long versionNumber;
    private long currentVersionNumber;
    private long versionCount;

    public DraftId draftId() { return draftId; }
    public void draftId(DraftId draftId) { this.draftId = draftId; }
    public long sequence() { return sequence; }
    public void sequence(long sequence) { this.sequence = sequence; }
    public Kind kind() { return kind; }
    public void kind(Kind kind) { this.kind = kind; }
    public AssetId assetId() { return assetId; }
    public void assetId(AssetId assetId) { this.assetId = assetId; }
    public Ref base() { return base; }
    public void base(Ref base) { this.base = base; }
    public Long baseLinkRevision() { return baseLinkRevision; }
    public void baseLinkRevision(Long baseLinkRevision) { this.baseLinkRevision = baseLinkRevision; }
    public String name() { return name; }
    public void name(String name) { this.name = name == null ? "" : name; }
    public String description() { return description; }
    public void description(String description) { this.description = description == null ? "" : description; }
    public String sourceNote() { return sourceNote; }
    public void sourceNote(String sourceNote) { this.sourceNote = sourceNote == null ? "" : sourceNote; }
    public String changeNote() { return changeNote; }
    public void changeNote(String changeNote) { this.changeNote = changeNote == null ? "" : changeNote; }
    public List<ReferenceSlot> references() { return references; }
    public List<Link> preservedLinks() { return preservedLinks; }
    public SaveStatus saveStatus() { return saveStatus; }
    public void saveStatus(SaveStatus saveStatus) { this.saveStatus = saveStatus; }
    public Problem pendingProblem() { return pendingProblem; }
    public void pendingProblem(Problem pendingProblem) { this.pendingProblem = pendingProblem; }
    public boolean baseChanged() { return baseChanged; }
    public void baseChanged(boolean baseChanged) { this.baseChanged = baseChanged; }
    public boolean readOnly() { return readOnly; }
    public void readOnly(boolean readOnly) { this.readOnly = readOnly; }
    public long versionNumber() { return versionNumber; }
    public void versionNumber(long versionNumber) { this.versionNumber = versionNumber; }
    public long currentVersionNumber() { return currentVersionNumber; }
    public void currentVersionNumber(long currentVersionNumber) { this.currentVersionNumber = currentVersionNumber; }
    public long versionCount() { return versionCount; }
    public void versionCount(long versionCount) { this.versionCount = versionCount; }
}
