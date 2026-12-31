package org.panelweft.generation.page;

import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.panelweft.api.Issue;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.Session;
import org.panelweft.api.VersionInfo;

/**
 * Read-only hints for replacing one or more slots of an actual page version. The actual frame
 * comes from the page layout; versions come only from AssetQueryService.versions(LAYOUT); and
 * issue positions come only from Core's Issue.positions. No position is inferred from an asset id
 * or from an image being equal to another slot.
 */
public record ReplacementHints(Ref page, long linkRevision, PageLayout layout,
                               List<Issue> issues,
                               Map<Position, PositionHint> positions, Session session) {
    public ReplacementHints(Ref page, long linkRevision, PageLayout layout,
                            List<Issue> issues, Map<Position, PositionHint> positions) {
        this(page, linkRevision, layout, issues, positions, null);
    }

    ReplacementHints inSession(Session owner) {
        if (session != null && !session.equals(owner)) throw new IllegalArgumentException("foreign session");
        return session != null ? this : new ReplacementHints(page, linkRevision, layout, issues, positions, owner);
    }

    public ReplacementHints {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(layout, "layout");
        if (linkRevision < 0) {
            throw new IllegalArgumentException("invalid link revision");
        }
        issues = List.copyOf(issues);
        EnumMap<Position, PositionHint> copy = new EnumMap<>(Position.class);
        copy.putAll(Objects.requireNonNull(positions, "positions"));
        positions = Collections.unmodifiableMap(copy);
        for (Map.Entry<Position, PositionHint> entry : positions.entrySet()) {
            if (entry.getKey() != entry.getValue().position()) {
                throw new IllegalArgumentException("hint key and position disagree");
            }
        }
    }

    public Optional<PositionHint> at(Position position) {
        return Optional.ofNullable(positions.get(position));
    }

    public record PositionHint(Position position, Ref actual, List<VersionInfo> versions,
                               List<Issue> causes) {
        public PositionHint {
            Objects.requireNonNull(position, "position");
            versions = List.copyOf(versions);
            causes = List.copyOf(causes);
        }
    }
}
