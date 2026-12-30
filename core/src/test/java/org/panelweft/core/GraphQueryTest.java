package org.panelweft.core;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Predicate;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.persistence.ProjectTransactions;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.api.Direction.INPUTS;
import static org.panelweft.api.Direction.USERS;

class GraphQueryTest extends StructureFixture {
    private GraphQuery graphs;
    private Ref actor;
    private Ref script;

    private static Link person(Ref ref, String where) {
        return new Link(ref, Use.CHARACTER, where, null, null, null);
    }

    @BeforeEach void seed() {
        graphs = new GraphQuery(writes);
        actor = root(success(assets.save(submit(), text(Kind.CHARACTER, null, "林遥", "圆形"))));
        script = root(success(assets.save(submit(),
                text(Kind.SCRIPT, null, "站台", "进站", person(actor, "检票")))));
    }

    private ShotMember shotWithBothPaths(int i) {
        var data = text(Kind.SHOT, null, "镜头" + i, "起身",
                new Link(script, Use.SCRIPT, "脚本", null, null, null), person(actor, "入画"), person(actor, "出画"));
        return new ShotMember(new DraftId(new UUID(2, i)), null, null, data);
    }

    private Ref saveShots(int count) {
        var members = new ArrayList<ShotMember>();
        for (int i = 0; i < count; i++) members.add(shotWithBothPaths(i));
        return root(success(structures.saveShots(submit(), new ShotOrder(0, members, List.of(), null))));
    }

    private GraphQuery.Scene graph(Ref center, Direction direction, int depth, Set<Ref> expanded, Set<Ref> collapsed) {
        return success(graphs.load(query(), center, Set.of(direction), depth, expanded, collapsed, 100));
    }

    @Test void neighborsDoNotTurnAtTheBoundaryAndCollapsingKeepsTheOtherPath() {
        var shot = saveShots(1);
        var sibling = root(success(assets.save(submit(),
                text(Kind.SCRIPT, null, "题外", "其他", person(actor, "画外")))));
        var inputs = graph(script, INPUTS, 5, Set.of(), Set.of());
        assertEquals(Set.of(script, actor), inputs.nodes().keySet());
        var users = graph(script, USERS, 5, Set.of(), Set.of());
        assertEquals(Set.of(script, shot), users.nodes().keySet());
        assertEquals(shot, users.edges().getFirst().output());
        assertEquals(script, users.edges().getFirst().link().input());
        var both = success(graphs.load(query(), script, Set.of(INPUTS, USERS), 2, Set.of(), Set.of(), 100));
        assertEquals(Set.of(shot, script, actor), both.nodes().keySet());
        assertFalse(both.nodes().containsKey(sibling));
        assertEquals(2, both.edges().size());
        assertFalse(both.truncated());
        var shallow = graph(shot, INPUTS, 1, Set.of(), Set.of());
        assertTrue(shallow.nodes().get(script).hasMore());
        assertFalse(shallow.nodes().get(actor).hasMore());
        assertEquals(3, shallow.edges().size());
        var expanded = graph(shot, INPUTS, 1, Set.of(script), Set.of());
        assertEquals(4, expanded.edges().size());
        assertFalse(expanded.nodes().get(script).hasMore());
        var collapsed = graph(shot, INPUTS, 5, Set.of(), Set.of(script));
        assertEquals(shallow, collapsed);
        assertEquals(Set.of("入画", "出画"), collapsed.edges().stream().filter(e -> e.link().input().equals(actor))
                .map(e -> e.link().position()).collect(java.util.stream.Collectors.toSet()));
        var hidden = graph(shot, INPUTS, 1, Set.of(script), Set.of(shot));
        assertEquals(Set.of(shot), hidden.nodes().keySet());
        assertTrue(hidden.nodes().get(shot).hasMore());
        assertTrue(hidden.edges().isEmpty());
        assertEquals(expanded, graph(shot, INPUTS, 1, Set.of(script), Set.of()));
        assertThrows(UnsupportedOperationException.class, () -> expanded.nodes().clear());
        assertThrows(UnsupportedOperationException.class, () -> expanded.edges().clear());
    }

