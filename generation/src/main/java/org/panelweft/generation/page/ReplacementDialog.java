package org.panelweft.generation.page;

import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletionStage;

import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import org.panelweft.api.*;
import org.panelweft.ui.Icon;
import org.panelweft.ui.Ui;

/** Select exact versions, stage a Swap, then explicitly confirm the preview in the same dialog. */
final class ReplacementDialog extends PageCommandDialog {
    private record Frame(AssetId id, String name) {
        @Override public String toString() { return name; }
    }

    private record Version(Ref ref, long number) {
        @Override public String toString() { return "V" + number; }
    }

    private record Review(Choice choice, String title) {
        @Override public String toString() { return title; }
    }

    private record Reason(Issue issue, ComboBox<Review> choice, TextField reason) {}

    private final Session session;
    private final Ref page;
    private final Position position;
    private final UUID step;
    private final ReplacementService service;
    private final AssetQueryService queries;
    private final DraftService drafts;
    private final PagePreviewLoader loader;
    private final Map<AssetId, Frame> frames = new LinkedHashMap<>();
    private final Map<Position, ComboBox<Version>> selections = new EnumMap<>(Position.class);
    private final List<Reason> reasons = new ArrayList<>();
    private final VBox changes = new VBox(6);
    private final Button preview = Ui.button("预览换图", Icon.EYE, this::preview);
    private PageDraftCoordinator coordinator;
    private ReplacementHints hints;
    private ReplacementDraft staged;
    private Swap restored;

    static Optional<Receipt> show(Node owner, Session session, Ref page, Position position, UUID step,
                                  ReplacementService service, AssetQueryService queries, DraftService drafts) {
        return show(owner, session, page, position, step, service, queries, drafts, null);
    }

    static Optional<Receipt> show(Node owner, Session session, Ref page, Position position, UUID step,
                                  ReplacementService service, AssetQueryService queries, DraftService drafts,
                                  DraftId id) {
        return show(owner, session, page, position, step, service, queries, drafts, id, null);
    }

    static Optional<Receipt> show(Node owner, Session session, Ref page, Position position, UUID step,
                                  ReplacementService service, AssetQueryService queries, DraftService drafts,
                                  DraftId id, PagePreviewLoader loader) {
        var dialog = new ReplacementDialog(owner, session, page, position, step, service, queries, drafts, loader);
        return dialog.open(() -> dialog.load(id));
    }

    private ReplacementDialog(Node owner, Session session, Ref page, Position position, UUID step,
                               ReplacementService service, AssetQueryService queries, DraftService drafts,
                               PagePreviewLoader loader) {
        super(owner, "逐格换图", "确认换图", "swap-submit");
        this.session = session;
        this.page = page;
        this.position = position;
        this.step = step;
        this.service = service;
        this.queries = queries;
        this.drafts = drafts;
        this.loader = loader;
        preview.setId("swap-preview");
    }

    private void load(DraftId id) {
        if (id != null) {
            run("正在核对换图草稿…", service.restore(session, drafts, page, id), recovered -> {
                coordinator = recovered.drafts();
                restored = recovered.preview().swap();
                populate(recovered.preview().hints());
            });
        } else {
            run("正在查找换图草稿…", service.latestSwapDraft(session, drafts, page), head -> {
                if (head.isPresent()) load(head.get().id());
                else fresh();
            });
        }
    }

    private void fresh() {
        fields.getChildren().clear();
        run("正在读取画格和影响…", service.loadHints(session, page), actual -> {
            restored = null;
            coordinator = new PageDraftCoordinator(drafts, new DraftId(UUID.randomUUID()), session, Swap.class, false);
            populate(actual);
        });
    }

    private void populate(ReplacementHints actual) {
        hints = actual;
        run("正在读取可用画格…", FrameQueries.search(queries, session, null), summaries -> {
            for (var summary : summaries) {
                if (summary.active()) frames.put(summary.id(), new Frame(summary.id(), summary.name()));
            }
            hints.layout().slots().forEach(slot -> slot(hints.at(slot.position()).orElseThrow()));
            var review = new VBox(8);
            for (var issue : hints.issues()) {
                if (issue.kind() == IssueKind.CHANGED && issue.state() != IssueState.KEPT
                        && issue.state() != IssueState.RESOLVED) reason(review, issue);
            }
            if (!review.getChildren().isEmpty()) {
                var section = Ui.section("其他影响决定", review);
                section.setExpanded(restored != null && !restored.otherDecisions().isEmpty());
                fields.getChildren().add(section);
            }
            fields.getChildren().addAll(preview, changes);
            status.setText(restored == null ? "只为需要替换的位置选择版本。" : "已恢复换图草稿，请重新预览并确认。");
        });
    }

