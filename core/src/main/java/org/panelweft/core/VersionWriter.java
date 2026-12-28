package org.panelweft.core;

import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import java.time.Instant;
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
        boolean valid = switch (edit.kind()) {
            case CHARACTER, SCENE, PROP, SCRIPT, SHOT -> edit.content() instanceof TextContent text
                    && TextSnapshot.accepts(edit.kind(), text) && (edit.kind() != Kind.SHOT
                    || edit.base() != null && StructureOperations.containsShot(edit.base().asset()));
            case FRAME -> edit.base() != null && edit.content() instanceof ImageContent;
            default -> false;
        };
        if (!valid || write.submitted() == null) return fail(Code.INVALID_ARGUMENT);
        return store(op, write, edit, edit.kind() == Kind.FRAME ? Origin.IMPORTED : Origin.MANUAL);
    }

    static Result<Receipt> importImage(Operation op, Write write, ImportImage image) {
        if (write.submitted() != null) return fail(Code.INVALID_ARGUMENT);
        var edit = new AssetEdit(image.kind(), null, null, image.name(), new ImageContent(image.ready()),
                List.of(), null, image.sourceNote(), image.changeNote());
        return store(op, write, edit, Origin.IMPORTED);
    }

    static Result<Receipt> store(Operation op, Write write, AssetEdit edit, Origin origin) {
        if (edit.name().isBlank()) return fail(Code.INVALID_ARGUMENT);
        DraftMark mark = write.submitted();
        Ref base = edit.base();
        AssetId asset = base == null ? null : base.asset();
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
        var validation = LinkRepository.validate(edit, prior);
        if (validation.status() != Status.OK) return fail(validation.problem().code());
        var matches = matches(edit.kind(), edit.name(), asset);
        if (write.confirmed() == null ? !matches.isEmpty() : !op.confirms(matches)) {
            return new Result<>(Status.CHECK, null, new Problem(Code.DUPLICATE_NAME,
                    "请核对同类型的重名资产", "name", UUID.randomUUID(), matches, List.of(),
                    List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID())));
        }

        // Changing only optional notes or the iteration order of the same positions is not a new version.
        boolean unchanged = prior != null && prior.name().equals(edit.name().strip())
                && prior.content().equals(edit.content()) && prior.effective().size() == edit.inputs().size()
                && subtract(prior.effective(), edit.inputs()).isEmpty();
        Receipt saved = unchanged ? receipt(op, mark, base, prior.info().versionNumber(), false)
                : append(op, mark, edit, origin, null);
        return ok(maybeAdvanceShots(edit.kind(), saved));
    }

    static boolean validInputs(AssetEdit edit, Detail prior) {
        return LinkRepository.valid(edit, prior);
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
            return ok(maybeAdvanceShots(source.kind(), append(op, null, copy, source.info().origin(), target)));
        }
        if (changed) {
            long revision = advance();
            move(current, target, revision);
            history(op, current, target, revision);
        }
        return ok(maybeAdvanceShots(source.kind(), receipt(op, null, target, source.info().versionNumber(), changed)));
    }

    private static Receipt maybeAdvanceShots(Kind kind, Receipt saved) {
        if (kind != Kind.SHOT || !saved.changed()
                || !StructureOperations.containsShot(saved.versions().getFirst().saved().asset())) return saved;
        return withOrder(saved, StructureOperations.advanceOrder(OrderKind.SHOTS));
    }

    static Receipt withOrder(Receipt saved, long revision) {
        return new Receipt(saved.key(), saved.recorded(), saved.versions(), revision, saved.objects(),
                saved.affected(), saved.changed(), saved.diagnostic());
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

    static Result<Receipt> conflict(Ref seen, Ref current) {
        return new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                "请核对当前版本及引用修订", "base", UUID.randomUUID(), List.of(),
                List.of(new Change(seen, current)), List.of(), List.of(), null));
    }

    private static Receipt append(Operation op, DraftMark mark, AssetEdit edit, Origin origin, Ref restored) {
        var binding = appendMember(op, mark == null ? null : mark.draft(), edit, origin, advance(), restored);
        return new Receipt(op.key(), Instant.now(), List.of(binding), null, List.of(), 0, true, UUID.randomUUID());
    }

    static Binding appendMember(Operation op, DraftId local, AssetEdit edit, Origin origin, long revision) {
        return appendMember(op, local, edit, origin, revision, null);
    }

    private static Binding appendMember(Operation op, DraftId local, AssetEdit edit, Origin origin,
                                        long revision, Ref restored) {
        Ref base = edit.base();
        Ref saved = op.allocate(local, base);
        String id = saved.asset().value().toString();
        String version = saved.version().value().toString();
        if (base == null) {
            sql().update("INSERT INTO asset(id,kind,current_id,current_epoch,active_epoch) VALUES(?,?,?,?,?)",
                    id, edit.kind().name(), version, revision, revision);
        }
        long max = sql().query("SELECT COALESCE(MAX(version_number),0) FROM asset_version WHERE asset_id=?",
                row -> row.getLong(1), id).getFirst();
        long number = Math.incrementExact(max);
        sql().update("""
                INSERT INTO asset_version(id,asset_id,version_number,name,name_key,origin,saved,
                                          source_note,change_note,restored_from,content,resource_id)
                VALUES(?,?,?,?,?,?,?,?,?,?,?,?)
                """, version, id, number, edit.name().strip(), normalize(edit.name()), origin.name(),
                Instant.now().toString(), note(edit.sourceNote()), note(edit.changeNote()),
                restored == null ? null : restored.version().value().toString(),
                VersionContent.encode(edit.content()),
                edit.content() instanceof ImageContent image ? image.resource().value().toString() : null);
        LinkRepository.insert(saved, 0, edit.inputs());
        if (restored != null && origin == Origin.GENERATED) GenerationArchive.copy(restored, saved);
        if (restored != null && edit.kind() == Kind.NOVEL) StructureOperations.copyChapters(restored, saved);
        if (base != null) move(base, saved, revision);
        history(op, base, saved, revision);
        return new Binding(local, saved, number);
    }

    private static String note(String text) {
        return text == null || text.isBlank() ? null : text;
    }

    static long advance() {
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