    @Test void flagsReflectOnlyLiveExactEvidenceAndIndependentReview() {
        var shot = saveShots(1);
        var newer = root(success(assets.save(submit(), text(Kind.CHARACTER, actor, "林遥", "菱形"))));
        var scene = graph(actor, USERS, 2, Set.of(), Set.of());
        var changed = scene.nodes().get(shot);
        assertTrue(changed.direct());
        assertTrue(changed.indirect());
        assertFalse(changed.reviewed());
        var old = scene.nodes().get(actor).caption();
        assertEquals(1, old.number());
        assertFalse(old.current());
        assertEquals(actor, old.ref());
        assertEquals("林遥", old.name());
        assertEquals(Kind.CHARACTER, old.kind());
        assertTrue(scene.nodes().get(script).direct());
        assertFalse(scene.nodes().get(script).indirect());
        assertEquals(Set.of(newer), graph(newer, USERS, 2, Set.of(), Set.of()).nodes().keySet());

        var issue = success(dependencies.impacts(first(), shot)).items().getFirst().causes().getFirst();
        success(dependencies.review(plain(), new Decision(issue.id(), issue.revision(), shot, actor, newer,
                Choice.KEEP, "旧设定有效")));
        var reviewed = graph(actor, USERS, 2, Set.of(), Set.of());
        assertTrue(reviewed.revision() > scene.revision());
        assertTrue(reviewed.nodes().get(shot).reviewed());
        assertFalse(reviewed.nodes().get(shot).direct());
        assertFalse(reviewed.nodes().get(shot).indirect());
        assertTrue(reviewed.nodes().get(script).direct());
        var usage = success(dependencies.usage(query(), actor.asset()));
        success(assets.setActive(plain(), newer, true, false, usage.revision()));
        var disabled = graph(actor, USERS, 2, Set.of(), Set.of());
        assertFalse(disabled.nodes().get(actor).caption().active());
        assertTrue(disabled.nodes().get(shot).reviewed());
        assertTrue(disabled.nodes().get(shot).direct());
        assertTrue(disabled.nodes().get(shot).indirect());
        var order = success(dependencies.usage(query(), shot.asset()));
        success(assets.setActive(plain(), shot, true, false, order.revision()));
        var historical = graph(actor, USERS, 2, Set.of(), Set.of()).nodes().get(shot);
        assertFalse(historical.direct() || historical.indirect() || historical.reviewed());
    }

    @Test void highlightsAllPositionsOfOneLiveIssueAndRejectsStaleSelections() {
        var shot = saveShots(2);
        var newer = root(success(assets.save(submit(), text(Kind.CHARACTER, actor, "林遥", "菱形"))));
        var scene = graph(actor, USERS, 2, Set.of(), Set.of());
        var issue = success(dependencies.impacts(first(), shot)).items().getFirst().causes().getFirst();
        var edges = success(graphs.highlight(query(), issue.id(), issue.revision(), scene.revision()));
        assertEquals(4, edges.size());
        assertTrue(scene.edges().containsAll(edges));
        assertTrue(edges.stream().allMatch(edge -> edge.output().equals(script) || edge.output().equals(shot)));
        assertEquals(2, edges.stream().filter(e -> e.output().equals(shot) && e.link().input().equals(actor)).count());
        var paths = success(dependencies.paths(first(), issue.id())).items();
        assertEquals(paths.stream().flatMap(t -> t.path().stream()).collect(java.util.stream.Collectors.toSet()), edges);
        var collapsed = graph(actor, USERS, 2, Set.of(), Set.of(script));
        assertEquals(3, collapsed.edges().stream().filter(edges::contains).count());
        assertThrows(UnsupportedOperationException.class, edges::clear);

        success(dependencies.review(plain(), new Decision(issue.id(), issue.revision(), shot, actor, newer,
                Choice.KEEP, "保留当前画面")));
        var reviewed = success(dependencies.impacts(first(), shot)).items().getFirst().causes().getFirst();
        var latest = graph(actor, USERS, 2, Set.of(), Set.of());
        problem(Code.STALE_QUERY, graphs.highlight(query(), issue.id(), issue.revision(), latest.revision()));
        problem(Code.STALE_QUERY, graphs.highlight(query(), issue.id(), reviewed.revision(), scene.revision()));
        assertEquals(edges, success(graphs.highlight(query(), issue.id(), reviewed.revision(), latest.revision())));
        success(assets.switchTo(plain(), newer, actor));
        var resolved = success(dependencies.impacts(first(), shot)).items().getFirst().causes().getFirst();
        var revision = graph(actor, USERS, 2, Set.of(), Set.of()).revision();
        assertEquals(IssueState.RESOLVED, resolved.state());
        problem(Code.STALE_QUERY, graphs.highlight(query(), issue.id(), resolved.revision(), revision));
        problem(Code.STALE_QUERY, graphs.highlight(query(), randomUUID(), 0, revision));
        problem(Code.INVALID_ARGUMENT, graphs.highlight(query(), issue.id(), -1, revision));
    }

