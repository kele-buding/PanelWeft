package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Link;
import org.panelweft.api.PreparedImage;
import org.panelweft.api.Problem;
import org.panelweft.api.Receipt;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;

/** Mutable model for an appended hand-edited frame (F04-A5). */
public final class HandEditState {
    private DraftId draftId;
    private long sequence;
    private Ref base;
    private Long baseLinkRevision;
    private AssetId targetFrame;
    private String name = "";
    private String sourceNote = "";
    private String changeNote = "";
    private ResourceId contentResource;
    private PreparedImage prepared;
    private boolean preparationReleased;
    private boolean formatConfirmed;
    private boolean baseLoaded;
    private final List<Link> inputs = new ArrayList<>();
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem pendingProblem;
    private SaveStatus draftStatus;
    private Ref savedRef;
    private Receipt lastReceipt;
    private boolean unchanged;
    private boolean baseChanged;
    private long versionNumber;
    private long currentVersionNumber;
    private long versionCount;
    private ImageInfo preparedInfo;

    public DraftId draftId() { return draftId; }
    public void draftId(DraftId value) { this.draftId = value; }
    public long sequence() { return sequence; }
    public void sequence(long value) { this.sequence = value; }
    public Ref base() { return base; }
    public void base(Ref value) { this.base = value; }
    public Long baseLinkRevision() { return baseLinkRevision; }
    public void baseLinkRevision(Long value) { this.baseLinkRevision = value; }
    public AssetId targetFrame() { return targetFrame; }
    public void targetFrame(AssetId value) { this.targetFrame = value; }
    public String name() { return name; }
    public void name(String value) { this.name = value == null ? "" : value; }
    public String sourceNote() { return sourceNote; }
    public void sourceNote(String value) { this.sourceNote = value == null ? "" : value; }
    public String changeNote() { return changeNote; }
    public void changeNote(String value) { this.changeNote = value == null ? "" : value; }
    public ResourceId contentResource() { return contentResource; }
    public void contentResource(ResourceId value) { this.contentResource = value; }
    public PreparedImage prepared() { return prepared; }
    public void prepared(PreparedImage value) { this.prepared = value; }
    public boolean preparationReleased() { return preparationReleased; }
    public void preparationReleased(boolean value) { this.preparationReleased = value; }
    public boolean formatConfirmed() { return formatConfirmed; }
    public void formatConfirmed(boolean value) { this.formatConfirmed = value; }
    public boolean baseLoaded() { return baseLoaded; }
    public void baseLoaded(boolean value) { this.baseLoaded = value; }
    public List<Link> inputs() { return inputs; }
    public SaveStatus saveStatus() { return saveStatus; }
    public void saveStatus(SaveStatus value) { this.saveStatus = value; }
    public Problem pendingProblem() { return pendingProblem; }
    public void pendingProblem(Problem value) { this.pendingProblem = value; }
    public SaveStatus draftStatus() { return draftStatus; }
    public void draftStatus(SaveStatus value) { this.draftStatus = value; }
    public Ref savedRef() { return savedRef; }
    public void savedRef(Ref value) { this.savedRef = value; }
    public Receipt lastReceipt() { return lastReceipt; }
    public void lastReceipt(Receipt value) { this.lastReceipt = value; }
    public boolean unchanged() { return unchanged; }
    public void unchanged(boolean value) { this.unchanged = value; }
    public boolean baseChanged() { return baseChanged; }
    public void baseChanged(boolean value) { this.baseChanged = value; }
    public long versionNumber() { return versionNumber; }
    public void versionNumber(long value) { this.versionNumber = value; }
    public long currentVersionNumber() { return currentVersionNumber; }
    public void currentVersionNumber(long value) { this.currentVersionNumber = value; }
    public long versionCount() { return versionCount; }
    public void versionCount(long value) { this.versionCount = value; }
    public ImageInfo preparedInfo() { return preparedInfo; }
    public void preparedInfo(ImageInfo value) { this.preparedInfo = value; }
}
