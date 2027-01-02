package org.panelweft.generation.task;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.Kind;
import org.panelweft.api.Link;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.TextContent;
import org.panelweft.api.Use;

/**
 * Deterministic prompt order: shot content, selected character texts in selection order,
 * selected scene texts in selection order, then the user's addition. A configured known limit
 * is enforced; content is never silently truncated. A null limit means the provider limit is
 * not verified (the caller must not pretend otherwise).
 */
public final class PromptComposer {
    private final Integer maxPromptCodePoints;

    public PromptComposer() {
        this(null);
    }

    public PromptComposer(Integer maxPromptCodePoints) {
        if (maxPromptCodePoints != null && maxPromptCodePoints <= 0) {
            throw new IllegalArgumentException("invalid prompt limit");
        }
        this.maxPromptCodePoints = maxPromptCodePoints;
    }

    public Result<PromptDraft> compose(Detail shot, List<Link> selectedLinks,
                                       List<Detail> selectedDetails, String userPrompt) {
        return compose(shot, new Link(shot.info().ref(), Use.SOURCE, "shot", null, null, null),
                selectedLinks, selectedDetails, userPrompt);
    }

    public Result<PromptDraft> compose(Detail shot, Link source, List<Link> selectedLinks,
                                       List<Detail> selectedDetails, String userPrompt) {
        Objects.requireNonNull(shot, "shot");
        Objects.requireNonNull(selectedLinks, "selectedLinks");
        Objects.requireNonNull(selectedDetails, "selectedDetails");
        Objects.requireNonNull(userPrompt, "userPrompt");
        if (shot.kind() != Kind.SHOT || !shot.info().ref().equals(source.input()) || source.use() != Use.SOURCE
                || source.position().isBlank() || source.sourceNovel() != null
                || selectedLinks.size() != selectedDetails.size()) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, "生成上下文不完整");
        }
        String shotText = textOf(shot);
        if (shotText.isBlank()) {
            return TaskResults.failed(Code.INVALID_ARGUMENT, "分镜文本为空");
        }

        List<PromptSegment> segments = new ArrayList<>();
        List<String> promptParts = new ArrayList<>();
        segments.add(new PromptSegment(shot.info().ref(), Use.SOURCE, shot.name(),
                shot.info().versionNumber(), source.position(), shotText));
        promptParts.add(shotText);
        for (int i = 0; i < selectedLinks.size(); i++) {
            Link link = selectedLinks.get(i);
            Detail detail = selectedDetails.get(i);
            Objects.requireNonNull(link, "link");
            Objects.requireNonNull(detail, "selected detail");
            if (!link.input().equals(detail.info().ref())) {
                return TaskResults.failed(Code.STALE_QUERY, "所选输入版本不匹配");
            }
            if (link.use() != Use.CHARACTER && link.use() != Use.SCENE && link.use() != Use.PROP) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "只能选择角色、场景或道具文本");
            }
            if (link.use() == Use.CHARACTER && detail.kind() != Kind.CHARACTER
                    || link.use() == Use.SCENE && detail.kind() != Kind.SCENE
                    || link.use() == Use.PROP && detail.kind() != Kind.PROP) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "所选文本类型不匹配");
            }
            String text = textOf(detail);
            if (text.isBlank()) {
                return TaskResults.failed(Code.INVALID_ARGUMENT, "所选设定文本为空");
            }
            segments.add(new PromptSegment(detail.info().ref(), link.use(), detail.name(),
                    detail.info().versionNumber(), link.position(), text));
            promptParts.add(text);
        }
        String addition = userPrompt.isBlank() ? "" : userPrompt;
        if (!addition.isEmpty()) {
            promptParts.add(addition);
        }
        String prompt = String.join("\n\n", promptParts);
        int codePoints = prompt.codePointCount(0, prompt.length());
        if (maxPromptCodePoints != null && codePoints > maxPromptCodePoints) {
            return TaskResults.failed(Code.INVALID_ARGUMENT,
                    "提示词超过已核实的长度限制 " + maxPromptCodePoints
                            + "（当前 " + codePoints + "），请删减，不会自动截断",
                    "prompt");
        }
        return TaskResults.ok(new PromptDraft(prompt, segments, addition));
    }

    private static String textOf(Detail detail) {
        if (!(detail.content() instanceof TextContent content)) {
            throw new IllegalArgumentException("generation context requires text content");
        }
        List<String> parts = new ArrayList<>();
        add(parts, content.text());
        add(parts, content.action());
        add(parts, content.dialogue());
        return String.join("\n", parts);
    }

    private static void add(List<String> parts, String text) {
        if (!text.isBlank()) {
            parts.add(text);
        }
    }
}
