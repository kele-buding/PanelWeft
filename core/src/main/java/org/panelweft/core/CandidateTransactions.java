package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Acceptance;
import org.panelweft.core.WriteCoordinator.Operation;
import org.panelweft.core.spi.CoreParticipant;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/**
 * One immutable command per call. App supplies the B side of the two synchronous callbacks.
 * The same project writer owns acceptance, preflight, optimistic projection, commit and notification.
 */
public final class CandidateTransactions implements CoreParticipant {
    private final Write write;
    private final CandidateCommand command;
    private final Function<CoreParticipant, Result<Receipt>> stage;
    private final Function<Receipt, Result<Unit>> associate;
    private final OpKey key;
    private final CandidateId candidate;
    private final TaskId task;
    private final int attempt;
    private final AssetId asset;
    private String basis;
    private String snapshot;
    private Operation owner;

    private CandidateTransactions(Write write, CandidateCommand command,
                                  Function<CoreParticipant, Result<Receipt>> stage,
                                  Function<Receipt, Result<Unit>> associate) {
        this.write = write;
        this.command = command;
        this.stage = stage;
        this.associate = associate;
        Action action;
        if (command instanceof Adoption adoption) {
            action = Action.ADOPT;
            var source = adoption.selected().source();
            candidate = source.candidate();
            task = source.task();
            attempt = source.attempt();
            asset = source.originalFrame() == null ? null : source.originalFrame().asset();
        } else if (command instanceof Incoming item) {
            action = Action.RETAIN;
            candidate = item.candidate();
            task = item.task();
            attempt = item.attempt();
            asset = null;
        } else {
            action = Action.CLEAN;
            candidate = ((Cleanup) command).candidate();
            task = null;
            attempt = 0;
            asset = null;
        }
        key = new OpKey(write.session().project(), action, write.id());
    }

    public static CompletionStage<Result<Receipt>> submit(WriteCoordinator writes, Write write,
            CandidateCommand command, Function<CoreParticipant, Result<Receipt>> stage,
            Function<Receipt, Result<Unit>> associate) {
        var joint = new CandidateTransactions(write, command, stage, associate);
        // A caller abandoning its wait must not cancel the coordinator's submitting-- callback.
        return writes.execute(write, joint.key.action(), joint.asset, command, joint::perform, joint)
                .toCompletableFuture().minimalCompletionStage();
    }

    /** Synchronous check inside attach, before either participant commits. */
    public static boolean matchesImage(ResourceId image, String expectedDigest) {
        var stored = ResourceLedger.find(image);
        return stored != null && stored.digest().equals(expectedDigest);
    }

    /** Recovery is read-only. PendingOperation does not expose the original preparation or ordinal. */
    public static CompletionStage<Boolean> matchesRetain(WriteCoordinator writes, Write write, Incoming item) {
        var joint = new CandidateTransactions(write, item, null, null);
        return writes.read(new Query(write.session(), UUID.randomUUID()), () -> {
            var entry = OperationRepository.find(joint.key);
            return ok(entry != null && entry.digest().equals(joint.digest(joint.prepareBasis())));
        }).thenApply(result -> result.status() == Status.OK && result.value());
    }

    /**
     * A PREPARING row has no preparation id. Never guess a token by hash. Exclusive recovery
     * has already retired unlocked older preparations. Fail closed on conflicting effects or locks.
     */
    public static boolean canRestartPreparation(WriteCoordinator writes, Session session,
            CandidateId candidate, TaskId task, int attempt, String digest) {
        return writes.pausedFor(session) && sql().query("""
                SELECT 1 FROM operation WHERE candidate_id=? OR
                    (action='RETAIN' AND subject_id=? AND candidate_attempt=?)
                UNION ALL SELECT 1 FROM resource_hold WHERE purpose='CANDIDATE' AND holder=?
                UNION ALL SELECT 1 FROM preparation p JOIN resource r ON r.id=p.resource_id
                    WHERE p.session_id<>? AND p.state='HELD' AND r.sha256=?
                LIMIT 1""", r -> true, candidate.value().toString(), task.value().toString(), attempt,
                candidate.value().toString(), session.id().value().toString(), digest).isEmpty();
    }

    public enum Recovery { RECONCILE, CONTINUE, UNVERIFIED }

