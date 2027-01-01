package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.panelweft.api.Code;
import org.panelweft.api.DraftId;
import org.panelweft.api.Removal;
import org.panelweft.api.Result;
import org.panelweft.api.ShotMember;
import org.panelweft.api.ShotOrder;
import org.panelweft.editor.model.ShotRow;

/**
 * Pure whole-order movement and complete ShotOrder construction. Filtered views never call
 * this planner; the submitted order always covers every member with filterScript=null.
 */
public final class ShotOrderPlanner {
    /** Adjacent move only; selection is kept by the controller using stable row identity. */
    public Result<List<ShotRow>> moveUnfiltered(List<ShotRow> rows, int from, int to) {
        if (rows == null || from < 0 || from >= rows.size() || to < 0 || to >= rows.size()
                || from == to || Math.abs(to - from) != 1) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "只能相邻移动分镜");
        }
        var copy = new ArrayList<>(rows);
        ShotRow moved = copy.remove(from);
        copy.add(to, moved);
        return EditorResults.ok(copy);
    }

    public Result<ShotOrder> build(List<ShotRow> rows, long revision, List<Removal> removed) {
        if (rows == null) return EditorResults.failed(Code.INVALID_ARGUMENT, "缺少分镜顺序");
        var locals = new HashSet<DraftId>();
        var members = new ArrayList<ShotMember>();
        for (ShotRow row : rows) {
            if (!locals.add(row.local())) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜成员重复", "order");
            }
            String name = row.name() == null ? "" : row.name().strip();
            if (name.isEmpty()) {
                return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜名称不能为空", "name");
            }
            if (row.isNew()) {
                try {
                    members.add(new ShotMember(row.local(), null, row.copiedFrom(), row.edit()));
                } catch (RuntimeException invalid) {
                    return EditorResults.failed(Code.INVALID_ARGUMENT, "新分镜内容无效", "order");
                }
            } else {
                if (row.base() == null) {
                    return EditorResults.failed(Code.INVALID_ARGUMENT, "已有分镜缺少基准版本", "base");
                }
                if (!row.dirty()) {
                    members.add(new ShotMember(row.local(), row.base(), null, null));
                } else {
                    if (row.baseLinkRevision() == null) {
                        return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜引用修订尚未读取", "base");
                    }
                    members.add(new ShotMember(row.local(), row.base(), null, row.edit()));
                }
            }
        }
        try {
            return EditorResults.ok(new ShotOrder(revision, members,
                    removed == null ? List.of() : removed, null));
        } catch (RuntimeException invalid) {
            return EditorResults.failed(Code.INVALID_ARGUMENT, "分镜编排无效", "order");
        }
    }
}
