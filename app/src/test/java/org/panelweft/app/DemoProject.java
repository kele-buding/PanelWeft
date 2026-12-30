package org.panelweft.app;

import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.util.UUID;
import org.panelweft.api.*;

/** Explicit, offline development entry point. Never loaded by the application or packaged in its runtime jar. */
public record DemoProject(Session session, Ref role, Ref frame, Ref page, UUID issue) {
    public static void main(String[] args) {
        boolean update = args.length == 2 && args[1].equals("--update");
        if (!update && args.length != 1) throw new IllegalArgumentException("请指定新项目目录，可选 --update");
        Path destination = Path.of(args[0]).toAbsolutePath().normalize();
        try (var runtime = new ProjectRuntime()) {
            var demo = seed(runtime, destination, update);
            var closed = runtime.close(demo.session()).toCompletableFuture().join();
            if (closed.status() != Status.OK) throw new IllegalStateException("示例项目未正常关闭");
            System.out.println("已生成《潮汐邮局》  " + destination);
        }
    }

    static DemoProject seed(ProjectRuntime runtime, Path newDirectory) {
        return seed(runtime, newDirectory, false);
    }

    /** D6 adds two direct shot paths without changing the original two-path D4 fixture. */
    static DemoProject seedForUpdate(ProjectRuntime runtime, Path newDirectory) {
        return seed(runtime, newDirectory, true);
    }

    private static DemoProject seed(ProjectRuntime runtime, Path newDirectory, boolean forUpdate) {
        var sample = SampleProject.seed(runtime, newDirectory, forUpdate);
        return new DemoProject(sample.session(), sample.role(), sample.frame(), sample.page(), sample.issue());
    }

    static BufferedImage draw(int panel) { return SampleProject.draw(panel); }
}
