package org.panelweft.core;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.sql.DriverManager;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.*;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.persistence.Migration;
import org.panelweft.persistence.ProjectTransactions;
import org.panelweft.persistence.SqliteProjectStorage;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

class DependencyOperationsTest {
    @TempDir Path temp;
    private final ProjectId project = new ProjectId(randomUUID());
    private final List<Event> events = new CopyOnWriteArrayList<>();
    private final EventBus bus = new EventBus() {
        @Override public Subscription subscribe(Optional<Session> s, Set<Topic> topics, Consumer<Event> listener) {
            throw new UnsupportedOperationException();
        }
        @Override public void publish(Event event) { events.add(event); }
    };
    private final SqliteProjectStorage db = database();
    private Session session;
    private ResourceOperations resources;
    private WriteCoordinator writes;
    private AssetOperations assets;
    private StructureOperations structure;
    private Path directory;

    private static SqliteProjectStorage database() {
        var migrations = new ArrayList<>(CoreSchema.migrations());
        migrations.add(new Migration("rollback", 1, List.of("CREATE TABLE inject(fault TEXT PRIMARY KEY)", """
                CREATE TRIGGER fail_issue AFTER INSERT ON issue_record WHEN EXISTS(SELECT 1 FROM inject)
                BEGIN SELECT RAISE(ABORT,'test'); END
                """)));
        return new SqliteProjectStorage(migrations);
    }

    @BeforeEach void setup() {
        directory = temp.resolve("影响测试");
        var create = new CreateProject(project, new OperationId(randomUUID()), directory, "影响测试", null);
        await(db.create(project.value(), directory, () -> {},
                () -> CoreSchema.initialize(create, CoreSchema.creationDigest(create))));
        var info = new ProjectInfo(project, "影响测试", null, directory, true, true);
        resources = new ResourceOperations(db, () -> Optional.of(new Context(session, info)), bus);
        writes = new WriteCoordinator(db, () -> Optional.of(session), bus, resources);
        assets = new AssetOperations(writes, resources);
        structure = new StructureOperations(writes);
        reopen();
    }

    private void reopen() {
        if (session != null) {
            resources.detach(session);
            await(db.close(project.value()));
        }
        await(db.openExclusive(project.value(), directory));
        await(db.migrate(project.value()));
        session = new Session(project, new SessionId(randomUUID()));
        db.bind(project.value(), session.id().value());
        transaction(() -> {
            CoreSchema.verify();
            CoreSchema.recover(project);
            ResourceOperations.recover(session);
            return true;
        });
    }

    @AfterEach void close() {
        try {
            if (resources != null) resources.close();
        } finally {
            db.close();
        }
    }

    private static <T> T await(CompletionStage<T> operation) {
        return operation.toCompletableFuture().orTimeout(15, TimeUnit.SECONDS).join();
    }

    private static <T> T success(CompletionStage<Result<T>> operation) {
        var result = await(operation);
        assertEquals(Status.OK, result.status(), () -> result.problem().code().name());
        return result.value();
    }

    private static Problem reject(Code code, CompletionStage<? extends Result<?>> operation) {
        var result = await(operation);
        assertNotNull(result.problem());
        assertEquals(code, result.problem().code());
        return result.problem();
    }

    private <T> T transaction(Supplier<T> task) {
        return await(db.write(project.value(), session.id().value(), task, ignored -> true));
    }

