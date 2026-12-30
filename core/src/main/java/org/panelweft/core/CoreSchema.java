package org.panelweft.core;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.panelweft.api.*;
import org.panelweft.persistence.Migration;

import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** The catalog is deliberately outside these project migrations. */
public final class CoreSchema {
    private CoreSchema() {}

    public static List<Migration> migrations() {
        return List.of(new Migration("core", 1, List.of(
                """
                CREATE TABLE project(
                    singleton INTEGER PRIMARY KEY CHECK(singleton=1),
                    id TEXT NOT NULL UNIQUE, name TEXT NOT NULL CHECK(length(trim(name))>0),
                    description TEXT,
                    data_rev INTEGER NOT NULL DEFAULT 0 CHECK(data_rev>=0),
                    graph_rev INTEGER NOT NULL DEFAULT 0 CHECK(graph_rev>=0),
                    shot_rev INTEGER NOT NULL DEFAULT 0,
                    page_rev INTEGER NOT NULL DEFAULT 0,
                    plan_rev INTEGER NOT NULL DEFAULT 0,
                    draft_rev INTEGER NOT NULL DEFAULT 0
                ) STRICT""",
                """
                CREATE TABLE operation(
                    seq INTEGER PRIMARY KEY, project_id TEXT NOT NULL REFERENCES project(id),
                    action TEXT NOT NULL, operation_id TEXT NOT NULL, digest TEXT NOT NULL,
                    basis TEXT NOT NULL, recorded TEXT NOT NULL, draft_id TEXT, edit_seq INTEGER,
                    asset_id TEXT, step_id TEXT, phase TEXT NOT NULL DEFAULT 'ACCEPTED',
                    status TEXT NOT NULL DEFAULT 'UNKNOWN', delivered INTEGER NOT NULL DEFAULT 0,
                    problem TEXT, ended TEXT,
                    UNIQUE(project_id, action, operation_id),
                    CHECK(delivered IN (0,1)),
                    CHECK((draft_id IS NULL)=(edit_seq IS NULL) AND edit_seq>=0),
                    CHECK((phase='ACCEPTED' AND status='UNKNOWN' AND ended IS NULL AND delivered=0)
                       OR (phase='FINAL' AND status IN ('OK','CHECK','FAILED') AND ended IS NOT NULL)),
                    CHECK((problem IS NOT NULL)=(status IN ('CHECK','FAILED')))
                ) STRICT""",
                "CREATE INDEX pending_operation ON operation(delivered,recorded,operation_id)",
                "CREATE INDEX draft_operation ON operation(draft_id,edit_seq)",
                """
                CREATE TABLE receipt(
                    op INTEGER PRIMARY KEY REFERENCES operation(seq), recorded TEXT NOT NULL,
                    structure_rev INTEGER, affected INTEGER NOT NULL CHECK(affected>=0),
                    changed INTEGER NOT NULL CHECK(changed IN (0,1)), diagnostic TEXT NOT NULL
                ) STRICT""",
                """
                CREATE TABLE op_object(
                    op INTEGER NOT NULL REFERENCES receipt(op), ordinal INTEGER NOT NULL,
                    object_id TEXT NOT NULL, PRIMARY KEY(op, ordinal)
                ) STRICT""")),
                new Migration("core", 2, AssetOperations.schema()),
                new Migration("core", 3, List.of("""
                CREATE TABLE op_binding(
                    op INTEGER NOT NULL REFERENCES receipt(op), ordinal INTEGER NOT NULL,
                    local_id TEXT, version_id TEXT NOT NULL REFERENCES asset_version(id),
                    PRIMARY KEY(op, ordinal)
                ) STRICT""")),
                new Migration("core", 4, ResourceOperations.schema()),
                new Migration("core", 5, StructureOperations.schema()),
                new Migration("core", 6, DependencySchema.statements()),
                new Migration("core", 7, List.of(
                        "ALTER TABLE operation ADD COLUMN subject_id TEXT",
                        "CREATE INDEX binding_version ON op_binding(version_id)"
                )),
                new Migration("core", 8, CandidateTransactions.schema()),
                new Migration("core", 9, PlanSchema.statements()));
    }

    /** Called exclusively inside the create transaction, after the catalog enters ENTERING. */
    public static void initialize(CreateProject request, String digest) {
        sql().update("INSERT INTO project(singleton,id,name,description) VALUES(1,?,?,?)",
                request.id().value().toString(), request.name(), request.description());
        var key = new OpKey(request.id(), Action.CREATE_PROJECT, request.operation());
        long op = OperationRepository.accept(key, digest, digest, null, null, null);
        OperationRepository.commit(op, new Receipt(key, Instant.now(), List.of(), null,
                List.of(request.id().value()), 0, true, UUID.randomUUID()));
    }

    public static String creationDigest(CreateProject request) {
        return OperationRepository.digest(request.id(), request.directory().toAbsolutePath().normalize().toString(),
                request.name(), request.description());
    }

    public static ProjectInfo info(Path directory, boolean writable) {
        return sql().query("SELECT id,name,description FROM project WHERE singleton=1",
                row -> new ProjectInfo(new ProjectId(UUID.fromString(row.getString(1))),
                        row.getString(2), row.getString(3), directory, true, writable)).getFirst();
    }

    /** A catalog hit cannot substitute for proof in the original project. */
    public static Result<Receipt> creation(OpKey key, String digest) {
        var found = OperationRepository.find(key);
        if (found == null || !found.digest().equals(digest)) return Results.fail(Code.PENDING);
        var result = found.result();
        if (result.status() != Status.OK || !result.value().objects().equals(List.of(key.project().value()))) {
            return Results.fail(Code.PENDING);
        }
        return result;
    }

    /** Reject unsupported or inconsistent existing snapshots before even a contributed upgrade. */
    public static void verifyExisting(Map<String, Integer> versions) {
        int core = versions.getOrDefault("core", 0);
        if (core == 0) throw new IllegalStateException("Not a Core project");
        if (core >= 2) AssetSchema.verify(core < 4);
        if (core >= 3) OperationRepository.verify();
    }

    /** Validate the locked, migrated database under a read snapshot before admitting requests. */
    public static List<Ref> verify() {
        var suspects = AssetSchema.verify(false);
        OperationRepository.verify();
        ResourceOperations.verify();
        StructureOperations.verify();
        DependencySchema.verify();
        CandidateTransactions.verify();
        PlanSchema.verify();
        return List.copyOf(suspects);
    }

    /** Only run in a new, exclusive writer before publishing the session. */
    public static void recover(ProjectId project) {
        PlanSchema.recover();
        OperationRepository.recover(project);
        DependencySchema.recover();
    }
}
