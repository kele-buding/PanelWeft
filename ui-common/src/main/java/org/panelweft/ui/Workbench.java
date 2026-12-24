package org.panelweft.ui;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.JobView;
import org.panelweft.api.Problem;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Unit;

public interface Workbench {
    void register(List<NavigationContribution> entries, List<ToolPaneProvider> panes,
                  List<TabProvider> tabs);
    CompletionStage<Result<Unit>> open(Location target);
    CompletionStage<Result<Unit>> prepareLeave(Session session);
    CompletionStage<Result<Boolean>> confirm(String title, String prompt);
    void notifyUser(String message, Optional<Problem> reason);
    void showJob(JobView job);
}
