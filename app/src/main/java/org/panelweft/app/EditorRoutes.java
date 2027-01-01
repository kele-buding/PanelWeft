package org.panelweft.app;

import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import org.panelweft.api.*;
import org.panelweft.editor.ui.EditTab;
import org.panelweft.ui.Location;
import org.panelweft.ui.View;

/** Resolve live asset links only after validation. Neither a draft nor a plan step is a live link. */
final class EditorRoutes {
    private EditorRoutes() {}

    record Target(Location location, boolean historical) {}

    static boolean editable(Kind kind) {
        return kind == Kind.CHARACTER || kind == Kind.SCENE || kind == Kind.PROP || kind == Kind.NOVEL
                || kind == Kind.SCRIPT || kind == Kind.SHOT;
    }

    static CompletionStage<Result<Target>> resolve(ProjectRuntime runtime, Location at) {
        return resolve(runtime, at, ignored -> false);
    }

    static CompletionStage<Result<Target>> resolve(ProjectRuntime runtime, Location at, Predicate<View> registered) {
        if (at.view() != View.EDIT || at.draft() != null || at.plan() != null) {
            return FxWorkbench.success(new Target(at, false));
        }
        var id = at.exact() == null ? at.asset() : at.exact().asset();
        if (id == null) return FxWorkbench.failure(Code.INVALID_ARGUMENT, "请选择资产");
        return runtime.queries().summary(new Query(at.session(), UUID.randomUUID()), id).thenApply(reply -> {
            if (reply.status() != Status.OK) return new Result<Target>(reply.status(), null, reply.problem());
            var asset = reply.value();
            if (!id.equals(asset.id())) return Feedback.<Target>failed(Code.ILLEGAL_REFERENCE);
            return new Result<>(Status.OK, resolve(at, asset.kind(), asset.current(), registered), null);
        });
    }

    static Target resolve(Location at, Kind kind, Ref current) {
        return resolve(at, kind, current, ignored -> false);
    }

    /** Overview, trace and impact may only know a version. Never make an exact page link writable. */
    static Target resolve(Location at, Kind kind, Ref current, Predicate<View> registered) {
        var ref = at.exact() == null ? current : at.exact();
        boolean history = !current.equals(ref);
        if (kind == Kind.FRAME && registered.test(View.FRAME)) {
            return new Target(new Location(View.FRAME, at.session(), ref.asset(), ref, null, null,
                    null, at.linkPosition(), null, null, null, null), history);
        }
        if (kind == Kind.PAGE && registered.test(View.PAGE)) {
            return new Target(new Location(View.PAGE, at.session(), ref.asset(), at.exact(), null, null,
                    at.position(), null, null, null, null, null), history);
        }
        // The library owns controlled previews and frame append. Other unsupported kinds use
        // the complete version snapshot. Historical media remain independently addressable.
        var view = editable(kind) ? View.EDIT
                : !history && (kind == Kind.FRAME || kind == Kind.IMAGE) ? View.LIBRARY : View.HISTORY;
        return new Target(new Location(view, at.session(), ref.asset(), ref, null, null,
                at.position(), at.linkPosition(), null, null, null, null), history);
    }

    // A save event can precede delivery of the new base to the editor that produced it.
    static boolean writes(EditTab editor, Ref current) {
        if (editor.isReadOnly()) return false;
        var at = editor.location();
        var base = editor.baseRef();
        if (base != null && base.asset().equals(current.asset()) && editor.leaveBlocked()) return true;
        return at.draft() == null && current.equals(base == null ? at.exact() : base);
    }

    static boolean matches(EditTab editor, Target wanted) {
        var open = editor.location();
        var at = wanted.location();
        if (at.view() != View.EDIT || !open.session().equals(at.session())) return false;
        if (editor.planBlocked() || at.plan() != null) return open.equals(at);
        if (at.draft() != null) return at.draft().equals(editor.draftId());
        return matchesVersion(open, editor.baseRef(), editor.ready() ? editor.isReadOnly() : null, wanted);
    }

    static boolean matchesVersion(Location open, Ref base, Boolean readOnly, Target wanted) {
        var at = wanted.location();
        if (open.view() != View.EDIT || at.view() != View.EDIT || !open.session().equals(at.session())
                || open.draft() != null || at.draft() != null || open.plan() != null || at.plan() != null
                || at.exact() == null || readOnly != null && readOnly != wanted.historical()) return false;
        // A new draft may publish an asset-only location after the first successful binding.
        // Only the editor's verified base can then establish equality with an exact link.
        return Objects.equals(base == null ? open.exact() : base, at.exact());
    }
}
