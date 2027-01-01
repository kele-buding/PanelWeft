package org.panelweft.app;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Predicate;
import javax.imageio.ImageIO;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.*;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.editor.model.ImportItemState;
import org.panelweft.editor.ui.*;
import org.panelweft.ui.Location;
import org.panelweft.ui.TabAction;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;

import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** Path D. Native file chooser results are supplied at the selection boundary. All documents,
 * commands, events, previews, drafts, receipts and windows belong to the production project. */
public final class EditorImportProbe {
    private static final String BOOK = "雾港来信";
    private static final String ORIGINAL = "雨停时，灯塔还亮着。\n林遥摊开航海图，在小岛的背面找到了旧邮局。";
    private static final String REVISED = ORIGINAL + "\n窗里有人朝她挥了挥手。";
    private static final String PROLOGUE = "天还没亮，船已经离开了码头。\n邮包里最后一封信，写给一座消失的小岛。";

    private final LifecycleProbe windows;
    private final Desktop.ProjectWindow project;
    private final Stage stage;
    private final Session session;
    private final Path out;

    private EditorImportProbe(LifecycleProbe windows, Path out) throws Exception {
        this.windows = windows;
        this.out = out;
        ok(fx(() -> windows.desktop().sample(windows.root())));
        project = fx(() -> windows.desktop().windows().getFirst());
        stage = project.stage();
        session = project.context().session();
        pictures(stage);
        size(stage, 1280, 800);
    }

    private Node content() { return active(project).content(); }
    private Detail detail(Ref ref) { return ok(project.runtime().queries().detail(query(project), ref)); }
    private Summary summary(Ref ref) { return ok(project.runtime().queries().summary(query(project), ref.asset())); }
    private TreeView<?> tree() { return (TreeView<?>) node(stage, "#asset-tree"); }

    private <T extends Node> T find(Class<T> type) {
        return content().lookupAll("*").stream().filter(type::isInstance).map(type::cast).findFirst().orElse(null);
    }

    private <T extends Node> T pane(Class<T> type) throws Exception {
        until(() -> find(type) != null);
        return fx(() -> find(type));
    }

    private Button button(String text) {
        return content().lookupAll(".button").stream()
                .filter(n -> n instanceof Button b && b.isVisible() && text.equals(b.getText()))
                .map(Button.class::cast).findFirst().orElse(null);
    }

    private void press(String text) throws Exception {
        until(() -> button(text) != null && !button(text).isDisabled() && button(text).getWidth() > 0);
        change(() -> button(text).fire());
    }

    private void changeTitle(String before, String after) throws Exception {
        change(() -> {
            var field = content().lookupAll(".text-field").stream()
                    .filter(n -> n instanceof TextField f && before.equals(f.getText()))
                    .map(TextField.class::cast).findFirst().orElseThrow();
            check(field.isEditable() && !field.isDisabled(), "Chapter title locked");
            field.setText(after);
        });
    }

    private void treeVersion(String name, int version) throws Exception {
        until(() -> !tree().isDisabled() && tree().lookupAll(".tree-cell").stream().anyMatch(n ->
                n instanceof TreeCell<?> c && !c.isEmpty() && c.lookup(".tree-asset") instanceof Label title
                        && title.getText().equals(name) && c.getTooltip().getText().contains("V" + version)));
    }

    private void openFromTree(String name, int version) throws Exception {
        input(stage, "asset-search", name);
        treeVersion(name, version);
        change(() -> {
            check(tree().getExpandedItemCount() == 3, "Expected one asset after search for " + name);
            tree().getSelectionModel().select(2);
            key(tree(), KeyCode.ENTER);
        });
    }