    /**
     * App invokes this on the exclusive project writer, after Core recovery, with B and writes paused.
     * A missing lookup alone says nothing. Cross-check the exact preparation and absence of competing
     * effects. A retired preparation cannot be used in another session, even for the same bytes.
     */
    public static Recovery recoverRetain(WriteCoordinator writes, Write write, Incoming item,
                                         UUID owner, String responseDigest) {
        if (!writes.pausedFor(write.session()) || write.confirmed() != null || write.step() != null
                || write.submitted() != null || item.ordinal() != 1) return Recovery.UNVERIFIED;
        var joint = new CandidateTransactions(write, item, null, null);
        var existing = OperationRepository.find(joint.key);
        String basis = joint.prepareBasis();
        String digest = joint.digest(basis);
        if (existing != null) {
            return existing.digest().equals(digest) ? Recovery.RECONCILE : Recovery.UNVERIFIED;
        }
        String candidate = item.candidate().value().toString();
        String task = item.task().value().toString();
        String prep = item.preparation().value().toString();
        String resource = item.image().value().toString();
        boolean current = write.session().id().value().equals(owner);
        if (owner == null || sql().query("""
                SELECT 1 FROM preparation p JOIN resource r ON r.id=p.resource_id
                WHERE p.id=? AND p.resource_id=? AND p.session_id=? AND p.state=? AND p.locked_op IS NULL
                  AND r.sha256=? AND r.retired=0
                  AND NOT EXISTS(SELECT 1 FROM operation WHERE prep_id=? OR candidate_id=?
                      OR (action='RETAIN' AND subject_id=? AND candidate_attempt=?))
                  AND NOT EXISTS(SELECT 1 FROM resource_hold WHERE purpose='CANDIDATE' AND holder=?)
                """, r -> true, prep, resource, owner.toString(), current ? "HELD" : "RELEASED",
                responseDigest, prep, candidate, task, item.attempt(), candidate).isEmpty()) {
            return Recovery.UNVERIFIED;
        }
        if (current) return Recovery.CONTINUE;

        // Record a definitive non-commit under the original key. A crash before B cleanup now
        // leaves a discoverable, digest-checked failure for the ordinary receipt path.
        long seq = OperationRepository.accept(joint.key, digest, basis, null, null, null);
        sql().update("""
                UPDATE operation SET candidate_id=?,subject_id=?,candidate_attempt=?,resource_id=?,prep_id=?
                WHERE seq=?""", candidate, task, item.attempt(), resource, prep, seq);
        OperationRepository.finish(seq, Status.FAILED, fail(Code.PERSISTENCE_ERROR).problem());
        return Recovery.RECONCILE;
    }

    /** Only the observation fields and token may change on confirmation. Never persist the prompt in operation. */
    String prepareBasis() {
        Object immutable = command;
        if (command instanceof Adoption item) {
            snapshot = GenerationArchive.encode(item.selected().source());
            immutable = new Object[]{snapshot, item.selected().image(), item.selected().revision(),
                    item.name(), item.sourceNote(), item.changeNote()};
        }
        String prefix = command instanceof Cleanup ? "text-v1:" : "candidate-v1:";
        return prefix + OperationRepository.digest(key.action(), asset, immutable, write.submitted(), write.step());
    }

    Acceptance accept(String prepared) {
        basis = prepared;
        var replay = previous(write, command);
        return new Acceptance(owner, replay.orElse(null), replay.isEmpty());
    }

    private String digest(String immutable) {
        return command instanceof Adoption item
                ? OperationRepository.digest(immutable, write.confirmed(), item.expectedFrame(), item.observedInputs())
                : OperationRepository.digest(immutable, write.confirmed());
    }

