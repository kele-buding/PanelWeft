package org.panelweft.core;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.ProjectTransactions;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Both public service examples use disposable, independently reopenable SQLite projects. */
abstract class StructureFixture {
    @TempDir Path directory;
    final ProjectId project = new ProjectId(randomUUID());
    SqliteProjectStorage db;
    Session session;
    WriteCoordinator writes;
    AssetOperations assets;
    DraftService drafts;
    StructureService structures;
    DependencyService dependencies;

    @BeforeEach void start() {
        var migrations = new ArrayList<>(CoreSchema.migrations());
        migrations.add(new Migration("faults", 1, List.of(
                "CREATE TABLE fault(name TEXT PRIMARY KEY)",
                """
                CREATE TRIGGER interrupt_book AFTER INSERT ON chapter_member
                WHEN NEW.ordinal=1 AND EXISTS(SELECT 1 FROM fault WHERE name='book')
                BEGIN SELECT RAISE(ABORT,'interrupt book'); END""",
                """
                CREATE TRIGGER interrupt_order AFTER INSERT ON order_member
                WHEN NEW.ordinal=1 AND EXISTS(SELECT 1 FROM fault WHERE name='order')
                BEGIN SELECT RAISE(ABORT,'interrupt order'); END""",
                """
                CREATE TRIGGER interrupt_draft AFTER UPDATE ON draft
                WHEN EXISTS(SELECT 1 FROM fault WHERE name='draft')
                BEGIN SELECT RAISE(ABORT,'interrupt draft'); END""")));
        db = new SqliteProjectStorage(migrations);
        var create = new CreateProject(project, new OperationId(randomUUID()), directory, "远岸灯塔", null);
        await(db.create(project.value(), directory, () -> {},
                () -> CoreSchema.initialize(create, CoreSchema.creationDigest(create))));
        services(db);
        reopen();
    }

    void services(ProjectTransactions transactions) {
        writes = new WriteCoordinator(transactions, () -> Optional.of(session), new EventBus() {
            public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> consumer) {
                throw new UnsupportedOperationException();
            }
            public void publish(Event event) {}
        });
        assets = new AssetOperations(writes);
        structures = new StructureOperations(writes);
        drafts = new DraftOperations(writes);
        dependencies = new DependencyOperations(writes);
    }

    void reopen() {
        if (session != null) await(db.close(project.value()));
        session = new Session(project, new SessionId(randomUUID()));
        await(db.openExclusive(project.value(), directory));
        await(db.migrate(project.value()));
        db.bind(project.value(), session.id().value());
        await(db.write(project.value(), session.id().value(), () -> {
            CoreSchema.verify();
            CoreSchema.recover(project);
            return true;
        }, Boolean::booleanValue));
    }

    void failAt(String point) {
        await(db.write(project.value(), session.id().value(), () -> {
            sql().update("DELETE FROM fault");
            if (point != null) sql().update("INSERT INTO fault VALUES(?)", point);
            return true;
        }, Boolean::booleanValue));
    }

    @AfterEach void stop() {
        if (db != null) db.close();
    }

    static <T> T await(CompletionStage<T> call) {
        return call.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    static <T> T success(CompletionStage<Result<T>> operation) {
        var result = await(operation);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    static Problem problem(Code code, CompletionStage<? extends Result<?>> operation) {
        var result = await(operation);
        assertNotNull(result.problem());
        assertEquals(code, result.problem().code());
        return result.problem();
    }

    Query query() { return new Query(session, randomUUID()); }
    Window first() { return new Window(query(), 0, 50, null); }
    Write plain() { return new Write(session, new OperationId(randomUUID()), null, null, null); }
    Write submit() { return submit(new DraftMark(local(), 0)); }
    Write submit(DraftMark mark) { return new Write(session, new OperationId(randomUUID()), null, mark, null); }
    static DraftId local() { return new DraftId(randomUUID()); }
    static Ref root(Receipt receipt) { return receipt.versions().getFirst().saved(); }

    static AssetEdit text(Kind kind, Ref base, String title, String body, Link... inputs) {
        return new AssetEdit(kind, base, base == null ? null : 0L, title, new TextContent(body, "", ""),
                List.of(inputs), null, null, null);
    }

    static NovelEdit book() {
        return new NovelEdit(null, "远岸灯塔", "灯亮\r\n潮落", List.of(
                new ChapterEdit(local(), null, "上", "灯亮\r\n", new Span(0, 4)),
                new ChapterEdit(local(), null, "下", "潮落", new Span(4, 6))), Set.of(), null, null);
    }

    static ShotMember shot(String title, Ref script) {
        var links = script == null ? new Link[0] : new Link[]{new Link(script, Use.SCRIPT, "脚本", null, null, null)};
        return new ShotMember(local(), null, null, text(Kind.SHOT, null, title, "", links));
    }
}
