package org.panelweft.generation.page;

import java.util.Optional;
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
    private final Dialog<Receipt> dialog = new Dialog<>();
    private final Button close;
    private final String confirmText;
    private OperationId pending;
    private boolean busy;
    boolean unstaged;

    PageCommandDialog(Node owner, String title, String confirmText, String id) {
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
        submit.setId(id);
        submit.setDisable(true);
        submit.addEventFilter(javafx.event.ActionEvent.ACTION, event -> {
            event.consume();
            boolean lookup = pending != null;
            if (!lookup) pending = new OperationId(UUID.randomUUID());
            run(lookup ? "正在核对原提交…" : "正在提交…", write(pending, lookup), receipt -> {
                pending = null;
                unstaged = false;
                dialog.setResult(receipt);
            });
        });
        dialog.setOnCloseRequest(event -> {
            if (busy || pending != null || unstaged && !confirm("关闭前确认", "离开会丢失本次尚未暂存的选择，已暂存的草稿将保留。")) {
                event.consume();
            }
        });
        status.setWrapText(true);
        status.setMinWidth(0);
        status.setId("page-operation-status");
        var scroll = new ScrollPane(fields);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(466);
        scroll.setPrefViewportHeight(330);
        var body = new VBox(8, scroll, status);
        VBox.setVgrow(scroll, javafx.scene.layout.Priority.ALWAYS);
        pane.setContent(body);
    }

    final Optional<Receipt> open(Runnable load) {
        dialog.setOnShown(event -> load.run());
        return dialog.showAndWait();
    }

    final boolean confirm(String title, String message) {
        return Ui.confirmation(dialog.getDialogPane().getScene().getWindow(), title, message)
                .showAndWait().filter(ButtonType.YES::equals).isPresent();
    }

    abstract CompletionStage<Result<Receipt>> write(OperationId id, boolean lookup);

    abstract boolean ready();

    void failed(Result<?> result) {}

    final void refresh() {
        close.setDisable(busy || pending != null);
        fields.setDisable(busy || pending != null);
        submit.setDisable(busy || pending == null && !ready());
        submit.setText(pending == null ? confirmText : "核对原提交");
    }

    final <T> void run(String message, CompletionStage<Result<T>> action, Consumer<T> done) {
        busy = true;
        status.setText(message);
        refresh();
        action.whenCompleteAsync((result, error) -> {
            if (!dialog.isShowing()) return;
            busy = false;
            if (error != null || result == null) {
                status.setText(pending != null ? "提交结果尚未确认，请核对原操作。" : "操作未完成，请重试。");
            } else if (result.status() == Status.OK) {
                status.setText("");
                done.accept(result.value());
            } else {
                if (result.status() != Status.UNKNOWN) pending = null;
                status.setText(result.problem().message());
                failed(result);
            }
            refresh();
        }, Platform::runLater);
    }
}
