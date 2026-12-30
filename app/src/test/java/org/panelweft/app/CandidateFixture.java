package org.panelweft.app;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.panelweft.api.*;
import org.panelweft.generation.spi.CandidateParticipant;
import org.panelweft.persistence.Migration;

import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** A controlled B participant. Only the fake provider input is in memory. All mutations use SQLite. */
final class CandidateFixture implements CandidateParticipant {
    private final Map<CandidateId, CandidateView> expected = new ConcurrentHashMap<>();
    volatile boolean rejectAttach;
    volatile boolean rejectLink;
    volatile boolean uncertain;
    volatile boolean cancelled;

    static List<Migration> migrations() {
        return List.of(new Migration("generation", 1, List.of("""
                CREATE TABLE test_candidate(
                    candidate TEXT PRIMARY KEY, task TEXT NOT NULL, attempt INTEGER NOT NULL,
                    image TEXT NOT NULL, revision INTEGER NOT NULL, version TEXT UNIQUE,
                    UNIQUE(task,attempt)
                ) STRICT""")));
    }

    void expect(CandidateView view) {
        expected.put(view.source().candidate(), view);
    }

    @Override public Result<Unit> attach(Write write, Incoming item) {
        var selected = expected.get(item.candidate());
        if (cancelled || selected == null || !selected.image().equals(item.image())
                || !selected.source().task().equals(item.task()) || selected.source().attempt() != item.attempt()
                || item.ordinal() != 1) return fail(Code.STATE_CONFLICT);
        int inserted = sql().update("""
                INSERT INTO test_candidate(candidate,task,attempt,image,revision)
                VALUES(?,?,?,?,?) ON CONFLICT DO NOTHING""",
                item.candidate().value().toString(), item.task().value().toString(), item.attempt(),
                item.image().value().toString(), selected.revision());
        if (rejectAttach) return fail(Code.PERSISTENCE_ERROR);
        return inserted == 1 ? ok(Unit.DONE) : fail(Code.STATE_CONFLICT);
    }

    @Override public Result<Unit> lock(Write write, CandidateCommand command) {
        if (uncertain) return fail(Code.PENDING);
        if (cancelled || !(command instanceof Adoption item)) return fail(Code.STATE_CONFLICT);
        var selected = item.selected();
        var source = selected.source();
        if (!selected.equals(expected.get(source.candidate()))) return fail(Code.STATE_CONFLICT);
        var rows = sql().query("""
                SELECT 1 FROM test_candidate WHERE candidate=? AND task=? AND attempt=?
                    AND image=? AND revision=? AND version IS NULL""", r -> true,
                source.candidate().value().toString(), source.task().value().toString(),
                source.attempt(), selected.image().value().toString(), selected.revision());
        return rows.isEmpty() ? fail(Code.STATE_CONFLICT) : ok(Unit.DONE);
    }

    @Override public Result<Unit> link(Write write, CandidateId candidate, Ref frame) {
        int changed = sql().update("UPDATE test_candidate SET version=? WHERE candidate=? AND version IS NULL",
                frame.version().value().toString(), candidate.value().toString());
        if (rejectLink) return fail(Code.PERSISTENCE_ERROR);
        return changed == 1 ? ok(Unit.DONE) : fail(Code.STATE_CONFLICT);
    }

    @Override public Result<Unit> markCleaned(Write write, Cleanup item) {
        throw new AssertionError("Cleanup must stay disabled");
    }
}
