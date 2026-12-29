package org.panelweft.editor.service;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.AssetId;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.JobControl;
import org.panelweft.api.Order;
import org.panelweft.api.OrderKind;
import org.panelweft.api.Query;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Status;
import org.panelweft.api.StructureService;
import org.panelweft.api.Summary;
import org.panelweft.api.Use;
import org.panelweft.editor.model.ShotFilterMatch;

/**
 * Reads every member's current version and checks whether it actually references the exact
 * filter script version. The order revision is verified before and after the reads; a
 * changed revision, failed read or cancellation never produces a partial match.
 */
public final class ShotFilterMatcher {
    private final AssetQueryService queries;
    private final StructureService structures;

    public ShotFilterMatcher(AssetQueryService queries, StructureService structures) {
        this.queries = queries;
        this.structures = structures;
    }

    public static boolean hit(Detail detail, Ref script) {
        if (detail == null || script == null) return false;
        return detail.effective().stream()
                .anyMatch(link -> link.use() == Use.SCRIPT && link.input().equals(script));
    }

    public CompletionStage<Result<ShotFilterMatch>> match(Order snapshot, Ref filterScript, Query query,
                                                          JobControl control) {
        if (snapshot == null || filterScript == null) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少筛选依据"));
        }
        return EditorResults.guard(structures.order(query, OrderKind.SHOTS)).thenCompose(before -> {
            if (before.status() != Status.OK) {
                return EditorResults.completed(new Result<>(before.status(), null, before.problem()));
            }
            Order order = before.value();
            if (order.revision() != snapshot.revision() || !order.members().equals(snapshot.members())) {
                return stale();
            }
            return matchMembers(order, filterScript, query, control, 0, new ArrayList<>());
        });
    }

    private CompletionStage<Result<ShotFilterMatch>> matchMembers(Order order, Ref filterScript, Query query,
                                                                  JobControl control, int index,
                                                                  List<AssetId> hits) {
        if (control != null && control.cancellationRequested()) {
            return EditorResults.completed(EditorResults.failed(Code.CANCELLED, "筛选已取消"));
        }
        if (index >= order.members().size()) {
            return EditorResults.guard(structures.order(query, OrderKind.SHOTS)).thenApply(after -> {
                if (after.status() != Status.OK) {
                    return new Result<ShotFilterMatch>(after.status(), null, after.problem());
                }
                Order latest = after.value();
                if (latest.revision() != order.revision() || !latest.members().equals(order.members())) {
                    return EditorResults.<ShotFilterMatch>failed(Code.STALE_QUERY, "筛选依据已变化，请重读");
                }
                return EditorResults.ok(new ShotFilterMatch(order.revision(), filterScript, order.members(),
                        List.copyOf(hits), true));
            });
        }
        AssetId asset = order.members().get(index);
        return EditorResults.guard(queries.summary(query, asset)).thenCompose(summary -> {
            if (summary.status() != Status.OK) {
                return EditorResults.completed(new Result<>(summary.status(), null, summary.problem()));
            }
            Summary value = summary.value();
            if (!asset.equals(value.id())) {
                return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "分镜摘要不匹配"));
            }
            return EditorResults.guard(queries.detail(query, value.current())).thenCompose(detail -> {
                if (detail.status() != Status.OK) {
                    return EditorResults.completed(new Result<>(detail.status(), null, detail.problem()));
                }
                if (hit(detail.value(), filterScript)) hits.add(asset);
                return matchMembers(order, filterScript, query, control, index + 1, hits);
            });
        });
    }

    private static <T> CompletionStage<Result<T>> stale() {
        return CompletableFuture.completedFuture(
                EditorResults.failed(Code.STALE_QUERY, "筛选依据已变化，请重读"));
    }
}
