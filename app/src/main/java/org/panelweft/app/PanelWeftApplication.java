package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;
import org.panelweft.api.*;
import org.panelweft.ui.Typography;
import org.panelweft.ui.View;

public final class PanelWeftApplication extends Application {
    private Desktop desktop;
    private ProjectRuntime catalog;
    private Path home;
    private boolean smoke;
    private Throwable failure;
    private Properties settings;

    @Override public void init() throws IOException {
        Typography.initialize();
        smoke = getParameters().getRaw().contains("--smoke");
        home = smoke ? Files.createTempDirectory("panelweft-smoke-") : ProjectRuntime.userDirectory();
        catalog = ProjectRuntime.production(home);
        settings = LocalState.read(home.resolve("desktop.properties"));
    }

    @Override public void start(Stage window) {
        desktop = new Desktop(window, home, catalog, settings);
        desktop.start();
        if (smoke) smoke(window).whenCompleteAsync((ignored, error) -> {
            failure = error;
            if (error == null) System.out.println("PanelWeft smoke passed (launcher, overview, asset library, routing, SQLite and disposal)");
            desktop.quit();
        }, Platform::runLater);
    }

    private static <T> T requireSuccess(Result<T> result) {
        if (result.status() != Status.OK) throw new IllegalStateException("项目自检失败");
        return result.value();
    }

    private CompletionStage<Void> smoke(Stage launcher) {
        if (!launcher.isShowing() || launcher.getScene().lookup(".welcome") == null
                || launcher.getScene().lookup(".tab-pane") != null) throw new IllegalStateException("欢迎窗口启动失败");
        var project = new CreateProject(new ProjectId(UUID.randomUUID()), new OperationId(UUID.randomUUID()),
                home.resolve("project"), "工作台自检", null);
        var key = new OpKey(project.id(), Action.CREATE_PROJECT, project.operation());
        return catalog.create(project).thenCompose(created -> {
            requireSuccess(created);
            return catalog.acknowledge(Optional.empty(), key, Status.OK);
        }).thenComposeAsync(delivered -> {
            requireSuccess(delivered);
            return desktop.open(project.id(), project.directory());
        }, Platform::runLater).thenComposeAsync(opened -> {
            requireSuccess(opened);
            var window = desktop.windows().getFirst();
            var host = window.host();
            if (window.runtime().generation().isEmpty()) {
                throw new IllegalStateException("候选登记服务未完成装配");
            }
            if (!host.registered(View.EDIT) || !host.registered(View.LIBRARY)) {
                throw new IllegalStateException("资产编辑器未完成注册");
            }
            for (var route : java.util.List.of(View.GENERATE, View.FRAME, View.TASK, View.CANDIDATE, View.PAGE)) {
                if (!host.registered(route)) throw new IllegalStateException("缺少业务入口 " + route);
            }
            for (var id : java.util.List.of("#nav-generate", "#nav-page")) {
                if (host.root().lookup(id).isDisabled()) throw new IllegalStateException("导航未启用 " + id);
            }
            var tabs = host.tabs();
            if (launcher.isShowing() || tabs.getTabs().size() != 1
                    || !(tabs.getTabs().getFirst().getUserData() instanceof OverviewTab)) {
                throw new IllegalStateException("项目概览未就绪");
            }
            var first = tabs.getTabs().getFirst();
            var session = window.context().session();
            var impact = EvidenceViews.at(View.IMPACT, session, null);
            return host.open(StartViews.SETTINGS).thenCompose(result -> {
                requireSuccess(result);
                if (tabs.getSelectionModel().getSelectedItem() == first) throw new IllegalStateException("设置未切换");
                return host.open(impact);
            }).thenCompose(result -> {
                requireSuccess(result);
                return host.open(impact);
            }).thenCompose(result -> {
                requireSuccess(result);
                if (tabs.getTabs().size() != 3 || host.root().lookup(".evidence") == null) {
                    throw new IllegalStateException("影响清单未复用");
                }
                return host.open(StartViews.overview(session));
            }).thenCompose(result -> {
                requireSuccess(result);
                if (tabs.getSelectionModel().getSelectedItem() != first) throw new IllegalStateException("概览未复用");
                return host.open(EvidenceViews.at(View.LIBRARY, session, null));
            }).thenCompose(result -> {
                requireSuccess(result);
                if (!(tabs.getSelectionModel().getSelectedItem().getUserData()
                        instanceof org.panelweft.editor.ui.LibraryTab)) throw new IllegalStateException("资产管理未就绪");
                return desktop.requestClose(window);
            }).thenAccept(closed -> {
                if (!closed || !launcher.isShowing() || !tabs.getTabs().isEmpty() || !desktop.windows().isEmpty()
                        || window.runtime().session().isPresent()) throw new IllegalStateException("关闭未释放会话");
            });
        }, Platform::runLater);
    }

    @Override public void stop() throws Exception {
        if (desktop != null) {
            desktop.close();
            desktop.awaitDisposal();
        } else if (catalog != null) catalog.close();
        if (smoke) {
            try (var files = Files.walk(home)) {
                for (var path : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path);
            }
        }
        if (failure != null) throw new IllegalStateException("工作台自检失败", failure);
    }
}
