package org.panelweft.generation.workspace;

import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.BailianModels;
import org.panelweft.ui.*;

import static org.panelweft.generation.workspace.StudioTab.wrap;

/** The service selected for this workspace is independent of the saved real endpoint. */
final class ServiceSettings {
    private final GenerationWorkspace studio;
    private final ServiceConfiguration config;
    private final Dialog<Void> dialog = new Dialog<>();
    private final ComboBox<String> mode = new ComboBox<>();
    private final TextField address = new TextField(ServiceConfiguration.DEFAULT_ADDRESS);
    private final ComboBox<String> model = new ComboBox<>();
    private final CheckBox enabled = new CheckBox("启用百炼");
    private final PasswordField key = new PasswordField();
    private final Label selected = wrap("");
    private final Label credential = wrap("");
    private final Label capability = wrap("");
    private final Label status = wrap("");
    private final Button set = Ui.button("设置凭据", Icon.SAVE, this::setKey);
    private final Button remove = Ui.button("删除凭据", Icon.TRASH, this::removeKey);
    private final Button save = Ui.button("保存并选用", Icon.SAVE, this::save);
    private final Button reload = Ui.button("重新读取", Icon.REFRESH, this::reload);
    private final Button probe = Ui.button("测试连接", Icon.PLAY, this::probe);
    private final VBox form = new VBox(10);
    private final VBox real = new VBox(8);
    private ServiceSetting saved;
    private CredentialState state = CredentialState.ABSENT;
    private boolean busy, loading, loaded, invalidated;

    static void show(GenerationWorkspace studio, Window owner) {
        var settings = new ServiceSettings(studio, owner);
        settings.dialog.show();
        settings.showMode();
    }

    private ServiceSettings(GenerationWorkspace studio, Window owner) {
        this.studio = studio;
        config = studio.services;
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("生成服务设置");
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().add(ButtonType.CLOSE);
        var close = (Button) pane.lookupButton(ButtonType.CLOSE);
        close.setId("service-close");
        close.setText("关闭");
        mode.setId("service-mode");
        mode.getItems().addAll("本地模拟", "百炼 · 真实服务");
        mode.getSelectionModel().select(studio.selected().endpoint().mode() == Mode.REAL ? 1 : 0);
        mode.setAccessibleText("生成服务");
        address.setId("service-address");
        address.setAccessibleText("百炼 HTTPS 服务端点");
        model.setId("service-model");
        model.setAccessibleText("默认模型");
        model.getItems().addAll(BailianModels.modelNames());
        model.setValue(BailianModels.DEFAULT_MODEL);
        enabled.setId("service-enabled");
        enabled.setSelected(true);
        key.setId("service-key");
        key.setPromptText("API Key · 不回显已存凭据");
        key.setAccessibleText("输入新的 API Key");
        set.setId("service-set");
        remove.setId("service-remove");
        save.setId("service-save");
        save.getStyleClass().add("primary");
        probe.setId("service-probe");
        reload.setId("service-reload");
        credential.setId("service-credential");
        capability.setId("service-capability");
        status.setId("service-status");
        real.getChildren().addAll(Ui.label("百炼服务端点 · HTTPS", "section"), address,
                wrap("模型清单测试需使用北京或新加坡业务空间域名。测试不发送项目内容，也不验证计费权限。"),
                new FlowPane(8, 6, new Label("默认模型"), model, enabled),
                new Separator(), credential, key, new FlowPane(8, 6, set, remove));
        real.setVisible(isReal());
        real.managedProperty().bind(real.visibleProperty());
        form.getChildren().addAll(selected, new FlowPane(8, 6, new Label("设置服务"), mode, reload), real,
                capability, new FlowPane(8, 6, save, probe));
        form.setPadding(new Insets(10));
        form.setMinWidth(0);
        var scroll = new ScrollPane(form);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(510);
        scroll.setPrefViewportHeight(450);
        pane.setContent(new VBox(10, scroll, status));
        VBox.setVgrow(scroll, Priority.ALWAYS);

        mode.valueProperty().addListener((obs, old, value) -> showMode());
        address.textProperty().addListener(obs -> edited());
        model.valueProperty().addListener(obs -> edited());
        enabled.selectedProperty().addListener(obs -> edited());
        key.textProperty().addListener(obs -> refresh());
        dialog.setOnCloseRequest(event -> {
            if (busy || !allowDiscard()) event.consume();
        });
        dialog.setOnHidden(event -> key.setText(""));
    }

