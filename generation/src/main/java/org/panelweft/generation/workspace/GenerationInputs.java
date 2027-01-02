package org.panelweft.generation.workspace;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import javafx.scene.control.*;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

import static org.panelweft.generation.workspace.StudioTab.*;

/** A row represents a business link, not just an asset. Loading never determines prompt order. */
final class GenerationInputs extends VBox {
    private enum State { LOADING, READY, UNAVAILABLE, FAILED, LOCAL, REMOVED }

    private final GenerationTab owner;
    private final GenerationWorkspace studio;
    private final boolean locked;
    private final Map<Link, Row> rows = new LinkedHashMap<>();

    GenerationInputs(GenerationTab owner, boolean locked) {
        super(6);
        this.owner = owner;
        this.studio = owner.studio;
        this.locked = locked;
    }

    boolean blocked() {
        return rows.values().stream().anyMatch(row -> row.selected && row.state != State.READY);
    }

    List<Link> selected() {
        // Match the stable role/scene grouping used at confirmation. Each group keeps row order.
        return rows.values().stream().filter(row -> row.selected && row.state == State.READY)
                .map(row -> row.link).sorted(Comparator.comparing(Link::use)).toList();
    }

    Detail detail(Link link) { return rows.get(link).detail; }

    void add(Link link, boolean include) {
        if (rows.containsKey(link)) return;
        var row = new Row(link, include);
        rows.put(link, row);
        getChildren().add(row);
        row.load();
    }

    /** The picker selects versions, not positions. Never manufacture a second position on a re-click. */
    void pick(Ref ref, Use use) {
        if (locked || owner.closed) return;
        var matches = rows.values().stream().filter(row -> row.link.input().equals(ref)
                && row.link.use() == use).toList();
        if (matches.isEmpty()) {
            add(new Link(ref, use, "text-" + UUID.randomUUID(), null, null, null), true);
            owner.inputChanged(true);
            return;
        }
        for (var row : matches) {
            if (row.state == State.REMOVED) {
                row.restore();
                return;
            }
        }
        boolean retried = false;
        for (var row : matches) {
            if (row.retryable()) {
                row.load();
                retried = true;
            }
        }
        owner.message.setText(retried ? "正在重试原位置的读取" : "此版本已列出，请在对应位置勾选");
    }

    private final class Row extends VBox {
        final Link link;
        boolean selected;
        State state;
        Detail detail;
        int ticket;

        Row(Link link, boolean selected) {
            super(4);
            this.link = link;
            this.selected = selected;
            setUserData(link);
            getStyleClass().add("generation-input");
        }

        boolean retryable() { return state == State.FAILED || state == State.UNAVAILABLE; }

        String position() {
            return link.position()
                    + (link.note() == null || link.note().isBlank() ? "" : " · " + link.note());
        }

        void load() {
            if (owner.closed || state != null && !retryable()) return;
            boolean retry = state != null;
            int request = ++ticket;
            state = State.LOADING;
            getChildren().setAll(wrap(position() + " · 读取关联版本…"));
            if (selected || retry) owner.inputChanged(false);
            CompletableFuture.completedFuture(link).thenCompose(input -> studio.assets.detail(studio.query(), input.input()))
                    .whenCompleteAsync((reply, error) -> {
                        if (owner.closed || ticket != request || state != State.LOADING) return;
                        if (error != null || reply == null || reply.status() != Status.OK
                                || !link.input().equals(reply.value().info().ref())) {
                            problem(State.FAILED, "无法读取指定版本");
                        } else {
                            display(reply.value());
                        }
                        if (selected || retry) owner.inputChanged(false);
                    }, studio::runLater);
        }

        void problem(State reason, String text) {
            state = reason;
            var retry = Ui.button("重试", Icon.REFRESH, this::load);
            var actions = new FlowPane(8, 4, retry);
            if (!locked) actions.getChildren().add(Ui.button("移除此项", Icon.TRASH, () ->
                    owner.confirm("从本次生成移除？", position() + " 将不参与本次提示词和新画格的引用，原稿不变。", this::remove)));
            getChildren().setAll(wrap(position() + " · " + text
                    + (selected ? "。请先处理此项再预览" : "。未选用")), actions);
        }

        void remove() {
            if (locked || !retryable()) return;
            selected = false;
            state = State.REMOVED;
            ticket++;
            getChildren().clear();
            GenerationInputs.this.getChildren().remove(this);
            owner.inputChanged(true);
            owner.message.setText("已移除 " + position() + "。请核对其余输入后重新预览");
        }

        void restore() {
            int index = (int) rows.values().stream().takeWhile(row -> row != this)
                    .filter(row -> row.state != State.REMOVED).count();
            GenerationInputs.this.getChildren().add(index, this);
            state = null;
            selected = true;
            load();
            owner.inputChanged(true);
            owner.message.setText("正在恢复 " + position());
        }

        void display(Detail value) {
            detail = value;
            String type = switch (detail.kind()) {
                case SCENE -> "场景";
                case CHARACTER -> "角色";
                case PROP -> "道具";
                case SCRIPT -> "脚本";
                case IMAGE -> "参考图";
                default -> "关联资产";
            };
            var line = new FlowPane(8, 4);
            String title = type + " · " + caption(detail);
            if (link.use() == Use.CHARACTER || link.use() == Use.SCENE) {
                if (!GenerationTab.usable(detail)
                        || detail.kind() != (link.use() == Use.CHARACTER ? Kind.CHARACTER : Kind.SCENE)
                        || !(detail.content() instanceof TextContent) || link.sourceNovel() != null) {
                    problem(State.UNAVAILABLE, title + " · 此位置暂不可用于文字生成");
                    return;
                }
                state = State.READY;
                var choose = new CheckBox(title);
                choose.setWrapText(true);
                choose.setSelected(selected);
                choose.setDisable(locked);
                choose.setOnAction(event -> {
                    if (locked || owner.closed || state != State.READY) return;
                    selected = choose.isSelected();
                    owner.inputChanged(true);
                });
                line.getChildren().add(choose);
            } else {
                state = State.LOCAL;
                line.getChildren().add(wrap(title + " · 仅供本地查看，不发送此类内容"));
            }
            getChildren().setAll(owner.inputLabel(link, position()), line);
            var ref = link.input();
            line.getChildren().addAll(owner.go("查看", Icon.HISTORY, studio.at(View.HISTORY, ref)),
                    owner.go("依赖", Icon.GRAPH, studio.at(View.TRACE, ref)));
            if (detail.content() instanceof ImageContent image)
                getChildren().add(more("本地参考", new Picture(owner, caption(detail)).load(image.resource())));
            detail.effective().stream().filter(item -> item.use() == Use.REFERENCE_IMAGE || item.use() == Use.PROP)
                    .forEach(item -> add(item, false));
        }
    }
}
