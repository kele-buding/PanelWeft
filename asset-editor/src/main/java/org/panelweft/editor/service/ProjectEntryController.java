package org.panelweft.editor.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;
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
 * open/switch handoff and UNKNOWN verification. All state/listener changes happen on the
 * UI thread through UiScheduler.deliver, even when the service futures complete on worker
 * threads. The app owns session handoff and navigation; failures keep the old context.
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
    private OpKey autoOpenedKey;
    private OpKey pendingDeliveryKey;
    private Result<?> pendingDeliveryResult;
    private CompletableFuture<Result<ProjectInfo>> inFlightCreate;
    private int recentGeneration;
    private boolean closed;
    private Problem lastProblem;
    private String lastMessage;
    private final Set<OpKey> resolvedCreations = new HashSet<>();
    private final Map<OpKey, CompletionStage<Result<Lookup>>> verifications = new HashMap<>();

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
    public OpKey pendingDelivery() { return pendingDeliveryKey; }
    public boolean hasPendingDelivery() { return pendingDeliveryKey != null; }
    public Problem lastProblem() { return lastProblem; }
    public String lastMessage() { return lastMessage; }
    public boolean closed() { return closed; }

    /**
     * True when leaving now must be refused because a creation/delivery/open result is unresolved.
     * The switch handoff itself (openInFlight) is not a blocker: the workbench's prepareLeave is
     * invoked by the same open() call, so the project page must not veto its own handoff.
     */
    public boolean hasUnresolvedOperation() {
        return creationInFlight || pendingCreation != null || openPending || pendingDeliveryKey != null;
    }

    private void changed() {
        if (!closed) listener.run();
    }

    private void message(String message, Problem problem) {
        lastMessage = message;
        lastProblem = problem;
    }

    private <T> CompletionStage<Result<T>> readOnUi(Supplier<CompletionStage<Result<T>>> call) {
        CompletionStage<Result<T>> stage;
        try {
            stage = EditorResults.guard(call.get());
        } catch (RuntimeException failure) {
            stage = EditorResults.completedFailure(Code.PERSISTENCE_ERROR);
        }
        final CompletionStage<Result<T>> finalStage = stage;
        return ui.deliver(() -> finalStage);
    }

    private <T> CompletionStage<Result<T>> writeOnUi(Supplier<CompletionStage<Result<T>>> call) {
        CompletionStage<Result<T>> stage;
        try {
            stage = EditorResults.guardWrite(call.get());
        } catch (RuntimeException failure) {
            stage = EditorResults.completed(new Result<>(Status.UNKNOWN, null,
                    EditorResults.problem(Code.PENDING, "写入结果待核对", null)));
        }
        final CompletionStage<Result<T>> finalStage = stage;
        return ui.deliver(() -> finalStage);
    }

    public CompletionStage<Result<List<ProjectInfo>>> refreshRecent() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        int generation = ++recentGeneration;
        recentLoading = true;
        changed();
        return readOnUi(() -> projects.recent()).thenCompose(result -> ui.deliver(() -> {
            if (closed || generation != recentGeneration) return EditorResults.completed(result);
            recentLoading = false;
            if (result.status() == Status.OK) {
                recent = List.copyOf(result.value());
                recentProblem = null;
            } else {
                recentProblem = result.problem();
            }
            changed();
            return EditorResults.completed(result);
        }));
    }

    /** Re-reads the active project for display only; does not open or create anything. */
    public CompletionStage<Result<Optional<Context>>> syncCurrent() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        return readOnUi(() -> projects.current()).thenCompose(result -> ui.deliver(() -> {
            if (closed) return EditorResults.completed(result);
            if (result.status() == Status.OK) {
                if (result.value().isPresent()) {
                    adopt(result.value().get());
                } else if (!openInFlight && !openPending) {
                    currentSession = null;
                    currentProjectName = null;
                }
            }
            changed();
            return EditorResults.completed(result);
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
     * A committed FAILED result is acknowledged through its original creation evidence.
     */
    public CompletionStage<Result<ProjectInfo>> create(ProjectForm form) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (form == null) return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "缺少项目表单"));
        if (pendingCreation != null) {
            // The original initialization is unresolved: never create a second identity.
            OpKey pending = pendingCreation;
            return verifyCreation(pending).thenApply(lookup -> {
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
        writeOnUi(() -> projects.create(request)).thenCompose(result -> ui.deliver(() -> {
            if (closed) {
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                return EditorResults.completed(result);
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
                    answer.complete(result);
                    acknowledgeCreate(key, result);
                    if (creationAutoOpen && !key.equals(autoOpenedKey)) {
                        autoOpenedKey = key;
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
                    acknowledgeCreate(key, result);
                    answer.complete(result);
                }
            }
            changed();
            return EditorResults.completed(result);
        }));
        return answer;
    }

    /** Verifies an UNKNOWN creation only through creation(OpKey); never creates again. */
    public CompletionStage<Result<Lookup>> verifyCreation(OpKey key) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        if (key == null || key.action() != Action.CREATE_PROJECT) {
            return EditorResults.completed(EditorResults.failed(Code.INVALID_ARGUMENT, "不是项目创建操作"));
        }
        CompletionStage<Result<Lookup>> existing = verifications.get(key);
        if (existing != null) return existing;
        var answer = new CompletableFuture<Result<Lookup>>();
        verifications.put(key, answer);
        readOnUi(() -> projects.creation(key))
                .thenCompose(outer -> ui.deliver(() -> handleCreationOuter(key, outer)))
                .whenComplete((result, error) -> {
                    verifications.remove(key, answer);
                    answer.complete(error != null || result == null
                            ? EditorResults.<Lookup>failed(Code.PERSISTENCE_ERROR) : result);
                });
        return answer;
    }

    private CompletionStage<Result<Lookup>> handleCreationOuter(OpKey key, Result<Lookup> outer) {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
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
        if (resolvedCreations.contains(key) && !key.equals(pendingDeliveryKey)) {
            // A late duplicate verification of an already resolved creation must not re-ack or re-open.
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
            return readOnUi(() -> projects.recent()).thenCompose(list -> ui.deliver(() -> {
                if (closed) return EditorResults.completed(outer);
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
                resolvedCreations.add(key);
                message("已核对初始化成功：「" + found.name() + "」", null);
                acknowledgeCreate(key, inner);
                changed();
                if (creationAutoOpen && !key.equals(autoOpenedKey)) {
                    autoOpenedKey = key;
                    open(found.id(), found.directory());
                }
                return EditorResults.completed(outer);
            }));
        }
        // Terminal CHECK/FAILED: apply the terminal problem, acknowledge original state, allow new confirmation.
        pendingCreation = null;
        pendingCreateRequest = null;
        resolvedCreations.add(key);
        message("创建未完成", inner.problem());
        acknowledgeCreate(key, inner);
        changed();
        return EditorResults.completed(outer);
    }

    /**
     * Acknowledges a displayed terminal creation result in the empty creation scope. A FAILED
     * result is confirmed only when creation(key) still returns the exact same durable problem;
     * a pre-registration rejection or UNKNOWN is never acknowledged. A failed acknowledgement
     * stays retryable without creating anything again.
     */
    private CompletionStage<Boolean> acknowledgeCreate(OpKey key, Result<?> displayed) {
        if (displayed.status() == Status.UNKNOWN) return CompletableFuture.completedFuture(false);
        CompletionStage<Boolean> stage;
        if (displayed.status() == Status.FAILED) {
            stage = readOnUi(() -> projects.creation(key)).thenCompose(read -> {
                if (read.status() != Status.OK || !key.equals(read.value().key())) {
                    return CompletableFuture.completedFuture(false);
                }
                if (!displayed.equals(read.value().outcome())) {
                    // Durable outcome differs from the shown one: nothing to deliver for this
                    // displayed state, so treat it as settled instead of retrying forever.
                    return CompletableFuture.completedFuture(true);
                }
                return ackOnUi(key, Status.FAILED);
            });
        } else {
            stage = ackOnUi(key, displayed.status());
        }
        return stage.thenCompose(ok -> ui.deliver(() -> {
            if (ok) {
                if (key.equals(pendingDeliveryKey)) {
                    pendingDeliveryKey = null;
                    pendingDeliveryResult = null;
                }
                return CompletableFuture.completedFuture(true);
            }
            if (!closed) {
                pendingDeliveryKey = key;
                pendingDeliveryResult = displayed;
                message("创建结果交付确认失败，请重试确认交付",
                        EditorResults.problem(Code.PENDING, "交付确认失败", null));
                changed();
            }
            return CompletableFuture.completedFuture(false);
        }));
    }

    private CompletionStage<Boolean> ackOnUi(OpKey key, Status seen) {
        CompletionStage<Boolean> stage;
        try {
            stage = projects.acknowledge(Optional.empty(), key, seen)
                    .thenApply(ack -> ack != null && ack.status() == Status.OK);
        } catch (RuntimeException failure) {
            stage = CompletableFuture.completedFuture(false);
        }
        final CompletionStage<Boolean> finalStage = stage;
        return ui.deliver(() -> finalStage);
    }

    /** Retries only the acknowledgement of an already displayed terminal creation result. */
    public CompletionStage<Result<Unit>> retryDelivery() {
        if (closed) return EditorResults.completedFailure(Code.SESSION_INVALID);
        OpKey key = pendingDeliveryKey;
        Result<?> displayed = pendingDeliveryResult;
        if (key == null || displayed == null) {
            return EditorResults.completed(EditorResults.failed(Code.STATE_CONFLICT, "没有待重试的交付确认"));
        }
        return acknowledgeCreate(key, displayed).thenApply(ok -> ok
                ? EditorResults.ok(Unit.DONE)
                : new Result<Unit>(Status.FAILED, null,
                        EditorResults.problem(Code.PENDING, "交付确认失败，请重试", null)));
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
        readOnUi(() -> projects.current()).thenCompose(cur -> {
            Session previous = cur.status() == Status.OK && cur.value().isPresent()
                    ? cur.value().get().session() : currentSession;
            return writeOnUi(() -> projects.open(previous, target, directory));
        }).thenCompose(result -> ui.deliver(() -> {
            if (closed) {
                answer.complete(EditorResults.failed(Code.SESSION_INVALID));
                return CompletableFuture.completedFuture(null);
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
            return CompletableFuture.completedFuture(null);
        }));
        return answer;
    }

    private void verifyOpenAfterUnknown(ProjectId target, Path directory, Result<Context> unknown,
                                        CompletableFuture<Result<Context>> answer) {
        readOnUi(() -> projects.current()).thenCompose(cur -> ui.deliver(() -> {
            if (closed) return CompletableFuture.completedFuture(null);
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
            return CompletableFuture.completedFuture(null);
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
        return readOnUi(() -> projects.current()).thenCompose(cur -> ui.deliver(() -> {
            if (closed) return EditorResults.completed(cur);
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
            return EditorResults.completed(cur);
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

}
