package org.panelweft.editor.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import org.panelweft.api.Action;
import org.panelweft.api.Code;
import org.panelweft.api.Context;
import org.panelweft.api.CreateProject;
import org.panelweft.api.Lookup;
import org.panelweft.api.OpKey;
import org.panelweft.api.OperationId;
import org.panelweft.api.Problem;
import org.panelweft.api.ProjectId;
import org.panelweft.api.ProjectInfo;
import org.panelweft.api.ProjectService;
import org.panelweft.api.Receipt;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Status;
import org.panelweft.api.Unit;
import org.panelweft.editor.model.ProjectForm;
import org.panelweft.editor.runtime.UiScheduler;
import org.panelweft.ui.Workbench;

/**
 * Project entry: recent list, create (initialize only, never activate by itself),
 * open/switch handoff and UNKNOWN verification. The app owns session handoff and
 * navigation; this controller keeps the previous context and form input on failure.
 */
public final class ProjectEntryController {
    private final ProjectService projects;
    private final Workbench workbench;
    private final UiScheduler ui;
    private final Runnable listener;

    private Session currentSession;
    private String currentProjectName;
    private List<ProjectInfo> recent = List.of();
    private Problem recentProblem;
    private boolean recentLoading;
    private boolean openInFlight;
    private boolean creationInFlight;
    private boolean openPending;
    private ProjectId openPendingTarget;
    private Path openPendingDirectory;
    private OpKey pendingCreation;
    private CreateProject pendingCreateRequest;
    private boolean creationAutoOpen;
    private CompletableFuture<Result<ProjectInfo>> inFlightCreate;
    private int recentGeneration;
    private boolean closed;
    private Problem lastProblem;
    private String lastMessage;

    public ProjectEntryController(ProjectService projects, Workbench workbench, UiScheduler ui, Runnable listener) {
        this.projects = Objects.requireNonNull(projects, "projects");
        this.workbench = Objects.requireNonNull(workbench, "workbench");
        this.ui = Objects.requireNonNull(ui, "ui");
        this.listener = listener == null ? () -> { } : listener;
    }

    public Session currentSession() { return currentSession; }
    public String currentProjectName() { return currentProjectName; }
    public List<ProjectInfo> recent() { return recent; }
    public Problem recentProblem() { return recentProblem; }
    public boolean recentLoading() { return recentLoading; }
    public boolean openInFlight() { return openInFlight; }
    public boolean creationInFlight() { return creationInFlight; }
    public boolean openPending() { return openPending; }
    public ProjectId openPendingTarget() { return openPendingTarget; }
    public Path openPendingDirectory() { return openPendingDirectory; }
    public OpKey pendingCreation() { return pendingCreation; }
    public boolean hasPendingCreation() { return pendingCreation != null; }
    public Problem lastProblem() { return lastProblem; }
    public String lastMessage() { return lastMessage; }

    /** True when leaving now must be refused because a creation/open result is unresolved. */
    public boolean hasUnresolvedOperation() {
        return openInFlight || creationInFlight || pendingCreation != null || openPending;
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private void message(String message, Problem problem) {
        lastMessage = message;
        lastProblem = problem;
    }

    public CompletionStage<Result<List<ProjectInfo>>> refreshRecent() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        int generation = ++recentGeneration;
        recentLoading = true;
        changed();
        return EditorResults.guard(projects.recent()).whenComplete((result, error) -> ui.run(() -> {
            if (closed || generation != recentGeneration) return;
            recentLoading = false;
            if (result.status() == Status.OK) {
                recent = List.copyOf(result.value());
                recentProblem = null;
            } else {
                recentProblem = result.problem();
            }
            changed();
        }));
    }

