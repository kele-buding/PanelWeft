package org.panelweft.generation.page;

import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import org.panelweft.api.ExportPage;
import org.panelweft.api.OutputTarget;
import org.panelweft.api.Session;

/** One set of inspected grants and its lease. Transfer exactly once to publish or cancel. */
public final class ExportPlan {
    private final Session session;
    private final ExportConfirmation confirmation;
    private final PageRenderProfile profile;
    private final List<Target> targets;
    private final AtomicBoolean consumed = new AtomicBoolean();

    ExportPlan(Session session, ExportConfirmation confirmation,
               PageRenderProfile profile, List<Target> targets) {
        this.session = Objects.requireNonNull(session, "session");
        this.confirmation = Objects.requireNonNull(confirmation, "confirmation");
        this.profile = Objects.requireNonNull(profile, "profile");
        this.targets = List.copyOf(targets);
        if (!session.equals(confirmation.snapshot().session())
                || targets.size() != confirmation.snapshot().pages().size()) {
            throw new IllegalArgumentException("export plan does not match its snapshot");
        }
    }

    public Session session() { return session; }
    public ExportConfirmation confirmation() { return confirmation; }
    public PageRenderProfile profile() { return profile; }
    public List<Target> targets() { return targets; }
    boolean take() { return consumed.compareAndSet(false, true); }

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
