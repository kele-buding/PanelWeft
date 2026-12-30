package org.panelweft.app;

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

/** Build outside the measurement interval. Each non-root version has one genuine production input. */
record GraphSample(ProjectRuntime runtime, Session session) {
    private record Setting(String title, Kind kind, Use use) {}

    private static final List<Setting> SETTINGS = List.of(
            new Setting("林遥", Kind.CHARACTER, Use.CHARACTER),
            new Setting("阿岑", Kind.CHARACTER, Use.CHARACTER),
            new Setting("摆渡人", Kind.CHARACTER, Use.CHARACTER),
            new Setting("灯塔湾", Kind.SCENE, Use.SCENE),
            new Setting("潮间石路", Kind.SCENE, Use.SCENE),
            new Setting("海上邮局", Kind.SCENE, Use.SCENE),
            new Setting("铜铃", Kind.PROP, Use.PROP),
            new Setting("潮信", Kind.PROP, Use.PROP),
            new Setting("袖章", Kind.PROP, Use.PROP));
    private static final List<String> CHAPTERS = List.of(
            "黎明", "启程", "拾信", "潮退", "微光", "相遇", "听铃", "抵岸", "投递", "归航");
    private static final List<String> SHOTS = List.of("全景", "中景", "近景", "特写", "转场");

    static Ref seed(ProjectRuntime runtime, Path newDirectory, int size) {
        if (size != 10 && size != 100 && size != 500) throw new IllegalArgumentException("请选择 10、100 或 500 个节点");
        if (value(runtime.current()).isPresent()) throw new IllegalStateException("请先关闭当前项目");
        try {
            var directory = Files.createDirectory(newDirectory.toAbsolutePath().normalize());
            var project = new CreateProject(new ProjectId(randomUUID()), new OperationId(randomUUID()), directory,
                    "潮汐邮局 · " + size + " 个节点", "依赖图实测样例");
            value(runtime.create(project));
            var key = new OpKey(project.id(), Action.CREATE_PROJECT, project.operation());
            value(runtime.acknowledge(Optional.empty(), key, Status.OK));
            var opened = value(runtime.open(null, project.id(), directory));
            return new GraphSample(runtime, opened.session()).build(size);
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }

    private static <T> T value(CompletionStage<Result<T>> call) {
        var result = call.toCompletableFuture().orTimeout(60, TimeUnit.SECONDS).join();
        if (result.status() != Status.OK) throw new IllegalStateException("依赖图样例生成失败 " + result.problem().code());
        return result.value();
    }

    private Write edit() {
        return new Write(session, new OperationId(randomUUID()), null, new DraftMark(new DraftId(randomUUID()), 0), null);
    }

    private List<Binding> commit(CompletionStage<Result<Receipt>> call) {
        var receipt = value(call);
        value(runtime.acknowledge(Optional.of(session), receipt.key(), Status.OK));
        return receipt.versions();
    }

    private Ref palette() throws IOException {
        Path source = Files.createTempFile("panelweft-palette-", ".png");
        try {
            int[] colors = {0x142740, 0x287f98, 0x69bfc9, 0xffe6ae, 0xe66b51};
            var raster = new BufferedImage(320, 128, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < raster.getHeight(); y++) {
                for (int x = 0; x < raster.getWidth(); x++) raster.setRGB(x, y, colors[x / 64]);
            }
            if (!ImageIO.write(raster, "png", source.toFile())) throw new IOException("PNG 编码失败");
            var ready = value(runtime.resources().prepare(session, source));
            var data = new ImportImage(randomUUID(), Kind.IMAGE, ready.image().id(), ready.preparation(),
                    "潮汐色谱", "海岛晨昏配色", null, true);
            var write = new Write(session, new OperationId(randomUUID()), null, null, null);
            return commit(runtime.commands().importImage(write, data)).getFirst().saved();
        } finally {
            Files.deleteIfExists(source);
        }
    }

    private static AssetEdit text(Kind kind, String name, Ref source, Use use, String position) {
        var link = new Link(source, use, position, null, null, null);
        return new AssetEdit(kind, null, null, name, new TextContent(name, "", ""), List.of(link), null, null, null);
    }

    private Ref build(int size) throws IOException {
        Ref center = palette();
        var scripts = new ArrayList<Ref>();
        for (var entry : SETTINGS) {
            var setting = text(entry.kind(), entry.title(), center, Use.REFERENCE_IMAGE, "配色");
            Ref parent = commit(runtime.commands().save(edit(), setting)).getFirst().saved();
            if (size == 10) continue;
            for (var chapter : CHAPTERS) {
                var script = text(Kind.SCRIPT, entry.title() + " · " + chapter, parent, entry.use(), "设定");
                scripts.add(commit(runtime.commands().save(edit(), script)).getFirst().saved());
            }
        }
        if (size == 500) {
            var shots = new ArrayList<ShotMember>();
            for (int i = 0; i < 400; i++) {
                int script = i % scripts.size();
                var title = String.format(Locale.ROOT, "%02d · %s", script + 1, SHOTS.get(i / scripts.size()));
                var content = text(Kind.SHOT, title, scripts.get(script), Use.SCRIPT, "剧本");
                shots.add(new ShotMember(new DraftId(randomUUID()), null, null, content));
            }
            var query = new Query(session, randomUUID());
            var order = value(runtime.structures().order(query, OrderKind.SHOTS));
            var batch = new ShotOrder(order.revision(), shots, List.of(), null);
            if (commit(runtime.structures().saveShots(edit(), batch)).size() != shots.size()) {
                throw new IllegalStateException("分镜样例数量不符");
            }
        }
        return center;
    }
}