    private void capture(String page, int width, String... actions) throws Exception {
        int height = switch (width) {
            case 865 -> 592;
            case 1024 -> 768;
            case 1280 -> 800;
            case 1440 -> 900;
            default -> throw new IllegalArgumentException();
        };
        size(stage, width, height);
        Runnable verify = () -> {
            if (active(project) instanceof LibraryTab && hasImage(content())) {
                var image = find(ImageView.class);
                for (var parent = image.getParent(); parent != null; parent = parent.getParent()) {
                    if (parent instanceof ScrollPane scroll) {
                        var bounds = scroll.getContent().sceneToLocal(image.localToScene(image.getBoundsInLocal()));
                        check(bounds.getMinX() >= 0 && bounds.getMaxX() <= scroll.getViewportBounds().getWidth() + 1,
                                "Clipped image preview " + page + " at " + width);
                        break;
                    }
                }
                for (var node : content().lookupAll(".list-cell .badge")) {
                    if (node instanceof Label badge && badge.getWidth() > 0) {
                        check(badge.getWidth() >= badge.prefWidth(-1) - 1,
                                "Clipped asset badge " + badge.getText() + " at " + width);
                    }
                }
            }
            for (String label : actions) {
                var target = button(label);
                check(target != null && target.getWidth() >= target.prefWidth(-1) - 1,
                        "Missing or clipped action " + page + " / " + label + " at " + width);
            }
        };
        if (fx(() -> stage.getScene().getWidth() != width || stage.getScene().getHeight() != height)) {
            System.out.printf("NOT RUN native Scene %dx%d, checking live root%n", width, height);
            WorkbenchProbe.liveRoot(project, out, width, height, "-" + page, verify);
        } else {
            change(verify);
            windows.pair(stage, page + "-" + width);
        }
    }

    private void open(Location target) throws Exception { ok(fx(() -> project.host().open(target))); }

    private void reuse(EditTab editor, Ref exact) throws Exception {
        var id = new Location(View.EDIT, session, exact.asset(), null, null, null,
                null, null, null, null, null, null);
        for (var target : List.of(id, EvidenceViews.at(View.EDIT, session, exact))) {
            open(target);
            check(fx(() -> active(project) == editor && !editor.isReadOnly() && exact.equals(editor.baseRef())
                    && project.host().tabs().getTabs().stream().filter(t -> t.getUserData() instanceof EditTab tab
                    && !tab.isReadOnly() && exact.asset().equals(tab.location().asset())).count() == 1),
                    "Mixed current novel routes duplicated the writable editor");
        }
    }

    private void book() throws Exception {
        var file = Files.writeString(windows.root().resolve(BOOK + ".txt"), ORIGINAL, StandardCharsets.UTF_8);
        change(() -> {
            var menu = node(stage, "#side-library").lookupAll(".menu-button").stream()
                    .filter(n -> n instanceof MenuButton m && m.getText().equals("导入"))
                    .map(MenuButton.class::cast).findFirst().orElseThrow();
            check(!menu.isDisabled() && menu.isVisible(), "Import menu unavailable");
            menu.getItems().stream().filter(item -> item.getText().equals("导入原文…")).findFirst().orElseThrow().fire();
        });
        var importer = pane(NovelImportPane.class);
        check(ORIGINAL.equals(ok(fx(() -> {
            importer.controller().chooseFile(file);
            return importer.controller().readSource();
        }))), "Strict UTF-8 read changed the source");
        until(() -> find(TextArea.class) != null && ORIGINAL.equals(find(TextArea.class).getText())
                && !find(TextArea.class).isEditable());
        changeTitle("第一章", "停雨时分");
        capture("txt-preview", 865, "选择 TXT…", "确认导入");
        capture("txt-preview", 1280, "选择 TXT…", "确认导入");
        input(stage, "asset-search", BOOK);
        until(() -> !tree().isDisabled() && tree().getExpandedItemCount() == 1);
        press("确认导入");
        pane(NovelEditorPane.class);
        var editor = fx(() -> (EditTab) active(project));
        var first = fx(editor::baseRef);
        treeVersion(BOOK, 1);
        check(fx(() -> first.equals(importer.controller().savedRef()) && !editor.isReadOnly()
                && ORIGINAL.equals(find(TextArea.class).getText())), "Wrong editor after TXT import");
        change(() -> find(TextArea.class).setText(REVISED));
        reuse(editor, first);
        check(fx(() -> editor.dirty() && REVISED.equals(find(TextArea.class).getText())), "Lost chapter edits");
        press("新增章节");
        changeTitle("新章节", "出航前夜");
        change(() -> find(TextArea.class).setText(PROLOGUE));
        press("上移");
        for (int width : new int[]{865, 1024, 1440, 1280}) {
            capture("novel-reorder", width, "上移", "下移", "新增章节", "保存");
        }
        press("保存");
        until(() -> !editor.dirty() && editor.baseRef() != null && !first.equals(editor.baseRef()));
        var current = summary(first);
        var saved = current.current();
        var book = (NovelContent) detail(saved).content();
        check(current.versionCount() == 2 && book.chapters().stream().map(ChapterEntry::title).toList()
                .equals(List.of("出航前夜", "停雨时分")), "Novel combination or chapter order changed");
        check(((TextContent) detail(book.chapters().getFirst().chapter()).content()).text().equals(PROLOGUE)
                && ((TextContent) detail(book.chapters().getLast().chapter()).content()).text().equals(REVISED),
                "Saved chapter text differs from input");
        treeVersion(BOOK, 2);
        reuse(editor, saved);
        open(EvidenceViews.at(View.EDIT, session, first));
        pane(NovelEditorPane.class);
        check(fx(() -> active(project) instanceof EditTab history && history != editor && history.isReadOnly()
                && first.equals(history.baseRef()) && !history.enabled().contains(TabAction.SAVE)
                && !find(TextArea.class).isEditable() && ORIGINAL.equals(find(TextArea.class).getText())),
                "Historical novel replaced or followed the current editor");
        check(fx(() -> button("保存") == null || button("保存").isDisabled()), "Historical novel offers saving");
        capture("novel-history", 1280);
        reuse(editor, saved);
        openFromTree("出航前夜", 1);
        until(() -> active(project) instanceof HistoryTab
                && book.chapters().getFirst().chapter().equals(active(project).location().exact()));
        System.out.println("D1 PASS UTF-8 preview, new chapter, reordered whole-book V2, tree events, "
                + "current ID/exact reuse with dirty content, historical V1 and chapter detail");
    }

