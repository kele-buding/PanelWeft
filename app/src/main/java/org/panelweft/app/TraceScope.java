package org.panelweft.app;

import org.panelweft.api.Access;
import org.panelweft.api.Code;
import org.panelweft.api.Direction;
import org.panelweft.api.Trace;

/** Only narrow the already loaded rows. A partial page never proves the absence of a relationship. */
enum TraceScope {
    ALL("全部关系"), DIRECT("直接关系"), INDIRECT("间接关系");

    private final String label;
    TraceScope(String label) { this.label = label; }
    @Override public String toString() { return label; }

    boolean matches(Trace row) {
        return switch (this) {
            case ALL -> true;
            case DIRECT -> row.path().size() == 1;
            case INDIRECT -> row.path().size() > 1;
        };
    }

    // Edge.inUse describes the output reachable from a live root, not whether its input is enabled.
    // An archived output can use an intermediate that is also live via a different path.
    static String status(Trace row) {
        if (row.broken()) return "不可读";
        if (row.path().stream().anyMatch(e -> e.access() == Access.UNCHECKED)) return "待核实";
        if (row.path().stream().anyMatch(edge -> !edge.inUse())) return "历史引用";
        return DIRECT.matches(row) ? "仍在引用" : "间接使用中";
    }

    String empty(Direction direction, boolean more) {
        if (more) return "已加载的路径中没有匹配的依赖关系，请加载更多";
        if (this != ALL) return "当前筛选条件下没有匹配的依赖关系";
        return direction == Direction.INPUTS ? "该资产没有上游来源" : "暂无其他资产使用此版本";
    }

    static String failure(Code code) {
        return switch (code) {
            case ASSET_MISSING, VERSION_MISSING -> "当前资产或版本不可用，请重新选择资产";
            case SESSION_INVALID -> "项目已关闭，请重新打开项目";
            default -> "依赖关系查询失败。" + Feedback.describe(code);
        };
    }
}
