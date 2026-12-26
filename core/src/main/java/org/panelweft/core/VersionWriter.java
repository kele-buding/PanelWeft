package org.panelweft.core;

import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

import static org.panelweft.core.AssetRepository.*;
import static org.panelweft.core.Results.fail;
import static org.panelweft.core.Results.ok;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Called only by the original operation's owner in the business transaction. */
final class VersionWriter {
    private VersionWriter() {}

    static Result<Receipt> save(Operation op, Write write, AssetEdit edit) {
        DraftMark mark = write.submitted();
        if (mark == null || write.step() != null || edit.name().isBlank()
                || !(edit.content() instanceof TextContent text) || !TextSnapshot.accepts(edit.kind(), text)) {
            return fail(Code.INVALID_ARGUMENT);
        }
        Ref base = edit.base();
        AssetId asset = base == null ? null : base.asset();
        if (retiredOrReassigned(mark, asset)) return fail(Code.STATE_CONFLICT);

        Detail prior = null;
        if (base != null) {
            var read = detail(base);
            if (read.value() == null) return fail(read.problem().code());
            prior = read.value();
            if (prior.kind() != edit.kind()) return fail(Code.INVALID_ARGUMENT);
            if (!base.equals(prior.info().current()) || edit.baseLinkRevision() != prior.linkRevision()) {
                return conflict(base, prior.info().current());
            }
        }
        if (!validInputs(edit, prior)) return fail(Code.ILLEGAL_REFERENCE);
        var matches = matches(edit.kind(), edit.name(), asset);
        if (write.confirmed() == null ? !matches.isEmpty() : !op.confirms(matches)) {
            return new Result<>(Status.CHECK, null, new Problem(Code.DUPLICATE_NAME,
                    "请核对同类型的重名资产", "name", UUID.randomUUID(), matches, List.of(),
                    List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID())));
        }

