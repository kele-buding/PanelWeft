package org.panelweft.generation.workspace;

import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import javafx.stage.Modality;
import javafx.stage.Window;
import javafx.util.StringConverter;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.BailianModels;
import org.panelweft.ui.*;

import static org.panelweft.generation.workspace.StudioTab.wrap;

/** Select a service for this workspace. Only the platform can save an endpoint or handle a key. */
final class ServiceSettings {
    private final ServiceSession studio;
    private final ServiceConfiguration config;
    private final Dialog<Void> dialog = new Dialog<>();
    private final ComboBox<String> mode = new ComboBox<>();
    private final TextField address = new TextField(ServiceConfiguration.DEFAULT_ADDRESS);
    private final MenuButton presets = new MenuButton("官方预设");
    private final ComboBox<String> model = new ComboBox<>();
    private final ComboBox<String> size = new ComboBox<>();
    private List<Parameters> options = List.of();
    private Parameters defaults = OutputSizes.STANDARD;
    private final CheckBox enabled = new CheckBox("启用服务");
    private final PasswordField key = new PasswordField();
    private final Label selected = wrap("");
    private final Label credential = wrap("");
    private final Label capability = wrap("");
    private final Label status = wrap("");
    private final Label changed = wrap("未保存");
    private final ProgressIndicator progress = new ProgressIndicator();
    private final Button set = Ui.button("保存凭据", Icon.SAVE, this::setKey);
    private final Button remove = Ui.button("删除凭据", Icon.TRASH, this::removeKey);
    private final Button save = Ui.button("保存并选用", Icon.SAVE, this::save);
    private final Button reload = Ui.button("重新读取", Icon.REFRESH, this::reload);
    private final Button probe = Ui.button("测试连接", Icon.PLAY, this::probe);
    private final VBox form = new VBox(10);
    private final VBox real = new VBox(8);
    private final ScrollPane scroll = new ScrollPane(form);
    private ServiceSetting saved;
    private CredentialState state = CredentialState.ABSENT;
    private boolean busy, loading, loaded, invalidated, external, publishing;
    private Runnable unsubscribe = () -> {};

    static void show(ServiceSession studio, Window owner) {
        var settings = new ServiceSettings(studio, owner);
        settings.dialog.show();
        settings.unsubscribe = studio.onSettings(settings::settingsUpdated);
        settings.showMode();
    }

