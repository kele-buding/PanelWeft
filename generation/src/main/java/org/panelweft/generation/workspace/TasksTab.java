package org.panelweft.generation.workspace;

import javafx.application.Platform;
import javafx.scene.layout.*;
import org.panelweft.api.*;
import org.panelweft.generation.store.*;
import org.panelweft.ui.*;

final class TasksTab extends StudioTab {
    private record Snapshot(TaskRecord task, CandidateRecord image) {}
    private TaskBrowser list;
    private int stamp;

    TasksTab(GenerationWorkspace studio, Location target) {
        super(studio, target);
        if (at.task() == null) {
            list = new TaskBrowser(studio);
            list.setPrefHeight(440);
            body.getChildren().addAll(Ui.label("生成记录", "headline"),
                    Ui.section("从分镜开始", new SourcePicker(studio, Kind.SHOT, "选择分镜并生成",
                            info -> studio.host.open(studio.at(View.GENERATE, info.ref())))), list);
            actions.getItems().add(Ui.button("刷新", Icon.REFRESH, list::refresh));
        } else load();
    }

    private void load() {
        int token = ++stamp;
        var repo = studio.repository;
        var session = studio.session;
        studio.transactions.read(session, () -> {
            var task = repo.findTask(session, at.task());
            if (task == null) return null;
            return new Snapshot(task, repo.findCandidate(session, at.task(), task.currentAttemptNo(), 1));
        }).whenCompleteAsync((snapshot, error) -> {
            if (closed || stamp != token) return;
            if (error != null || snapshot == null) { message.setText("无法读取任务，请刷新"); return; }
            var task = snapshot.task();
            var image = snapshot.image();
            actions.getItems().setAll(Ui.button("刷新", Icon.REFRESH, this::load),
                    go("来源分镜", Icon.SHOT, studio.at(View.HISTORY, task.shot())));
            body.getChildren().setAll(Ui.label(service(task.endpoint()), "headline"),
                    wrap(date(task.createdAt()) + " · " + output(task.parameters())));
            if (image != null && image.resourceId() != null) {
                body.getChildren().add(new Picture(this, CandidateTab.state(image)).load(image.resourceId()));
                actions.getItems().addFirst(go("查看候选", Icon.REVIEW, studio.task(task.taskId(), image.candidateId())));
            }
            body.getChildren().addAll(more("实际提示词", read(task.prompt(), 5)),
                    more("任务标识", read(task.taskId().value().toString(), 2)));
            message.setText(TaskBrowser.state(task.state()) + " · " + task.message());
        }, Platform::runLater);
    }

    @Override public void close() {
        super.close();
        if (list != null) list.close();
    }
}
