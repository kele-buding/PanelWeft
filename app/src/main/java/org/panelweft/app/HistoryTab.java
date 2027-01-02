package org.panelweft.app;

import java.util.*;
import java.util.function.Function;
import javafx.geometry.Orientation;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.app.VersionSnapshot.Field;
import org.panelweft.ui.*;

/** A version browser and an independent operation journal. Never infer a version number from a row. */
final class HistoryTab extends VersionTab {
    private final TableView<VersionInfo> versions = new TableView<>();
    private final TableView<HistoryEntry> journal = new TableView<>();
    private final Label ratio = Ui.badge("", "accent");
    private final Label state = text("", "muted");
    private final Label title = text("原快照", "tool-title");
    private final Button toggle = flat("停用", Icon.SETTINGS, this::usage);
    private final Button more = flat("加载更多", Icon.MORE, this::more);
    private final Button switchTo = flat("切为当前", Icon.CHECK, () -> pointer(false));
    private final Button restore = flat("恢复另存", Icon.UNDO, () -> pointer(true));
    private final Button openVersion = flat("打开所选版本", Icon.FILE, () -> open(versionView(), this.selected));
    private final Button trace = flat("依赖追溯", Icon.STACK, () -> open(View.TRACE, this.selected));
    private final Button compare = flat("对照", Icon.LEFT, this::compare);
    private final ComboBox<VersionInfo> left = picker("左侧版本");
    private final ComboBox<VersionInfo> right = picker("右侧版本");
    private final ToggleButton formal = new ToggleButton("正式版本");
    private final ToggleButton actions = new ToggleButton("操作记录");
    private final BorderPane main = new BorderPane();
    private final ListView<Field> fields = new ListView<>();
    private final ThumbnailView preview;
    private final EvidenceRead summaries = reader();
    private final EvidenceRead details = reader();
    private final EvidenceRead users = reader();
    private final EvidenceRead names = reader();
    private final EvidencePages<VersionInfo> pages = new EvidencePages<>(this, more::setDisable);
    private final EvidencePages<HistoryEntry> records = new EvidencePages<>(this, more::setDisable);
    private final Map<Ref, VersionInfo> byVersion = new HashMap<>();
    private Ref selected, first, second;
    private boolean initialized, retried, checkingUsage;
    private int currentIndex = -1;
    private Summary summary;
    private Detail detail;
    private String message = "";

    Location resumeAt() {
        return selected == null ? location() : EvidenceViews.at(View.HISTORY, session, selected);
    }

    HistoryTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        selected = exact;
        preview = new ThumbnailView(host.thumbnails(), Icon.IMAGE.node(24));
        preview.setMaxWidth(240);
        preview.managedProperty().bind(preview.visibleProperty());
        preview.setVisible(false);
        ratio.setId("history-count");
        var top = line(heading, ratio, state, Ui.spacer(), toggle,
                Ui.icon(Icon.REFRESH, "刷新历史", () -> { host.thumbnails().invalidateCache(); refresh(); }));
        top.getStyleClass().add("evidence-identity");
        var mode = new ToggleGroup();
        mode.getToggles().setAll(formal, actions);
        mode.selectToggle(formal);
        mode.selectedToggleProperty().addListener((p, old, next) -> {
            if (next == null) mode.selectToggle(old);
            else refresh();
        });
        var switcher = new HBox(formal, actions);
        switcher.getStyleClass().add("evidence-directions");
        var selectors = line(left, Icon.ARROW.node(), right, compare);
        selectors.visibleProperty().bind(formal.selectedProperty());
        selectors.managedProperty().bind(selectors.visibleProperty());
        var tools = Ui.toolbar(switcher, Ui.spacer(), selectors, more);
        tools.disableProperty().bind(root.centerProperty().isNotEqualTo(main)
                .and(root.centerProperty().isNotEqualTo(journal)).or(deliveryBusyProperty()));
        compact(720, compare, more);
        compact(720, openVersion, switchTo, restore, trace);
        root.setTop(new VBox(top, tools));

