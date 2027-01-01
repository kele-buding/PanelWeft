package org.panelweft.editor.model;

import java.util.ArrayList;
import java.util.List;
import org.panelweft.api.AssetId;
import org.panelweft.api.DraftId;
import org.panelweft.api.Problem;
import org.panelweft.api.Ref;
import org.panelweft.api.Removal;

/** Mutable editor model for the project's unique SHOTS order and selected shot content. */
public final class ShotEditState {
    private DraftId orderDraftId;
    private long orderSequence;
    private long orderRevision;
    private List<ShotRow> rows = new ArrayList<>();
    private Ref filterScript;
    private ShotFilterMatch filterMatch;
    private boolean filterLoading;
    private Problem filterProblem;
    private DraftId selectedLocal;
    private final List<Removal> pendingRemovals = new ArrayList<>();
    private SaveStatus saveStatus = SaveStatus.CLEAN;
    private Problem pendingProblem;
    private boolean loaded;
    private boolean readOnly;
    private boolean stale;
    private long versionNumber;
    private long versionCount;

    public DraftId orderDraftId() { return orderDraftId; }
    public void orderDraftId(DraftId value) { this.orderDraftId = value; }
    public long orderSequence() { return orderSequence; }
    public void orderSequence(long value) { this.orderSequence = value; }
    public long orderRevision() { return orderRevision; }
    public void orderRevision(long value) { this.orderRevision = value; }
    public List<ShotRow> rows() { return rows; }
    public void rows(List<ShotRow> value) { this.rows = new ArrayList<>(value); }
    public Ref filterScript() { return filterScript; }
    public void filterScript(Ref value) { this.filterScript = value; }
    public ShotFilterMatch filterMatch() { return filterMatch; }
    public void filterMatch(ShotFilterMatch value) { this.filterMatch = value; }
    public boolean filterLoading() { return filterLoading; }
    public void filterLoading(boolean value) { this.filterLoading = value; }
    public Problem filterProblem() { return filterProblem; }
    public void filterProblem(Problem value) { this.filterProblem = value; }
    public DraftId selectedLocal() { return selectedLocal; }
    public void selectedLocal(DraftId value) { this.selectedLocal = value; }
    public List<Removal> pendingRemovals() { return pendingRemovals; }
    public SaveStatus saveStatus() { return saveStatus; }
    public void saveStatus(SaveStatus value) { this.saveStatus = value; }
    public Problem pendingProblem() { return pendingProblem; }
    public void pendingProblem(Problem value) { this.pendingProblem = value; }
    public boolean loaded() { return loaded; }
    public void loaded(boolean value) { this.loaded = value; }
    public boolean readOnly() { return readOnly; }
    public void readOnly(boolean value) { this.readOnly = value; }
    public boolean stale() { return stale; }
    public void stale(boolean value) { this.stale = value; }
    public long versionNumber() { return versionNumber; }
    public void versionNumber(long value) { this.versionNumber = value; }
    public long versionCount() { return versionCount; }
    public void versionCount(long value) { this.versionCount = value; }

    public boolean filterActive() {
        return filterScript != null;
    }

    public int indexOf(DraftId local) {
        if (local == null) return -1;
        for (int i = 0; i < rows.size(); i++) {
            if (rows.get(i).local().equals(local)) return i;
        }
        return -1;
    }

    public ShotRow row(DraftId local) {
        int index = indexOf(local);
        return index < 0 ? null : rows.get(index);
    }

    public void replaceRow(ShotRow row) {
        int index = indexOf(row.local());
        if (index >= 0) rows.set(index, row);
    }

    public ShotRow selectedRow() {
        return row(selectedLocal);
    }

    /** Rows currently visible in the read-only filtered view, in global relative order. */
    public List<ShotRow> visibleRows() {
        if (!filterActive()) return List.copyOf(rows);
        ShotFilterMatch match = filterMatch;
        if (match == null || !match.valid()) return List.of();
        var visible = new ArrayList<ShotRow>();
        for (AssetId asset : match.matches()) {
            for (ShotRow row : rows) {
                if (asset.equals(row.assetId())) {
                    visible.add(row);
                    break;
                }
            }
        }
        return visible;
    }
}
