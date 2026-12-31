package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.panelweft.api.AssetId;
import org.panelweft.api.Detail;
import org.panelweft.api.Impact;
import org.panelweft.api.Issue;
import org.panelweft.api.Kind;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Slot;
import org.panelweft.api.VersionInfo;

/** Pure mapper from Core page/impacts/versions responses to per-position replacement hints. */
public final class IssueHintAssembler {
    private IssueHintAssembler() {}

    public static ReplacementHints assemble(Detail pageDetail, List<Impact> impacts,
                                            Map<AssetId, List<VersionInfo>> versionsByAsset) {
        Objects.requireNonNull(pageDetail, "pageDetail");
        Objects.requireNonNull(impacts, "impacts");
        Objects.requireNonNull(versionsByAsset, "versionsByAsset");
        if (pageDetail.kind() != Kind.PAGE
                || !(pageDetail.content() instanceof PageLayout layout)) {
            throw new IllegalArgumentException("detail is not a page layout");
        }
        PageLayoutModel.requireDraft(layout);
        List<Issue> issues = new ArrayList<>();
        for (Impact impact : impacts) {
            if (impact != null) {
                issues.addAll(impact.causes());
            }
        }
        EnumMap<Position, ReplacementHints.PositionHint> positions =
                new EnumMap<>(Position.class);
        for (Slot slot : layout.slots()) {
            Ref actual = slot.frame();
            List<VersionInfo> candidates = actual == null
                    ? List.of() : versionsByAsset.getOrDefault(actual.asset(), List.of());
            List<Issue> causes = issues.stream()
                    .filter(issue -> declares(issue, slot.position()))
                    .toList();
            positions.put(slot.position(), new ReplacementHints.PositionHint(
                    slot.position(), actual, candidates, causes));
        }
        return new ReplacementHints(pageDetail.info().ref(), pageDetail.linkRevision(),
                layout, issues, positions);
    }

    /** Match only the position names declared by Core; never infer from resource or image ids. */
    public static boolean declares(Issue issue, Position position) {
        Objects.requireNonNull(issue, "issue");
        Objects.requireNonNull(position, "position");
        for (String declared : issue.positions()) {
            if (declared != null && position.name().equalsIgnoreCase(declared.trim())) {
                return true;
            }
        }
        return false;
    }

    /** Keep the first occurrence of each issue id while preserving Core's order. */
    static Map<java.util.UUID, Issue> byId(List<Issue> issues) {
        Map<java.util.UUID, Issue> map = new LinkedHashMap<>();
        for (Issue issue : issues) {
            map.putIfAbsent(issue.id(), issue);
        }
        return map;
    }
}