        versions.setId("history-versions");
        versions.getColumns().add(column("版次", 120, 94, v -> text(version(v),
                v.current().equals(v.ref()) ? "accent" : "evidence-asset"), VersionTab::version));
        add(versions, "保存时间", 175, 104, v -> TIME.format(v.saved()), 480);
        add(versions, "创建方式", 106, 80, VersionTab::origin, 0);
        add(versions, "来源备注", 150, 88, v -> note(v.sourceNote()), 710);
        add(versions, "变更说明", 216, 88, v -> note(v.changeNote()), 620);
        add(versions, "使用情况", 104, 76, v -> v.inUse() ? "在用" : "历史", 400);
        versions.getColumns().add(column("内容", 98, 80, v -> text(access(v.content()),
                v.ability().readable() ? "muted" : "issue-danger"), v -> access(v.content())));
        versions.getSelectionModel().selectedItemProperty().addListener((p, old, row) -> {
            if (row != null) select(row);
        });
        journal.setId("history-log");
        add(journal, "操作时间", 184, 112, h -> TIME.format(h.time()), 0);
        add(journal, "操作", 140, 84, h -> VersionSnapshot.action(h.action()), 0);
        add(journal, "当前指向", 140, 86, h -> (h.beforeNumber() == null ? "—" : "V" + h.beforeNumber())
                + " → V" + h.afterNumber(), 0);
        add(journal, "来源备注", 152, 88, h -> note(h.sourceNote()), 560);
        add(journal, "变更说明", 216, 88, h -> note(h.changeNote()), 640);
        for (var table : List.of(versions, journal)) {
            table.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_ALL_COLUMNS);
            table.getStyleClass().add("evidence-table");
            table.setPlaceholder(text("暂无记录", "muted"));
            table.setMinSize(0, 92);
        }
        fields.setId("version-snapshot");
        fields.setCellFactory(list -> new ListCell<>() {
            @Override protected void updateItem(Field field, boolean empty) {
                super.updateItem(field, empty);
                setText(null);
                if (field == null || empty) { setGraphic(null); return; }
                var key = text(field.label(), "muted");
                key.setMinWidth(96);
                var value = text(field.value());
                value.setWrapText(true);
                value.setMinHeight(Region.USE_PREF_SIZE);
                HBox.setHgrow(value, Priority.ALWAYS);
                setGraphic(fitRow(fields, line(key, value)));
            }
        });
        fields.setMinSize(0, 0);
        var snapshot = line(preview, fields);
        HBox.setHgrow(fields, Priority.ALWAYS);
        VBox.setVgrow(snapshot, Priority.ALWAYS);
        var controls = line(title, Ui.spacer(), openVersion, trace, switchTo, restore);
        controls.getStyleClass().add("evidence-detail-bar");
        var split = new SplitPane(versions, new VBox(controls, snapshot));
        split.setOrientation(Orientation.VERTICAL);
        split.setDividerPositions(.47);
        main.setCenter(split);
        root.setCenter(main);
        left.setOnAction(e -> { if (left.getValue() != null) first = left.getValue().ref(); enable(); });
        right.setOnAction(e -> { if (right.getValue() != null) second = right.getValue().ref(); enable(); });
        enable();
    }

    private <T> void add(TableView<T> table, String title, double width, double min,
                         Function<T, String> show, int threshold) {
        var col = column(title, width, min, row -> text(show.apply(row)), show);
        if (threshold > 0) col.visibleProperty().bind(root.widthProperty().greaterThanOrEqualTo(threshold));
        table.getColumns().add(col);
    }

    private ComboBox<VersionInfo> picker(String title) {
        var box = new ComboBox<>(versions.getItems());
        box.setAccessibleText(title);
        box.setTooltip(new Tooltip(title));
        box.setPrefWidth(84);
        box.setMinWidth(56);
        box.setConverter(new javafx.util.StringConverter<>() {
            @Override public String toString(VersionInfo v) { return v == null ? "" : "V" + v.versionNumber(); }
            @Override public VersionInfo fromString(String ignored) { throw new UnsupportedOperationException(); }
        });
        return box;
    }

    @Override public void activate(Location target) {
        if (target != location() && target.exact() != null && !deliveryBusy()) selected = target.exact();
        super.activate(target);
    }

    @Override void refresh() {
        if (deliveryBusy()) return;
        clear();
        if (!showing()) return;
        root.setCenter(formal.isSelected() ? main : journal);
        status.setText("正在读取历史…");
        summaries.start(q -> runtime.queries().summary(q, asset), value -> {
            summary = value;
            heading.setText(value.name());
            host.title(this, value.name() + " · 历史");
            heading.setGraphic(Icon.kind(value.kind()).node());
            heading.setTooltip(new Tooltip(value.name()));
            ratio.setText("当前 " + value.currentVersionNumber() + "/" + value.versionCount());
            state.setText(value.active() ? "已启用" : "已停用");
            toggle.setText(value.active() ? "停用…" : "启用…");
            Ui.describe(toggle, value.active() ? "停用资产" : "重新启用资产");
            if (selected == null) selected = value.current();
            if (formal.isSelected()) versions(true);
            else journal(true);
        }, this::failed);
    }

    private void more() {
        if (formal.isSelected()) versions(false);
        else journal(false);
    }

    private void versions(boolean reset) {
        pages.read(reset, w -> runtime.queries().versions(w, asset, Purpose.MANAGE), rows -> Set.of(),
                (batch, names) -> {
            if (batch.items().stream().anyMatch(row -> !row.current().equals(summary.current()))) {
                stale();
                return;
            }
            var all = versions.getItems();
            for (var v : batch.items()) {
                if (v.ref().equals(summary.current())) currentIndex = byVersion.size();
                byVersion.put(v.ref(), v);
            }
            all.addAll(batch.items());
            if (initialized) return;
            if (pages.more() && (currentIndex < 0 || currentIndex == all.size() - 1 || !byVersion.containsKey(selected)
                    || first != null && !byVersion.containsKey(first) || second != null && !byVersion.containsKey(second))) {
                versions(false);
                return;
            }
            if (currentIndex < 0 || !byVersion.containsKey(selected)) {
                failed(Code.VERSION_MISSING);
                return;
            }
            initialized = true;
            if (first == null && all.size() > 1)
                first = all.get(currentIndex + 1 < all.size() ? currentIndex + 1 : currentIndex - 1).ref();
            if (second == null) second = summary.current();
            left.setValue(byVersion.get(first));
            right.setValue(byVersion.get(second));
            versions.getSelectionModel().select(byVersion.get(selected));
            versions.scrollTo(byVersion.get(selected));
        }, this::readError);
    }

    private void journal(boolean reset) {
        records.read(reset, w -> runtime.versions().history(w, asset), rows -> Set.of(), (batch, labels) -> {
            journal.getItems().addAll(batch.items());
            status.setText("操作按提交时间倒序显示  ·  已读取 " + journal.getItems().size() + " 条");
            enable();
        }, this::readError);
    }

    private void stale() {
        if (!retried) {
            retried = true;
            refresh();
        } else {
            clear();
            failed(Code.STALE_QUERY);
        }
    }

    private void readError(Code code) {
        if (code == Code.STALE_QUERY) stale();
        else failed(code);
    }

    private void select(VersionInfo row) {
        selected = row.ref();
        if (showing()) host.contextChanged(this);
        status.setText("正在读取原快照…");
        title.setText("V" + row.versionNumber());
        detail = null;
        enable();
        preview.clear();
        preview.setVisible(false);
        fields.getItems().clear();
        details.start(q -> VersionSnapshot.load(runtime, q, row.ref()), snapshot -> {
            var value = snapshot.detail();
            if (!value.info().equals(row)) {
                stale();
                return;
            }
            retried = false;
            detail = value;
            host.title(this, detail.name() + " V" + row.versionNumber() + " · 历史");
            title.setText(detail.name() + "  ·  " + version(row));
            title.setTooltip(new Tooltip(title.getText()));
            fields.getItems().setAll(snapshot.fields());
            fields.scrollTo(0);
            if (detail.content() instanceof ImageContent || detail.content() instanceof PageLayout) {
                preview.setVisible(true);
                preview.show(session, selected);
            }
            status.setText(message.isEmpty() ? "只读快照  ·  切换只移动当前指向，恢复另存会创建新版本" : message);
            message = "";
            enable();
        }, this::readError);
    }

    private View versionView() {
        if (detail == null) return null;
        return switch (detail.kind()) {
            case FRAME -> host.registered(View.FRAME) ? View.FRAME : View.LIBRARY;
            case PAGE -> View.PAGE;
            case IMAGE -> View.LIBRARY;
            default -> EditorRoutes.editable(detail.kind()) ? View.EDIT : null;
        };
    }

    private void enable() {
        boolean busy = summary == null || deliveryBusy() || checkingUsage;
        toggle.setDisable(busy || (formal.isSelected() && detail == null));
        compare.setDisable(busy || left.getValue() == null || right.getValue() == null || Objects.equals(first, second));
        trace.setDisable(detail == null);
        var destination = versionView();
        boolean opens = destination != null && host.registered(destination);
        openVersion.setVisible(opens);
        openVersion.setManaged(openVersion.isVisible());
        openVersion.setDisable(busy || !opens || !detail.info().ability().readable());
        boolean locked = busy || detail == null || selected.equals(summary.current()) || !detail.info().ability().readable();
        switchTo.setDisable(locked);
        restore.setDisable(locked);
    }

    private void compare() {
        if (!compare.isDisabled()) host.open(CompareTab.at(session, first, second));
    }

    private void pointer(boolean copy) {
        var seen = detail;
        var current = summary;
        if (seen == null || deliveryBusy() || seen.info().ref().equals(current.current())) return;
        String from = "V" + current.currentVersionNumber();
        String to = "V" + seen.info().versionNumber();
        String extra = seen.kind() == Kind.NOVEL ? "\n保留各章独立当前版和未提交输入，仅选用快照中的章版组合。" : "";
        String prompt = copy ? "将 " + to + " 原快照与核实引用（修订 " + seen.linkRevision() + "）另存为新版，取代 "
                + from + " 成为当前版？" : "将当前指向从 " + from + " 切换到 " + to + "？不会新增版本。";
        host.confirm(copy ? "从历史版本恢复另存" : "切换当前版本", prompt + extra + "\n旧版和其他成稿的用图保持不变。")
                .thenAccept(answer -> {
                    if (answer.status() != Status.OK || !answer.value() || !showing()) return;
                    if (detail != seen || summary != current) { failed(Code.STALE_QUERY); return; }
                    commit(copy ? Action.RESTORE_VERSION : Action.SWITCH_VERSION, write -> copy
                            ? runtime.versions().restore(write, current.current(), seen.info().ref(), seen.linkRevision())
                            : runtime.versions().switchTo(write, current.current(), seen.info().ref()), this::received);
                });
    }

    private void usage() {
        var seen = summary;
        if (seen == null || deliveryBusy()) return;
        checkingUsage = true;
        enable();
        root.setCenter(text("正在读取所有使用位置…", "muted"));
        status.setText("正在核对使用位置和修订…");
        users.start(q -> runtime.dependencies().usage(q, asset), usage -> {
            var refs = new HashSet<Ref>();
            usage.users().forEach(edge -> { refs.add(edge.output()); refs.add(edge.link().input()); });
            names.start(q -> runtime.display().captions(q, refs), values -> {
                labels.putAll(values);
                var list = new ListView<Edge>();
                list.setPlaceholder(text("当前没有使用者", "muted"));
                list.setCellFactory(view -> new ListCell<>() {
                    @Override protected void updateItem(Edge edge, boolean empty) {
                        super.updateItem(edge, empty);
                        setText(empty || edge == null ? null : (edge.inUse() ? "在用" : "历史") + "  ·  "
                                + name(edge.output()) + "  ·  " + EvidenceViews.position(edge.link().position())
                                + "  →  " + name(edge.link().input()));
                    }
                });
                list.getItems().setAll(usage.users());
                var action = seen.active() ? "停用" : "重新启用";
                var confirm = button("确认" + action, () -> {
                    if (seen == summary && showing()) commit(Action.SET_ACTIVE, w -> runtime.versions().setActive(w,
                            seen.current(), seen.active(), !seen.active(), usage.revision()), this::received);
                });
                confirm.disableProperty().bind(deliveryBusyProperty());
                var bar = Ui.toolbar(text(action + "前核对全部 " + usage.users().size() + " 处引用", "tool-title"),
                        Ui.spacer(), button("返回", this::refresh), confirm);
                root.setCenter(new BorderPane(list, bar, null, null, null));
                status.setText("仅调整选材资格并重新核实影响，已用版本、原件及历史位置均保留");
            }, this::usageFailed);
        }, this::usageFailed);
    }

    private void usageFailed(Code code) {
        checkingUsage = false;
        root.setCenter(formal.isSelected() ? main : journal);
        enable();
        failed(code);
    }

    private void received(Result<Receipt> result) {
        if (result.status() == Status.OK) {
            var receipt = result.value();
            if (receipt.key().action() != Action.SET_ACTIVE) {
                selected = receipt.versions().getFirst().saved();
                first = second = null;
            }
            message = "已提交  ·  影响 " + receipt.affected() + " 个成稿，原有引用仍使用原版";
        } else message = Feedback.describe(result.problem().code());
        status.setText(message);
    }

    @Override void deliveryChanged(boolean busy) {
        formal.setDisable(busy);
        actions.setDisable(busy);
        versions.setDisable(busy);
        left.setDisable(busy);
        right.setDisable(busy);
        enable();
        if (!busy && showing()) refresh();
    }

    private void clear() {
        summaries.invalidate();
        users.invalidate();
        names.invalidate();
        details.invalidate();
        records.clear();
        pages.clear();
        preview.clear();
        preview.setVisible(false);
        summary = null;
        detail = null;
        initialized = false;
        checkingUsage = false;
        currentIndex = -1;
        title.setText("原快照");
        title.setTooltip(null);
        enable();
        versions.getItems().clear();
        byVersion.clear();
        journal.getItems().clear();
        fields.getItems().clear();
        labels.clear();
    }

    @Override public void deactivate() {
        super.deactivate();
        clear();
    }
}