    private boolean isReal() { return mode.getSelectionModel().getSelectedIndex() == 1; }

    private boolean dirty() {
        if (!loaded) return false;
        return !address.getText().equals(saved == null ? ServiceConfiguration.DEFAULT_ADDRESS : saved.endpoint().address())
                || !model.getValue().equals(saved == null ? BailianModels.DEFAULT_MODEL : saved.endpoint().model())
                || enabled.isSelected() != (saved == null || saved.enabled());
    }

    private boolean confirm(String title, String message) {
        return Ui.confirmation(dialog.getDialogPane().getScene().getWindow(), title, message)
                .showAndWait().filter(ButtonType.YES::equals).isPresent();
    }

    private boolean allowDiscard() {
        return (!dirty() && key.getLength() == 0)
                || confirm("放弃未保存的更改？", "输入的新配置和凭据将被清除。已保存的设置不会改变。");
    }

    private void showMode() {
        real.setVisible(isReal());
        if (!isReal()) status.setText("本地模拟无需凭据。保存后切换服务，保留已存百炼配置。");
        else if (!studio.local.supportsReal()) status.setText("当前工作台未接入真实服务，仅可查看模型限制。");
        else if (!loaded) {
            reload();
            return;
        } else status.setText("保存配置并设置凭据后，请测试连接。测试不会发送创作内容。");
        refresh();
    }

    private void reload() {
        if (!allowDiscard()) return;
        key.setText("");
        loaded = false;
        run("正在读取服务配置…", config.load(), binding -> {
            if (studio.selected().endpoint().mode() == Mode.REAL && !studio.selected().equals(binding.setting())) {
                studio.local.invalidate(studio.selected().endpoint());
                studio.settingsChanged(LocalGeneration.MOCK);
            }
            display(binding);
            if (saved != null && state != CredentialState.PRESENT && saved.equals(studio.selected()))
                studio.settingsChanged(studio.selected());
            status.setText(saved == null ? "请先保存百炼端点和模型，再设置凭据。"
                    : "已读取配置。保存后选用此服务，测试连接不会发送创作内容。");
        });
    }

    private void display(ServiceConfiguration.Binding binding) {
        loading = true;
        saved = binding.setting();
        state = binding.credential();
        address.setText(saved == null ? ServiceConfiguration.DEFAULT_ADDRESS : saved.endpoint().address());
        model.setValue(saved == null ? BailianModels.DEFAULT_MODEL : saved.endpoint().model());
        enabled.setSelected(saved == null || saved.enabled());
        loaded = true;
        invalidated = false;
        loading = false;
    }

    private void edited() {
        if (loading || !loaded) return;
        if (saved != null && !invalidated) {
            invalidated = true;
            studio.local.invalidate(saved.endpoint());
            studio.settingsChanged(studio.selected());
        }
        status.setText("更改配置后请保存并重新测试连接。");
        refresh();
    }

