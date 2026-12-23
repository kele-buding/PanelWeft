package org.panelweft.ui;

import java.util.Set;
import java.util.concurrent.CompletionStage;
import javafx.scene.Node;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;

public interface WorkspaceTab extends AutoCloseable {
    Location location();
    Node content();
    void activate(Location target);
    void deactivate();
    boolean dirty();
    Set<TabAction> enabled();
    CompletionStage<Result<Unit>> execute(TabAction action);
    CompletionStage<Result<Leave>> requestLeave();
    CompletionStage<Result<Unit>> discardConfirmed();
    void close();
}
