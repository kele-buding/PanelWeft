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
            // Count suffixes across distinct paths, so two records at a reused path can still
            // be distinguished from other directories before adding a short identity.
            var paths = group.stream().collect(Collectors.groupingBy(r -> r.directory().normalize()));
            var counts = new HashMap<Path, Integer>();
            for (var path : paths.keySet()) {
                for (int i = 0; i < path.getNameCount(); i++) {
                    counts.merge(path.subpath(i, path.getNameCount()), 1, Integer::sum);
                }
            }
            paths.forEach((path, matches) -> {
                var suffix = path;
                for (int i = path.getNameCount() - 1; i >= 0; i--) {
                    var candidate = path.subpath(i, path.getNameCount());
                    if (counts.get(candidate) == 1) {
                        suffix = candidate;
                        break;
                    }
                }
                for (var row : matches) {
                    String hint = suffix.toString();
                    if (matches.size() > 1) hint += " · " + row.id().value().toString().substring(0, 8);
                    hints.put(row.id(), hint);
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