    private void refresh() {
        form.setDisable(busy);
        dialog.getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(busy);
        selected.setText("当前选用 · " + StudioTab.service(studio.selected().endpoint()));
        boolean editingKey = key.getLength() != 0;
        mode.setDisable(editingKey);
        reload.setManaged(isReal());
        reload.setVisible(isReal());
        reload.setDisable(!studio.local.supportsReal());
        if (!isReal()) {
            save.setText("保存并选用");
            save.setDisable(false);
            probe.setDisable(false);
            capability.setText("单张模拟图片 · 本地生成，不访问真实端点或凭据。"
                    + studio.local.connections().cached(LocalGeneration.MOCK)
                            .map(view -> "\n模拟测试通过 · " + StudioTab.date(view.testedAt())).orElse(""));
            return;
        }
        boolean configured = loaded && saved != null && !dirty();
        address.setDisable(!loaded || editingKey);
        model.setDisable(editingKey || (studio.local.supportsReal() && !loaded));
        enabled.setDisable(!loaded || editingKey);
        key.setDisable(!configured);
        set.setDisable(!configured || !editingKey);
        set.setText(state == CredentialState.ABSENT ? "设置凭据" : "替换凭据");
        remove.setDisable(!configured || editingKey || state == CredentialState.ABSENT);
        save.setDisable(!loaded || editingKey);
        save.setText(enabled.isSelected() ? "保存并选用" : "保存并停用");
        boolean canTest = configured && saved.enabled() && !editingKey && state == CredentialState.PRESENT
                && !config.uncertain();
        probe.setDisable(!canTest);
        String keyStatus = config.uncertain() ? "变更待核对，请重新设置" : switch (state) {
            case PRESENT -> "已设置";
            case UNREADABLE -> "状态不可读，请检查系统凭据服务";
            case ABSENT -> "未设置";
        };
        credential.setText(configured ? "系统凭据 · " + keyStatus + "　配置版本 " + saved.revision()
                : "系统凭据 · 请先保存服务配置");
        var profile = BailianModels.require(model.getValue());
        String proof = canTest ? studio.local.connections().cached(saved)
                .map(view -> "已核验 · " + StudioTab.date(view.testedAt())).orElse("请测试连接") : "未核验";
        capability.setText("文生图 · 每次 1 张 · " + proof + "\n指定宽高时共 " + profile.minOutputPixels()
                + " 至 " + profile.maxOutputPixels() + " 像素，宽高比 1∶8 至 8∶1。"
                + "不发送参考图或独立画幅参数。");
    }

    private void save() {
        if (!isReal()) {
            if (studio.selected().endpoint().mode() == Mode.REAL) studio.local.invalidate(studio.selected().endpoint());
            studio.settingsChanged(LocalGeneration.MOCK);
            status.setText("已选用本地模拟。");
            refresh();
            return;
        }
        var draft = config.draft(saved, address.getText(), model.getValue(), enabled.isSelected());
        if (draft.status() != Status.OK) {
            status.setText(draft.problem().message());
            return;
        }
        run("正在保存…", config.save(saved, draft.value()), binding -> {
            display(binding);
            studio.settingsChanged(saved.enabled() ? saved : LocalGeneration.MOCK);
            status.setText(!saved.enabled() ? "已停用百炼，当前使用本地模拟。"
                    : state == CredentialState.PRESENT ? "已选用百炼。生成前请先测试连接。"
                    : "已保存。请设置可用凭据，再测试连接。");
        });
    }

    private void setKey() {
        if (state != CredentialState.ABSENT && !confirm("替换凭据？", "旧凭据将被覆盖，所有生成预览将失效。")) return;
        char[] chars = key.getText().toCharArray();
        key.setText("");
        studio.settingsChanged(studio.selected());
        run("正在设置凭据…", config.set(saved, chars), this::keyChanged);
    }

    private void removeKey() {
        if (confirm("删除凭据？", "删除后须重新设置凭据并测试连接，才能使用真实服务。")) {
            studio.settingsChanged(studio.selected());
            run("正在删除凭据…", config.remove(saved), this::keyChanged);
        }
    }

    private void keyChanged(ServiceConfiguration.Binding binding) {
        display(binding);
        studio.settingsChanged(studio.selected().endpoint().mode() == Mode.REAL ? saved : LocalGeneration.MOCK);
        status.setText(state == CredentialState.PRESENT ? "已设置凭据，请重新测试连接。" : "已删除凭据。");
    }

    private void probe() {
        run("正在测试连接…", config.probe(isReal() ? saved : LocalGeneration.MOCK), view -> {
            studio.settingsChanged(studio.selected());
            status.setText("连接测试通过 · " + StudioTab.service(view.setting().endpoint())
                    + "。未发起生成请求。");
        });
    }

    private <T> void run(String message, CompletionStage<Result<T>> stage, Consumer<T> success) {
        busy = true;
        status.setText(message);
        refresh();
        stage.whenCompleteAsync((reply, error) -> {
            busy = false;
            if (!dialog.isShowing()) return;
            if (error != null || reply == null || reply.status() != Status.OK) {
                if (config.uncertain()) state = CredentialState.UNREADABLE;
                studio.settingsChanged(config.uncertain() ? LocalGeneration.MOCK : studio.selected());
                status.setText(error != null || reply == null ? "结果未能核实，请重新读取。" : reply.problem().message());
            } else success.accept(reply.value());
            refresh();
        }, Platform::runLater);
    }
}
