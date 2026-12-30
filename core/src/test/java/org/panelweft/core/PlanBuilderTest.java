package org.panelweft.core;

import java.util.*;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import static org.junit.jupiter.api.Assertions.*;

class PlanBuilderTest {
    private static UUID id(long number) { return new UUID(1, number); }

    private static StepSpec step(long number, long... parents) {
        return new StepSpec(id(number), new Ref(new AssetId(new UUID(2, number)), new VersionId(new UUID(3, number))),
                Work.MANUAL, List.of(), Arrays.stream(parents).mapToObj(p -> new Requirement(null, id(p))).toList());
    }

    private static List<Long> order(StepSpec... steps) {
        var result = PlanBuilder.order(List.of(steps), 42);
        assertEquals(Status.OK, result.status());
        assertEquals(42, result.value().revision());
        return result.value().selected().stream().map(s -> s.id().getLeastSignificantBits()).toList();
    }

    @Test void emptyDuplicateAndMissingPredecessorNeverExpandSelection() {
        assertEquals(Code.INVALID_ARGUMENT, PlanBuilder.order(List.of(), 1).problem().code());
        assertEquals(Code.INVALID_ARGUMENT, PlanBuilder.order(List.of(step(0), step(0)), 1).problem().code());
        var problem = PlanBuilder.order(List.of(step(1, 2)), 1).problem();
        assertEquals(Code.INVALID_ARGUMENT, problem.code());
        assertTrue(problem.location().contains(id(1).toString()));
        assertTrue(problem.location().contains(id(2).toString()));
        assertEquals(List.of(1L), order(step(1)));
    }

    @Test void stableQueueIncludesNewlyReadyEarlierChoicesAndOnlyCountsDistinctParents() {
        assertEquals(List.of(3L, 1L, 2L), order(step(2, 1), step(3), step(1)));
        assertEquals(List.of(1L, 3L, 2L, 4L, 5L, 6L),
                order(step(4, 2, 3), step(3, 1, 1), step(2, 1), step(1), step(6, 5), step(5)));
    }

    @Test void witnessIsAnActualDirectedCycleWithoutBlockedTail() {
        for (var selected : List.of(List.of(step(0, 2), step(1, 2), step(2, 1), step(3)),
                List.of(step(0, 2), step(1, 2), step(2, 3), step(3, 1), step(4)),
                List.of(step(1, 1)))) {
            var problem = PlanBuilder.order(selected, 0).problem();
            assertEquals(Code.WAIT_CYCLE, problem.code());
            assertTrue(problem.cycle().isEmpty());
            var loop = problem.waiting();
            assertEquals(loop.getFirst(), loop.getLast());
            assertFalse(loop.contains(id(0)));
            assertEquals(loop.size() - 1, new HashSet<>(loop).size());
            for (int i = 1; i < loop.size(); i++) {
                var parent = new Requirement(null, loop.get(i - 1));
                var child = loop.get(i);
                assertTrue(selected.stream().anyMatch(s -> s.id().equals(child) && s.inputs().contains(parent)));
            }
        }
    }

    @Test void stableSortMatchesIndependentDeleteFirstEligibleOracle() {
        var random = new Random(20261228);
        for (int trial = 0; trial < 500; trial++) {
            var selection = new ArrayList<StepSpec>();
            int count = 1 + random.nextInt(40);
            for (int i = 0; i < count; i++) {
                selection.add(i == 0 ? step(i) : step(i, random.longs(random.nextInt(8), 0, i).toArray()));
            }
            Collections.shuffle(selection, random);
            var expected = new ArrayList<StepSpec>();
            var done = new HashSet<UUID>();
            while (expected.size() < count) {
                var next = selection.stream().filter(s -> !done.contains(s.id()))
                        .filter(s -> s.inputs().stream().allMatch(r -> done.contains(r.predecessor())))
                        .findFirst().orElseThrow();
                done.add(next.id());
                expected.add(next);
            }
            assertEquals(expected, PlanBuilder.order(selection, 1).value().selected(), "graph " + trial);
        }
    }

    @Test void longChainAndResidualCycleUseNoRecursiveTraversal() {
        int n = 60_000;
        var selected = new ArrayList<StepSpec>(n);
        for (int i = 0; i < n; i++) selected.add(i == 0 ? step(i) : step(i, i - 1));
        long start = System.nanoTime();
        var ordered = PlanBuilder.order(selected, 1).value().selected();
        long chain = System.nanoTime() - start;
        assertEquals(selected, ordered);
        selected.set(0, step(0, n - 1));
        start = System.nanoTime();
        var loop = PlanBuilder.order(selected, 1).problem().waiting();
        long cycle = System.nanoTime() - start;
        assertEquals(n + 1, loop.size());
        assertEquals(loop.getFirst(), loop.getLast());
        System.out.printf(Locale.ROOT, "PlanBuilder %,d steps, chain %.3f ms, cycle %.3f ms%n",
                n, chain / 1e6, cycle / 1e6);
    }
}