    private Query query() { return new Query(session, randomUUID()); }
    private Window window() { return new Window(query(), 0, 40, null); }
    private Write write() { return new Write(session, new OperationId(randomUUID()), null, null, null); }
    private Write submit() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0), null);
    }
    private static Link link(Ref from, Use use, String position) {
        return new Link(from, use, position, null, null, null);
    }
    private static AssetEdit text(Kind kind, Ref base, String name, String body, Link... links) {
        return new AssetEdit(kind, base, base == null ? null : 0L, name, new TextContent(body, "", ""),
                List.of(links), null, null, null);
    }
    private static Ref saved(Receipt receipt) { return receipt.versions().getFirst().saved(); }
    private Ref save(AssetEdit edit) { return saved(success(assets.save(submit(), edit))); }
    private Ref frame(String name, int colour) throws IOException {
        var picture = new BufferedImage(7, 5, BufferedImage.TYPE_INT_RGB);
        picture.setRGB(1, 0, colour);
        Path file = temp.resolve(name + ".png");
        assertTrue(ImageIO.write(picture, "png", file.toFile()));
        var prepared = success(resources.prepare(session, file));
        var item = new ImportImage(randomUUID(), Kind.FRAME, prepared.image().id(), prepared.preparation(),
                name, null, null, false);
        return saved(success(assets.importImage(write(), item)));
    }
    private Ref page(Ref top, Ref bottom) {
        var slots = List.of(new Slot(Position.TOP, top), new Slot(Position.BOTTOM, bottom));
        var edit = new PageEdit(null, "乙", new PageLayout(Layout.STACKED, slots), 0L, null, null, null, null);
        return saved(success(assets.savePage(submit(), edit)));
    }
    private Map<Ref, List<Issue>> live() {
        return success(assets.impacts(window(), null)).items().stream()
                .collect(Collectors.toMap(Impact::output, Impact::causes));
    }
    private List<Issue> all(Ref output) {
        var items = success(assets.impacts(window(), output)).items();
        return items.isEmpty() ? List.of() : items.getFirst().causes();
    }
    private static Decision choose(Issue issue, Choice choice) {
        return new Decision(issue.id(), issue.revision(), issue.output(), issue.actual(), issue.target(), choice, "核对后保留");
    }
    private Receipt correct(Ref output, long revision, Link... inputs) {
        return success(assets.correct(write(), output, revision, List.of(inputs), "补录实际来源"));
    }
    private void active(Ref ref, boolean active) {
        var usage = success(assets.usage(query(), ref.asset()));
        success(assets.setActive(write(), ref, !active, active, usage.revision()));
    }

    @Test void historicalReferenceRejectsWrongOwnerTypePositionAndFutureCorrection() {
        var a = save(text(Kind.CHARACTER, null, "列车员", "圆形"));
        var b = save(text(Kind.CHARACTER, a, "列车员", "方形"));
        var script = save(text(Kind.SCRIPT, null, "初稿", "开场", link(a, Use.CHARACTER, "首行")));
        var edge = success(assets.usage(query(), a.asset())).users().getFirst();
        assertEquals(a, edge.link().input());
        assertEquals(b, edge.currentInput());
        assertEquals(1, edge.actualNumber());
        assertEquals(2, edge.currentNumber());
        var other = new Ref(new AssetId(randomUUID()), a.version());
        for (var invalid : List.of(link(other, Use.CHARACTER, "首行"), link(a, Use.PROP, "1"),
                link(script, Use.MATERIAL, "2"), link(a, Use.CHARACTER, " "))) {
            reject(Code.ILLEGAL_REFERENCE, assets.correct(write(), script, 0, List.of(invalid), "不允许"));
        }
        reject(Code.ILLEGAL_REFERENCE, assets.correct(write(), b, 0,
                List.of(link(a, Use.REFERENCE_IMAGE, "参考")), "不允许"));
        reject(Code.VERSION_CONFLICT, assets.correct(write(), script, 1, List.of(), "旧修订"));
        assertEquals(0, success(assets.detail(query(), script)).linkRevision());
        assertFalse(correct(script, 0, edge.link()).changed());
        active(b, false);
        assertEquals(Set.of(IssueKind.CHANGED, IssueKind.DISABLED),
                live().get(script).stream().map(Issue::kind).collect(Collectors.toSet()));
        reject(Code.ILLEGAL_REFERENCE, assets.correct(write(), script, 0,
                List.of(link(a, Use.CHARACTER, "另一个位置")), "新增引用"));
        active(b, true);
        assertEquals(1, live().get(script).size());
        assertTrue(correct(script, 0).changed());
        assertTrue(live().isEmpty());
        assertEquals(2, all(script).size());
        assertTrue(all(script).stream().allMatch(issue -> issue.state() == IssueState.RESOLVED));
        assertTrue(success(assets.usage(query(), a.asset())).users().isEmpty());
        correct(script, 1, edge.link());
        assertEquals(2, success(assets.detail(query(), script)).corrections().size());
        assertEquals(2, live().get(script).getFirst().revision());
        reopen();
        assertEquals(1, live().size());
    }

    @Test void diamondHasBothPathsAndIndependentDecisionHistoryAfterReopen() throws IOException {
        var person = save(text(Kind.CHARACTER, null, "林遥", "圆形"));
        var scene = save(text(Kind.SCENE, null, "车站", "傍晚"));
        var left = frame("甲", 1);
        var right = frame("丁", 2);
        frame("丙", 3);
        var page = page(left, right);
        var personLink = link(person, Use.CHARACTER, "袖章");
        correct(left, 0, personLink);
        var sceneLink = link(scene, Use.SCENE, "背景");
        correct(right, 0, personLink, sceneLink);
        assertTrue(live().isEmpty());
        var change = success(assets.save(submit(), text(Kind.CHARACTER, person, "林遥", "菱形")));
        var two = saved(change);
        assertEquals(3, change.affected());
        assertEquals(Set.of(left, right, page), live().keySet());
        var candidate = live().get(page).getFirst();
        assertEquals(List.of("TOP", "BOTTOM"), candidate.positions());
        assertEquals(2, success(assets.paths(window(), candidate.id())).items().size());
        var paths = success(assets.trace(window(), person, Direction.USERS)).items();
        assertEquals(4, paths.size());
        assertEquals(2, paths.stream().filter(path -> path.path().getLast().output().equals(page)).count());
        var first = success(assets.trace(new Window(query(), 0, 1, null), page, Direction.INPUTS));
        var next = new Window(first.query(), first.nextOffset(), 1, first.revision());
        assertEquals(1, success(assets.trace(next, page, Direction.INPUTS)).items().size());
        assertEquals(5, success(assets.trace(window(), page, Direction.INPUTS)).items().size());
        var retained = live().get(right).getFirst();
        var decision = choose(retained, Choice.KEEP);
        var request = write();
        var review = success(assets.review(request, decision));
        int count = events.size();
        assertEquals(review, success(assets.review(request, decision)));
        assertEquals(count, events.size());
        assertEquals(1, events.stream().filter(e -> review.key().equals(e.cause())
                && e.topic() == Topic.ISSUES_CHANGED && decision.issue().equals(e.subject())).count());
        reject(Code.STALE_QUERY, assets.trace(next, page, Direction.INPUTS));
        reject(Code.STATE_CONFLICT, assets.review(write(), decision));
        assertFalse(live().containsKey(right));
        assertEquals(IssueState.OPEN, all(page).getFirst().state());
        save(text(Kind.SCENE, scene, "车站", "黎明"));
        var other = live().get(right).getFirst();
        success(assets.review(write(), choose(other, Choice.DEFER)));
        assertEquals(2, live().get(page).size());
        var later = save(text(Kind.CHARACTER, two, "林遥", "条纹"));
        reject(Code.STATE_CONFLICT, assets.review(write(), choose(candidate, Choice.KEEP)));
        reopen();
        assertEquals(2, live().get(right).size());
        assertTrue(live().get(right).stream().anyMatch(i -> i.state() == IssueState.DEFERRED));
        assertTrue(live().get(right).stream().anyMatch(i -> !i.id().equals(retained.id()) && later.equals(i.target())));
        var history = all(right).stream().filter(i -> i.id().equals(retained.id())).findFirst().orElseThrow();
        assertEquals(IssueState.RESOLVED, history.state());
        assertTrue(history.history().stream().anyMatch(r -> r.state() == IssueState.KEPT && r.choice() == Choice.KEEP));
        assertEquals(personLink, success(assets.detail(query(), right)).effective().getFirst());
        assertEquals(1, success(assets.paths(window(), history.id())).items().size());
    }

    @Test void correctionOnAlreadyPlacedFrameUpdatesPageAndMapsOnlyRemainingSwapPosition() throws IOException {
        var one = save(text(Kind.CHARACTER, null, "林遥", "旧"));
        save(text(Kind.CHARACTER, one, "林遥", "新"));
        var original = frame("甲", 1);
        var fresh = frame("新稿", 2);
        var page = page(original, original);
        var link = link(one, Use.CHARACTER, "袖章");
        assertEquals(2, correct(original, 0, link).affected());
        var detail = success(assets.detail(query(), original));
        assertTrue(detail.original().isEmpty());
        assertEquals(List.of(link), detail.effective());
        assertEquals(1, detail.linkRevision());
        assertEquals(1, detail.corrections().size());
        assertEquals(1, success(assets.versions(window(), original.asset(), Purpose.TRACE)).items().size());
        assertEquals(Set.of(original, page), live().keySet());
        var issue = live().get(page).getFirst();
        assertEquals(2, success(assets.paths(window(), issue.id())).items().size());
        var top = new SlotChange(Position.TOP, original, fresh);
        var bottom = new SlotChange(Position.BOTTOM, original, fresh);
        var keep = choose(issue, Choice.KEEP);
        reject(Code.VERSION_CONFLICT, assets.replaceSlots(submit(),
                new Swap(page, 0, List.of(top, bottom), List.of(keep), null, null)));
        assertEquals(page, success(assets.summary(query(), page.asset())).current());
        assertEquals(2, success(assets.paths(window(), issue.id())).items().size());
        var update = new Swap(page, 0, List.of(top), List.of(keep), null, null);
        var revised = saved(success(assets.replaceSlots(submit(), update)));
        assertEquals(IssueState.KEPT, all(revised).getFirst().state());
        assertEquals(List.of("BOTTOM"), all(revised).getFirst().positions());
        assertEquals(IssueState.OPEN, all(page).getFirst().state());
        assertEquals(Set.of(original), live().keySet());
        var restored = success(assets.switchTo(write(), revised, page));
        assertEquals(1, restored.affected());
        assertEquals(1, all(page).getFirst().history().size());
        assertEquals(Set.of(original, page), live().keySet());
        active(page, false);
        assertEquals(Set.of(original), live().keySet());
        active(page, true);
        assertEquals(Set.of(original, page), live().keySet());
        reopen();
    }

    @Test void recoveredResourceEndsOnlyItsOwnRoundAcrossEveryVersionAndPosition() throws IOException {
        var a = frame("甲", 42);
        var b = frame("丁", 42);
        var page = page(a, b);
        var id = ((ImageContent) success(assets.detail(query(), a)).content()).resource();
        assertEquals(id, ((ImageContent) success(assets.detail(query(), b)).content()).resource());
        var path = directory.resolve("resources").resolve(id.value().toString());
        byte[] bytes = Files.readAllBytes(path);
        Files.delete(path);
        assertEquals(Access.MISSING, success(resources.inspect(query(), id)).access());
        var first = live().get(page).getFirst();
        assertEquals(id, first.resource());
        assertEquals(IssueKind.BROKEN, first.kind());
        assertEquals(2, first.positions().size());
        var broken = success(assets.paths(window(), first.id())).items();
        assertEquals(2, broken.size());
        assertTrue(broken.stream().allMatch(Trace::broken));
        assertFalse(success(assets.recheck(write(), first.id(), first.revision())).changed());
        assertEquals(1, all(page).getFirst().history().size());
        Files.write(path, bytes);
        var request = write();
        var checked = success(assets.recheck(request, first.id(), first.revision()));
        assertTrue(checked.changed());
        assertTrue(live().isEmpty());
        assertEquals(IssueState.RESOLVED, all(page).getFirst().state());
        Files.delete(path);
        assertEquals(checked, success(assets.recheck(request, first.id(), first.revision())));
        assertTrue(live().isEmpty());
        success(resources.inspect(query(), id));
        var next = live().get(page).getFirst();
        assertNotEquals(first.id(), next.id());
        Files.write(path, bytes);
        success(resources.inspect(query(), id));
        assertTrue(live().isEmpty());
        reopen();
        assertEquals(2, all(page).size());
    }

    @Test void chapterOrderIsNotAnEdgeAndIndirectLoopUsesTheExactOldShot() throws IOException {
        var chapters = List.of(new ChapterEdit(new DraftId(randomUUID()), null, "甲", "一", new Span(0, 1)),
                new ChapterEdit(new DraftId(randomUUID()), null, "乙", "二", new Span(1, 2)));
        var book = saved(success(structure.saveNovel(submit(),
                new NovelEdit(null, "来信", "一二", chapters, Set.of(), null, null))));
        var original = success(structure.chapters(query(), book));
        var first = original.getFirst().chapter();
        var second = original.getLast().chapter();
        var source = new Link(second, Use.SOURCE, "第二章", null, book, 1);
        var script = save(text(Kind.SCRIPT, null, "来信剧本", "海边", source));
        var wrong = new Link(second, Use.SOURCE, "错序", null, book, 0);
        reject(Code.ILLEGAL_REFERENCE, assets.correct(write(), script, 0, List.of(wrong), "核对"));
        var edit = text(Kind.SHOT, null, "车站", "晚", link(script, Use.SCRIPT, "来信"));
        var member = new ShotMember(new DraftId(randomUUID()), null, null, edit);
        var shot = saved(success(structure.saveShots(submit(),
                new ShotOrder(0, List.of(member), List.of(), null))));
        var frame = frame("甲", 6);
        correct(frame, 0, link(shot, Use.SOURCE, "分镜"));
        var page = page(frame, frame);
        var secondEdit = new ChapterEdit(new DraftId(randomUUID()), second, "乙", "二", null);
        var firstEdit = new ChapterEdit(new DraftId(randomUUID()), first, "甲", "一", null);
        var reordered = saved(success(structure.saveNovel(submit(), new NovelEdit(book, "来信", null,
                List.of(secondEdit, firstEdit), Set.of(), null, null))));
        assertTrue(live().isEmpty());
        var changed = new ChapterEdit(secondEdit.local(), second, "乙", "二改", null);
        var revised = success(structure.saveNovel(submit(), new NovelEdit(reordered, "来信", null,
                List.of(changed, firstEdit), Set.of(), null, null)));
        assertEquals(4, revised.affected());
        assertEquals(Set.of(script, shot, frame, page), live().keySet());
        var issue = live().get(page).getFirst();
        assertEquals(second, issue.actual());
        var paths = success(assets.paths(window(), issue.id())).items();
        assertEquals(2, paths.size());
        assertEquals(4, paths.getFirst().path().size());
        assertEquals(source, paths.getFirst().path().getLast().link());
        var borrow = link(frame, Use.MATERIAL, "借鉴画格");
        var later = save(text(Kind.SHOT, shot, "车站", "夜"));
        long graphRevision = success(assets.usage(query(), frame.asset())).revision();
        int count = events.size();
        var failure = reject(Code.REFERENCE_CYCLE, assets.correct(write(), shot, 0, List.of(borrow), "误记"));
        assertEquals(3, failure.cycle().size());
        assertEquals(failure.cycle().getFirst(), failure.cycle().getLast());
        assertTrue(failure.cycle().containsAll(List.of(frame, shot)));
        assertEquals(0, success(assets.detail(query(), shot)).linkRevision());
        assertEquals(graphRevision, success(assets.usage(query(), frame.asset())).revision());
        assertEquals(count, events.size());
        correct(later, 0, borrow);
        assertEquals(List.of(borrow), success(assets.detail(query(), later)).effective());
        reopen();
    }

    @Test void staleComputationRetriesBeforeAnyWriteAndRollbackLeaksNoEvidenceOrNotification() {
        var first = save(text(Kind.CHARACTER, null, "林遥", "旧"));
        var script = save(text(Kind.SCRIPT, null, "脚本", "剧情"));
        var gate = new GatedWriter();
        var delayed = new AssetOperations(new WriteCoordinator(gate, () -> Optional.of(session), bus));
        var changed = delayed.save(submit(), text(Kind.CHARACTER, first, "林遥", "变更"));
        await(gate.blocked);
        try {
            correct(script, 0, link(first, Use.CHARACTER, "首行"));
            assertTrue(live().isEmpty());
            assertEquals(first, success(assets.summary(query(), first.asset())).current());
        } finally {
            gate.release.complete(null);
        }
        var revised = success(changed);
        assertEquals(3, gate.writes.get()); // Acceptance, aborted stale calculation, successful retry.
        assertEquals(1, revised.affected());
        assertEquals(saved(revised), live().get(script).getFirst().target());
        var old = live();
        int count = events.size();
        transaction(() -> sql().update("INSERT INTO inject VALUES('yes')"));
        reject(Code.PERSISTENCE_ERROR, assets.save(submit(), text(Kind.CHARACTER, saved(revised), "林遥", "回滚")));
        assertEquals(old, live());
        assertEquals(saved(revised), success(assets.summary(query(), first.asset())).current());
        assertEquals(count, events.size());
        transaction(() -> sql().update("DELETE FROM inject"));
        reopen();
        assertEquals(old, live());
    }

    @Test void measureSqliteWorkflowWithOneThousandAssetsAndFiveThousandPositions() {
        var hero = save(text(Kind.CHARACTER, null, "林遥", "圆形"));
        var script = save(text(Kind.SCRIPT, null, "列车", "出发", link(hero, Use.CHARACTER, "开场")));
        var shots = new ArrayList<ShotMember>();
        for (int i = 0; i < 998; i++) {
            var links = new ArrayList<Link>();
            links.add(link(script, Use.SCRIPT, "剧本"));
            for (int j = 0; j < (i < 9 ? 5 : 4); j++) links.add(link(hero, Use.CHARACTER, "位置" + j));
            var member = text(Kind.SHOT, null, "分镜" + i, "动作", links.toArray(Link[]::new));
            shots.add(new ShotMember(new DraftId(new UUID(1, i)), null, null, member));
        }
        var request = new ShotOrder(0, shots, List.of(), null);
        long start = System.nanoTime();
        var built = success(structure.saveShots(submit(), request));
        long loaded = System.nanoTime();
        assertEquals(998, built.versions().size());
        assertEquals(5000, transaction(() -> sql().query("SELECT count(*) FROM version_link", row -> row.getInt(1))
                .getFirst()));
        long t0 = System.nanoTime();
        var revised = success(assets.save(submit(), text(Kind.CHARACTER, hero, "林遥", "菱形")));
        long t1 = System.nanoTime();
        var usage = success(assets.usage(query(), hero.asset()));
        long t2 = System.nanoTime();
        var trace = success(assets.trace(new Window(query(), 0, 25, null), hero, Direction.USERS));
        long t3 = System.nanoTime();
        var impacts = success(assets.impacts(new Window(query(), 0, 25, null), null));
        long t4 = System.nanoTime();
        var issue = success(assets.impacts(window(), saved(built))).items().getFirst().causes().getFirst();
        long t5 = System.nanoTime();
        var paths = success(assets.paths(window(), issue.id()));
        long end = System.nanoTime();
        assertEquals(999, revised.affected());
        assertEquals(4002, usage.users().size());
        assertEquals(25, trace.nextOffset());
        assertEquals(25, impacts.nextOffset());
        assertEquals(6, paths.items().size());
        System.out.printf(Locale.ROOT, "SQLite assets=1000 edges=5000 outputs=999 batchMs=%.3f updateMs=%.3f "
                        + "usageMs=%.3f traceMs=%.3f impactsMs=%.3f pathsMs=%.3f%n",
                (loaded - start) / 1e6, (t1 - t0) / 1e6, (t2 - t1) / 1e6,
                (t3 - t2) / 1e6, (t4 - t3) / 1e6, (end - t5) / 1e6);
    }

    @Test void detachedDiagnosticsPreserveDanglingInputsAndRefuseUntrustedRelations() throws Exception {
        var old = frame("甲", 1);
        var page = page(old, old);
        var replacement = success(resources.prepare(session, temp.resolve("甲.png")));
        var next = save(new AssetEdit(Kind.FRAME, old, 0L, "甲新版", new ImageContent(replacement.image().id()),
                List.of(), replacement.preparation(), null, null));
        var chapter = new ChapterEdit(new DraftId(randomUUID()), null, "开场", "二", new Span(0, 1));
        var novel = saved(success(structure.saveNovel(submit(), new NovelEdit(null, "故事", "二",
                List.of(chapter), Set.of(), null, null))));
        var part = success(structure.chapters(query(), novel)).getFirst().chapter();
        var script = save(text(Kind.SCRIPT, null, "脚本", "剧情", new Link(part, Use.SOURCE, "节选", null, novel, 0),
                link(old, Use.MATERIAL, "参考")));
        assertThrows(CompletionException.class, () -> transaction(() -> sql().update(
                "DELETE FROM asset_version WHERE id=?", LinkRepository.id(old))));
        var query = window();
        resources.detach(session);
        await(db.close(project.value()));
        session = null;
        for (var missing : List.of(old, next, novel, script)) {
            var copy = Files.createTempDirectory(temp, "诊断 #");
            var file = Files.copy(directory.resolve("panelweft.sqlite"), copy.resolve("panelweft.sqlite"));
            try (var connection = DriverManager.getConnection("jdbc:sqlite:" + file.toUri().toASCIIString());
                 var command = connection.createStatement()) {
                command.execute("PRAGMA foreign_keys=OFF");
                try (var mode = command.executeQuery("PRAGMA journal_mode=DELETE")) {
                    assertTrue(mode.next());
                    assertEquals("delete", mode.getString(1));
                }
                if (missing.equals(script)) {
                    command.execute("DROP TABLE version_link");
                } else {
                    try (var delete = connection.prepareStatement("DELETE FROM asset_version WHERE id=?")) {
                        delete.setString(1, LinkRepository.id(missing));
                        assertEquals(1, delete.executeUpdate());
                    }
                }
            }
            byte[] before = Files.readAllBytes(file);
            assertThrows(RuntimeException.class, () -> SqliteProjectStorage.inspect(copy, () -> true));
            if (missing.equals(script)) {
                reject(Code.PERSISTENCE_ERROR, DependencyDiagnostic.trace(copy, query, page, Direction.INPUTS));
            } else {
                var traces = success(DependencyDiagnostic.trace(copy, query, page, Direction.INPUTS)).items();
                assertEquals(2, traces.size());
                for (var trace : traces) {
                    var edge = trace.path().getFirst();
                    assertEquals(old, edge.link().input());
                    assertEquals(missing.equals(old) ? null : 1L, edge.actualNumber());
                    assertEquals(next, edge.currentInput());
                    assertEquals(missing.equals(next) ? null : 2L, edge.currentNumber());
                    assertEquals(!missing.equals(novel), trace.broken());
                }
                var branch = success(DependencyDiagnostic.trace(copy, query, script, Direction.INPUTS)).items();
                assertEquals(2, branch.size());
                assertEquals(1, branch.stream().filter(Trace::broken).count());
                var source = branch.stream().map(t -> t.path().getFirst()).filter(e -> e.link().use() == Use.SOURCE)
                        .findFirst().orElseThrow();
                assertEquals(novel, source.link().sourceNovel());
                assertEquals(1, source.actualNumber());
            }
            assertArrayEquals(before, Files.readAllBytes(file));
            try (var entries = Files.list(copy)) {
                assertEquals(List.of(file), entries.toList());
            }
        }
        reopen();
        assertEquals(2, success(assets.trace(window(), page, Direction.INPUTS)).items().size());
    }

    /** Hold the projected command immediately before writer submission, without tying up a DB thread. */
    private final class GatedWriter implements ProjectTransactions {
        final CompletableFuture<Void> blocked = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();
        final AtomicInteger writes = new AtomicInteger();

        @Override public <T> CompletionStage<T> read(UUID project, UUID session, Supplier<T> work) {
            return db.read(project, session, work);
        }

        @Override public <T> CompletionStage<T> write(UUID project, UUID session, Supplier<T> work,
                                                      Predicate<T> commitIf) {
            if (writes.incrementAndGet() != 2) return db.write(project, session, work, commitIf);
            blocked.complete(null);
            return release.thenCompose(ignored -> db.write(project, session, work, commitIf));
        }
    }
}
