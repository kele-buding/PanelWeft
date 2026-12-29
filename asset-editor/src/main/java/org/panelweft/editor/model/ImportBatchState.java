package org.panelweft.editor.model;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.panelweft.api.Kind;

/** One batch fixes one kind and one batch UUID; rows keep the frozen selection order. */
public final class ImportBatchState {
    private final UUID batchId = UUID.randomUUID();
    private final Kind kind;
    private final List<ImportItemState> items;
    private boolean cancelRequested;
    private boolean running;

    public ImportBatchState(Kind kind, List<ImportItemState> items) {
        if (kind != Kind.IMAGE && kind != Kind.FRAME) throw new IllegalArgumentException("仅支持 IMAGE 或 FRAME");
        this.kind = kind;
        this.items = List.copyOf(items);
        if (this.items.isEmpty()) throw new IllegalArgumentException("至少需要一个文件");
    }

    public UUID batchId() { return batchId; }
    public Kind kind() { return kind; }
    public List<ImportItemState> items() { return items; }
    public boolean cancelRequested() { return cancelRequested; }
    public void cancelRequested(boolean value) { this.cancelRequested = value; }
    public boolean running() { return running; }
    public void running(boolean value) { this.running = value; }

    public int total() { return items.size(); }

    public int count(ImportPhase phase) {
        return (int) items.stream().filter(item -> item.phase() == phase).count();
    }

    public int successCount() { return count(ImportPhase.SUCCESS); }

    /** Failed plus explicitly abandoned items (both count as unfinished failures). */
    public int failureCount() {
        return (int) items.stream().filter(item -> item.phase() == ImportPhase.FAILED).count();
    }

    public int pendingCount() { return count(ImportPhase.UNKNOWN); }

    public int notStartedCount() {
        return count(ImportPhase.WAITING) + count(ImportPhase.NOT_STARTED);
    }

    public int processedCount() {
        return (int) items.stream().filter(item -> item.phase() == ImportPhase.SUCCESS
                || item.phase() == ImportPhase.FAILED || item.phase() == ImportPhase.UNKNOWN).count();
    }

    public boolean active() {
        return items.stream().anyMatch(item -> item.phase() == ImportPhase.PREPARING
                || item.phase() == ImportPhase.SUBMITTING
                || item.awaitingDecision() || item.releasing());
    }

    /** Serial execution can be over while a row still needs its original key or preparation. */
    public String leaveBlockReason() {
        int unknown = pendingCount();
        if (unknown > 0) return "上一批导入仍有 " + unknown + " 项结果待核对，请先核对后再离开或开始新的导入。";
        if (items.stream().anyMatch(item -> item.releaseProblem() != null)) {
            return "准备资源释放失败，请在对应行重试释放。";
        }
        if (items.stream().anyMatch(item -> item.pendingDelivery() != null && !item.acknowledging())) {
            return "导入结果确认交付失败，请在对应行重试确认交付。";
        }
        if (items.stream().anyMatch(ImportItemState::releasing)) return "正在释放准备资源，请稍候。";
        if (items.stream().anyMatch(ImportItemState::acknowledging)) return "正在确认导入结果交付，请稍候。";
        if (items.stream().anyMatch(ImportItemState::awaitingDecision)) {
            return "请先确认或放弃待确认项。可先取消剩余导入。";
        }
        if (running || active() || count(ImportPhase.WAITING) > 0) {
            return "正在导入图片，请等待完成或取消剩余导入。";
        }
        return null;
    }

    /** True once the batch has stopped and no row is waiting/planned/preparing/submitting. */
    public boolean summaryBalanced() {
        if (running || active() || count(ImportPhase.WAITING) > 0) return false;
        return successCount() + failureCount() + pendingCount() + count(ImportPhase.NOT_STARTED) == total();
    }

    public String summary() {
        return "成功 " + successCount() + "，失败 " + failureCount() + "，待核对 " + pendingCount()
                + "，未开始 " + notStartedCount() + " / 共 " + total();
    }
}
