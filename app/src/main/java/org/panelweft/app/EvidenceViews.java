package org.panelweft.app;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.ui.*;

final class EvidenceViews implements TabProvider, NavigationContribution {
    private final ProjectRuntime runtime;
    private final FxWorkbench host;

    static void install(ProjectRuntime runtime, FxWorkbench host) {
        var evidence = new EvidenceViews(runtime, host);
        var navigation = new ArrayList<>(StartViews.navigation());
        navigation.add(1, evidence);
        host.register(navigation, List.of(new StartViews.Tools(host), evidence.picker()),
                List.of(new StartViews(runtime, host), evidence));
    }

    EvidenceViews(ProjectRuntime runtime, FxWorkbench host) {
        this.runtime = runtime;
        this.host = host;
    }

    static Location at(View view, Session session, Ref exact) {
        return new Location(view, session, exact == null ? null : exact.asset(), exact, null, null,
                null, null, null, null, null, null);
    }

    @Override public String key() { return "app.impact"; }
    @Override public String label() { return "变更清单"; }
    @Override public boolean visible(Optional<Session> session) { return session.isPresent(); }
    @Override public Location destination(Optional<Session> session) { return at(View.IMPACT, session.orElseThrow(), null); }
    @Override public Set<View> views() { return Set.of(View.TRACE, View.IMPACT); }

    @Override public WorkspaceTab create(Location target) {
        return target.view() == View.TRACE ? new TraceTab(runtime, host, target) : new ImpactTab(runtime, host, target);
    }

    static String kind(Kind kind) {
        return switch (kind) {
            case NOVEL -> "原文";
            case CHAPTER -> "章节";
            case CHARACTER -> "角色";
            case SCENE -> "场景";
            case PROP -> "道具";
            case SCRIPT -> "脚本";
            case SHOT -> "分镜";
            case IMAGE -> "图片";
            case FRAME -> "画格";
            case PAGE -> "页面";
        };
    }

    static String position(String text) {
        return switch (text) {
            case "TOP" -> "上格";
            case "BOTTOM" -> "下格";
            case "FULL" -> "整格";
            default -> text;
        };
    }

    ToolPaneProvider picker() {
        return new ToolPaneProvider() {
            @Override public String key() { return "app.resources"; }
            @Override public boolean supports(Location target) { return target.session() != null; }
            @Override public PaneHandle create(Location target) {
                return new ResourcesTree(runtime, host, target.session(), target.exact());
            }
        };
    }
}