    private Path picture(String name, int panel, String format) throws Exception {
        var path = windows.root().resolve(name + "." + format);
        check(ImageIO.write(SampleProject.draw(panel), format, path.toFile()), "Could not write fixture");
        return path;
    }

    private List<Ref> batch(Kind kind, List<Path> paths) throws Exception {
        open(EvidenceViews.at(View.LIBRARY, session, null));
        press("导入图片…");
        var pane = pane(ImageImportPane.class);
        // Supply only the native chooser's return value. The form builds the batch on the actual button press.
        var accept = ImageImportPane.class.getDeclaredMethod("acceptFiles", List.class);
        accept.setAccessible(true);
        fx(() -> {
            var kinds = (ComboBox<?>) pane.lookup(".combo-box");
            kinds.getSelectionModel().select(kind == Kind.IMAGE ? 0 : 1);
            accept.invoke(pane, paths);
            return null;
        });
        press("开始导入");
        until(() -> pane.controller().batch() != null && pane.controller().leaveBlockReason() == null);
        var batch = fx(() -> pane.controller().batch());
        check(batch.kind() == kind && batch.summaryBalanced() && batch.total() == paths.size()
                && batch.successCount() == paths.size() && batch.items().stream()
                .map(ImportItemState::currentKey).distinct().count() == paths.size(), batch.summary());
        for (var item : batch.items()) {
            var result = detail(item.savedRef());
            check(item.receipt().key().equals(item.currentKey()) && result.kind() == kind
                    && result.name().equals(item.name()) && result.info().origin() == Origin.IMPORTED
                    && result.info().versionNumber() == 1 && result.content() instanceof ImageContent,
                    "Wrong per-item import result");
        }
        String page = kind == Kind.IMAGE ? "image-batch" : "frame-batch";
        capture(page, 865, "开始导入", "返回资产管理");
        capture(page, 1280, "开始导入", "返回资产管理");
        press("返回资产管理");
        until(() -> find(ImageImportPane.class) == null);
        return batch.items().stream().map(ImportItemState::savedRef).toList();
    }

    private static boolean hasImage(Node root) {
        return root.lookupAll(".image-view").stream().anyMatch(n -> n instanceof ImageView view
                && view.getImage() != null && !view.getImage().isError() && view.getImage().getWidth() > 0);
    }

    private void preview(Ref ref) throws Exception {
        var item = detail(ref);
        openFromTree(item.name(), (int) item.info().versionNumber());
        if (item.kind() == Kind.FRAME) {
            until(() -> active(project).location().view() == View.FRAME
                    && ref.equals(active(project).location().exact()) && hasImage(content()));
            press("在资产管理中查看");
        }
        until(() -> active(project) instanceof LibraryTab tab && tab.controller().detail().detail() != null
                && ref.equals(tab.controller().detail().shownRef()) && hasImage(content()));
    }

