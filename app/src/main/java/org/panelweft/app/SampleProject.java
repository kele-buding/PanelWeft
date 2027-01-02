package org.panelweft.app;

import java.awt.Color;
import java.awt.GradientPaint;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.panelweft.api.*;

import static java.util.UUID.randomUUID;

/** Original offline sample. Only run on a worker, with an unused directory and a fresh runtime. */
record SampleProject(Session session, Ref role, Ref frame, Ref page, UUID issue) {
    static final String NAME = "潮汐邮局";

    static CreateProject request(Path directory) {
        return new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()), directory,
                NAME, "林遥沿退潮后的海堤，送一封给未来的信。");
    }

    static SampleProject seed(ProjectRuntime runtime, Path newDirectory, boolean forUpdate) {
        if (value(runtime.current()).isPresent()) throw new IllegalStateException("请先关闭当前项目");
        try {
            Path directory = Files.createDirectory(newDirectory.toAbsolutePath().normalize());
            var request = request(directory);
            value(runtime.create(request));
            var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
            value(runtime.acknowledge(Optional.empty(), key, Status.OK));
            var opened = value(runtime.open(null, request.id(), directory));
            return populate(runtime, opened.session(), forUpdate);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    /** Only invoked once for a newly created, exclusively opened project. */
    static SampleProject populate(ProjectRuntime runtime, Session session, boolean forUpdate) throws IOException {
        return populate(runtime, session, forUpdate, false);
    }

    static void beforeChange(ProjectRuntime runtime, Session session) throws IOException {
        populate(runtime, session, false, true);
    }

    private static SampleProject populate(ProjectRuntime runtime, Session session, boolean forUpdate,
                                          boolean beforeChange) throws IOException {
        var story = new Story(runtime, session);
        if (!value(runtime.overview().load(story.query())).counts().isEmpty()) {
            throw new IllegalStateException("项目已有内容，已保留原文件");
        }
        return story.create(forUpdate, beforeChange);
    }

    private static <T> T value(CompletionStage<Result<T>> call) {
        var result = call.toCompletableFuture().orTimeout(30, TimeUnit.SECONDS).join();
        if (result.status() != Status.OK) throw new IllegalStateException("生成样例失败 " + result.problem().code());
        return result.value();
    }

    private static Link link(Ref input, Use use, String position) {
        return new Link(input, use, position, null, null, null);
    }

    private record Story(ProjectRuntime runtime, Session session) {
        Query query() { return new Query(session, randomUUID()); }
        Write plain() { return new Write(session, new OperationId(randomUUID()), null, null, null); }
        Write edit() {
            return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0), null);
        }

        Receipt commit(CompletionStage<Result<Receipt>> call) {
            var saved = value(call);
            value(runtime.acknowledge(Optional.of(session), saved.key(), Status.OK));
            return saved;
        }

        Ref text(Kind kind, Ref base, String name, String body, Link... links) {
            var edit = new AssetEdit(kind, base, base == null ? null : 0L, name, new TextContent(body, "", ""),
                    List.of(links), null, "潮汐邮局", base == null ? null : "第二幕换装");
            var command = edit();
            value(runtime.drafts().put(session, command.submitted(), edit));
            return commit(runtime.commands().save(command, edit)).versions().getFirst().saved();
        }

        Receipt novel() {
            var titles = List.of("一封潮信", "消失的路", "灯下回音");
            var bodies = List.of("林遥在灯塔脚下捡到一封信，邮戳是明天。\n",
                    "潮退了，海面下浮出一条白色石路。守灯人阿岑把铜铃系在她腕上。\n",
                    "尽头的邮筒里，传来与她腕上一模一样的铃声。她寄出了今天的回信。");
            StringBuilder source = new StringBuilder();
            var parts = new ArrayList<ChapterEdit>();
            for (int i = 0; i < titles.size(); i++) {
                int start = source.length();
                source.append(titles.get(i)).append('\n').append(bodies.get(i));
                parts.add(new ChapterEdit(new DraftId(randomUUID()), null, titles.get(i), bodies.get(i),
                        new Span(start, source.length())));
            }
            var novel = new NovelEdit(null, "潮汐邮局", source.toString(), parts, Set.of(), "原创短篇", null);
            return commit(runtime.structures().saveNovel(edit(), novel));
        }

        ShotMember shot(String name, String body, Ref script, Ref scene, Ref role) {
            var inputs = new ArrayList<>(List.of(link(script, Use.SCRIPT, "剧本"), link(scene, Use.SCENE, "环境")));
            if (role != null) inputs.add(link(role, Use.CHARACTER, "邮差"));
            var data = new AssetEdit(Kind.SHOT, null, null, name, new TextContent(body, "", ""),
                    inputs, null, null, null);
            return new ShotMember(new DraftId(randomUUID()), null, null, data);
        }

        Ref illustration(String name, Kind kind, int panel, Link... inputs) throws IOException {
            Path source = Files.createTempFile("panelweft-demo-", ".png");
            try {
                if (!ImageIO.write(draw(panel), "png", source.toFile())) throw new IOException("PNG 编码失败");
                var ready = value(runtime.resources().prepare(session, source));
                var command = new ImportImage(randomUUID(), kind, ready.image().id(), ready.preparation(),
                        name, "原创程序绘图", null, true);
                var output = commit(runtime.commands().importImage(plain(), command)).versions().getFirst().saved();
                if (inputs.length > 0) {
                    commit(runtime.dependencies().correct(plain(), output, 0, List.of(inputs), "按画稿登记取材位置"));
                }
                return output;
            } finally {
                Files.deleteIfExists(source);
            }
        }

        Ref page(String name, PageLayout layout) {
            long revision = value(runtime.structures().order(query(), OrderKind.PAGES)).revision();
            var data = new PageEdit(null, name, layout, revision, null, null, "潮汐邮局", null);
            return commit(runtime.commands().savePage(edit(), data)).versions().getFirst().saved();
        }

        Issue change(Ref output, Ref actual) {
            var list = value(runtime.dependencies().impacts(new Window(query(), 0, 50, null), output));
            return list.items().stream().flatMap(item -> item.causes().stream())
                    .filter(issue -> issue.kind() == IssueKind.CHANGED && issue.actual().equals(actual))
                    .findFirst().orElseThrow();
        }

        SampleProject create(boolean forUpdate, boolean beforeChange) throws IOException {
            var book = novel().versions();
            var source = new Link(book.get(2).saved(), Use.SOURCE, "第二章", null, book.getFirst().saved(), 1);
            var chart = illustration("退潮色稿", Kind.IMAGE, 0);
            var yao = text(Kind.CHARACTER, null, "林遥", "海岛邮差，蓝外套左臂缝圆形袖章。");
            var cen = text(Kind.CHARACTER, null, "阿岑", "灯塔守望人，黑色披肩。");
            var tower = text(Kind.SCENE, null, "灯塔湾", "清晨潮水初退。", link(chart, Use.REFERENCE_IMAGE, "晨光"));
            var road = text(Kind.SCENE, null, "潮间石路", "细长石路通往远处小岛。");
            var bell = text(Kind.PROP, null, "铜铃", "风中有两种音色。");
            var letter = text(Kind.PROP, null, "潮信", "沾水仍清晰的蓝色邮戳。");
            var script = text(Kind.SCRIPT, null, "退潮前后", "林遥循铃声找到刚露出海面的路。", source,
                    link(cen, Use.CHARACTER, "守望人"), link(bell, Use.PROP, "腕铃"));
            Ref role = forUpdate ? yao : null;
            var shots = List.of(shot("远眺", "远景，邮差背对镜头。", script, tower, role),
                    shot("投递", "近景，邮差抬起左手。", script, road, role),
                    shot("回声", "全景，灯塔在暮色里亮灯。", script, tower, null));
            long revision = value(runtime.structures().order(query(), OrderKind.SHOTS)).revision();
            var ordered = commit(runtime.structures().saveShots(edit(),
                    new ShotOrder(revision, shots, List.of(), null))).versions();
            var badge = link(yao, Use.CHARACTER, forUpdate || beforeChange ? "左臂袖章" : "左臂圆形袖章");
            var distance = link(ordered.get(0).saved(), Use.SOURCE, "远景");
            // The exercise has no outstanding impacts. The user edits the common character
            // while keeping the scene and the other panel at their original versions.
            var a = beforeChange
                    ? illustration("甲 · 远眺", Kind.FRAME, 1, distance, badge, link(tower, Use.SCENE, "海湾"))
                    : illustration("甲 · 远眺", Kind.FRAME, 1, distance, badge);
            var d = illustration("丁 · 投递", Kind.FRAME, 2, link(ordered.get(1).saved(), Use.SOURCE, "近景"), badge);
            var c = illustration("丙 · 回声", Kind.FRAME, 3, link(ordered.get(2).saved(), Use.SOURCE, "全景"),
                    link(letter, Use.PROP, "信封"));
            var b = page("乙 · 岸与桥", new PageLayout(Layout.STACKED,
                    List.of(new Slot(Position.TOP, a), new Slot(Position.BOTTOM, d))));
            page("尾声 · 暮色", new PageLayout(Layout.SINGLE, List.of(new Slot(Position.FULL, c))));

            if (beforeChange) return new SampleProject(session, yao, a, b, null);
            text(Kind.CHARACTER, yao, "林遥", "海岛邮差，左臂换成菱形袖章。");
            var usage = value(runtime.dependencies().usage(query(), letter.asset()));
            commit(runtime.versions().setActive(plain(), letter, true, false, usage.revision()));
            var reason = change(d, yao);
            var keep = new Decision(reason.id(), reason.revision(), d, yao, reason.target(),
                    Choice.KEEP, "投递发生于换装前，保留旧袖章");
            commit(runtime.dependencies().review(plain(), keep));
            var current = value(runtime.queries().summary(query(), b.asset())).current();
            return new SampleProject(session, yao, a, current, change(current, yao).id());
        }
    }

    /** A small, original four-colour coastal scene. Same panel number produces the same drawing offline. */
    static BufferedImage draw(int panel) {
        var image = new BufferedImage(960, 540, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            boolean dusk = panel == 3;
            Color ink = new Color(0x142740);
            Color light = new Color(0xffe6ae);
            Color coral = new Color(0xe66b51);
            g.setPaint(new GradientPaint(0, 0, new Color(dusk ? 0x353967 : 0x69bfc9),
                    0, 340, new Color(dusk ? 0xf79e79 : 0xffead2)));
            g.fillRect(0, 0, 960, 540);
            g.setColor(light);
            g.fillOval(540 - panel * 45, 65 + panel * 48, 115, 115);
            g.setColor(new Color(dusk ? 0x32466b : 0x287f98));
            g.fillRect(0, 318, 960, 222);
            for (int i = 0; i < 90; i++) {
                g.setColor(i % 3 == 0 ? light : new Color(0x80bbc1));
                g.fillRoundRect(i * 191 % 953, 325 + i * 37 % 210, 9 + i * 19 % 55, 3, 3, 3);
            }
            g.setColor(ink);
            g.fillPolygon(new int[]{0, 170, 320, 500, 0}, new int[]{261, 251, 295, 342, 342}, 5);
            g.fillPolygon(new int[]{120, 146, 195, 218}, new int[]{272, 99, 99, 272}, 4);
            g.setColor(light);
            g.fillPolygon(new int[]{128, 152, 185, 204}, new int[]{259, 115, 115, 259}, 4);
            g.setColor(coral);
            g.fillRect(145, 144, 48, 36);
            g.fillPolygon(new int[]{124, 169, 214}, new int[]{76, 45, 76}, 3);
            g.setColor(ink);
            g.fillRect(135, 76, 68, 36);
            g.setColor(light);
            g.fillRect(143, 80, 52, 21);
            if (panel == 1 || panel == 2 || panel == 4) {
                g.translate(panel == 2 ? 625 : 725, panel == 2 ? 318 : 354);
                double scale = panel == 2 ? 1.72 : 1.0;
                g.scale(scale, scale);
                g.setColor(ink);
                g.fillOval(-59, -115, 120, 123);
                g.fillRoundRect(-93, -22, 186, 260, 78, 78);
                g.setColor(new Color(0x254d77));
                g.fillRoundRect(-85, -18, 144, 249, 70, 70);
                g.setColor(coral);
                g.fillRoundRect(-65, -22, 138, 27, 19, 19);
                g.fillPolygon(new int[]{57, 150, 205, 146, 40}, new int[]{-16, 5, -9, 28, 0}, 5);
                g.setColor(light);
                if (panel == 4) {
                    g.fillPolygon(new int[]{-68, -42, -68, -94}, new int[]{19, 45, 71, 45}, 4);
                    g.setColor(coral);
                    g.fillPolygon(new int[]{-68, -50, -68, -86}, new int[]{27, 45, 63, 45}, 4);
                } else {
                    g.fillOval(-86, 25, 39, 39);
                    g.setColor(coral);
                    g.fillOval(-80, 31, 27, 27);
                }
            } else if (dusk) {
                g.setColor(light);
                g.fillRect(608, 344, 216, 139);
                g.setColor(ink);
                g.drawLine(608, 344, 716, 428);
                g.drawLine(716, 428, 824, 344);
                g.setColor(coral);
                g.fillOval(695, 407, 42, 42);
            }
            return image;
        } finally {
            g.dispose();
        }
    }
}
