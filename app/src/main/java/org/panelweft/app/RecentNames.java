package org.panelweft.app;

import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;
import org.panelweft.api.ProjectId;
import org.panelweft.app.ProjectRuntime.Recent;

/** Display hints only. Identity and open/forget always use the original id and directory. */
final class RecentNames {
    private RecentNames() {}

    static Map<ProjectId, String> hints(List<Recent> rows) {
        var hints = new HashMap<ProjectId, String>();
        for (var group : rows.stream().collect(Collectors.groupingBy(Recent::name)).values()) {
            if (group.size() < 2) continue;
            String name = group.getFirst().name();
            var paths = group.stream().collect(Collectors.groupingBy(r -> r.directory().normalize()));
            // A folder named after the project contributes no information. Use its parent,
            // unless the parent is itself another project's directory.
            var labels = new HashMap<Path, Path>();
            var counts = new HashMap<Path, Integer>();
            for (var original : paths.keySet()) {
                var parent = original.getParent();
                var path = parent != null && original.getFileName().toString().equals(name)
                        && !paths.containsKey(parent) ? parent : original;
                labels.put(original, path);
                for (int i = 0; i < path.getNameCount(); i++) {
                    counts.merge(path.subpath(i, path.getNameCount()), 1, Integer::sum);
                }
            }
            paths.forEach((original, matches) -> {
                var path = labels.get(original);
                var suffix = path;
                for (int i = path.getNameCount() - 1; i >= 0; i--) {
                    var candidate = path.subpath(i, path.getNameCount());
                    if (counts.get(candidate) == 1 && !candidate.toString().equals(name)) {
                        suffix = candidate;
                        break;
                    }
                }
                // A replacement at exactly the same path has no distinguishing suffix.
                // Use a stable display order, never surface the internal project identifier.
                matches.sort(Comparator.comparing(r -> r.id().value()));
                for (int i = 0; i < matches.size(); i++) {
                    String hint = suffix.toString();
                    if (matches.size() > 1) hint += " · 记录 " + (i + 1);
                    hints.put(matches.get(i).id(), hint);
                }
            });
        }
        return Map.copyOf(hints);
    }

    static String revealLabel(String os) {
        if (os.startsWith("Mac")) return "在 Finder 中显示";
        if (os.startsWith("Windows")) return "在文件资源管理器中显示";
        return "在文件管理器中显示";
    }
}
