package org.panelweft.editor.app;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.panelweft.api.DraftId;
import org.panelweft.api.Kind;

/**
 * Short-lived intent for a "new settings draft" location. The tool pane registers
 * the kind and the generated DraftId, then asks the workbench to open the EDIT tab.
 * Cleared on module disposal; after disposal no new intent may be created.
 */
public final class NewDraftIntentCache {
    private final Map<DraftId, Kind> intents = new ConcurrentHashMap<>();
    private volatile boolean disposed;

    public DraftId register(Kind kind) {
        if (disposed) throw new IllegalStateException("编辑器模块已释放");
        if (!isCreatable(kind)) throw new IllegalArgumentException("只支持设定、脚本或分镜类型");
        var id = new DraftId(UUID.randomUUID());
        intents.put(id, kind);
        return id;
    }

    public Optional<Kind> peek(DraftId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(intents.get(id));
    }

    public Optional<Kind> consume(DraftId id) {
        return id == null ? Optional.empty() : Optional.ofNullable(intents.remove(id));
    }

    public void forget(DraftId id) {
        if (id != null) intents.remove(id);
    }

    public void dispose() {
        disposed = true;
        intents.clear();
    }

    public boolean disposed() {
        return disposed;
    }

    public boolean isEmpty() {
        return intents.isEmpty();
    }

    public static boolean isSettings(Kind kind) {
        return Objects.equals(kind, Kind.CHARACTER)
                || Objects.equals(kind, Kind.SCENE)
                || Objects.equals(kind, Kind.PROP);
    }

    /** Kinds that can be created from the library tool pane as a new draft. */
    public static boolean isCreatable(Kind kind) {
        return isSettings(kind) || Objects.equals(kind, Kind.SCRIPT) || Objects.equals(kind, Kind.SHOT);
    }
}