    private ServiceSettings(ServiceSession studio, Window owner) {
        this.studio = studio;
        config = studio.config();
        dialog.initOwner(owner);
        dialog.initModality(Modality.WINDOW_MODAL);
        dialog.setTitle("AI 服务");
        dialog.setResizable(true);
        var pane = dialog.getDialogPane();
        pane.getButtonTypes().add(ButtonType.CLOSE);
        var close = (Button) pane.lookupButton(ButtonType.CLOSE);
        close.setId("service-close");
        close.setText("关闭");
        mode.setId("service-mode");
        mode.getItems().addAll("本地模拟", "真实服务");
        mode.getSelectionModel().select(studio.selected().endpoint().mode() == Mode.REAL ? 1 : 0);
        mode.setAccessibleText("生成模式");
        address.setId("service-address");
        address.setAccessibleText("百炼 HTTPS 服务根地址");
        address.setPromptText("https://…");
        address.setMinWidth(0);
        HBox.setHgrow(address, Priority.ALWAYS);
        presets.getItems().addAll(preset("北京", ServiceConfiguration.DEFAULT_ADDRESS),
                preset("新加坡", "https://dashscope-intl.aliyuncs.com"));
        model.setId("service-model");
        model.setAccessibleText("默认模型");
        model.getItems().addAll(BailianModels.modelNames());
        model.setConverter(new StringConverter<>() {
            public String toString(String id) { return id == null ? "" : BailianModels.displayName(id) + " · " + id; }
            public String fromString(String text) { return null; }
        });
        model.setValue(BailianModels.DEFAULT_MODEL);
        size.setId("service-size");
        size.setAccessibleText("默认图片尺寸");
        enabled.setId("service-enabled");
        enabled.setSelected(true);
        key.setId("service-key");
        key.setPromptText("输入新的 API Key，已存凭据不回显");
        key.setAccessibleText("输入新的 API Key");
        key.setMinWidth(0);
        HBox.setHgrow(key, Priority.ALWAYS);
        set.setId("service-set");
        remove.setId("service-remove");
        save.setId("service-save");
        save.getStyleClass().add("primary");
        probe.setId("service-probe");
        reload.setId("service-reload");
        credential.setId("service-credential");
        capability.setId("service-capability");
        status.setId("service-status");
        changed.setId("service-dirty");
        changed.getStyleClass().addAll("badge", "warning");
        changed.managedProperty().bind(changed.visibleProperty());
        progress.setMaxSize(18, 18);
        progress.managedProperty().bind(progress.visibleProperty());
        var help = wrap("使用百炼 HTTPS 根地址。可填写北京或新加坡的业务空间域名。");
        help.getStyleClass().add("hint");
        real.getChildren().addAll(new Separator(),
                new FlowPane(10, 6, Ui.label("服务提供商", "section"), new Label("阿里云百炼 · DashScope"), enabled),
                Ui.row(8, new Label("API 地址"), address, presets), help,
                new FlowPane(8, 6, new Label("默认模型"), model, size), new Separator(),
                credential, Ui.row(8, key, set, remove));
        real.setVisible(isReal());
        real.managedProperty().bind(real.visibleProperty());
        form.getChildren().addAll(new FlowPane(8, 6, Ui.label("生成模式", "section"), mode, reload, changed),
                selected, real, capability);
        form.setPadding(new Insets(8, 12, 8, 12));
        form.setMinWidth(0);
        scroll.setFitToWidth(true);
        scroll.setPrefViewportWidth(528);
        scroll.setMinHeight(96);
        scroll.setPrefViewportHeight(isReal() ? 396 : 140);
        var controls = new FlowPane(8, 6, save, probe, progress);
        controls.setPadding(new Insets(0, 12, 0, 12));
        status.setPadding(new Insets(0, 12, 0, 12));
        pane.setContent(new VBox(8, scroll, controls, status));
        VBox.setVgrow(scroll, Priority.ALWAYS);

        mode.valueProperty().addListener((obs, old, value) -> showMode());
        address.textProperty().addListener(obs -> edited());
        model.valueProperty().addListener((obs, old, next) -> {
            if (loading || !loaded || next == null) return;
            boolean reset = sizes(parameters());
            edited();
            if (reset) status.setText("新模型不支持原尺寸，已改选 1024 × 1024。请确认并保存后重新测试。");
        });
        size.valueProperty().addListener(obs -> edited());
        enabled.selectedProperty().addListener(obs -> edited());
        key.textProperty().addListener(obs -> refresh());
        dialog.setOnCloseRequest(event -> {
            if (busy || !allowDiscard()) event.consume();
        });
        dialog.setOnHidden(event -> {
            unsubscribe.run();
            key.setText("");
        });
    }

    private MenuItem preset(String name, String baseUrl) {
        var item = new MenuItem(name + " · " + baseUrl);
        item.setOnAction(event -> address.setText(baseUrl));
        return item;
    }

    private Parameters parameters() {
        int index = size.getSelectionModel().getSelectedIndex();
        return index == -1 ? OutputSizes.STANDARD : options.get(index);
    }

    private boolean sizes(Parameters requested) {
        boolean before = loading;
        loading = true;
        options = OutputSizes.choices(model.getValue(), requested);
        size.getItems().setAll(options.stream().map(OutputSizes::label).toList());
        int index = options.indexOf(requested);
        size.getSelectionModel().select(Math.max(0, index));
        loading = before;
        return index < 0;
    }

    private boolean isReal() { return mode.getSelectionModel().getSelectedIndex() == 1; }

    private boolean dirty() {
        if (!loaded) return false;
        return !address.getText().equals(saved == null ? ServiceConfiguration.DEFAULT_ADDRESS : saved.endpoint().address())
                || !model.getValue().equals(saved == null ? BailianModels.DEFAULT_MODEL : saved.endpoint().model())
                || !parameters().equals(defaults)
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
        scroll.setPrefViewportHeight(isReal() ? 396 : 140);
        scroll.setVvalue(0);
        if (!isReal()) status.setText("无需 API Key。保存后切换为离线演示，保留已存的真实服务配置。");
        else if (!studio.supportsReal()) status.setText("当前工作台未接入真实服务，仅可查看模型限制。");
        else if (!loaded || external) reload();
        else status.setText("测试连接不会发起推理，也不发送项目内容。");
        refresh();
        if (dialog.isShowing()) dialog.getDialogPane().getScene().getWindow().sizeToScene();
    }