    private void media() throws Exception {
        var images = batch(Kind.IMAGE, List.of(picture("海岬日照", 5, "png"), picture("邮差袖章", 4, "jpg")));
        preview(images.getLast());
        capture("image-preview", 865, "版本历史");
        capture("image-preview", 1280, "版本历史");
        var frames = batch(Kind.FRAME, List.of(picture("迎风", 1, "jpg"), picture("听潮", 2, "jpg")));
        var frame = frames.getFirst();
        preview(frame);
        press("追加手修稿…");
        var hand = pane(HandEditPane.class);
        until(() -> hand.controller().state().baseLoaded());
        var revision = picture("迎风改稿", 4, "png");
        ok(fx(() -> hand.controller().chooseFile(revision)));
        capture("frame-append", 865, "选择手修文件…", "保存");
        capture("frame-append", 1280, "选择手修文件…", "保存");
        press("保存");
        until(() -> hand.controller().savedRef() != null && !active(project).dirty());
        var changed = fx(() -> hand.controller().savedRef());
        // The hand-edited picture comes from an external file. Core records it as IMPORTED.
        check(changed.asset().equals(frame.asset()) && !frame.equals(changed) && summary(frame).versionCount() == 2
                && detail(changed).info().origin() == Origin.IMPORTED && !detail(frame).content().equals(detail(changed).content()),
                "Hand edit did not append a distinct V2 to the imported frame");
        treeVersion("迎风", 2);
        press("返回资产管理");
        until(() -> find(HandEditPane.class) == null);
        preview(changed);
        press("版本历史");
        until(() -> active(project) instanceof LibraryTab tab && tab.controller().versions().size() == 2);
        capture("frame-versions", 1280, "追加手修稿…");
        select(item -> item instanceof VersionInfo version && version.ref().equals(frame));
        until(() -> active(project) instanceof LibraryTab tab && frame.equals(tab.controller().detail().shownRef())
                && hasImage(content()));
        check(fx(() -> button("追加手修稿…") == null || button("追加手修稿…").isDisabled()),
                "Historical frame offers editing");
        capture("frame-history", 1280, "版本历史");
        select(item -> item instanceof VersionInfo version && version.ref().equals(changed));
        until(() -> active(project) instanceof LibraryTab tab && changed.equals(tab.controller().detail().shownRef())
                && hasImage(content()) && button("追加手修稿…") != null);
        System.out.println("D2 PASS separate PNG/JPEG material and frame batches, individual receipts, "
                + "controlled image preview, appended hand edit, frame V1/V2 history");
        reference(images.getLast());
    }

    private void select(Predicate<Object> matches) throws Exception {
        until(() -> {
            for (var n : content().lookupAll(".list-view")) {
                if (!(n instanceof ListView<?> list)) continue;
                for (int i = 0; i < list.getItems().size(); i++) {
                    if (matches.test(list.getItems().get(i))) {
                        list.getSelectionModel().select(i);
                        return true;
                    }
                }
            }
            return false;
        });
    }

    private void reference(Ref image) throws Exception {
        openFromTree("阿岑", 1);
        pane(SettingsEditorPane.class);
        var editor = fx(() -> (EditTab) active(project));
        var base = fx(editor::baseRef);
        press("添加参考图…");
        var picker = pane(ReferencePickerPane.class);
        select(item -> item instanceof Summary row && row.current().equals(image));
        select(item -> item instanceof VersionInfo version && version.ref().equals(image));
        until(() -> picker.controller().canConfirm() && image.equals(picker.controller().selectedRef()) && hasImage(picker));
        change(() -> {
            for (var parent = picker.getParent(); parent != null; parent = parent.getParent()) {
                if (parent instanceof ScrollPane scroll) scroll.setVvalue(1);
            }
        });
        capture("reference-picker", 865, "选定");
        capture("reference-picker", 1280, "选定");
        press("选定");
        until(() -> editor.dirty() && find(ReferencePickerPane.class) == null);
        press("保存");
        until(() -> !editor.dirty() && !base.equals(editor.baseRef()));
        treeVersion("阿岑", 2);
        var saved = summary(base);
        check(saved.versionCount() == 2 && detail(saved.current()).effective().stream()
                .anyMatch(link -> link.input().equals(image) && link.use() == Use.REFERENCE_IMAGE),
                "Wrong exact reference or use after saving character");
        capture("reference-saved", 1280, "保存");
        System.out.println("D3 PASS selected exact reference image after preview and verified the saved character link");
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var out = Path.of(args[0]);
        var windows = new LifecycleProbe(out);
        try {
            windows.start();
            var probe = new EditorImportProbe(windows, out);
            probe.book();
            probe.media();
            check(ok(probe.project.runtime().pending(java.util.Optional.of(probe.session))).isEmpty(),
                    "Undelivered project operations");
            check(close(windows.desktop(), probe.project), "Could not close the project cleanly");
        } finally {
            try { windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}
