package org.panelweft.app;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.*;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.ui.*;

abstract class EvidenceTab implements WorkspaceTab {
    final ProjectRuntime runtime;
    final FxWorkbench host;
    final Session session;
    final Ref exact;
    final BorderPane root = new BorderPane();
    final Label heading = StartViews.label("", "tool-title");
    final Label status = StartViews.label("", "muted");
    final Map<Ref, Caption> labels = new HashMap<>();
    private Location location;
    private boolean closed;
    private final EvidenceDelivery delivery;
    private final ReadOnlyBooleanWrapper busy = new ReadOnlyBooleanWrapper();
    private final Label progress = StartViews.label("", "muted");
    private final Button retry = new Button();

    EvidenceTab(ProjectRuntime runtime, FxWorkbench host, Location location) {
        this.runtime = runtime;
        this.host = host;
        this.session = location.session();
        this.exact = location.exact();
        this.location = location;
        root.getStyleClass().add("evidence");
        delivery = new EvidenceDelivery(session, runtime.projects(), runtime.commands(), Platform::runLater,
                this::alive, this::phaseChanged);
        progress.visibleProperty().bind(busy);
        progress.managedProperty().bind(busy);
        retry.setOnAction(event -> delivery.retry());
        retry.setVisible(false);
        retry.managedProperty().bind(retry.visibleProperty());
        retry.setGraphic(Icon.REFRESH.node());
        status.setMinWidth(0);
        var help = new Tooltip();
        help.textProperty().bind(status.textProperty());
        status.setTooltip(help);
        var footer = line(status, Ui.spacer(), progress, retry);
        footer.getStyleClass().add("evidence-status");
        root.setBottom(footer);
    }

    final Query query() { return new Query(session, UUID.randomUUID()); }
    final boolean alive() { return !closed && runtime.session().equals(Optional.of(session)); }

    final String name(Ref ref) {
        if (ref == null) return "无法定位";
        var info = labels.get(ref);
        if (info == null) return "版本缺失 · " + ref.version().value().toString().substring(0, 6);
        return info.name() + " V" + info.number() + (info.active() ? "" : "（已停用）");
    }

    static Set<Ref> references(List<Trace> traces) {
        var refs = new HashSet<Ref>();
        for (var trace : traces) for (var edge : trace.path()) {
            refs.add(edge.output());
            refs.add(edge.link().input());
            if (edge.currentInput() != null) refs.add(edge.currentInput());
        }
        return refs;
    }

    final String path(Trace trace, Direction direction) {
        var edges = direction == Direction.INPUTS ? trace.path() : trace.path().reversed();
        if (edges.isEmpty()) return "原件";
        StringBuilder text = new StringBuilder(name(edges.getFirst().output()));
        for (var edge : edges) {
            text.append(" 在「").append(EvidenceViews.position(edge.link().position())).append("」引用了 ")
                    .append(name(edge.link().input()));
        }
        return text.toString();
    }

    final void open(View view, Ref ref) {
        var destination = (view == View.EDIT || view == View.PAGE) && ref != null && !host.registered(view)
                ? View.HISTORY : view;
        host.open(EvidenceViews.at(destination, session, ref)).thenAccept(result -> {
            if (alive() && result.status() != Status.OK && result.problem().code() != Code.STALE_QUERY) {
                host.notifyUser("打开失败，请核对所选版本", Optional.of(result.problem()));
            }
        });
    }

    static Button button(String name, Runnable action) {
        var button = new Button(name);
        button.setOnAction(e -> action.run());
        return button;
    }

    static HBox line(Node... children) {
        var row = Ui.row(8, children);
        row.setMinWidth(0);
        return row;
    }

    static Label text(String title, String... styles) {
        var label = new Label(title);
        label.setMinWidth(0);
        label.getStyleClass().addAll(styles);
        return label;
    }

    static Button flat(String title, Icon icon, Runnable run) {
        var button = Ui.button(title, icon, run);
        button.getStyleClass().add("flat");
        return Ui.describe(button, title);
    }

    /** Preserve every command when the sidebars leave little horizontal room. */
    final void compact(double threshold, ButtonBase... buttons) {
        // A replaced toolbar must not be retained by the tab's width listener.
        var display = javafx.beans.binding.Bindings.when(root.widthProperty().lessThan(threshold))
                .then(ContentDisplay.GRAPHIC_ONLY).otherwise(ContentDisplay.LEFT);
        for (var button : buttons) button.contentDisplayProperty().bind(display);
    }

    /** Fit a virtualized row to the viewport, with room for cell insets and the scrollbar. */
    static HBox fitRow(ListView<?> list, HBox row) {
        row.setMinWidth(0);
        row.prefWidthProperty().bind(list.widthProperty().subtract(40));
        row.maxWidthProperty().bind(row.prefWidthProperty());
        return row;
    }

    static String usage(Use use) {
        return switch (use) {
            case SOURCE -> "出处";
            case SCRIPT -> "脚本";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            case REFERENCE_IMAGE -> "参考图";
            case MATERIAL -> "素材";
            case PANEL -> "格位";
        };
    }

    final Icon icon(Ref ref) {
        var info = labels.get(ref);
        return info == null ? Icon.FILE : Icon.kind(info.kind());
    }

    final Label asset(Ref ref) {
        var label = text(name(ref), "evidence-asset");
        label.setGraphic(icon(ref).node());
        label.setGraphicTextGap(8);
        var info = labels.get(ref);
        if (info == null || !info.active()) label.getStyleClass().add("issue-danger");
        return label;
    }