    private void reload() {
        if (!allowDiscard()) return;
        key.setText("");
        loaded = false;
        external = false;
        run("正在读取服务配置…", config.load(), binding -> {
            if (studio.selected().endpoint().mode() == Mode.REAL && !studio.selected().equals(binding.setting())) {
                studio.invalidate(studio.selected().endpoint());
                publish(LocalGeneration.MOCK);
            }
            display(binding);
            if (saved != null && state != CredentialState.PRESENT && saved.equals(studio.selected()))
                publish(studio.selected());
            status.setText(!binding.warning().isEmpty() ? binding.warning()
                    : saved == null ? "请先保存服务地址和模型，再设置 API Key。"
                    : "测试连接不发送创作内容，不验证额度或计费权限。");
        });
    }

    private void display(ServiceConfiguration.Binding binding) {
        loading = true;
        saved = binding.setting();
        state = binding.credential();
        address.setText(saved == null ? ServiceConfiguration.DEFAULT_ADDRESS : saved.endpoint().address());
        model.setValue(saved == null ? BailianModels.DEFAULT_MODEL : saved.endpoint().model());
        enabled.setSelected(saved == null || saved.enabled());
        defaults = binding.parameters().width() == null ? OutputSizes.STANDARD : binding.parameters();
        sizes(defaults);
        loaded = true;
        invalidated = false;
        loading = false;
    }

    private void publish(ServiceSetting setting) {
        publishing = true;
        try { studio.settingsChanged(setting); }
        finally { publishing = false; }
    }

    private void settingsUpdated() {
        if (publishing || !dialog.isShowing()) return;
        if (loaded && !busy && !java.util.Objects.equals(saved, studio.latestSaved())) {
            external = true;
            key.setText("");
            status.setText("其他窗口更改了配置，已清除未提交的密钥。请重新读取。");
        }
        refresh();
    }

    private void edited() {
        if (loading || !loaded) return;
        if (saved != null && !invalidated) {
            invalidated = true;
            studio.invalidate(saved.endpoint());
            publish(studio.selected());
        }
        status.setText(saved != null && !saved.endpoint().address().equals(address.getText())
                ? "更换地址后，原凭据不会发往新地址。请先保存，再重新设置凭据。"
                : "请保存更改，重新测试连接并预览请求。");
        refresh();
    }

    private void refresh() {
        form.setDisable(busy);
        progress.setVisible(busy);
        dialog.getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(busy);
        selected.setText("当前选用 · " + StudioTab.service(studio.selected().endpoint()));
        boolean editingKey = key.getLength() != 0;
        mode.setDisable(editingKey);
        reload.setManaged(isReal());
        reload.setVisible(isReal());
        reload.setDisable(!studio.supportsReal());
        changed.setVisible(dirty() || editingKey);
        save.setText("保存并选用");
        probe.setText("测试连接");
        if (!isReal()) {
            save.setDisable(busy);
            probe.setDisable(busy);
            capability.setText("离线演示 · 生成 1 张模拟图，不外发项目内容，不访问系统凭据。"
                    + studio.connections().cached(LocalGeneration.MOCK)
                            .map(view -> "\n模拟测试通过 · " + StudioTab.date(view.testedAt())).orElse(""));
            return;
        }
        boolean editable = loaded && !external && !editingKey;
        boolean configured = loaded && !external && saved != null && !dirty();
        address.setDisable(!editable);
        presets.setDisable(!editable);
        model.setDisable(!editable);
        size.setDisable(!editable);
        enabled.setDisable(!editable);
        boolean unavailable = state == CredentialState.UNREADABLE;
        key.setDisable(!configured || unavailable);
        set.setDisable(!configured || unavailable || !editingKey);
        set.setText(state == CredentialState.ABSENT ? "保存凭据" : "替换凭据");
        remove.setDisable(!configured || editingKey || state != CredentialState.PRESENT);
        save.setDisable(busy || !editable);
        if (!enabled.isSelected()) save.setText("保存并停用");
        boolean canTest = configured && saved.enabled() && !editingKey && state == CredentialState.PRESENT
                && !config.uncertain();
        probe.setDisable(busy || !canTest);
        if (canTest && !saved.equals(studio.selected())) probe.setText("测试连接并选用");
        String keyStatus = unavailable ? "系统凭据服务不可用，请检查授权或使用本地模拟"
                : config.uncertain() ? "变更待核对，请重新设置"
                : !configured ? "请先保存服务配置" : state == CredentialState.PRESENT ? "已配置" : "未配置";
        credential.setText("API Key · " + keyStatus);
        String proof = canTest ? studio.connections().cached(saved)
                .map(view -> view.catalogVerified() ? "模型查询成功 · " + StudioTab.date(view.testedAt())
                        : "此地址暂不支持模型查询")
                .orElse("连接待验证") : "连接未验证";
        capability.setText("单图文生图 · 仅发送文字 · " + proof + "\n"
                + (canTest && studio.verified(saved) ? "此配置已成功生成过图片" : "真实生成尚未验证"));
    }

