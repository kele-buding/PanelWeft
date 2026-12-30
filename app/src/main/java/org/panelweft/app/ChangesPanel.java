package org.panelweft.app;

import java.util.*;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.VBox;
import org.panelweft.api.*;
import org.panelweft.core.AssetOperations.Caption;
import org.panelweft.core.OverviewQuery.Change;
import org.panelweft.ui.*;

/** Navigation only. ImpactTab re-reads the exact output and owns every review and its revision checks. */
final class ChangesPanel extends RecordPanel {
    private final EvidenceRead changes;
    private final VBox pending = new VBox();
    private final VBox reasons = new VBox();
    private final VBox history = new VBox();
    private final TitledPane review = group("待复核", pending);
    private final TitledPane processed = group("已处理记录", history);
    private static final int PAGE = 40;
    private int pendingLimit = PAGE, historyLimit = PAGE;

    ChangesPanel(ProjectRuntime runtime, FxWorkbench host, Session session) {
        super(runtime, host, session, "变更", ExportPreflight.CHANGES);
        changes = new EvidenceRead(session, runtime::session, Platform::runLater);
        review.setId("changes-pending");
        processed.setId("changes-history");
        var all = row("changes-all", "全部影响清单", Icon.REVIEW, () -> host.showIssues(null));
        body.getChildren().addAll(all, review, group("按原因筛选", reasons), processed);
    }

    record Group(Map<Caption, List<Change>> outputs, long assets, int causes) {
        static Group of(List<Change> items) {
            var outputs = items.stream().collect(Collectors.groupingBy(Change::output,
                    LinkedHashMap::new, Collectors.toList()));
            long assets = outputs.keySet().stream().map(c -> c.ref().asset()).distinct().count();
            return new Group(outputs, assets, items.size());
        }
    }

    @Override void read() {
        changes.start(runtime.overview()::changes, items -> {
            var open = items.stream().filter(Change::pending).toList();
            show(Group.of(open), false);
            show(Group.of(items.stream().filter(Change::reviewed).toList()), true);
            reasons.getChildren().clear();
            for (var kind : IssueKind.values()) {
                long count = open.stream().filter(item -> item.kind() == kind).count();
                var icon = switch (kind) {
                    case CHANGED -> Icon.HISTORY;
                    case DISABLED -> Icon.CLOSE;
                    case BROKEN -> Icon.WARNING;
                };
                reasons.getChildren().add(row("changes-" + kind, ImpactTab.kind(kind) + "    " + count,
                        icon, () -> host.showIssues(kind)));
            }
        }, this::failed);
    }

    private void show(Group group, boolean past) {
        var rows = past ? history : pending;
        var section = past ? processed : review;
        var title = past ? "已处理记录" : "待复核";
        var counts = group.assets() + " 个资产 · " + group.causes() + " 个原因";
        section.setText(title + "  " + group.assets());
        section.setTooltip(new javafx.scene.control.Tooltip(counts));
        rows.getChildren().clear();
        if (group.outputs().isEmpty()) {
            rows.getChildren().add(note(past ? "暂无处理记录" : "暂无待处理原因"));
            return;
        }
        rows.getChildren().add(note(counts));
        int limit = past ? historyLimit : pendingLimit;
        var prefix = past ? "changes-history-" : "changes-pending-";
        for (var entry : group.outputs().entrySet()) {
            if (limit-- == 0) {
                rows.getChildren().add(row(prefix + "more", "显示更多", Icon.DOWN, () -> {
                    if (past) historyLimit += PAGE;
                    else pendingLimit += PAGE;
                    show(group, past);
                }));
                break;
            }
            var output = entry.getKey();
            var causes = entry.getValue();
            var label = output.name() + "  V" + output.number() + (output.current() ? "" : " 历史")
                    + (causes.size() > 1 ? "  · " + causes.size() + " 个原因" : "");
            var link = row(prefix + output.ref().version().value(), label, Icon.kind(output.kind()),
                    () -> route(EvidenceViews.at(View.IMPACT, session, output.ref()), tab -> {
                        if (tab instanceof ImpactTab impact) impact.focusIssue(causes.getFirst().issue());
                    }));
            Ui.describe(link, label + "\n" + causes.stream().map(c -> ImpactTab.kind(c.kind())).distinct()
                    .collect(Collectors.joining("、")));
            rows.getChildren().add(link);
        }
    }

    @Override public void close() {
        changes.invalidate();
        super.close();
    }
}