    private void slot(ReplacementHints.PositionHint hint) {
        Position place = hint.position();
        String id = "swap-" + place.name().toLowerCase(Locale.ROOT);
        var heading = Ui.label(name(place) + " · " + describe(hint.actual(), hint), "section");
        if (place == position) heading.getStyleClass().add("accent");
        var asset = new ComboBox<Frame>();
        asset.setId(id + "-asset");
        asset.setAccessibleText(name(place) + "替换画格");
        asset.setMaxWidth(Double.MAX_VALUE);
        asset.setMinWidth(90);
        HBox.setHgrow(asset, Priority.ALWAYS);
        asset.getItems().setAll(frames.values());
        var version = new ComboBox<Version>();
        version.setId(id + "-version");
        version.setAccessibleText(name(place) + "替换版本");
        version.setPromptText("保留原图");
        version.setPrefWidth(116);
        selections.put(place, version);
        Ref replacement = restored == null ? null : restored.selected().stream()
                .filter(c -> c.position() == place).map(SlotChange::replacement).findFirst().orElse(null);
        var selected = replacement == null ? hint.actual() : replacement;
        asset.setValue(frames.get(selected.asset()));
        options(hint, version, selected.asset(), replacement);
        asset.setOnAction(event -> {
            version.getItems().clear();
            invalidate();
            if (asset.getValue() == null) return;
            AssetId requested = asset.getValue().id();
            run("正在读取可选版本…", service.offerFrame(session, hints, place, requested), updated -> {
                hints = updated;
                options(updated.at(place).orElseThrow(), version, requested, null);
                if (version.getItems().isEmpty()) status.setText("该画格没有其他可用版本。");
            });
        });
        version.setOnAction(event -> invalidate());
        var keep = Ui.button("保留", Icon.UNDO, () -> {
            version.getSelectionModel().clearSelection();
            invalidate();
        });
        var row = new VBox(4, heading, Ui.row(6, asset, version, keep));
        for (Issue cause : hint.causes()) {
            String kind = switch (cause.kind()) {
                case CHANGED -> "引用版本有变化";
                case BROKEN -> "原件不可读";
                case DISABLED -> "引用已停用";
            };
            String state = switch (cause.state()) {
                case OPEN -> "待核对";
                case DEFERRED -> "已暂缓";
                case TO_UPDATE -> "待更新";
                case KEPT -> "已保留";
                case RESOLVED -> "已解决";
            };
            row.getChildren().add(Ui.label(kind + " · " + state, "muted"));
        }
        fields.getChildren().add(row);
    }

    private void options(ReplacementHints.PositionHint hint, ComboBox<Version> box, AssetId asset, Ref selected) {
        for (VersionInfo item : hint.versions()) {
            if (!asset.equals(item.ref().asset()) || hint.actual().equals(item.ref())
                    || item.content() != Access.AVAILABLE || !item.ability().readable()
                    || !item.ability().selectable()) continue;
            var version = new Version(item.ref(), item.versionNumber());
            box.getItems().add(version);
            if (item.ref().equals(selected)) box.setValue(version);
        }
    }

    private String describe(Ref ref, ReplacementHints.PositionHint hint) {
        var frame = frames.get(ref.asset());
        String version = hint.versions().stream().filter(v -> v.ref().equals(ref))
                .map(v -> " V" + v.versionNumber()).findFirst().orElse("");
        return (frame == null ? "已用画格" : frame.name()) + version;
    }

    private static String name(Position place) {
        return switch (place) {
            case FULL -> "整格";
            case TOP -> "上格";
            case BOTTOM -> "下格";
        };
    }

