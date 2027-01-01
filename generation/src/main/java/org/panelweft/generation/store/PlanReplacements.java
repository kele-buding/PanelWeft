package org.panelweft.generation.store;

import java.util.Optional;
import java.util.UUID;
import org.panelweft.api.*;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** B's immutable routing evidence. Only Core owns the formal command and its delivery status. */
public final class PlanReplacements {
    public static final String SCHEMA = """
            CREATE TABLE gen_plan_replacement(
                project_id TEXT NOT NULL,
                operation_id TEXT NOT NULL,
                draft_id TEXT NOT NULL,
                edit_sequence INTEGER NOT NULL CHECK(edit_sequence>=0),
                page_asset_id TEXT NOT NULL,
                page_version_id TEXT NOT NULL,
                plan_id TEXT NOT NULL,
                step_id TEXT NOT NULL,
                plan_revision INTEGER NOT NULL CHECK(plan_revision>=0),
                PRIMARY KEY(project_id,operation_id)
            ) STRICT""";

    private PlanReplacements() {}

    public record Origin(OpKey key, DraftMark mark, Ref page, UUID plan, UUID step, long revision) {}

    /** Never overwrite an operation's origin, even if the draft and page appear unchanged. */
    public static boolean insert(Origin origin) {
        return sql().update("""
                INSERT INTO gen_plan_replacement(project_id,operation_id,draft_id,edit_sequence,
                    page_asset_id,page_version_id,plan_id,step_id,plan_revision)
                VALUES(?,?,?,?,?,?,?,?,?)
                """, origin.key().project().value().toString(), origin.key().id().value().toString(),
                origin.mark().draft().value().toString(), origin.mark().sequence(),
                origin.page().asset().value().toString(), origin.page().version().value().toString(),
                origin.plan().toString(), origin.step().toString(), origin.revision()) == 1;
    }

    public static Optional<Origin> find(OpKey key) {
        if (key.action() != Action.REPLACE_SLOTS) throw new IllegalArgumentException("Not a page replacement");
        return sql().query("""
                SELECT draft_id,edit_sequence,page_asset_id,page_version_id,plan_id,step_id,plan_revision
                  FROM gen_plan_replacement WHERE project_id=? AND operation_id=?
                """, row -> new Origin(key,
                new DraftMark(new DraftId(UUID.fromString(row.getString(1))), row.getLong(2)),
                new Ref(new AssetId(UUID.fromString(row.getString(3))), new VersionId(UUID.fromString(row.getString(4)))),
                UUID.fromString(row.getString(5)), UUID.fromString(row.getString(6)), row.getLong(7)),
                key.project().value().toString(), key.id().value().toString()).stream().findFirst();
    }
}
