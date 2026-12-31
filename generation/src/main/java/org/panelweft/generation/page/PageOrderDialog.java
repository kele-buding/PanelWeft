package org.panelweft.generation.page;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletionStage;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import org.panelweft.api.*;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

/** Each move is a complete staged permutation. A competing order needs an explicit new confirmation. */
final class PageOrderDialog extends PageCommandDialog {
    private final Session session;
    private final PageOrderService service;
    private final AssetQueryService queries;
    private final AssetCommandService commands;
    private final ListView<AssetId> pages = new ListView<>();
    private final Map<AssetId, String> names = new HashMap<>();
    private final Button up = Ui.button("上移", Icon.UP, () -> move(-1));
    private final Button down = Ui.button("下移", Icon.DOWN, () -> move(1));
    private final Button reload = Ui.button("核对页序", Icon.REFRESH, this::reload);
    private final Button restage = new Button("再次暂存");
    private PageOrderEditing editing;
    private boolean conflict;

    static Optional<Receipt> show(Node owner, Session session, PageOrderService service,
                                   AssetQueryService queries, AssetCommandService commands) {
        return show(owner, session, service, queries, commands, null);
    }

    static Optional<Receipt> show(Node owner, Session session, PageOrderService service,
                                   AssetQueryService queries, AssetCommandService commands, DraftId draft) {
        var dialog = new PageOrderDialog(owner, session, service, queries, commands);
        return dialog.open(() -> dialog.load(draft));
    }

    private PageOrderDialog(Node owner, Session session, PageOrderService service,
                            AssetQueryService queries, AssetCommandService commands) {
        super(owner, "调整页序", "保存页序", "order-submit");
        this.session = session;
        this.service = service;
        this.queries = queries;
        this.commands = commands;
        pages.setId("order-list");
        pages.setPrefHeight(238);
        pages.setPlaceholder(Ui.label("项目暂无正式页面", "muted"));
        pages.getSelectionModel().selectedIndexProperty().addListener((p, old, index) -> buttons());
        pages.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(AssetId id, boolean empty) {
                super.updateItem(id, empty);
                int before = empty || editing == null ? -1 : editing.members().indexOf(id);
                String prior = before < 0 || before == getIndex() ? "" : "    · 正式第 " + (before + 1) + " 页";
                setText(empty ? null : (getIndex() + 1) + "    " + names.getOrDefault(id, "页面名称待刷新") + prior);
            }
        });
        up.setId("order-up");
        down.setId("order-down");
        reload.setId("order-reload");
        restage.setId("order-restage");
        restage.setOnAction(e -> confirmOrder());
        fields.getChildren().setAll(Ui.row(6, up, down, Ui.spacer(), reload, restage), pages);
        buttons();
    }

    private void load(DraftId id) {
        if (id != null) {
            run("正在读取页序草稿…", service.restore(session, id), this::loaded);
        } else {
            run("正在查找页序草稿…", service.latestPageOrderDraft(session), head -> {
                if (head.isPresent()) load(head.get().id());
                else run("正在读取页序…", service.open(session), this::loaded);
            });
        }
    }

    private void loaded(PageOrderEditing order) {
        run("正在读取页面名称…", PageBatches.<Summary>collect(session,
                w -> queries.search(w, new Filter(Kind.PAGE, null, Purpose.MANAGE, true)),
                "页面列表读取失败"), summaries -> {
            for (Summary summary : summaries) names.put(summary.id(), summary.name());
            display(order, 0);
            status.setText(order.staged() ? "已恢复暂存页序，请核对后保存。"
                    : order.drafts().dirty() ? "已读取正式页序，请核对本地排列并再次暂存。"
                    : "移动后自动暂存，保存后更新正式页序。");
        });
    }

    private void display(PageOrderEditing order, int select) {
        editing = order;
        pages.getItems().setAll(editing.local());
        if (!editing.local().isEmpty()) {
            pages.getSelectionModel().select(select);
            pages.scrollTo(select);
        }
        buttons();
    }

    private void buttons() {
        int index = pages.getSelectionModel().getSelectedIndex();
        up.setDisable(conflict || index <= 0);
        down.setDisable(conflict || index < 0 || index + 1 >= pages.getItems().size());
        reload.setDisable(editing == null);
        restage.setVisible(editing != null && !conflict && !editing.staged() && editing.drafts().dirty());
        restage.setManaged(restage.isVisible());
    }

    private void move(int shift) {
        int from = pages.getSelectionModel().getSelectedIndex();
        run("正在暂存页序…", service.move(editing, from, from + shift), moved -> {
            display(moved, from + shift);
            status.setText("已暂存页序，关闭后可继续编辑。");
        });
    }

    private void reload() {
        run("正在核对当前页序…", service.reload(editing), current -> {
            boolean membershipChanged = !current.local().containsAll(current.members())
                    || !current.members().containsAll(current.local());
            if (membershipChanged) {
                if (!confirm("页面成员已变化", "原排列不能直接提交。是否载入全部正式页面重新排列？原暂存将在下次移动时更新。")) {
                    conflict = true;
                    buttons();
                    status.setText("本地排列仍保留，请重新核对页面成员。");
                    return;
                }
                current = service.acceptCurrentOrder(current).value();
            }
            conflict = false;
            loaded(current);
        });
    }

    private void confirmOrder() {
        run("正在暂存核对后的页序…", service.reorder(editing, editing.local()), staged -> {
            display(staged, 0);
            status.setText("已按最新基准暂存，请确认保存。");
        });
    }

    @Override boolean ready() {
        return editing != null && !conflict && editing.staged();
    }

    @Override CompletionStage<Result<Receipt>> write(OperationId id, boolean lookup) {
        var answer = lookup ? service.reconcile(editing, id, commands) : service.submit(editing, id);
        return answer.thenApply(result -> result.status() == Status.OK
                ? PageResults.ok(result.value().receipt()) : PageResults.copyFailure(result));
    }

    @Override void failed(Result<?> result) {
        if (result.problem().code() == Code.STRUCTURE_CONFLICT) {
            conflict = true;
            status.setText("正式页序已变化。本地排列仍保留，请先核对页序。");
        }
        buttons();
    }
}
