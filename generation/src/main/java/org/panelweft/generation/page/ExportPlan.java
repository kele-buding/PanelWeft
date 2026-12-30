package org.panelweft.generation.page;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

import org.panelweft.api.ExportPage;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.Session;

/** Targets returned by PlatformService.inspectOutput for one frozen export snapshot. */
public record ExportPlan(Session session, ExportConfirmation confirmation,
                         PageRenderProfile profile, List<Target> targets) {
    public ExportPlan {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(confirmation, "confirmation");
        Objects.requireNonNull(profile, "profile");
        targets = List.copyOf(targets);
        if (!session.equals(confirmation.snapshot().session())
                || targets.size() != confirmation.snapshot().pages().size()) {
            throw new IllegalArgumentException("export plan does not match its snapshot");
        }
    }

    public record Target(ExportPage page, OutputTarget seen) {
        public Target {
            Objects.requireNonNull(page, "page");
            Objects.requireNonNull(seen, "seen");
        }

        public Path path() {
            return seen.path();
        }
    }
}
