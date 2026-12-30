package org.panelweft.app;

import java.util.Optional;
import java.util.Set;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.util.Duration;
import org.panelweft.api.Subscription;
import org.panelweft.api.Topic;

/** New outputs can refer to a visible version without being part of the previous query.
 * Coalesce the operation's events for the active dependency view only. Hidden tabs re-read on activation. */
final class TraceChanges {
    private TraceChanges() {}

    static Subscription observe(EvidenceTab owner) {
        var pause = new PauseTransition(Duration.millis(100));
        pause.setOnFinished(e -> {
            if (visible(owner) && !owner.dirty()) owner.refresh();
        });
        var subscription = owner.runtime.events().subscribe(Optional.of(owner.session),
                Set.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED, Topic.ASSET_STATE_CHANGED,
                        Topic.ISSUES_CHANGED, Topic.LINKS_CHANGED), event -> Platform.runLater(() -> {
                    if (visible(owner) && !owner.dirty()) pause.playFromStart();
                }));
        return () -> {
            subscription.close();
            pause.stop();
        };
    }

    private static boolean visible(EvidenceTab owner) {
        var tab = owner.host.tabs().getSelectionModel().getSelectedItem();
        return tab != null && tab.getUserData() == owner && owner.alive();
    }
}
