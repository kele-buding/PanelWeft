package org.panelweft.editor.support;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.JobView;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;
import org.panelweft.ui.Location;
import org.panelweft.ui.NavigationContribution;
import org.panelweft.ui.TabProvider;
import org.panelweft.ui.ToolPaneProvider;
import org.panelweft.ui.View;
import org.panelweft.ui.Workbench;

/** Recording workbench with the same all-or-nothing registration rules as the app shell. */
public final class RecordingWorkbench implements Workbench {
    public final List<Location> opened = new ArrayList<>();
    public final List<String> notifications = new ArrayList<>();
    public final List<String> confirmTitles = new ArrayList<>();
    public final Deque<Boolean> confirmAnswers = new ArrayDeque<>();
    public final List<NavigationContribution> navigation = new ArrayList<>();
    public final List<ToolPaneProvider> toolPanes = new ArrayList<>();
    public final List<TabProvider> tabs = new ArrayList<>();
    public final Map<View, TabProvider> routes = new EnumMap<>(View.class);
    public boolean registered;
    public Result<Unit> openResult = new Result<>(org.panelweft.api.Status.OK, Unit.DONE, null);
    /** Optional route check run before accepting an open (mirrors FxWorkbench's RouteChecks). */
    public java.util.function.Function<Location, Result<Unit>> openCheck;

    @Override
    public void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                         List<TabProvider> providers) {
        if (registered) throw new IllegalStateException("工作台已注册");
        var keys = new HashSet<String>();
        var views = new EnumMap<View, TabProvider>(View.class);
        for (var entry : entries) checkKey(keys, entry.key());
        for (var pane : panes) checkKey(keys, pane.key());
        for (var provider : providers) {
            for (var view : provider.views()) {
                if (views.putIfAbsent(view, provider) != null) {
                    throw new IllegalArgumentException("重复的工作区视图 " + view);
                }
            }
        }
        registered = true;
        navigation.addAll(entries);
        toolPanes.addAll(panes);
        tabs.addAll(providers);
        routes.putAll(views);
    }

    private static void checkKey(Set<String> keys, String key) {
        if (key == null || key.isBlank() || !keys.add(key)) {
            throw new IllegalArgumentException("工作台扩展标识为空或重复");
        }
    }

    @Override
    public CompletionStage<Result<Unit>> open(Location target) {
        if (openCheck != null) {
            Result<Unit> check = openCheck.apply(target);
            if (check != null && check.status() != org.panelweft.api.Status.OK) {
                return CompletableFuture.completedFuture(check);
            }
        }
        opened.add(target);
        return CompletableFuture.completedFuture(openResult);
    }

    @Override
    public CompletionStage<Result<Unit>> prepareLeave(Session session) {
        return CompletableFuture.completedFuture(new Result<>(org.panelweft.api.Status.OK, Unit.DONE, null));
    }

    @Override
    public CompletionStage<Result<Boolean>> confirm(String title, String prompt) {
        confirmTitles.add(title);
        boolean answer = confirmAnswers.isEmpty() ? true : confirmAnswers.poll();
        return CompletableFuture.completedFuture(new Result<>(org.panelweft.api.Status.OK, answer, null));
    }

    @Override
    public void notifyUser(String message, Optional<Problem> reason) {
        notifications.add(message);
    }

    @Override
    public void showJob(JobView job) { }
}