        // Changing only optional notes or the iteration order of the same positions is not a new version.
        boolean unchanged = prior != null && prior.name().equals(edit.name().strip())
                && prior.content().equals(text) && prior.effective().size() == edit.inputs().size()
                && subtract(prior.effective(), edit.inputs()).isEmpty();
        Receipt saved = unchanged ? receipt(op, mark, base, prior.info().versionNumber(), false)
                : append(op, mark, edit, null);
        requireOne(sql().update("""
                INSERT INTO draft_floor(id,through_seq,bound_id,last_op) VALUES(?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET through_seq=excluded.through_seq,
                    bound_id=excluded.bound_id,last_op=excluded.last_op
                WHERE through_seq IS NULL OR through_seq<excluded.through_seq
                """, mark.draft().value().toString(), mark.sequence(),
                saved.versions().getFirst().saved().version().value().toString(), op.seq()));
        return ok(saved);
    }

    private static boolean retiredOrReassigned(DraftMark mark, AssetId asset) {
        return !sql().query("""
                SELECT 1 FROM draft_floor d LEFT JOIN asset_version v ON d.bound_id=v.id
                 WHERE d.id=? AND (d.through_seq>=? OR (d.bound_id IS NOT NULL AND v.asset_id IS NOT ?))
                """, row -> true, mark.draft().value().toString(), mark.sequence(),
                asset == null ? null : asset.value().toString()).isEmpty();
    }

    private static boolean validInputs(AssetEdit edit, Detail prior) {
        if (edit.inputs().isEmpty()) return true;
        if (edit.kind() != Kind.SCRIPT) return false;
        record Position(Use use, String slot) {}
        var positions = new HashSet<Position>();
        var existing = new HashSet<Link>();
        if (prior != null) existing.addAll(prior.effective());
        for (var link : edit.inputs()) {
            if (link.sourceNovel() != null || link.position().isBlank()
                    || !positions.add(new Position(link.use(), link.position()))) return false;
            Kind target = switch (link.use()) {
                case CHARACTER -> Kind.CHARACTER;
                case SCENE -> Kind.SCENE;
                case PROP -> Kind.PROP;
                default -> null;
            };
            // An unchanged, disabled input can still be inspected or removed, but cannot be newly selected.
            if (target == null || !validInput(link.input(), target, existing.contains(link))) return false;
        }
        return true;
    }

    static Result<Receipt> changeVersion(Operation op, Write write, Ref current, Ref target, Long linkRevision) {
        if (!plain(write) || !current.asset().equals(target.asset())
                || (linkRevision != null && linkRevision < 0)) return fail(Code.INVALID_ARGUMENT);
        var origin = detail(current);
        if (origin.value() == null) return fail(origin.problem().code());
        Ref actual = origin.value().info().current();
        if (!actual.equals(current)) return conflict(current, actual);
        var read = detail(target);
        if (read.value() == null) return fail(read.problem().code());
        Detail source = read.value();
        if (linkRevision != null && source.linkRevision() != linkRevision) return conflict(target, target);
        if (!source.info().ability().readable()) return fail(Code.RESOURCE_UNREADABLE);
        boolean changed = !current.equals(target);
        if (changed && linkRevision != null) {
            // Restore always appends and preserves the source note, even if the text happens to match.
            var copy = new AssetEdit(source.kind(), current, origin.value().linkRevision(), source.name(),
                    source.content(), source.effective(), null, source.info().sourceNote(), null);
            return ok(append(op, null, copy, target));
        }
        if (changed) {
            long revision = advance();
            move(current, target, revision);
            history(op, current, target, revision);
        }
        return ok(receipt(op, null, target, source.info().versionNumber(), changed));
    }

    static Result<Receipt> setActive(Operation op, Write write, Ref current, boolean expected,
                                     boolean active, long usageRevision) {
        if (!plain(write) || usageRevision < 0) return fail(Code.INVALID_ARGUMENT);
        var read = detail(current);
        if (read.value() == null) return fail(read.problem().code());
        var info = read.value().info();
        if (!info.current().equals(current)) return conflict(current, info.current());
        if (graphRevision() != usageRevision || summary(current.asset()).value().active() != expected) {
            return fail(Code.STATE_CONFLICT);
        }
        if (expected != active) {
            long revision = advance();
            requireOne(sql().update("""
                    UPDATE asset SET active=?,active_epoch=? WHERE id=? AND current_id=? AND active=?
                    """, active ? 1 : 0, revision, current.asset().value().toString(),
                    current.version().value().toString(), expected ? 1 : 0));
            history(op, current, current, revision);
        }
        return ok(receipt(op, null, current, info.versionNumber(), expected != active));
    }

    private static boolean plain(Write write) {
        return write.submitted() == null && write.step() == null && write.confirmed() == null;
    }

    private static Result<Receipt> conflict(Ref seen, Ref current) {
        return new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                "请核对当前版本及引用修订", "base", UUID.randomUUID(), List.of(),
                List.of(new Change(seen, current)), List.of(), List.of(), null));
    }

    private static Receipt append(Operation op, DraftMark mark, AssetEdit edit, Ref restored) {
        Ref base = edit.base();
        var asset = base == null ? new AssetId(UUID.randomUUID()) : base.asset();
        var saved = new Ref(asset, new VersionId(UUID.randomUUID()));
        String id = asset.value().toString();
        String version = saved.version().value().toString();
        long revision = advance();
        if (base == null) {
            sql().update("INSERT INTO asset(id,kind,current_id,current_epoch,active_epoch) VALUES(?,?,?,?,?)",
                    id, edit.kind().name(), version, revision, revision);
        }
        long max = sql().query("SELECT COALESCE(MAX(version_number),0) FROM asset_version WHERE asset_id=?",
                row -> row.getLong(1), id).getFirst();
        long number = Math.incrementExact(max);
        sql().update("""
                INSERT INTO asset_version(id,asset_id,version_number,name,name_key,origin,saved,
                                          source_note,change_note,restored_from,content)
                VALUES(?,?,?,?,?,?,?,?,?,?,?)
                """, version, id, number, edit.name().strip(), normalize(edit.name()), Origin.MANUAL.name(),
                Instant.now().toString(), edit.sourceNote(), edit.changeNote(),
                restored == null ? null : restored.version().value().toString(),
                TextSnapshot.encode((TextContent) edit.content()));
        int ordinal = 0;
        for (var link : edit.inputs()) {
            sql().update("""
                    INSERT INTO version_link(output_id,revision,ordinal,input_asset_id,input_id,use_kind,position,note)
                    VALUES(?,0,?,?,?,?,?,?)
                    """, version, ordinal++, link.input().asset().value().toString(),
                    link.input().version().value().toString(), link.use().name(), link.position(), link.note());
        }
        if (base != null) move(base, saved, revision);
        history(op, base, saved, revision);
        return receipt(op, mark, saved, number, true);
    }

    private static long advance() {
        requireOne(sql().update("UPDATE project SET data_rev=data_rev+1,graph_rev=graph_rev+1 WHERE singleton=1"));
        return graphRevision();
    }

    private static void move(Ref current, Ref target, long revision) {
        requireOne(sql().update("UPDATE asset SET current_id=?,current_epoch=? WHERE id=? AND current_id=?",
                target.version().value().toString(), revision, current.asset().value().toString(),
                current.version().value().toString()));
    }

    private static void history(Operation op, Ref before, Ref after, long revision) {
        requireOne(sql().update("""
                INSERT INTO asset_history(asset_id,op,before_id,after_id,subject_id,active,graph_rev,at)
                SELECT id,?,?,current_id,current_id,active,?,? FROM asset WHERE id=? AND current_id=?
                """, op.seq(), before == null ? null : before.version().value().toString(), revision,
                Instant.now().toString(), after.asset().value().toString(), after.version().value().toString()));
    }

    private static Receipt receipt(Operation op, DraftMark mark, Ref ref, long number, boolean changed) {
        var binding = new Binding(mark == null ? null : mark.draft(), ref, number);
        return new Receipt(op.key(), Instant.now(), List.of(binding), null, List.of(), 0, changed, UUID.randomUUID());
    }

    private static void requireOne(int updated) {
        if (updated != 1) throw new IllegalStateException("Unexpected asset update count");
    }
}
