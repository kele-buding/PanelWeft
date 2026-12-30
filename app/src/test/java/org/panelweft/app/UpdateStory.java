package org.panelweft.app;

import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.panelweft.api.*;
import org.panelweft.api.Feedback;

import static java.util.UUID.randomUUID;

/** Pausable, offline D6 demonstration. Used by real workbench probes and integration tests off the FX thread. */
final class UpdateStory {
    private final ProjectRuntime runtime;
    private final CandidateFixture participant;
    private final DemoProject story;
    final StepSpec draw;
    final StepSpec replace;
    final TaskId task = new TaskId(randomUUID());
    final int attempt;
    final Ref role;
    final Ref shot;
    final Ref keep;
    UUID plan;

    UpdateStory(ProjectRuntime runtime, CandidateFixture participant, DemoProject story) {
        this(runtime, participant, story, 1);
    }

    UpdateStory(ProjectRuntime runtime, CandidateFixture participant, DemoProject story, int attempt) {
        this.runtime = runtime;
        this.participant = participant;
        this.story = story;
        this.attempt = attempt;
        shot = detail(story.frame()).effective().getFirst().input();
        role = ok(runtime.queries().summary(query(), story.role().asset())).current();
        keep = detail(story.page()).effective().getLast().input();
        var impacts = ok(runtime.dependencies().impacts(new Window(query(), 0, 50, null), story.frame()));
        var change = impacts.items().getFirst().causes().stream()
                .filter(i -> i.actual().equals(story.role())).findFirst().orElseThrow();
        draw = new StepSpec(randomUUID(), story.frame(), Work.GENERATE, List.of(change.id()),
                List.of(new Requirement(shot, null), new Requirement(role, null)));
        replace = new StepSpec(randomUUID(), story.page(), Work.REPLACE, List.of(story.issue()),
                List.of(new Requirement(null, draw.id()), new Requirement(keep, null)));
    }

    private static <T> T ok(CompletionStage<Result<T>> response) {
        var result = response.toCompletableFuture().orTimeout(25, TimeUnit.SECONDS).join();
        if (result.status() != Status.OK) throw new IllegalStateException(result.problem().code().name());
        return result.value();
    }
    private Session session() {
        return runtime.session().filter(s -> s.project().equals(story.session().project())).orElseThrow();
    }
    private Query query() { return new Query(session(), randomUUID()); }
    private Write plain(UUID step) { return new Write(session(), new OperationId(randomUUID()), null, null, step); }
    private Detail detail(Ref ref) { return ok(runtime.queries().detail(query(), ref)); }
    private Receipt commit(CompletionStage<Result<Receipt>> call) {
        var saved = ok(call);
        ok(runtime.acknowledge(Optional.of(session()), saved.key(), Status.OK));
        return saved;
    }

    UUID create() {
        var preview = ok(runtime.plans().preview(query(), List.of(replace, draw)));
        if (!preview.selected().equals(List.of(draw, replace))) throw new IllegalStateException("Unexpected order");
        plan = commit(runtime.plans().create(plain(null), preview)).objects().getFirst();
        return plan;
    }

    Plan read() { return ok(runtime.plans().get(query(), plan)); }

    Plan report(StepSpec step, Fact fact) {
        boolean generated = step.work() == Work.GENERATE;
        var feedback = new Feedback(plan, step.id(), read().revision(), fact,
                generated ? task : null, generated ? attempt : null, null, null);
        commit(runtime.plans().feedback(plain(step.id()), feedback));
        return read();
    }

    Adoption candidate() throws IOException { return candidate(attempt); }

    Adoption candidate(int number) throws IOException {
        var image = Files.createTempFile("panelweft-offline-", ".png");
        PreparedImage prepared;
        try {
            if (!ImageIO.write(DemoProject.draw(4), "png", image.toFile())) throw new IOException("PNG");
            prepared = ok(runtime.resources().prepare(session(), image));
        } finally {
            Files.deleteIfExists(image);
        }
        var original = detail(story.frame());
        var links = original.effective().stream().map(link -> link.use() == Use.SOURCE ? link
                : new Link(role, link.use(), link.position(), null, null, null)).toList();
        var source = new GenerationSource(task, number, new CandidateId(randomUUID()),
                new Endpoint(randomUUID(), Mode.MOCK, null, "offline"), shot, links, story.frame(),
                "退潮，左臂为菱形袖章", new Parameters(1, 960, 540, null), Instant.now());
        var view = new CandidateView(source, prepared.image().id(), 1);
        participant.expect(view);
        commit(runtime.candidates().retain(plain(null), new Incoming(task, number, 1, source.candidate(),
                view.image(), prepared.preparation())));
        return new Adoption(view, original.name(), story.frame(), List.of(shot, role), "离线样例", "换装");
    }

    Receipt adopt(Adoption selection) {
        return commit(runtime.candidates().adopt(plain(draw.id()), selection));
    }

    Receipt swap(Ref result) {
        var top = new SlotChange(Position.TOP, story.frame(), result);
        var command = new Write(session(), new OperationId(randomUUID()), null,
                new DraftMark(new DraftId(randomUUID()), 0), replace.id());
        return commit(runtime.commands().replaceSlots(command,
                new Swap(story.page(), 0, List.of(top), List.of(), null, "只换上格")));
    }
}