    @Override public Optional<Result<Receipt>> previous(Write request, CandidateCommand expected) {
        if (owner != null || !write.equals(request) || !command.equals(expected)) {
            return Optional.of(fail(Code.OPERATION_MISMATCH));
        }
        String digest = digest(basis);
        var existing = OperationRepository.find(key);
        if (existing != null) {
            return Optional.of(existing.digest().equals(digest) ? existing.result() : fail(Code.OPERATION_MISMATCH));
        }
        if (command instanceof Cleanup || stage == null || command instanceof Adoption && associate == null) {
            return Optional.of(fail(Code.STATE_CONFLICT));
        }
        if (write.submitted() != null || command instanceof Incoming item
                && (item.ordinal() != 1 || write.confirmed() != null || write.step() != null)) {
            return Optional.of(fail(Code.INVALID_ARGUMENT));
        }
        String id = candidate.value().toString();
        if (OperationRepository.reserved(key.action(), null, asset, basis) || !sql().query("""
                SELECT 1 FROM operation WHERE candidate_id=? AND
                    (status='UNKNOWN' OR status='OK' AND action IN (?, 'ADOPT', 'CLEAN')) LIMIT 1
                """, r -> true, id, key.action().name()).isEmpty()) return Optional.of(fail(Code.STATE_CONFLICT));
        if (command instanceof Incoming && !sql().query("""
                SELECT 1 FROM operation WHERE action='RETAIN' AND subject_id=? AND candidate_attempt=?
                    AND status IN ('UNKNOWN','OK') LIMIT 1""", r -> true, task.value().toString(), attempt).isEmpty()) {
            return Optional.of(fail(Code.STATE_CONFLICT));
        }
        if (command instanceof Adoption adoption && sql().query("""
                SELECT 1 FROM operation WHERE action='RETAIN' AND status='OK' AND candidate_id=?
                    AND subject_id=? AND candidate_attempt=? AND resource_id=?""", r -> true,
                id, task.value().toString(), attempt, adoption.selected().image().value().toString()).isEmpty()) {
            return Optional.of(fail(Code.STATE_CONFLICT));
        }
        Problem prior = null;
        var evidence = write.confirmed();
        if (evidence != null) {
            var check = OperationRepository.find(new OpKey(key.project(), key.action(), evidence.prior()));
            if (check == null || check.status() != Status.CHECK || !check.basis().equals(basis)
                    || !evidence.equals(check.result().problem().evidence())) {
                return Optional.of(fail(Code.OPERATION_MISMATCH));
            }
            prior = check.result().problem();
        }
        if (command instanceof Adoption item && !AdoptionWriter.observed(item, prior)) {
            return Optional.of(fail(Code.OPERATION_MISMATCH));
        }
        long seq = OperationRepository.accept(key, digest, basis, null, asset, write.step());
        sql().update("UPDATE operation SET candidate_id=?,subject_id=?,candidate_attempt=? WHERE seq=?",
                id, task.value().toString(), attempt, seq);
        Code error = PlanOperations.reserve(seq, write, key.action());
        if (error == null) error = ResourceLedger.reserve(seq, write, command);
        if (error != null) return Optional.of(fail(error)); // commitIf=false also rolls back acceptance.
        owner = new Operation(seq, key, prior);
        return Optional.empty();
    }

    private Result<Receipt> perform(Operation op) {
        if (owner != op) throw new IllegalStateException("Lost candidate ownership");
        return stage.apply(this);
    }

    @Override public Result<Receipt> occupy(Write request, Incoming item) {
        if (owner == null || !write.equals(request) || !command.equals(item)) return fail(Code.OPERATION_MISMATCH);
        if (!ResourceLedger.occupyCandidate(owner.seq(), item)) return fail(Code.STATE_CONFLICT);
        return ok(new Receipt(key, Instant.now(), List.of(), null, List.of(candidate.value()), 0, true, UUID.randomUUID()));
    }

    @Override public Result<Receipt> register(Write request, Adoption item) {
        if (owner == null || !write.equals(request) || !command.equals(item)) return fail(Code.OPERATION_MISMATCH);
        return AdoptionWriter.register(owner, item, snapshot);
    }

    Result<Receipt> link(Result<Receipt> staged) {
        if (!(command instanceof Adoption)) return staged;
        var associated = associate.apply(staged.value());
        return associated.status() == Status.OK ? staged : new Result<>(associated.status(), null, associated.problem());
    }

    void notifyCommitted(EventBus events, Receipt receipt) {
        Ref saved = receipt.versions().isEmpty() ? null : receipt.versions().getFirst().saved();
        try {
            events.publish(new Event(UUID.randomUUID(), write.session(), Topic.CANDIDATE_CHANGED,
                    receipt.recorded(), key, saved, null, task, candidate));
        } catch (RuntimeException ignored) {
            // A listener cannot invalidate a committed result or trigger another adoption.
        }
    }

    // B13: no deletion path. Only previous() may return an already recorded cleanup result.
    @Override public Result<Unit> reserve(Write request, Cleanup item) { return fail(Code.STATE_CONFLICT); }
    @Override public Result<Receipt> finish(Write request, Cleanup item) { return fail(Code.STATE_CONFLICT); }
    @Override public CompletionStage<Result<Unit>> isolate(Session session, OperationId operation) {
        return completedFuture(fail(Code.STATE_CONFLICT));
    }
    @Override public CompletionStage<Result<Unit>> recover(Session session, OperationId operation) {
        return completedFuture(fail(Code.STATE_CONFLICT));
    }

    static List<String> schema() {
        return List.of("ALTER TABLE operation ADD COLUMN candidate_id TEXT",
                "ALTER TABLE operation ADD COLUMN candidate_attempt INTEGER CHECK(candidate_attempt>0)",
                "CREATE INDEX candidate_operation ON operation(candidate_id,status)",
                """
                CREATE UNIQUE INDEX one_image_per_attempt ON operation(subject_id,candidate_attempt)
                WHERE action='RETAIN' AND status IN ('OK','UNKNOWN')""",
                """
                CREATE UNIQUE INDEX candidate_committed ON operation(candidate_id,action)
                WHERE candidate_id IS NOT NULL AND action IN ('RETAIN','ADOPT') AND status='OK'""",
                """
                CREATE TABLE generation_archive(
                    version_id TEXT PRIMARY KEY REFERENCES asset_version(id),
                    snapshot TEXT NOT NULL CHECK(json_valid(snapshot))
                ) STRICT""");
    }