    /** Re-reads the active project for display only; does not open or create anything. */
    public CompletionStage<Result<Optional<Context>>> syncCurrent() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        return EditorResults.guard(projects.current()).whenComplete((result, error) -> ui.run(() -> {
            if (closed) return;
            if (result.status() == Status.OK) {
                if (result.value().isPresent()) {
                    adopt(result.value().get());
                } else if (!openInFlight && !openPending) {
                    currentSession = null;
                    currentProjectName = null;
                }
            }
            changed();
        }));
    }

    private void adopt(Context context) {
        currentSession = context.session();
        currentProjectName = context.project().name();
        upsertRecent(context.project());
    }

    private void upsertRecent(ProjectInfo info) {
        var list = new ArrayList<ProjectInfo>(recent);
        list.removeIf(item -> item.id().equals(info.id()));
        list.add(0, info);
        recent = List.copyOf(list);
    }

    /**
     * Creates a project. Blank names fail locally with zero service calls. Repeated clicks
     * of the same confirmation reuse the same ProjectId/OperationId and the same future.
     * An UNKNOWN result keeps the snapshot and only routes subsequent calls to verifyCreation.
     */
    public CompletionStage<Result<ProjectInfo>> create(ProjectForm form) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (form == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少项目表单"));
        if (pendingCreation != null) {
            // The original initialization is unresolved: never create a second identity.
            OpKey pending = pendingCreation;
            var verify = verifyCreation(pending);
            return verify.thenApply(lookup -> {
                if (lookup.status() != Status.OK) {
                    return new Result<ProjectInfo>(lookup.status(), null, lookup.problem());
                }
                Result<Receipt> inner = lookup.value().outcome();
                if (inner.status() == Status.OK) {
                    ProjectInfo found = recent.stream()
                            .filter(item -> item.id().equals(pending.project()))
                            .findFirst().orElse(null);
                    return found == null
                            ? EditorResults.<ProjectInfo>failed(Code.PENDING, "项目定位待核对")
                            : EditorResults.ok(found);
                }
                return new Result<ProjectInfo>(inner.status(), null, inner.problem());
            });
        }
        String name = form.name() == null ? "" : form.name().strip();
        if (name.isEmpty()) {
            Problem problem = EditorResults.problem(Code.INVALID_ARGUMENT, "项目名称不能为空", "name");
            message("项目名称不能为空", problem);
            changed();
            return EditorResults.completed(new Result<ProjectInfo>(Status.FAILED, null, problem));
        }
        if (form.directory() == null) {
            Problem problem = EditorResults.problem(Code.INVALID_ARGUMENT, "请选择项目目录", "directory");
            message("请选择项目目录", problem);
            changed();
            return EditorResults.completed(new Result<ProjectInfo>(Status.FAILED, null, problem));
        }
        if (creationInFlight) return inFlightCreate;
        if (openInFlight) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "正在切换项目，请稍候"));
        }
        var projectId = new ProjectId(UUID.randomUUID());
        var operation = new OperationId(UUID.randomUUID());
        String description = form.description() == null || form.description().isBlank()
                ? null : form.description().strip();
        var request = new CreateProject(projectId, operation, form.directory(), name, description);
        var key = new OpKey(projectId, Action.CREATE_PROJECT, operation);
        creationAutoOpen = form.autoOpen();
        pendingCreateRequest = request;
        creationInFlight = true;
        var answer = new CompletableFuture<Result<ProjectInfo>>();
        inFlightCreate = answer;
        changed();
        EditorResults.guard(projects.create(request)).whenComplete((result, error) -> ui.run(() -> {
            if (closed) {
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                return;
            }
            creationInFlight = false;
            inFlightCreate = null;
            switch (result.status()) {
                case OK -> {
                    ProjectInfo info = result.value();
                    pendingCreation = null;
                    pendingCreateRequest = null;
                    upsertRecent(info);
                    message("已创建项目「" + info.name() + "」", null);
                    acknowledgeCreate(key, result);
                    answer.complete(result);
                    if (creationAutoOpen) {
                        open(info.id(), info.directory());
                    }
                }
                case UNKNOWN -> {
                    pendingCreation = key;
                    message("创建结果待核对，保留原表单，请核对原初始化", result.problem());
                    answer.complete(result);
                }
                case CHECK, FAILED -> {
                    pendingCreation = null;
                    pendingCreateRequest = null;
                    message("创建未完成", result.problem());
                    answer.complete(result);
                }
            }
            changed();
        }));
        return answer;
    }

    /** Verifies an UNKNOWN creation only through creation(OpKey); never creates again. */
    public CompletionStage<Result<Lookup>> verifyCreation(OpKey key) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (key == null || key.action() != Action.CREATE_PROJECT) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "不是项目创建操作"));
        }
        return EditorResults.guard(projects.creation(key)).thenCompose(outer -> {
            if (outer.status() != Status.OK) {
                message("初始化结果待核对，请稍后重试", outer.problem());
                changed();
                return EditorResults.completed(outer);
            }
            Lookup lookup = outer.value();
            if (!key.equals(lookup.key())) {
                message("初始化结果待核对", EditorResults.problem(Code.PENDING, "初始化结果待核对", null));
                changed();
                return EditorResults.completed(outer);
            }
            Result<Receipt> inner = lookup.outcome();
            if (inner.status() == Status.UNKNOWN) {
                message("初始化结果待核对，请稍后重试", inner.problem());
                changed();
                return EditorResults.completed(outer);
            }
            if (inner.status() == Status.OK) {
                // Do not invent a ProjectInfo from the receipt: resolve the real project via recent().
                return EditorResults.guard(projects.recent()).thenCompose(list -> {
                    if (list.status() != Status.OK) {
                        message("项目定位待核对", list.problem());
                        changed();
                        return EditorResults.completed(outer);
                    }
                    ProjectInfo found = list.value().stream()
                            .filter(item -> item.id().equals(key.project()))
                            .findFirst().orElse(null);
                    if (found == null) {
                        message("项目定位待核对", EditorResults.problem(Code.PENDING, "项目定位待核对", null));
                        changed();
                        return EditorResults.completed(outer);
                    }
                    recent = List.copyOf(list.value());
                    recentProblem = null;
                    pendingCreation = null;
                    pendingCreateRequest = null;
                    message("已核对初始化成功：「" + found.name() + "」", null);
                    acknowledgeCreate(key, inner);
                    changed();
                    if (creationAutoOpen) open(found.id(), found.directory());
                    return EditorResults.completed(outer);
                });
            }
            // Terminal CHECK/FAILED: apply the terminal problem, acknowledge original state, allow new confirmation.
            pendingCreation = null;
            pendingCreateRequest = null;
            message("创建未完成", inner.problem());
            acknowledgeCreate(key, inner);
            changed();
            return EditorResults.completed(outer);
        });
    }

    private void acknowledgeCreate(OpKey key, Result<?> displayed) {
        if (displayed.status() == Status.UNKNOWN) return;
        if (displayed.status() == Status.FAILED) {
            EditorResults.guard(projects.creation(key)).thenCompose(read -> {
                if (read.status() != Status.OK || !key.equals(read.value().key())
                        || !displayed.equals(read.value().outcome())) {
                    return CompletableFuture.completedFuture(false);
                }
                return projects.acknowledge(Optional.empty(), key, Status.FAILED)
                        .thenApply(ack -> ack.status() == Status.OK);
            }).whenComplete((ok, error) -> {
                if (error != null || !Boolean.TRUE.equals(ok)) {
                    message("创建结果交付失败，请在「核对操作」重试", EditorResults.problem(Code.PENDING, "交付失败", null));
                }
            });
            return;
        }
        projects.acknowledge(Optional.empty(), key, displayed.status()).whenComplete((ack, error) -> {
            if (error != null || ack == null || ack.status() != Status.OK) {
                message("创建结果交付失败，请在「核对操作」重试", EditorResults.problem(Code.PENDING, "交付失败", null));
            }
        });
    }

    /**
     * Opens/switches to a project through the app handoff. The previous session is read from
     * current() (only empty when no project is active). Failures keep the old workspace.
     */
    public CompletionStage<Result<Context>> open(ProjectId target, Path directory) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (directory == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少项目目录"));
        if (openInFlight) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "正在切换项目，请稍候"));
        }
        openInFlight = true;
        changed();
        var answer = new CompletableFuture<Result<Context>>();
        EditorResults.guard(projects.current()).thenCompose(cur -> {
            Session previous = cur.status() == Status.OK && cur.value().isPresent()
                    ? cur.value().get().session() : currentSession;
            return EditorResults.guard(projects.open(previous, target, directory));
        }).whenComplete((result, error) -> ui.run(() -> {
            if (closed) {
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                return;
            }
            openInFlight = false;
            switch (result.status()) {
                case OK -> {
                    Context context = result.value();
                    openPending = false;
                    openPendingTarget = null;
                    openPendingDirectory = null;
                    adopt(context);
                    message("已打开项目「" + context.project().name() + "」", null);
                    answer.complete(result);
                }
                case FAILED, CHECK -> {
                    message("目标项目加载失败，保留当前工作区", result.problem());
                    answer.complete(result);
                }
                case UNKNOWN -> verifyOpenAfterUnknown(target, directory, result, answer);
            }
            changed();
        }));
        return answer;
    }

    private void verifyOpenAfterUnknown(ProjectId target, Path directory, Result<Context> unknown,
                                        CompletableFuture<Result<Context>> answer) {
        EditorResults.guard(projects.current()).whenComplete((cur, error) -> ui.run(() -> {
            if (closed) return;
            Context context = cur.status() == Status.OK && cur.value().isPresent() ? cur.value().get() : null;
            if (context != null && matches(context, target, directory)) {
                openPending = false;
                openPendingTarget = null;
                openPendingDirectory = null;
                adopt(context);
                message("已核对当前项目为「" + context.project().name() + "」", null);
                answer.complete(EditorResults.ok(context));
            } else {
                openPending = true;
                openPendingTarget = target;
                openPendingDirectory = directory;
                message("项目切换结果待核对，请稍后核对当前项目", unknown.problem());
                answer.complete(unknown);
            }
            changed();
        }));
    }

    private static boolean matches(Context context, ProjectId target, Path directory) {
        if (target != null) return target.equals(context.project().id());
        if (directory == null) return false;
        return context.project().directory().toAbsolutePath().normalize()
                .equals(directory.toAbsolutePath().normalize());
    }

    /** Manual verification of an UNKNOWN open: only reads current(), never opens again. */
    public CompletionStage<Result<Optional<Context>>> verifyOpen() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (!openPending) return syncCurrent();
        return EditorResults.guard(projects.current()).whenComplete((cur, error) -> ui.run(() -> {
            if (closed) return;
            if (cur.status() == Status.OK && cur.value().isPresent()
                    && matches(cur.value().get(), openPendingTarget, openPendingDirectory)) {
                Context context = cur.value().get();
                openPending = false;
                openPendingTarget = null;
                openPendingDirectory = null;
                adopt(context);
                message("已核对当前项目为「" + context.project().name() + "」", null);
            } else {
                message("项目切换结果待核对，请稍后核对当前项目", cur.problem());
            }
            changed();
        }));
    }

    public void clearForm() {
        pendingCreateRequest = null;
        changed();
    }

    /** Called when the module/tab is closed; pending futures never touch UI again. */
    public void close() {
        closed = true;
        recentGeneration++;
    }

    public boolean closed() {
        return closed;
    }
}