    private void reason(VBox review, Issue issue) {
        var choice = new ComboBox<Review>();
        choice.getItems().addAll(new Review(null, "不作决定"), new Review(Choice.KEEP, "保留"),
                new Review(Choice.DEFER, "暂缓"), new Review(Choice.MANUAL, "手动更新"),
                new Review(Choice.GENERATE, "重新生成"));
        choice.getSelectionModel().selectFirst();
        var reason = new TextField();
        reason.setPromptText("选择后填写理由");
        HBox.setHgrow(reason, Priority.ALWAYS);
        if (restored != null) {
            for (Decision decision : restored.otherDecisions()) {
                if (!issue.id().equals(decision.issue())) continue;
                choice.getItems().stream().filter(r -> r.choice() == decision.choice()).findFirst()
                        .ifPresent(choice::setValue);
                reason.setText(decision.reason());
            }
        }
        choice.setOnAction(event -> invalidate());
        reason.textProperty().addListener((p, old, text) -> invalidate());
        var places = hints.layout().slots().stream().map(Slot::position)
                .filter(p -> IssueHintAssembler.declares(issue, p)).map(ReplacementDialog::name).toList();
        var label = new Label(String.join("、", places) + " · 引用变更 " + (reasons.size() + 1));
        review.getChildren().add(new VBox(4, label, Ui.row(6, choice, reason)));
        reasons.add(new Reason(issue, choice, reason));
    }

    private void invalidate() {
        unstaged = true;
        changes.getChildren().clear();
        staged = null;
        status.setText("请重新预览换图。");
        refresh();
    }

    private void preview() {
        var selected = new ArrayList<SlotChange>();
        selections.forEach((place, box) -> {
            if (box.getValue() != null) selected.add(new SlotChange(place, hints.at(place).orElseThrow().actual(),
                    box.getValue().ref()));
        });
        var decisions = new ArrayList<Decision>();
        for (Reason row : reasons) {
            Choice choice = row.choice().getValue().choice();
            if (choice == null) continue;
            var result = service.issueDecision(hints, row.issue().id(), row.issue().revision(), choice,
                    row.reason().getText());
            if (result.status() != Status.OK) {
                status.setText(result.problem().message());
                return;
            }
            decisions.add(result.value());
        }
        staged = null;
        changes.getChildren().clear();
        run("正在暂存换图预览…", service.preview(session, coordinator, hints, selected, decisions,
                restored == null ? null : restored.sourceNote(), restored == null ? null : restored.changeNote()),
                draft -> {
                    unstaged = false;
                    if (loader == null) showPreview(draft, Map.of());
                    else images(draft);
                });
    }

    private void images(ReplacementDraft draft) {
        PageLayout after = hints.layout();
        for (SlotChange change : draft.swap().selected()) {
            after = PageLayoutModel.selectFrame(after, change.position(), change.replacement());
        }
        var profile = new PageRenderProfile(300, 425, 10, 4, 10, "#ffffff", 8, 150);
        var loaded = loader.load(session, after, profile).thenApplyAsync(result -> {
            if (result.status() != Status.OK) return PageResults.<Map<Position, Image>>copyFailure(result);
            Map<Position, Image> images = new EnumMap<>(Position.class);
            for (var change : draft.swap().selected()) {
                var bytes = result.value().images().get(change.position()).bytes();
                var image = new Image(new ByteArrayInputStream(bytes), 116, 72, true, true);
                if (image.isError()) return PageResults.<Map<Position, Image>>failed(Code.RESOURCE_UNREADABLE,
                        "图像无法预览，草稿已保留。");
                images.put(change.position(), image);
            }
            return PageResults.ok(images);
        });
        run("正在核实原件…", loaded, images -> showPreview(draft, images));
    }

    private void showPreview(ReplacementDraft draft, Map<Position, Image> images) {
        staged = draft;
        for (SlotChange change : draft.swap().selected()) {
            var hint = hints.at(change.position()).orElseThrow();
            var label = new Label(name(change.position()) + "    " + describe(change.original(), hint)
                    + " → " + describe(change.replacement(), hint));
            label.setWrapText(true);
            if (images.containsKey(change.position())) label.setGraphic(new ImageView(images.get(change.position())));
            changes.getChildren().add(label);
        }
        status.setText("已暂存。请核对 " + draft.swap().selected().size() + " 处换图及 "
                + draft.swap().otherDecisions().size() + " 项决定，确认后生成新页版。");
    }

    @Override boolean ready() { return staged != null; }

    @Override CompletionStage<Result<Receipt>> write(OperationId id, boolean lookup) {
        return lookup ? service.reconcile(session, coordinator, staged, id)
                : service.commit(session, coordinator, staged, id, step);
    }

    @Override void failed(Result<?> result) {
        if (result.status() == Status.CHECK) {
            staged = null;
            status.setText("页面或影响依据已变化，已保留本次草稿。请重新打开并核对。");
        } else if (coordinator == null && result.problem().code() == Code.STATE_CONFLICT) {
            fields.getChildren().setAll(Ui.button("保留原稿，另建换图稿", Icon.PLUS, this::fresh));
        }
    }
}
