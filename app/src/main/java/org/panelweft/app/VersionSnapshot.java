package org.panelweft.app;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;
import org.panelweft.api.*;
import org.panelweft.core.Results;

import static org.panelweft.app.VersionTab.*;

/** Builds read-only rows off the UI thread, including the exact original and corrected links. */
record VersionSnapshot(Detail detail, List<Field> fields) {
    record Field(String label, String value) {}

    static CompletionStage<Result<VersionSnapshot>> load(ProjectRuntime runtime, Query query, Ref target) {
        return runtime.queries().detail(query, target).thenComposeAsync(answer -> {
            if (answer.status() != Status.OK) return CompletableFuture.completedFuture(Results.fail(answer.problem().code()));
            Detail detail = answer.value();
            Supplier<Query> next = () -> new Query(query.session(), UUID.randomUUID());
            return runtime.display().captions(next.get(), VersionDiff.related(detail)).thenApplyAsync(result -> {
                if (result.status() != Status.OK) return Results.fail(result.problem().code());
                var fields = new ArrayList<Field>();
                Function<Ref, String> name = ref -> caption(result.value(), ref);
                var info = detail.info();
                fields.add(new Field("保存", TIME.format(info.saved()) + "  ·  " + origin(info) + "  ·  "
                        + access(info.content()) + (info.inUse() ? "  ·  在用" : "  ·  历史留存")));
                fields.add(new Field("来源备注", note(info.sourceNote())));
                fields.add(new Field("变更说明", note(info.changeNote())));
                if (info.restoredFrom() != null) fields.add(new Field("恢复自", name.apply(info.restoredFrom())));
                if (detail.generation() != null) {
                    var source = detail.generation();
                    fields.add(new Field("生成依据", (source.endpoint().mode() == Mode.MOCK ? "模拟" : "真实")
                            + "  ·  " + source.endpoint().model() + "  ·  " + name.apply(source.shot())
                            + "  ·  第 " + source.attempt() + " 次尝试"));
                    fields.add(new Field("生成任务", source.task().value().toString()));
                    if (source.originalFrame() != null) fields.add(new Field("依据原稿", name.apply(source.originalFrame())));
                    links(fields, "生成输入", source.inputs(), name);
                }
                switch (detail.content()) {
                    case TextContent text -> {
                        body(fields, "正文", text.text());
                        body(fields, "动作", text.action());
                        body(fields, "对白", text.dialogue());
                    }
                    case ImageContent image -> fields.add(new Field("原件编号", image.resource().value().toString()));
                    case PageLayout page -> {
                        fields.add(new Field("版式", VersionDiff.layout(page)));
                        for (var slot : page.slots()) fields.add(new Field(EvidenceViews.position(slot.position().name()),
                                slot.frame() == null ? "空格" : name.apply(slot.frame())));
                    }
                    case NovelContent novel -> {
                        // Book membership is immutable. Current chapter pointers are only a contextual hint.
                        int order = 0;
                        for (var entry : novel.chapters()) {
                            var ref = entry.chapter();
                            var label = result.value().get(ref);
                            String current = "当前";
                            if (label == null) return Results.fail(Code.VERSION_MISSING);
                            if (!label.current()) {
                                var summary = runtime.queries().summary(next.get(), ref.asset()).toCompletableFuture().join();
                                if (summary.status() != Status.OK) return Results.fail(summary.problem().code());
                                current += " V" + summary.value().currentVersionNumber();
                            } else current += " V" + label.number();
                            fields.add(new Field("第 " + ++order + " 章", name.apply(ref) + "  ·  " + current));
                        }
                        body(fields, "原文", novel.source());
                    }
                }
                links(fields, "原始引用", detail.original(), name);
                links(fields, "核实引用", detail.effective(), name);
                for (var edit : detail.corrections()) {
                    fields.add(new Field("更正记录", TIME.format(edit.time()) + "  ·  " + edit.reason()));
                    links(fields, "更正前", edit.before(), name);
                    links(fields, "更正后", edit.after(), name);
                }
                return Results.ok(new VersionSnapshot(detail, List.copyOf(fields)));
            });
        });
    }

    private static void body(List<Field> rows, String title, String value) {
        if (value.isEmpty()) return;
        for (var row : VersionDiff.lines(value))
            rows.add(new Field(title + " " + row.number(), row.body()));
    }

    private static void links(List<Field> rows, String title, List<Link> links, Function<Ref, String> name) {
        if (links.isEmpty()) rows.add(new Field(title, "无"));
        for (var link : links) rows.add(new Field(title, EvidenceTab.usage(link.use()) + "  ·  "
                + EvidenceViews.position(link.position()) + "  →  " + VersionDiff.target(link, name)));
    }

    static String action(Action action) {
        return switch (action) {
            case IMPORT_IMAGE -> "导入图片";
            case SAVE_NOVEL -> "保存原文";
            case SAVE_SHOTS -> "保存分镜";
            case SAVE_PAGE -> "保存页面";
            case REPLACE_SLOTS -> "替换格位";
            case SWITCH_VERSION -> "切换当前版";
            case RESTORE_VERSION -> "恢复另存";
            case SET_ACTIVE -> "调整启停状态";
            case CORRECT -> "更正引用";
            case ADOPT -> "采纳候选";
            case SAVE_ASSET -> "保存资产";
            default -> "其他操作";
        };
    }
}