    static void verify() {
        var invalid = sql().query("""
                SELECT 1 FROM asset_version v JOIN asset a ON a.id=v.asset_id
                    LEFT JOIN generation_archive g ON v.id=g.version_id
                WHERE (v.origin='GENERATED')<>(g.version_id IS NOT NULL)
                    OR v.origin='GENERATED' AND (a.kind<>'FRAME'
                      OR v.restored_from IS NOT NULL AND NOT EXISTS (
                        SELECT 1 FROM asset_version prior JOIN generation_archive original ON original.version_id=prior.id
                        WHERE prior.id=v.restored_from AND prior.asset_id=v.asset_id
                          AND prior.version_number<v.version_number AND prior.resource_id=v.resource_id
                          AND original.snapshot=g.snapshot))
                UNION ALL
                SELECT 1 FROM operation o LEFT JOIN op_object result ON result.op=o.seq AND result.ordinal=0
                    LEFT JOIN resource_hold h ON h.holder=o.candidate_id AND h.purpose='CANDIDATE'
                    LEFT JOIN op_binding b ON b.op=o.seq AND b.ordinal=0
                    LEFT JOIN asset_version v ON v.id=b.version_id
                WHERE o.action IN ('RETAIN','ADOPT') AND (
                    o.candidate_id IS NULL OR o.subject_id IS NULL OR o.resource_id IS NULL OR o.candidate_attempt IS NULL
                    OR o.status='OK' AND (result.object_id IS NOT o.candidate_id
                      OR o.action='ADOPT' AND (h.holder IS NOT NULL OR v.origin IS NOT 'GENERATED' OR v.restored_from IS NOT NULL
                        OR v.resource_id IS NOT o.resource_id OR NOT EXISTS(
                            SELECT 1 FROM operation i WHERE i.action='RETAIN' AND i.status='OK'
                                AND i.candidate_id=o.candidate_id AND i.subject_id=o.subject_id
                                AND i.candidate_attempt=o.candidate_attempt AND i.resource_id=o.resource_id))
                      OR o.action='RETAIN' AND (b.op IS NOT NULL OR h.resource_id IS NOT o.resource_id
                        AND NOT EXISTS (SELECT 1 FROM operation a WHERE a.status='OK'
                            AND a.action IN ('ADOPT','CLEAN') AND a.candidate_id=o.candidate_id)))
                    OR o.status='UNKNOWN' AND (o.action='ADOPT' AND h.resource_id IS NOT o.resource_id
                        OR o.action='RETAIN' AND h.holder IS NOT NULL))
                LIMIT 1""", row -> true);
        if (!invalid.isEmpty()) throw new IllegalStateException("Inconsistent candidate protection");
        sql().query("""
                SELECT v.asset_id,v.id,g.snapshot,v.link_rev,v.restored_from,o.candidate_id,o.subject_id,o.candidate_attempt,
                       v.version_number
                FROM generation_archive g JOIN asset_version v ON g.version_id=v.id
                    LEFT JOIN op_binding b ON b.version_id=v.id AND EXISTS (
                        SELECT 1 FROM operation x WHERE x.seq=b.op AND x.action='ADOPT')
                    LEFT JOIN operation o ON o.seq=b.op""", r -> {
            Ref exact = AssetRepository.ref(new AssetId(UUID.fromString(r.getString(1))), r.getString(2));
            var source = GenerationArchive.decode(r.getString(3), LinkRepository.links(exact, 0));
            if (r.getLong(4) != 0 || r.getString(5) == null
                    && (!source.candidate().value().toString().equals(r.getString(6))
                    || !source.task().value().toString().equals(r.getString(7)) || source.attempt() != r.getInt(8)
                    || !validOriginal(source.originalFrame(), exact, r.getLong(9)))) {
                throw new IllegalStateException("Inconsistent generated version");
            }
            return true;
        });
    }

    // A confirmed stale adoption may refer to an older frame than the one it actually replaced.
    private static boolean validOriginal(Ref original, Ref saved, long number) {
        if (original == null) return number == 1;
        return original.asset().equals(saved.asset()) && !sql().query("""
                SELECT 1 FROM asset_version WHERE asset_id=? AND id=? AND version_number<?
                """, row -> true, saved.asset().value().toString(), LinkRepository.id(original), number).isEmpty();
    }
}
