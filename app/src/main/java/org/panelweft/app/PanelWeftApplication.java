package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.TabPane;
import javafx.stage.Stage;
import org.panelweft.api.CreateProject;
import org.panelweft.api.OperationId;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.ui.Location;

public final class PanelWeftApplication extends Application {
    private FxWorkbench workbench;
    private ProjectRuntime runtime;
    private boolean exiting;
    private volatile boolean startupFailed;
    private Path smokeRoot;

    @Override public void init() throws IOException {
        org.panelweft.ui.Typography.initialize();
        if (getParameters().getRaw().contains("--smoke")) {
            smokeRoot = Files.createTempDirectory("panelweft-smoke-");
            runtime = new ProjectRuntime(smokeRoot, List.of());
        } else {
            runtime = new ProjectRuntime();
        }
    }

    @Override public void start(Stage window) {
        workbench = new FxWorkbench(runtime);
        runtime.onLeave(workbench::prepareLeave, workbench::refreshSession);
        EvidenceViews.install(runtime, workbench);
        var scene = new Scene(workbench.root(), 1280, 800);
        var stylesheet = Objects.requireNonNull(getClass().getResource("workbench.css"));
        scene.getStylesheets().add(stylesheet.toExternalForm());
        window.setTitle("PanelWeft");
        window.setScene(scene);
        window.setMinWidth(720);
        window.setMinHeight(480);
        window.setOnCloseRequest(event -> {
            event.consume();
            if (exiting) return;
            exiting = true;
            workbench.prepareExit().whenCompleteAsync((allowed, error) -> {
                exiting = false;
                if (error == null && allowed) window.hide();
                else workbench.notifyUser("请先处理未保存的编辑、待核对的操作或正在运行的作业", Optional.empty());
            }, Platform::runLater);
        });
        window.show();
        openStartPage(StartViews.HOME).thenCompose(ignored -> {
            if (smokeRoot != null) return smoke(window);
            workbench.refreshPending();
            return CompletableFuture.completedFuture(null);
        }).exceptionally(error -> {
            startupFailed = true;
            Platform.exit();
            return null;
        });
    }

    private static <T> T requireSuccess(Result<T> result) {
        if (result.status() != Status.OK) throw new IllegalStateException("项目自检失败");
        return result.value();
    }

    private CompletionStage<Void> smokeProject() {
        var project = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                smokeRoot.resolve("project"), "工作台自检", null);
        return runtime.projects().create(project).thenCompose(created -> {
            var info = requireSuccess(created);
            return runtime.projects().open(null, info.id(), info.directory());
        }).thenComposeAsync(opened -> {
            var session = requireSuccess(opened).session();
            var target = EvidenceViews.at(org.panelweft.ui.View.IMPACT, session, null);
            return openStartPage(target).thenCompose(ignored -> openStartPage(target))
                    .thenCompose(ignored -> {
                        var tabs = (TabPane) workbench.root().lookup(".tab-pane");
                        if (tabs.getTabs().size() != 3 || workbench.root().lookup(".evidence") == null) {
                            throw new IllegalStateException("影响清单没有复用工作台标签页");
                        }
                        return openStartPage(StartViews.HOME);
                    }).thenCompose(ignored -> runtime.projects().close(session));
        }, Platform::runLater)
                .thenAccept(PanelWeftApplication::requireSuccess);
    }

    private CompletionStage<Void> openStartPage(Location target) {
        return workbench.open(target).thenAcceptAsync(result -> {
            if (result.status() != Status.OK) throw new IllegalStateException("工作台启动视图不可用");
        }, Platform::runLater);
    }

    private CompletionStage<Void> smoke(Stage window) {
        var root = workbench.root();
        var tabs = (TabPane) root.lookup(".tab-pane");
        if (!window.isShowing() || tabs == null || tabs.getTabs().size() != 1
                || root.lookupAll(".tool-panel").size() != 1) {
            throw new IllegalStateException("工作台初始布局不完整");
        }
        var first = tabs.getSelectionModel().getSelectedItem();
        var firstTools = root.lookup(".tool-panel");
        return openStartPage(StartViews.SETTINGS).thenCompose(ignored -> {
            if (tabs.getSelectionModel().getSelectedItem() == first || firstTools.getParent() != null) {
                throw new IllegalStateException("工作台未切换标签与工具面板");
            }
            return openStartPage(StartViews.HOME);
        }).thenCompose(ignored -> smokeProject()).thenRunAsync(() -> {
            if (tabs.getTabs().size() != 2 || tabs.getSelectionModel().getSelectedItem() != first) {
                throw new IllegalStateException("工作台未复用已有标签");
            }
            workbench.close();
            if (!tabs.getTabs().isEmpty() || root.lookup(".tool-panel") != null) {
                throw new IllegalStateException("工作台退出时未释放视图");
            }
            System.out.println("PanelWeft smoke passed (JavaFX, routing, SQLite create/open/close and disposal)");
            window.hide();
        }, Platform::runLater);
    }

    @Override public void stop() throws IOException {
        if (workbench != null) workbench.close();
        if (runtime != null) runtime.close();
        if (smokeRoot != null) {
            try (var files = Files.walk(smokeRoot)) {
                for (var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        if (startupFailed) throw new IllegalStateException("工作台启动或冒烟检查失败");
    }
}
