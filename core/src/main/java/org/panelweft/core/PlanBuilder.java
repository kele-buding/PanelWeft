package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;

import static org.panelweft.core.Results.*;

/** The wait graph has step identities. It never adds a reference to the asset graph. */
final class PlanBuilder {
    private PlanBuilder() {}

    static Result<PlanDraft> order(List<StepSpec> selection, long revision) {
        if (selection.isEmpty()) return invalid(null, "请至少选择一个步骤");
        int n = selection.size();
        var index = new HashMap<UUID, Integer>();
        var successors = new ArrayList<List<Integer>>(n);
        for (int i = 0; i < n; i++) {
            var id = selection.get(i).id();
            if (index.put(id, i) != null) return invalid(id, "同一步骤只能选择一次");
            successors.add(new ArrayList<>());
        }
        int[] degree = new int[n];
        var queue = new PriorityQueue<Integer>();
        for (int i = 0; i < n; i++) {
            var step = selection.get(i);
            var parents = new HashSet<Integer>();
            for (var input : step.inputs()) {
                if (input.predecessor() == null) continue;
                Integer parent = index.get(input.predecessor());
                if (parent == null) {
                    return invalid(step.id() + "/" + input.predecessor(), "请补选缺少的前置步骤，或改用已有版本");
                }
                if (parents.add(parent)) successors.get(parent).add(i);
            }
            degree[i] = parents.size();
            if (degree[i] == 0) queue.add(i);
        }
        var ordered = new ArrayList<StepSpec>(n);
        while (!queue.isEmpty()) {
            int item = queue.remove();
            ordered.add(selection.get(item));
            for (int next : successors.get(item)) {
                if (--degree[next] == 0) queue.add(next);
            }
        }
        if (ordered.size() == n) return ok(new PlanDraft(ordered, revision));
        var loop = cycle(selection, successors, degree);
        return new Result<>(Status.FAILED, null, new Problem(Code.WAIT_CYCLE,
                "步骤之间互相等待，请将环中一处改用已有版本", loop.getFirst().toString(),
                UUID.randomUUID(), List.of(), List.of(), List.of(), loop, null));
    }

    /** Iterative DFS. A residual vertex can be a blocked tail, not part of the cycle. */
    private static List<UUID> cycle(List<StepSpec> steps, List<List<Integer>> successors, int[] degree) {
        int[] depth = new int[steps.size()];
        int[] cursor = new int[steps.size()];
        var stack = new ArrayList<Integer>();
        for (int i = 0; i < steps.size(); i++) {
            if (degree[i] == 0 || depth[i] != 0) continue;
            stack.add(i);
            depth[i] = 1;
            while (!stack.isEmpty()) {
                int item = stack.getLast();
                var edges = successors.get(item);
                if (cursor[item] == edges.size()) {
                    depth[stack.removeLast()] = -1;
                    continue;
                }
                int next = edges.get(cursor[item]++);
                if (depth[next] == 0) {
                    stack.add(next);
                    depth[next] = stack.size();
                } else if (depth[next] > 0) {
                    var loop = new ArrayList<UUID>();
                    for (int j = depth[next] - 1; j < stack.size(); j++) loop.add(steps.get(stack.get(j)).id());
                    loop.add(steps.get(next).id());
                    return loop;
                }
            }
        }
        throw new IllegalStateException("Residual graph must contain a cycle");
    }

    static <T> Result<T> invalid(Object location, String message) {
        return new Result<>(Status.FAILED, null, new Problem(Code.INVALID_ARGUMENT, message,
                Objects.toString(location, null), UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }
}
