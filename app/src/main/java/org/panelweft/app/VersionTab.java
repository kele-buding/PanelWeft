package org.panelweft.app;

import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import javafx.application.Platform;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.ui.*;

abstract class VersionTab extends EvidenceTab {
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    final AssetId asset;
    private final Subscription notices;
    private boolean showing;

    VersionTab(ProjectRuntime runtime, FxWorkbench host, Location target) {
        super(runtime, host, target);
        asset = Objects.requireNonNull(exact == null ? target.asset() : exact.asset());
        root.getStyleClass().add("version-view");
        root.getStylesheets().add(Objects.requireNonNull(getClass().getResource("versions.css")).toExternalForm());
        heading.setMinWidth(0);
        notices = runtime.events().subscribe(Optional.of(session), Set.of(Topic.VERSION_CREATED,
                Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED, Topic.LINKS_CHANGED, Topic.ISSUES_CHANGED), event -> {
            if (event.version() != null && event.version().asset().equals(asset)) Platform.runLater(() -> {
                if (showing && alive() && !deliveryBusy()) refresh();
            });
        });
    }

    final EvidenceRead reader() { return new EvidenceRead(session, runtime::session, Platform::runLater); }

    static String caption(Map<Ref, Caption> captions, Ref ref) {
        var value = captions.get(ref);
        if (value == null) return "版本缺失 · " + ref.version().value();
        return value.name() + " V" + value.number() + (value.active() ? "" : "（已停用）");
    }

    static String origin(VersionInfo row) {
        if (row.restoredFrom() != null) return "恢复另存";
        return switch (row.origin()) {
            case MANUAL -> "手工创建";
            case IMPORTED -> "外部导入";
            case GENERATED -> "生成采纳";
        };
    }

    static String note(String value) { return value == null || value.isBlank() ? "—" : value; }

    static String access(Access access) {
        return switch (access) {
            case AVAILABLE -> "可读";
            case MISSING -> "缺失";
            case DENIED -> "无权读取";
            case CORRUPT -> "损坏";
            case UNCHECKED -> "待核实";
        };
    }

    static String version(VersionInfo value) {
        return "V" + value.versionNumber() + (value.ref().equals(value.current()) ? " · 当前" : "");
    }

    final void failed(Code code) { status.setText(Feedback.describe(code)); }
    final boolean showing() { return showing && alive(); }

    @Override public void activate(Location target) {
        showing = true;
        super.activate(target);
    }

    @Override public void deactivate() { showing = false; }

    @Override public void close() {
        deactivate();
        notices.close();
        super.close();
    }
}
