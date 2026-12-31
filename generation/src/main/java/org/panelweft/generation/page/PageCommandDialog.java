package org.panelweft.generation.page;

import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.WindowEvent;
import org.panelweft.api.OperationId;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.ui.Ui;

/** Owned by the workbench so its ThemeManager styles the dialog and all child popups. */
abstract class PageCommandDialog {
    final VBox fields = new VBox(10);
    final Label status = Ui.label("", "muted");
    final Button submit;
    final PageCommandDelivery delivery;
    private final Dialog<Void> dialog = new Dialog<>();
    private final Button close;
    private final String confirmText;
    private boolean busy;
    private boolean writing;
    boolean unstaged;

    PageCommandDialog(Node owner, String title, String confirmText, String id, PageCommandDelivery delivery) {
        this.delivery = delivery;
        this.confirmText = confirmText;
        dialog.initOwner(owner.getScene().getWindow());
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle(title);
        dialog.setResizable(true);
        dialog.setResultConverter(button -> null);
        var pane = dialog.getDialogPane();
        var confirm = new ButtonType(confirmText);
        pane.getButtonTypes().setAll(ButtonType.CANCEL, confirm);
        close = (Button) pane.lookupButton(ButtonType.CANCEL);
        close.setText("关闭");
        submit = (Button) pane.lookupButton(confirm);
        submit.getStyleClass().add("primary");
        // ButtonBar otherwise sizes itself only for the shorter initial labels on macOS.
        submit.setMinWidth(104);
        submit.setPrefWidth(104);
        close.setMinWidth(96);
        close.setPrefWidth(96);
        submit.setId(id);
        submit.setDisable(true);
        submit.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            event.consume();
            if (!busy) submit();
        });
        dialog.setOnCloseRequest(event -> {
            if (writing || !delivery.pending() && (busy || unstaged
                    && !confirm("关闭前确认", "离开会丢失本次尚未暂存的选择，已暂存的草稿将保留。"))) {
                event.consume();
            }
        });
        status.setWrapText(true);
        status.setMinWidth(0);
        status.setMinHeight(javafx.scene.layout.Region.USE_PREF_SIZE);
        status.setId("page-operation-status");
        var scroll = new ScrollPane(fields);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(466);
        scroll.setPrefViewportHeight(330);
        var body = new VBox(8, scroll, status);
        VBox.setVgrow(scroll, javafx.scene.layout.Priority.ALWAYS);
        pane.setContent(body);
    }

    final void open(Runnable load) {
        dialog.setOnShown(event -> {
            // Funnel the window manager's close through the same guard as Escape and Cancel.
            dialog.getDialogPane().getScene().getWindow().addEventFilter(WindowEvent.WINDOW_CLOSE_REQUEST, e -> {
                e.consume();
                dialog.close();
            });
            load.run();
        });
        dialog.showAndWait();
    }

    final boolean confirm(String title, String message) {
        return Ui.confirmation(dialog.getDialogPane().getScene().getWindow(), title, message)
                .showAndWait().filter(ButtonType.YES::equals).isPresent();
    }

    abstract CompletionStage<Result<Receipt>> write(OperationId id);

    abstract boolean ready();

    void failed(Result<?> result) {}

    private void submit() {
        if (delivery.displayed()) {
            acknowledgeFailure();
            return;
        }
        boolean lookup = delivery.pending();
        busy = true;
        writing = !lookup;
        status.setText(lookup ? "正在核对原提交，可稍后核对…" : "正在提交，请稍候…");
        refresh();
        var reply = lookup ? delivery.lookup() : write(new OperationId(UUID.randomUUID()));
        reply.whenCompleteAsync((result, failure) -> {
            if (!dialog.isShowing()) return;
            busy = writing = false;
            // Validation or another editor may have prevented admission. No key was issued.
            if (!delivery.pending()) {
                status.setText(result == null ? "提交未发出，请重试。" : result.problem().message());
                if (result != null) failed(result);
                refresh();
                return;
            }
            var outcome = failure == null && result != null ? delivery.accept(result, lookup)
                    : PageResults.<Receipt>unknown("回执未确认");
            if (outcome.status() == Status.UNKNOWN) {
                status.setText("结果未确认，请勿重复提交。也可稍后在页签核对。");
            } else if (outcome.status() == Status.OK) {
                unstaged = false;
                dialog.close();
                return;
            } else {
                status.setText(outcome.problem().message());
                failed(outcome);
                acknowledgeFailure();
            }
            refresh();
        }, Platform::runLater);
    }

    private void acknowledgeFailure() {
        busy = true;
        delivery.acknowledge().whenCompleteAsync((ok, error) -> {
            if (!dialog.isShowing()) return;
            busy = false;
            if (Boolean.TRUE.equals(ok)) delivery.clear();
            else status.setText(delivery.terminal().problem().message() + " 交付确认失败，请重试确认。");
            refresh();
        }, Platform::runLater);
        refresh();
    }

    final void refresh() {
        boolean later = delivery.pending() && !writing;
        close.setDisable(busy && !later);
        close.setText(later ? "稍后核对" : "关闭");
        fields.setDisable(busy || delivery.pending());
        submit.setDisable(busy || !delivery.pending() && !ready());
        submit.setText(delivery.displayed() ? "重试确认" : later ? "核对原提交" : confirmText);
    }

    final <T> void run(String message, CompletionStage<Result<T>> action, Consumer<T> done) {
        busy = true;
        status.setText(message);
        refresh();
        action.whenCompleteAsync((result, error) -> {
            if (!dialog.isShowing()) return;
            busy = false;
            if (error != null || result == null) {
                status.setText("操作未完成，请重试。");
            } else if (result.status() == Status.OK) {
                status.setText("");
                done.accept(result.value());
            } else {
                status.setText(result.problem().message());
                failed(result);
            }
            refresh();
        }, Platform::runLater);
    }
}