    final Button assetLink(Ref ref) {
        var link = flat(name(ref), icon(ref), () -> open(View.TRACE, ref));
        link.getStyleClass().add("asset-link");
        link.setMinWidth(0);
        link.setDisable(!labels.containsKey(ref));
        link.setTooltip(new Tooltip("依赖追溯 · " + name(ref)));
        return link;
    }

    /** Page references carry the exact output version as well as the panel position. */
    final Location pageSlot(Edge edge) {
        return edge.link().use() == Use.PANEL ? pageSlot(edge.output(), edge.link().position()) : null;
    }

    final Location pageSlot(Ref page, String reference) {
        if (!host.registered(View.PAGE)) return null;
        Position position = switch (reference) {
            case "TOP" -> Position.TOP;
            case "BOTTOM" -> Position.BOTTOM;
            case "FULL" -> Position.FULL;
            default -> null;
        };
        return position == null ? null : new Location(View.PAGE, session, page.asset(), page,
                null, null, position, null, null, null, null, null);
    }

    final Button slotLink(Location target) {
        String label = EvidenceViews.position(target.position().name());
        var link = button(label, () -> openSlot(target));
        link.getStyleClass().addAll("flat", "asset-link");
        link.setMinWidth(Region.USE_PREF_SIZE);
        link.setId("locate-slot-" + target.position().name().toLowerCase(Locale.ROOT));
        return Ui.describe(link, "打开" + name(target.exact()) + "，定位到" + label);
    }

    final void openSlot(Location target) {
        host.open(target).thenAccept(result -> {
            if (alive() && result.status() != Status.OK && result.problem().code() != Code.STALE_QUERY) {
                host.notifyUser(result.problem().message(), Optional.empty());
            }
        });
    }

    static <T> TableColumn<T, T> column(String title, double pref, double min,
                                        Function<T, Node> render, Function<T, String> description) {
        var col = new TableColumn<T, T>(title);
        col.setMinWidth(min);
        col.setPrefWidth(pref);
        col.setCellValueFactory(value -> new ReadOnlyObjectWrapper<>(value.getValue()));
        col.setCellFactory(ignored -> new TableCell<>() {
            @Override protected void updateItem(T value, boolean empty) {
                super.updateItem(value, empty);
                setText(null);
                if (empty || value == null) {
                    setGraphic(null);
                    setTooltip(null);
                    setAccessibleText(null);
                    return;
                }
                var label = description.apply(value);
                setAccessibleText(label);
                setTooltip(new Tooltip(label));
                var cell = render.apply(value);
                if (cell instanceof Region region) region.maxWidthProperty().bind(widthProperty().subtract(20));
                setGraphic(cell);
            }
        });
        col.setSortable(false);
        return col;
    }

    final boolean deliveryBusy() { return delivery.busy(); }
    final ReadOnlyBooleanProperty deliveryBusyProperty() { return busy.getReadOnlyProperty(); }
    void deliveryChanged(boolean busy) {}

    final boolean commit(Action action, Function<Write, CompletionStage<Result<Receipt>>> command,
                         Consumer<Result<Receipt>> feedback) {
        boolean accepted = delivery.submit(action, command, result -> {
            status.setText(result.status() == Status.OK ? "已提交" : Feedback.describe(result.problem().code()));
            feedback.accept(result);
        });
        if (!accepted) status.setText(deliveryBusy() ? "请先完成原操作的核对和交付" : "项目会话已失效");
        return accepted;
    }

    private void phaseChanged(EvidenceDelivery.Phase phase) {
        boolean pending = deliveryBusy();
        progress.setGraphic(switch (phase) {
            case IDLE -> null;
            case UNKNOWN, ACK_FAILED -> Icon.WARNING.node();
            default -> Icon.CLOCK.node();
        });
        progress.setText(switch (phase) {
            case IDLE -> "";
            case SUBMITTING -> "正在提交…";
            case UNKNOWN -> "结果待核对，请保留原始输入";
            case CHECKING -> "正在核对原操作…";
            case ACKNOWLEDGING -> "正在确认交付…";
            case ACK_FAILED -> "确认交付失败，请重试";
        });
        retry.setVisible(phase == EvidenceDelivery.Phase.UNKNOWN || phase == EvidenceDelivery.Phase.ACK_FAILED);
        retry.setText(phase == EvidenceDelivery.Phase.UNKNOWN ? "核对原操作" : "重试确认");
        if (busy.get() != pending) {
            busy.set(pending);
            deliveryChanged(pending);
        }
        if (!pending) host.refreshPending();
    }

    abstract void refresh();
    @Override public Location location() { return location; }
    @Override public Node content() { return root; }
    @Override public void activate(Location target) {
        location = target;
        if (!deliveryBusy()) refresh();
    }
    @Override public void deactivate() {}
    @Override public boolean dirty() { return deliveryBusy(); }
    @Override public Set<TabAction> enabled() { return Set.of(); }
    @Override public CompletionStage<Result<Unit>> execute(TabAction action) {
        return FxWorkbench.failure(Code.STATE_CONFLICT, "请使用选中项的操作");
    }
    @Override public CompletionStage<Result<Leave>> requestLeave() {
        return FxWorkbench.success(dirty() ? Leave.CANCEL : Leave.CLEAN);
    }
    @Override public CompletionStage<Result<Unit>> discardConfirmed() {
        return dirty() ? FxWorkbench.failure(Code.STATE_CONFLICT, "请先核对操作") : FxWorkbench.success(Unit.DONE);
    }
    @Override public void close() { closed = true; labels.clear(); }
}