    private void save() {
        if (busy) return;
        if (!isReal()) {
            if (studio.selected().endpoint().mode() == Mode.REAL) studio.invalidate(studio.selected().endpoint());
            publish(LocalGeneration.MOCK);
            status.setText("已选用本地模拟。");
            refresh();
            return;
        }
        var draft = config.draft(saved, address.getText(), model.getValue(), enabled.isSelected());
        if (draft.status() != Status.OK) {
            status.setText(draft.problem().message());
            return;
        }
        run("正在保存…", config.save(saved, draft.value(), parameters()), binding -> {
            display(binding);
            publish(saved.enabled() ? saved : LocalGeneration.MOCK);
            status.setText(!binding.warning().isEmpty() ? binding.warning()
                    : !saved.enabled() ? "已停用服务，当前使用本地模拟。"
                    : state == CredentialState.PRESENT ? "已选用百炼。生成前请先测试连接。"
                    : "已保存。请设置可用凭据，再测试连接。");
        });
    }

    private void setKey() {
        if (state != CredentialState.ABSENT && !confirm("替换凭据？", "旧凭据将被覆盖，所有生成预览将失效。")) return;
        char[] chars = key.getText().toCharArray();
        key.setText("");
        run("正在设置凭据…", config.set(saved, chars), this::keyChanged);
    }

    private void removeKey() {
        if (confirm("删除凭据？", "删除后须重新设置凭据并测试连接，才能使用真实服务。"))
            run("正在删除凭据…", config.remove(saved), this::keyChanged);
    }

    private void keyChanged(ServiceConfiguration.Binding binding) {
        display(binding);
        publish(studio.selected().endpoint().mode() == Mode.REAL ? saved : LocalGeneration.MOCK);
        status.setText(!binding.warning().isEmpty() ? binding.warning()
                : state == CredentialState.PRESENT ? "已设置凭据，请重新测试连接。" : "已删除凭据。");
    }

    private void probe() {
        var target = isReal() ? saved : LocalGeneration.MOCK;
        run("正在验证连接，不发送项目内容…", config.probe(target), view -> {
            if (studio.connections().cached(target).filter(view::equals).isEmpty()) {
                status.setText("配置或凭据已变化，请重新读取并测试。");
                return;
            }
            if (target.endpoint().mode() == Mode.REAL) publish(target);
            status.setText(target.endpoint().mode() == Mode.MOCK ? "本地模拟测试通过。"
                    : view.catalogVerified() ? "连接测试通过 · 已查到模型。未发起生成，不代表可用额度。"
                    : "此地址暂不支持模型查询。已核对本地凭据状态，使用前须确认首次真实调用。");
        });
    }

    private <T> void run(String message, CompletionStage<Result<T>> stage, Consumer<T> success) {
        var atStart = studio.latestSaved();
        busy = true;
        status.setText(message);
        refresh();
        stage.whenCompleteAsync((reply, error) -> {
            busy = false;
            if (!dialog.isShowing()) return;
            var latest = studio.latestSaved();
            var returned = reply != null && reply.value() instanceof ServiceConfiguration.Binding binding
                    ? binding.setting() : saved;
            if (isReal() && latest != null && !latest.equals(atStart) && !latest.equals(returned)) {
                external = true;
                key.setText("");
                status.setText("配置已被其他窗口更新，请重新读取。");
            } else if (error != null || reply == null || reply.status() != Status.OK) {
                if (config.uncertain()) state = CredentialState.UNREADABLE;
                publish(config.uncertain() ? LocalGeneration.MOCK : studio.selected());
                status.setText(error != null || reply == null ? "结果未能核实，请重新读取。" : reply.problem().message());
            } else success.accept(reply.value());
            refresh();
        }, studio::runLater);
    }
}
