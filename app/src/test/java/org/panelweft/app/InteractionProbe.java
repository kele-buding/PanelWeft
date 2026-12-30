package org.panelweft.app;

import java.nio.file.Files;
import java.util.*;
import javafx.application.Platform;
import javafx.scene.control.*;
import org.panelweft.api.*;
import org.panelweft.ui.View;

import static org.panelweft.app.EvidenceProbe.*;

/** Deliberately fire both events in the same FX pulse, before the page result can be applied. */
public final class InteractionProbe {
    private static TableView<?> table(EvidenceProbe screen) {
        return (TableView<?>) screen.active().root.lookup(".table-view");
    }

    private static Button more(EvidenceProbe screen) {
        return screen.active().root.lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> Set.of("更多成稿", "加载更多").contains(b.getText()))
                .findFirst().orElseThrow();
    }

    private static Button action(EvidenceProbe screen, String title) {
        return screen.active().root.lookupAll(".button").stream().filter(Button.class::isInstance)
                .map(Button.class::cast).filter(b -> title.equals(b.getText())).findFirst().orElseThrow();
    }

    private static ComboBox<?> choices(EvidenceProbe screen, Class<?> type) {
        return screen.active().root.lookupAll(".combo-box").stream().map(n -> (ComboBox<?>) n)
                .filter(c -> !c.getItems().isEmpty() && type.isInstance(c.getItems().getFirst()))
                .findFirst().orElse(null);
    }

    private static void historical(EvidenceProbe screen, Session session, Ref output, Ref original) throws Exception {
        screen.open(EvidenceViews.at(View.TRACE, session, output));
        fx(() -> { action(screen, "更正引用记录…").fire(); return null; });
        until(() -> choices(screen, Summary.class) != null);
        fx(() -> { action(screen, "更多资产").fire(); return null; });
        until(() -> choices(screen, Summary.class).getItems().size() > 40);
        fx(() -> {
            var box = choices(screen, Summary.class);
            var actor = box.getItems().stream().map(Summary.class::cast)
                    .filter(s -> s.id().equals(original.asset())).findFirst().orElseThrow();
            box.getSelectionModel().select(box.getItems().indexOf(actor));
            return null;
        });
        until(() -> choices(screen, VersionInfo.class) != null);
        fx(() -> { action(screen, "更多版本").fire(); return null; });
        until(() -> choices(screen, VersionInfo.class).getItems().size() == 45);
        fx(() -> {
            var box = choices(screen, VersionInfo.class);
            box.getSelectionModel().selectLast();
            if (!((VersionInfo) box.getValue()).ref().equals(original)) throw new AssertionError("Incorrect V1");
            action(screen, "取消").fire();
            return null;
        });
        System.out.println("Paged through assets and selected exact V1 out of 45 versions");
    }

    public static void main(String[] args) throws Exception {
        var base = Files.createTempDirectory("pw-pages-");
        Platform.startup(() -> Platform.setImplicitExit(false));
        try (var runtime = new ProjectRuntime(base.resolve("catalog"), List.of())) {
            var story = DemoProject.seed(runtime, base.resolve("潮汐邮局"));
            var session = story.session();
            var actor = text(runtime, session, Kind.CHARACTER, null, "灯塔值守员", "原稿");
            for (int i = 0; i < 45; i++) {
                text(runtime, session, Kind.SCRIPT, null, "灯塔 " + i, "第 " + i + " 航次",
                        new Link(actor, Use.CHARACTER, "灯塔窗口 " + i, null, null, null));
            }
            text(runtime, session, Kind.CHARACTER, actor, "灯塔值守员", "第二版");
            var original = text(runtime, session, Kind.CHARACTER, null, "邮政员", "初稿");
            Ref latest = original;
            for (int i = 2; i <= 45; i++) latest = text(runtime, session, Kind.CHARACTER,
                    latest, "邮政员", "第 " + i + " 稿");
            var query = new Query(session, UUID.randomUUID());
            int total = ok(runtime.dependencies().impacts(new Window(query, 0, 100, null), null))
                    .items().stream().mapToInt(i -> i.causes().size()).sum();
            var screen = fx(() -> new EvidenceProbe(runtime));
            try {
                screen.open(EvidenceViews.at(View.IMPACT, session, null));
                until(() -> table(screen).getItems().size() >= 40 && !more(screen).isDisabled());
                var selected = fx(() -> {
                    var issues = table(screen);
                    System.out.println("First page " + issues.getItems().size() + " / " + total);
                    more(screen).fire();
                    issues.getSelectionModel().select(2);
                    return (Issue) issues.getSelectionModel().getSelectedItem();
                });
                try {
                    until(() -> table(screen).getItems().size() == total
                            && !((ListView<?>) screen.active().root.lookup("#issue-paths")).getItems().isEmpty());
                } finally {
                    System.out.println(fx(() -> "Loaded " + table(screen).getItems().size() + " / " + total
                            + ", disabled=" + more(screen).isDisabled()));
                }
                if (!fx(() -> selected.equals(table(screen).getSelectionModel().getSelectedItem())
                        && more(screen).isDisabled())) throw new AssertionError("Lost focus or stale cursor");
                historical(screen, session, story.frame(), original);
                ok(runtime.close(session));
                until(() -> screen.tabs().getTabs().isEmpty());
                System.out.println("Simultaneous pagination and selection passed");
            } finally { screen.close(); }
        } finally { Platform.exit(); }
    }
}