    @Test void closingCancelsQueuedWorkAndReplacingSessionInvalidatesLateRequests() {
        var release = new CompletableFuture<Void>();
        services(new ProjectTransactions() {
            @Override public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
                return release.thenCompose(ignored -> db.read(project, session, work));
            }
            @Override public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                                          Predicate<T> commitIf) {
                throw new AssertionError("A graph query must not write");
            }
        });
        var query = query();
        var gated = new GraphQuery(writes);
        var request = gated.load(query, actor, Set.of(USERS), 2, Set.of(), Set.of(), 100).toCompletableFuture();
        assertTrue(request.cancel(false));
        release.complete(null);
        assertThrows(CancellationException.class, request::join);
        reopen();
        problem(Code.SESSION_INVALID, gated.load(query, actor, Set.of(USERS), 2, Set.of(), Set.of(), 100));
        problem(Code.INVALID_ARGUMENT, graphs.load(query(), actor, Set.of(), 2, Set.of(), Set.of(), 20));
        problem(Code.INVALID_ARGUMENT, graphs.load(query(), actor, Set.of(INPUTS), 1, Set.of(), Set.of(), 0));
        var missing = new Ref(actor.asset(), new VersionId(randomUUID()));
        problem(Code.VERSION_MISSING, graphs.load(query(), missing, Set.of(USERS), 1, Set.of(), Set.of(), 10));
    }

    @ParameterizedTest @ValueSource(ints = {10, 100, 500})
    void timedViewsUseExactPositionsAndStableLimits(int size) {
        saveShots(size - 2);
        success(assets.save(submit(), text(Kind.CHARACTER, actor, "林遥", "菱形")));
        long start = System.nanoTime();
        var complete = success(graphs.load(query(), actor, Set.of(USERS), 2, Set.of(), Set.of(), size));
        long end = System.nanoTime();
        assertEquals(size, complete.nodes().size());
        assertEquals(1 + (size - 2) * 3, complete.edges().size());
        assertFalse(complete.truncated());
        assertEquals(size - 2, complete.nodes().values().stream().filter(GraphQuery.Node::indirect).count());
        int limit = Math.min(100, size / 2);
        var partial = success(graphs.load(query(), actor, Set.of(USERS), 2, Set.of(), Set.of(), limit));
        assertTrue(partial.truncated());
        assertTrue(partial.nodes().get(actor).hasMore());
        assertEquals(limit, partial.nodes().size());
        assertTrue(partial.edges().stream().allMatch(e -> partial.nodes().containsKey(e.output())
                && partial.nodes().containsKey(e.link().input())));
        assertEquals(partial, success(graphs.load(query(), actor, Set.of(USERS), 2, Set.of(), Set.of(), limit)));
        System.out.printf(Locale.ROOT, "C15 nodes=%d positions=%d SQLite sceneMs=%.3f%n",
                size, complete.edges().size(), (end - start) / 1e6);
    }
}
