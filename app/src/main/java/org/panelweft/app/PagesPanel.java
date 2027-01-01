package org.panelweft.app;

import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import javafx.application.Platform;
import javafx.scene.layout.VBox;
import org.panelweft.api.*;
import org.panelweft.generation.page.PageBatches;
import org.panelweft.ui.*;

/** Browse the saved order. A row follows the live page, while history opens an exact read-only version. */
final class PagesPanel extends RecordPanel {
    private final VBox rows = new VBox();
    private final EvidenceRead request;

    PagesPanel(ProjectRuntime runtime, FxWorkbench host, Session session) {
        super(runtime, host, session, "页面", ExportPreflight.CHANGES);
        request = new EvidenceRead(session, runtime::session, Platform::runLater);
        body.getChildren().addAll(row("pages-new", "新建漫画页面", Icon.PLUS, () -> open(null)),
                group("已保存的页面", rows));
    }

    private void open(AssetId page) {
        route(new Location(View.PAGE, session, page, null, null, null, null, null, null, null, null, null),
                ignored -> {});
    }

    @Override void read() {
        var filter = new Filter(Kind.PAGE, "", Purpose.MANAGE, true);
        request.start(query -> runtime.structures().order(query, OrderKind.PAGES).thenCompose(order -> {
            if (order.status() != Status.OK) return FxWorkbench.<List<Summary>>failure(
                    order.problem().code(), "页序读取失败");
            return PageBatches.collect(session, window -> runtime.queries().search(window, filter), "页面读取失败")
                    .thenApply(reply -> {
                        if (reply.status() != Status.OK) return reply;
                        var byId = reply.value().stream().collect(Collectors.toMap(Summary::id, Function.identity()));
                        var pages = order.value().members().stream().map(byId::get).toList();
                        return pages.contains(null) ? Feedback.<List<Summary>>failed(Code.STALE_QUERY)
                                : new Result<>(Status.OK, pages, null);
                    });
        }), pages -> {
            rows.getChildren().clear();
            if (pages.isEmpty()) rows.getChildren().add(note("还没有漫画页面"));
            int index = 0;
            for (var page : pages) {
                var label = ++index + "   " + page.name() + " · V" + page.currentVersionNumber();
                rows.getChildren().add(row("pages-" + page.id().value(), label, Icon.PAGE, () -> open(page.id())));
            }
        }, this::failed);
    }

    @Override public void close() {
        request.invalidate();
        super.close();
    }
}
