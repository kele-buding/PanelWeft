package org.panelweft.core;

import java.time.Instant;
import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.Results.*;
import static org.panelweft.persistence.SqliteProjectStorage.sql;

/** Validate user observations separately from the immutable inputs that actually produced the image. */
final class AdoptionWriter {
    private AdoptionWriter() {}

    static boolean observed(Adoption adoption, Problem prior) {
        var source = adoption.selected().source();
        Map<AssetId, Ref> confirmed = new HashMap<>();
        if (prior != null) {
            for (var change : prior.differences()) {
                if (change.current() == null) return false;
                confirmed.put(change.seen().asset(), change.current());
            }
        }
        var original = source.originalFrame();
        Ref target = original == null ? null : confirmed.getOrDefault(original.asset(), original);
        if (!Objects.equals(target, adoption.expectedFrame())) return false;
        var expected = source.inputs().stream().map(Link::input)
                .map(ref -> confirmed.getOrDefault(ref.asset(), ref)).toList();
        return expected.equals(adoption.observedInputs());
    }

    static Result<Receipt> register(Operation op, Adoption adoption, String snapshot) {
        var selected = adoption.selected();
        var source = selected.source();
        if (!GenerationArchive.valid(source)) return fail(Code.INVALID_ARGUMENT);
        if (!ResourceLedger.candidateHeld(selected.image(), source.candidate())) return fail(Code.STATE_CONFLICT);
        var image = ResourceLedger.find(selected.image());
        if (image == null || image.info().access() != Access.AVAILABLE) return fail(Code.RESOURCE_UNREADABLE);

        Ref original = source.originalFrame();
        if (original != null && !AssetRepository.validInput(original, Kind.FRAME, false)) {
            return fail(Code.ILLEGAL_REFERENCE);
        }
        var validation = LinkRepository.validate(Kind.FRAME, original, source.inputs(), List.of());
        if (validation.status() != Status.OK) return fail(validation.problem().code());
        var differences = new LinkedHashSet<Change>();
        boolean changed = false;
        for (int i = 0; i < source.inputs().size(); i++) {
            changed |= compare(source.inputs().get(i).input(), adoption.observedInputs().get(i), differences);
        }
        if (original != null) changed |= compare(original, adoption.expectedFrame(), differences);
        var matches = AssetRepository.matches(Kind.FRAME, adoption.name(), original == null ? null : original.asset());
        if (changed || (op.prior() == null ? !matches.isEmpty() : !op.confirms(matches))) {
            return new Result<>(Status.CHECK, null, new Problem(changed ? Code.VERSION_CONFLICT : Code.DUPLICATE_NAME,
                    "请核对生成输入、目标画格及同名项，继续采纳将保留生成时的实际依据", "adoption",
                    UUID.randomUUID(), matches, List.copyOf(differences), List.of(), List.of(),
                    new Evidence(op.key().id(), UUID.randomUUID())));
        }

        Ref base = adoption.expectedFrame();
        Long revision = base == null ? null : sql().query(
                "SELECT link_rev FROM asset_version WHERE id=?", r -> r.getLong(1), LinkRepository.id(base)).getFirst();
        var edit = new AssetEdit(Kind.FRAME, base, revision,
                adoption.name(), new ImageContent(selected.image()), source.inputs(), null,
                adoption.sourceNote(), adoption.changeNote());
        var binding = VersionWriter.appendMember(op, null, edit, Origin.GENERATED, VersionWriter.advance());
        GenerationArchive.save(binding.saved(), snapshot);
        if (!ResourceLedger.handoffCandidate(selected.image(), source.candidate(), binding.saved())) {
            return fail(Code.STATE_CONFLICT);
        }
        return ok(new Receipt(op.key(), Instant.now(), List.of(binding), null, List.of(source.candidate().value()),
                0, true, UUID.randomUUID()));
    }

    /** Include still-stale inputs on every new CHECK, even if only the target changed again. */
    private static boolean compare(Ref original, Ref observed, Set<Change> differences) {
        Ref current = AssetRepository.summary(original.asset()).value().current();
        if (!original.equals(current)) differences.add(new Change(original, current));
        else if (!observed.equals(current)) differences.add(new Change(observed, current));
        return !observed.equals(current);
    }
}
