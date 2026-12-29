package org.panelweft.core;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.*;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.SqliteProjectStorage;

import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class AssetOperationsTest {
    @TempDir Path directory;
    private final ProjectId project = new ProjectId(randomUUID());
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private SqliteProjectStorage db;
    private Session session;
    private WriteCoordinator writes;
    private AssetOperations assets;

    @BeforeEach
    void create() {
        var migrations = new ArrayList<>(CoreSchema.migrations());
        // SQLite faults live only in this disposable test project. All production writes are unchanged.
        var faults = new ArrayList<>(List.of("CREATE TABLE fault(point TEXT PRIMARY KEY)"));
        for (var table : List.of("asset_version", "version_link", "asset_history", "receipt", "op_binding")) {
            faults.add("CREATE TRIGGER after_" + table + " AFTER INSERT ON " + table
                    + " WHEN EXISTS(SELECT 1 FROM fault WHERE point='" + table + "')"
                    + " BEGIN SELECT RAISE(ABORT,'rollback'); END");
        }
        migrations.add(new Migration("faults", 1, faults));
        db = new SqliteProjectStorage(migrations);
        var request = new CreateProject(project, new OperationId(randomUUID()), directory, "同名测试", null);
        await(db.create(project.value(), directory, () -> {},
                () -> CoreSchema.initialize(request, CoreSchema.creationDigest(request))));
        writes = new WriteCoordinator(db, () -> Optional.of(session), new EventBus() {
            public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> consumer) {
                throw new UnsupportedOperationException();
            }
            public void publish(Event event) {
                events.add(event);
            }
        });
        assets = new AssetOperations(writes);
        open();
    }

    private void open() {
        if (session != null) await(db.close(project.value()));
        session = new Session(project, new SessionId(randomUUID()));
        await(db.openExclusive(project.value(), directory));
        await(db.migrate(project.value()));
        db.bind(project.value(), session.id().value());
        await(db.read(project.value(), session.id().value(), () -> {
            CoreSchema.verify();
            return true;
        }));
        await(db.write(project.value(), session.id().value(), () -> {
            CoreSchema.recover(project);
            return true;
        }, applied -> applied));
    }

    @AfterEach
    void close() {
        db.close();
    }

    private static <T> T await(CompletionStage<T> operation) {
        return operation.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static <T> T success(CompletionStage<Result<T>> operation) {
        var result = await(operation);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static Problem problem(Code code, CompletionStage<? extends Result<?>> operation) {
        var result = await(operation);
        assertNotNull(result.problem());
        assertEquals(code, result.problem().code());
        return result.problem();
    }

    private Query query() {
        return new Query(session, randomUUID());
    }

    private Window first() {
        return new Window(query(), 0, 50, null);
    }

    private Write plain() {
        return new Write(session, new OperationId(randomUUID()), null, null, null);
    }

    private Write submit() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0), null);
    }

    private Write confirm(Write original, Evidence evidence) {
        return new Write(session, new OperationId(randomUUID()), evidence, original.submitted(), null);
    }

    private static AssetEdit edit(Kind kind, Ref base, String name, String body, Link... links) {
        return new AssetEdit(kind, base, base == null ? null : 0L, name, new TextContent(body, "", ""),
                List.of(links), null, "口述", "修订 " + body);
    }

    private Ref save(AssetEdit edit) {
        return success(assets.save(submit(), edit)).versions().getFirst().saved();
    }

    private Summary summary(Ref ref) {
        return success(assets.summary(query(), ref.asset()));
    }

    @Test
    void concurrentDoubleClickProducesOnlyOneVersionAndOneCreationEvent() {
        var request = submit();
        var edit = edit(Kind.CHARACTER, null, "列车员", "蓝衣");
        var one = assets.save(request, edit);
        var two = assets.save(request, edit);
        var key = new OpKey(project, Action.SAVE_ASSET, request.id());
        var replies = List.of(await(one), await(two));
        var committed = success(assets.receipt(query(), key)).outcome();
        assertEquals(Status.OK, committed.status());
        assertTrue(replies.contains(committed));
        assertTrue(replies.stream().allMatch(reply -> reply.equals(committed) || reply.status() == Status.UNKNOWN));
        assertEquals(1, success(assets.search(first(), new Filter(null, null, Purpose.MANAGE, false))).items().size());
        assertEquals(1, events.stream().filter(event -> event.topic() == Topic.VERSION_CREATED).count());
        assertEquals(1, success(writes.pending(session)).size());
    }

    @Test
    void firstSaveIsDurableAndReplayChecksTheOriginalIntentBeforeDraftOrVersion() {
        var write = submit();
        var initial = edit(Kind.CHARACTER, null, "  站长  ", "圆形\r\n袖章");
        var result = success(assets.save(write, initial));
        var key = new OpKey(project, Action.SAVE_ASSET, write.id());
        assertEquals(key, result.key());
        var first = result.versions().getFirst().saved();
        assertEquals(List.of(new Binding(write.submitted().draft(), first, 1)), result.versions());
        assertEquals(result, success(assets.save(write, initial)));
        problem(Code.OPERATION_MISMATCH, assets.save(write, edit(Kind.CHARACTER, null, "站长", "不同")));
        problem(Code.STATE_CONFLICT, assets.save(confirm(write, null), initial));
        var later = new Write(session, new OperationId(randomUUID()), null,
                new DraftMark(write.submitted().draft(), 1), null);
        problem(Code.STATE_CONFLICT, assets.save(later, initial));
        var second = success(assets.save(confirm(later, null),
                edit(Kind.CHARACTER, first, "新站长", "菱形"))).versions().getFirst().saved();
        assertEquals(2, events.stream().filter(e -> e.topic() == Topic.VERSION_CREATED).count());

        open();
        problem(Code.SESSION_INVALID, assets.save(write, initial));
        assertEquals(result, success(assets.save(new Write(session, write.id(), null, write.submitted(), null), initial)));
        assertEquals(result, success(assets.receipt(query(), key)).outcome().value());
        assertEquals(Status.UNKNOWN, success(assets.receipt(query(),
                new OpKey(project, Action.SAVE_ASSET, new OperationId(randomUUID())))).outcome().status());
        var item = success(writes.pending(session)).stream().filter(p -> key.equals(p.key())).findFirst().orElseThrow();
        assertEquals(write.submitted(), item.submitted());
        problem(Code.STATE_CONFLICT, writes.acknowledge(session, key, Status.FAILED));
        success(writes.acknowledge(session, key, Status.OK));
        success(writes.acknowledge(session, key, Status.OK));
        assertFalse(success(writes.pending(session)).stream().anyMatch(p -> p.key().equals(key)));
        assertEquals(result, success(assets.receipt(query(), key)).outcome().value());
        assertEquals(second, summary(first).current());
        var exact = success(assets.detail(query(), first));
        assertEquals("站长", exact.name());
        assertEquals(initial.content(), exact.content());
        assertEquals(2, exact.info().currentVersionNumber());
        assertEquals(2, events.stream().filter(e -> e.topic() == Topic.VERSION_CREATED).count());
    }

    @Test
    void duplicateEvidenceBindsEveryDisplayedRefAndSearchUsesAStableLiteralWindow() {
        var hero = save(edit(Kind.CHARACTER, null, "Hero", "1"));
        save(edit(Kind.SCENE, null, "Hero", "场景"));
        var request = submit();
        var edit = edit(Kind.CHARACTER, null, "  hERO ", "2");
        var firstCheck = problem(Code.DUPLICATE_NAME, assets.save(request, edit));
        assertEquals(List.of(hero), firstCheck.matches());
        problem(Code.OPERATION_MISMATCH, assets.save(confirm(request, new Evidence(request.id(), randomUUID())), edit));
        problem(Code.OPERATION_MISMATCH, assets.save(confirm(request, firstCheck.evidence()),
                edit(Kind.CHARACTER, null, "  hERO ", "3")));
        Ref current = save(edit(Kind.CHARACTER, hero, "Hero", "修改"));
        open();
        var nextCheck = problem(Code.DUPLICATE_NAME, assets.save(confirm(request, firstCheck.evidence()), edit));
        assertEquals(List.of(current), nextCheck.matches());
        var accepted = success(assets.save(confirm(request, nextCheck.evidence()), edit));
        var other = accepted.versions().getFirst().saved();
        assertNotEquals(hero.asset(), other.asset());
        assertEquals("hERO", summary(other).name());

        var filter = new Filter(Kind.CHARACTER, " ER ", Purpose.MANAGE, false);
        var page = success(assets.search(new Window(query(), 0, 1, null), filter));
        var next = new Window(page.query(), page.nextOffset(), 1, page.revision());
        var last = success(assets.search(next, filter));
        assertNull(last.nextOffset());
        var result = List.of(page.items().getFirst(), last.items().getFirst());
        assertEquals(Set.of(hero.asset(), other.asset()), Set.of(result.get(0).id(), result.get(1).id()));
        assertTrue(result.get(0).id().value().toString().compareTo(result.get(1).id().value().toString()) < 0);
        var literal = save(edit(Kind.PROP, null, "第 50%_次", "钥匙"));
        problem(Code.STALE_QUERY, assets.search(next, filter));
        assertEquals(List.of(summary(literal)), success(assets.search(first(),
                new Filter(null, "%_", Purpose.MANAGE, false))).items());
        assertTrue(success(assets.search(first(), new Filter(null, "no match", Purpose.MANAGE, false)))
                .items().isEmpty());
    }

    @Test
    void dependencyAndLibrarySearchIgnoreSpacingBeforePaginationWithoutChangingNamesOrDuplicateChecks() {
        var spaced = save(edit(Kind.CHARACTER, null, "乙 · 岸与桥", "1"));
        save(edit(Kind.SCENE, null, "乙 · 岸与桥", "2"));
        for (String fragment : List.of("乙·岸与桥", "乙 · 岸与桥", "乙 ·岸与桥", "乙　·岸与桥")) {
            var rows = success(assets.search(first(), new Filter(Kind.CHARACTER, fragment, Purpose.TRACE, true)));
            assertEquals(List.of(summary(spaced)), rows.items());
            assertEquals("乙 · 岸与桥", rows.items().getFirst().name());
        }
        var compact = save(edit(Kind.CHARACTER, null, "乙·岸与桥", "3"));
        var filter = new Filter(Kind.CHARACTER, "乙 · 岸与桥", Purpose.MANAGE, true);
        var first = success(assets.search(new Window(query(), 0, 1, null), filter));
        var second = success(assets.search(new Window(first.query(), first.nextOffset(), 1, first.revision()), filter));
        assertEquals(List.of(summary(spaced)), first.items());
        assertEquals(List.of(summary(compact)), second.items());
        assertNull(second.nextOffset());
    }

    @Test
    void switchingFiveToFourKeepsFiveVersionsAndRestoringThreeCreatesSix() {
        var refs = new ArrayList<Ref>();
        for (int i = 1; i <= 5; i++) {
            refs.add(save(edit(Kind.SCENE, refs.isEmpty() ? null : refs.getLast(), "车站", "场景" + i)));
        }
        var third = refs.get(2);
        var fourth = refs.get(3);
        var fifth = refs.get(4);
        var switchWrite = plain();
        var switched = success(assets.switchTo(switchWrite, fifth, fourth));
        assertEquals(new Binding(null, fourth, 4), switched.versions().getFirst());
        assertEquals(4, summary(fourth).currentVersionNumber());
        assertEquals(5, summary(fourth).versionCount());
        int eventCount = events.size();
        var noteOnly = new AssetEdit(Kind.SCENE, fourth, 0L, "车站", new TextContent("场景4", "", ""),
                List.of(), null, "另一条备注", null);
        assertFalse(success(assets.save(submit(), noteOnly)).changed());
        assertFalse(success(assets.restore(plain(), fourth, fourth, 0)).changed());
        assertFalse(success(assets.switchTo(plain(), fourth, fourth)).changed());
        problem(Code.VERSION_CONFLICT, assets.restore(plain(), fifth, third, 0));
        problem(Code.VERSION_CONFLICT, assets.restore(plain(), fourth, third, 1));
        assertEquals(eventCount, events.size());
        assertEquals("口述", success(assets.detail(query(), fourth)).info().sourceNote());

        var restore = success(assets.restore(plain(), fourth, third, 0));
        assertEquals(6, restore.versions().getFirst().versionNumber());
        var sixth = restore.versions().getFirst().saved();
        assertEquals(switched, success(assets.switchTo(switchWrite, fifth, fourth)));
        open();
        assertEquals(6, summary(sixth).currentVersionNumber());
        assertEquals(6, summary(sixth).versionCount());
        var restored = success(assets.detail(query(), sixth));
        assertEquals(third, restored.info().restoredFrom());
        assertEquals("口述", restored.info().sourceNote());
        assertNull(restored.info().changeNote());
        assertEquals(success(assets.detail(query(), third)).content(), restored.content());
        refs.add(sixth);
        var versions = success(assets.versions(first(), sixth.asset(), Purpose.SELECT)).items();
        assertEquals(refs.reversed(), versions.stream().map(VersionInfo::ref).toList());
        var history = success(assets.history(first(), sixth.asset())).items();
        assertEquals(7, history.size());
        assertEquals(Action.RESTORE_VERSION, history.getFirst().action());
        assertEquals(Action.SWITCH_VERSION, history.get(1).action());
        assertEquals(5L, history.get(1).beforeNumber());
        assertEquals(4L, history.get(1).afterNumber());
        assertNull(history.get(1).changeNote());
        assertNull(history.getLast().before());
    }

    @Test
    void activeChangesAreGuardedAndPublishedOnceWithoutNewVersions() {
        var role = save(edit(Kind.CHARACTER, null, "乘客", "红衣"));
        var asset = role.asset();
        long usage = success(assets.usage(query(), asset)).revision();
        var write = plain();
        var disabled = success(assets.setActive(write, role, true, false, usage));
        assertEquals(disabled, success(assets.setActive(write, role, true, false, usage)));
        assertFalse(summary(role).ability().selectable());
        for (var purpose : List.of(Purpose.MANAGE, Purpose.SELECT)) {
            assertTrue(success(assets.search(first(), new Filter(null, null, purpose, false))).items().isEmpty());
        }
        assertEquals(List.of(summary(role)), success(assets.search(first(),
                new Filter(null, null, Purpose.MANAGE, true))).items());
        problem(Code.STATE_CONFLICT, assets.setActive(plain(), role, false, true, usage));
        long latest = success(assets.usage(query(), asset)).revision();
        problem(Code.STATE_CONFLICT, assets.setActive(plain(), role, true, false, latest));
        assertFalse(success(assets.setActive(plain(), role, false, false, latest)).changed());
        fault("asset_history");
        problem(Code.PERSISTENCE_ERROR, assets.setActive(plain(), role, false, true, latest));
        assertFalse(summary(role).active());
        fault(null);
        success(assets.setActive(plain(), role, false, true, latest));
        assertTrue(summary(role).ability().selectable());
        assertEquals(1, summary(role).versionCount());
        assertEquals(2, events.stream().filter(e -> e.topic() == Topic.ASSET_STATE_CHANGED).count());
        assertEquals(3, success(assets.history(first(), asset)).items().size());
    }

    @Test
    void exactReferencesAreRetainedAndOnlyChangedPositionsDiffer() {
        var first = save(edit(Kind.CHARACTER, null, "甲", "圆形"));
        var second = save(edit(Kind.CHARACTER, first, "甲", "菱形"));
        var scene = save(edit(Kind.SCENE, null, "车站", "雨天"));
        var original = new Link(first, Use.CHARACTER, "站长", null, null, null);
        var replacement = new Link(second, Use.CHARACTER, "站长", null, null, null);
        var same = new Link(scene, Use.SCENE, "场景", null, null, null);
        var before = save(edit(Kind.SCRIPT, null, "第一幕", "迎客", original, same));
        assertTrue(success(assets.detail(query(), first)).info().inUse());
        var after = save(edit(Kind.SCRIPT, before, "第一幕", "迎客", replacement, same));
        var noChange = success(assets.save(submit(), edit(Kind.SCRIPT, after, "第一幕", "迎客", same, replacement)));
        assertFalse(noChange.changed());
        assertFalse(success(assets.detail(query(), first)).info().inUse());
        var users = success(assets.usage(query(), first.asset())).users();
        assertEquals(2, users.size());
        assertEquals(original, users.getFirst().link());
        assertEquals(second, users.getFirst().currentInput());
        assertFalse(users.getFirst().inUse());
        assertTrue(users.getLast().inUse());
        open();
        var diff = success(assets.compare(query(), before, after));
        assertEquals(List.of(original), diff.removed());
        assertEquals(List.of(replacement), diff.added());
        assertEquals(List.of(replacement), success(assets.compare(query(), after, before)).removed());
        var stale = problem(Code.VERSION_CONFLICT, assets.save(submit(), edit(Kind.SCRIPT, before, "第一幕", "改稿")));
        assertEquals(List.of(new Change(before, after)), stale.differences());
        assertNull(stale.evidence());
        assertEquals(2, summary(after).versionCount());
    }

    @Test
    void invalidFieldsWrongKindOrForgedVersionCannotWrite() {
        var role = save(edit(Kind.CHARACTER, null, "甲", "正文"));
        var prop = save(edit(Kind.PROP, null, "钥匙", ""));
        var mismatch = new Ref(role.asset(), prop.version());
        var unknown = new Ref(new AssetId(randomUUID()), prop.version());
        problem(Code.ASSET_MISSING, assets.detail(query(), unknown));
        problem(Code.VERSION_MISSING, assets.detail(query(), mismatch));
        problem(Code.INVALID_ARGUMENT, assets.compare(query(), role, prop));
        problem(Code.INVALID_ARGUMENT, assets.switchTo(plain(), role, prop));
        problem(Code.VERSION_MISSING, assets.restore(plain(), role, mismatch, 0));
        problem(Code.INVALID_ARGUMENT, assets.save(plain(), edit(Kind.CHARACTER, role, "甲", "乙")));
        problem(Code.INVALID_ARGUMENT, assets.save(submit(), edit(Kind.SCENE, role, "甲", "乙")));
        problem(Code.INVALID_ARGUMENT, assets.save(submit(), edit(Kind.SCRIPT, null, "甲", " ")));
        problem(Code.INVALID_ARGUMENT, assets.save(submit(), edit(Kind.CHARACTER, null, " ", "乙")));
        problem(Code.INVALID_ARGUMENT, assets.save(submit(), edit(Kind.SHOT, null, "镜头", "乙")));
        var illegal = new Link(role, Use.REFERENCE_IMAGE, "参考", null, null, null);
        problem(Code.ILLEGAL_REFERENCE, assets.save(submit(), edit(Kind.CHARACTER, null, "乙", "正文", illegal)));
        var stale = new AssetEdit(Kind.CHARACTER, role, 1L, "甲", new TextContent("乙", "", ""),
                List.of(), null, null, null);
        problem(Code.VERSION_CONFLICT, assets.save(submit(), stale));
        assertEquals(1, summary(role).versionCount());
        assertEquals(2, events.stream().filter(e -> e.topic() == Topic.VERSION_CREATED).count());
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "UPDATE asset_version SET content='{\"format\":2,\"content\":{}}' WHERE version_number=1",
            "UPDATE asset SET current_id=(SELECT id FROM asset_version WHERE version_number=1)",
            "UPDATE asset_history SET before_id=NULL WHERE before_id IS NOT NULL"
    })
    void damagedSnapshotOrHistoryCannotPassRecoveryEvenWithValidForeignKeys(String tamper) {
        var first = save(edit(Kind.PROP, null, "钥匙", "1"));
        save(edit(Kind.PROP, first, "钥匙", "2"));
        await(db.write(project.value(), session.id().value(), () -> sql().update(tamper), count -> count == 1));
        assertThrows(CompletionException.class, this::open);
    }

    @ParameterizedTest
    @ValueSource(strings = {"asset_version", "version_link", "receipt", "op_binding"})
    void interruptedBusinessTransactionRollsBackVersionLinksAndReceiptEvenAfterReopen(String point) {
        var role = save(edit(Kind.CHARACTER, null, "甲", "正文"));
        var link = new Link(role, Use.CHARACTER, "角色", null, null, null);
        var base = save(edit(Kind.SCRIPT, null, "脚本", "初稿"));
        var edit = edit(Kind.SCRIPT, base, "脚本", "改稿", link);
        var write = submit();
        fault(point);
        var failed = await(assets.save(write, edit));
        assertEquals(Code.PERSISTENCE_ERROR, failed.problem().code());
        fault(null);
        open();
        var replay = new Write(session, write.id(), null, write.submitted(), null);
        assertEquals(failed, await(assets.save(replay, edit)));
        assertEquals(base, summary(base).current());
        assertEquals(1, summary(base).versionCount());
        assertTrue(success(assets.usage(query(), role.asset())).users().isEmpty());
        assertEquals(2, events.stream().filter(e -> e.topic() == Topic.VERSION_CREATED).count());
        var retry = success(assets.save(confirm(write, null), edit));
        assertEquals(2, retry.versions().getFirst().versionNumber());
        assertEquals(1, success(assets.usage(query(), role.asset())).users().size());
    }

    private void fault(String table) {
        await(db.write(project.value(), session.id().value(), () -> {
            sql().update("DELETE FROM fault");
            if (table != null) sql().update("INSERT INTO fault(point) VALUES(?)", table);
            return true;
        }, applied -> applied));
    }
}
