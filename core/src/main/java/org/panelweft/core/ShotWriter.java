package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.AssetRepository.*;
import static org.panelweft.core.Results.fail;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Validate the complete project order before allocating any member or moving any pointer. */
final class ShotWriter {
    private ShotWriter() {}

    static Result<Receipt> save(Operation op, Write write, ShotOrder edit) {
        Order current = StructureOperations.order(OrderKind.SHOTS);
        if (edit.revision() != current.revision() || !validSelection(edit, current)) {
            return fail(Code.STRUCTURE_CONFLICT);
        }
        var remaining = new HashMap<AssetId, Ref>();
        for (Ref currentRef : sql().query("""
                SELECT a.id,a.current_id FROM order_member m JOIN asset a ON a.id=m.asset_id
                WHERE m.kind='SHOTS'""", r -> LinkRepository.ref(r.getString(1), r.getString(2)))) {
            remaining.put(currentRef.asset(), currentRef);
        }
        var changed = new HashSet<DraftId>();
        var locals = new HashSet<DraftId>();
        var names = new StructureOperations.Names();
        for (var member : edit.members()) {
            if (!locals.add(member.local())) return fail(Code.STRUCTURE_CONFLICT);
            var base = member.base();
            Detail previous = null;
            if (base != null) {
                if (!base.equals(remaining.remove(base.asset()))) return fail(Code.STRUCTURE_CONFLICT);
                if (member.edit() != null) previous = detail(base).value();
            }
            if (member.copiedFrom() != null && (base != null || !validInput(member.copiedFrom(), Kind.SHOT, true))) {
                return fail(Code.ILLEGAL_REFERENCE);
            }
            var data = member.edit();
            if (data == null) continue;
            if (data.name().isBlank() || !(data.content() instanceof TextContent)) return fail(Code.INVALID_ARGUMENT);
            if (previous != null && data.baseLinkRevision() != previous.linkRevision()) {
                return VersionWriter.conflict(base, previous.info().current());
            }
            var checked = LinkRepository.validate(data, previous);
            if (checked.status() != Status.OK) return fail(checked.problem().code());
            if (previous == null || !previous.name().equals(data.name().strip())
                    || !previous.content().equals(data.content()) || previous.effective().size() != data.inputs().size()
                    || !subtract(previous.effective(), data.inputs()).isEmpty()) {
                changed.add(member.local());
                names.add(Kind.SHOT, data.name(), base);
            }
        }
        long graph = graphRevision();
        for (var removal : edit.removed()) {
            if (removal.usageRevision() != graph || remaining.remove(removal.asset()) == null) {
                return fail(Code.STRUCTURE_CONFLICT);
            }
        }
        if (!remaining.isEmpty()) return fail(Code.STRUCTURE_CONFLICT);
        var check = names.check(op, write);
        if (check.isPresent()) return check.get();

        long revision = changed.isEmpty() ? graph : VersionWriter.advance();
        var ids = new ArrayList<AssetId>();
        var bindings = new ArrayList<Binding>();
        for (var member : edit.members()) {
            Ref ref = member.base();
            if (changed.contains(member.local())) {
                var binding = VersionWriter.appendMember(op, member.local(), member.edit(), Origin.MANUAL, revision);
                bindings.add(binding);
                ref = binding.saved();
            }
            ids.add(ref.asset());
        }
        long next = current.revision();
        if (!current.members().equals(ids)) next = StructureOperations.replaceOrder(OrderKind.SHOTS, ids);
        else if (!bindings.isEmpty()) next = StructureOperations.advanceOrder(OrderKind.SHOTS);
        return StructureOperations.saved(op, bindings, next, next != current.revision());
    }

    private static boolean validSelection(ShotOrder edit, Order current) {
        Ref script = edit.filterScript();
        if (script == null) return true;
        if (edit.members().size() != current.members().size() || !validInput(script, Kind.SCRIPT, true)) return false;

        var selected = new HashSet<>(sql().query("""
                SELECT a.id FROM asset a JOIN asset_version v ON v.id=a.current_id
                  JOIN version_link l ON l.output_id=v.id AND l.revision=v.link_rev
                 WHERE a.kind='SHOT' AND l.use_kind='SCRIPT' AND l.input_asset_id=? AND l.input_id=?
                """, row -> new AssetId(UUID.fromString(row.getString(1))),
                script.asset().value().toString(), script.version().value().toString()));
        for (int i = 0; i < current.members().size(); i++) {
            var member = edit.members().get(i);
            if (member.base() == null || member.copiedFrom() != null || member.edit() != null) return false;
            AssetId original = current.members().get(i);
            if (!selected.contains(original) && !original.equals(member.base().asset())) return false;
        }
        return true;
    }
}
