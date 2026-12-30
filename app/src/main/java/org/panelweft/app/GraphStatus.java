package org.panelweft.app;

import java.util.EnumSet;
import java.util.stream.Collectors;
import org.panelweft.core.GraphQuery;

/** One ordered vocabulary for card badges, tooltips and the selected version's inspector. */
enum GraphStatus {
    ACTIVE("已启用", "muted"), DISABLED("已停用", "danger"),
    CURRENT("当前版本", "muted"), HISTORICAL("历史版本", "warning"),
    DIRECT("直接影响", "warning"), INDIRECT("间接影响", "warning"), KEPT("已复核（保留）", "success");

    final String label, tone;

    GraphStatus(String label, String tone) {
        this.label = label;
        this.tone = tone;
    }

    static EnumSet<GraphStatus> all(GraphQuery.Node node) {
        var status = EnumSet.of(node.caption().active() ? ACTIVE : DISABLED,
                node.caption().current() ? CURRENT : HISTORICAL);
        if (node.direct()) status.add(DIRECT);
        if (node.indirect()) status.add(INDIRECT);
        if (node.reviewed()) status.add(KEPT);
        return status;
    }

    static String describe(GraphQuery.Node node) {
        return all(node).stream().map(s -> s.label).collect(Collectors.joining(" · "));
    }

    static EnumSet<GraphStatus> markers(GraphQuery.Node node) {
        var status = all(node);
        status.remove(ACTIVE);
        status.remove(CURRENT);
        return status;
    }

    String compact() { return this == KEPT ? "已复核" : label; }
}
