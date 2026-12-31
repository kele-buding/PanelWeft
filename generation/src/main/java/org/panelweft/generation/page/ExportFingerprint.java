package org.panelweft.generation.page;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.Issue;
import org.panelweft.api.IssueState;
import org.panelweft.api.PageLayout;
import org.panelweft.api.PageRange;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;

/** Immutable summary of one frozen export: enough to detect any content change before confirm. */
public record ExportFingerprint(PageRange range, long orderRevision, boolean sampleRequired,
                                List<PageFingerprint> pages) {
    public ExportFingerprint {
        range = range == null ? new PageRange(null, null) : range;
        if (orderRevision < 0) {
            throw new IllegalArgumentException("invalid order revision");
        }
        pages = List.copyOf(pages);
    }

    public static ExportFingerprint of(PageRange requested, ExportSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        PageRange range = requested == null ? new PageRange(null, null) : requested;
        List<PageFingerprint> pages = snapshot.pages().stream()
                .map(page -> new PageFingerprint(page.number(), page.page(), page.layout(),
                        page.originals(), page.unresolved().stream()
                        .map(issue -> new IssueFingerprint(issue.id(), issue.revision(),
                                issue.state())).toList()))
                .toList();
        return new ExportFingerprint(range, snapshot.orderRevision(),
                snapshot.sampleRequired(), pages);
    }

    public record PageFingerprint(int number, Ref page, PageLayout layout,
                                  List<ResourceId> originals,
                                  List<IssueFingerprint> unresolved) {
        public PageFingerprint {
            Objects.requireNonNull(page, "page");
            Objects.requireNonNull(layout, "layout");
            if (number <= 0) {
                throw new IllegalArgumentException("invalid page number");
            }
            originals = List.copyOf(originals);
            unresolved = List.copyOf(unresolved);
        }
    }

    public record IssueFingerprint(UUID issue, long revision, IssueState state) {
        public IssueFingerprint {
            Objects.requireNonNull(issue, "issue");
            Objects.requireNonNull(state, "state");
            if (revision < 0) {
                throw new IllegalArgumentException("invalid issue revision");
            }
        }

        public static IssueFingerprint of(Issue issue) {
            return new IssueFingerprint(issue.id(), issue.revision(), issue.state());
        }
    }
}
