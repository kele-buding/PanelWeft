package org.panelweft.app;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import javafx.application.Platform;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.Typography;

import static java.util.UUID.randomUUID;
import static org.panelweft.app.EvidenceProbe.*;
import static org.panelweft.app.LifecycleProbe.*;
import static org.panelweft.app.RedesignProbe.change;

/** W06. Exercise the real welcome view with a second writer that stops after creation, before delivery. */
public final class LauncherRecoveryProbe {
    private final LifecycleProbe windows;
    private final Path home;
    private Stage stage;

    private LauncherRecoveryProbe(Path out) throws Exception {
        windows = new LifecycleProbe(out);
        home = windows.root().resolve("local");
    }

    private String message() { return ((Label) node(stage, "#recovery-message")).getText(); }
    private boolean shown() { return node(stage, "#launcher-recovery").isVisible(); }

    private int count(String selector) {
        return stage.getScene().getRoot().lookupAll(selector).size();
    }

    private boolean result(String text) {
        return stage.getScene().getRoot().lookupAll(".creation-result").stream()
                .anyMatch(n -> n instanceof Label label && label.getText().contains(text));
    }

    private CreateProject create(ProjectRuntime writer, String name) {
        var request = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()),
                windows.root().resolve(name), name, null);
        ok(writer.create(request));
        return request;
    }

    private void run() throws Exception {
        Files.writeString(home, "Temporary obstruction");
        windows.start();
        stage = windows.launcher();
        until(() -> shown() && message().contains("无法读取"));
        Files.move(home, windows.root().resolve("backup"));
        click(stage, "#recovery-check");
        until(() -> !shown());
        System.out.println("W06 failed catalog read offered retry and empty inbox stayed hidden");

        try (var writer = new ProjectRuntime(home, List.of())) {
            var first = create(writer, "长安夜雨");
            change(windows.desktop()::welcome);
            until(() -> shown() && message().contains(first.name()));
            windows.pair(stage, "recovery");
            click(stage, "#recovery-check");
            until(() -> count(".creation-confirm") == 1 && result("项目已创建"));
            check(ok(writer.pending(Optional.empty())).size() == 1, "Reading acknowledged the result");

            var moved = Files.move(first.directory(), windows.root().resolve("moved"));
            click(stage, ".creation-confirm");
            until(() -> result("确认未完成") && !node(stage, ".creation-confirm").isDisabled());
            check(ok(writer.pending(Optional.empty())).size() == 1 && Files.notExists(first.directory()),
                    "Acknowledgement failure hid or replayed the write");
            var relocated = windows.root().resolve("新位置");
            Files.move(moved, relocated);
            ok(fx(() -> windows.desktop().open(first.id(), relocated)));
            var reopened = fx(() -> windows.desktop().windows().getFirst());
            check(close(windows.desktop(), reopened), "Could not close relocated project");
            until(() -> shown() && message().contains(first.name()));
            check(ok(writer.pending(Optional.empty())).getFirst().directory().equals(relocated),
                    "Missing receipt at the verified new location");
            click(stage, "#recovery-check");
            until(() -> count(".creation-confirm") == 1 && result("项目已创建"));
            click(stage, ".creation-confirm");
            until(() -> !shown());
            check(ok(writer.pending(Optional.empty())).isEmpty(), "Confirmation did not remove the result");
            System.out.println("W06 checked one creation, retained failed delivery, relocated and retried the same operation");

            var second = create(writer, "雾岛来信");
            var third = create(writer, "潮声手记");
            change(windows.desktop()::welcome);
            until(() -> shown() && message().contains("2 项"));
            click(stage, "#recovery-details");
            until(() -> count(".creation-entry") == 2 && count(".creation-check") == 2);
            size(stage, 865, 592);
            windows.pair(stage, "recovery-details");
            change(() -> {
                var details = (ScrollPane) node(stage, "#launcher-recovery .scroll-pane");
                check(details.getViewportBounds().getHeight() >= details.getContent().getLayoutBounds().getHeight() - 1,
                        "Two pending results should fit at 865 × 592");
            });
            Files.move(second.directory(), moved);
            Files.move(third.directory(), second.directory());
            click(stage, "#recovery-check");
            until(() -> result("仍未确定") && result("无法读取"));
            check(fx(() -> count(".creation-confirm") == 0), "Unsafe acknowledgement offered");
            check(ok(writer.pending(Optional.empty())).size() == 2 && Files.notExists(third.directory()),
                    "Created a replacement project or acknowledged uncertain results");

            Files.move(second.directory(), third.directory());
            Files.move(moved, second.directory());
            click(stage, "#recovery-check");
            until(() -> count(".creation-confirm") == 2);
            windows.pair(stage, "recovery-results");
            click(stage, ".creation-confirm");
            until(() -> count(".creation-confirm") == 1);
            check(ok(writer.pending(Optional.empty())).size() == 1, "Dismissed the wrong number of results");
            click(stage, ".creation-confirm");
            until(() -> !shown());
            check(ok(writer.pending(Optional.empty())).isEmpty() && ok(writer.recent()).size() == 3,
                    "Unexpected number of receipts or projects");
            System.out.println("W06 two original keys, unavailable read, unknown result, retry and separate delivery passed");
        }
    }

    public static void main(String[] args) throws Exception {
        Typography.initialize();
        Platform.startup(() -> Platform.setImplicitExit(false));
        var probe = new LauncherRecoveryProbe(Path.of(args[0]));
        try {
            probe.run();
        } finally {
            try { if (probe.windows.desktop() != null) probe.windows.stop(); }
            finally { Platform.exit(); }
        }
    }
}
