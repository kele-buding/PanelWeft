package org.panelweft.core;

import java.util.*;
import org.panelweft.api.*;
import org.panelweft.core.WriteCoordinator.Operation;

import static org.panelweft.core.GraphSnapshot.*;

/** Build one candidate graph for the whole command, including every member of a batch. */
final class GraphProjection {
    private final GraphSnapshot before;
    private final long revision;
    private final Map<AssetId, Asset> assets;
    private final Map<Ref, Version> versions;
    private final Map<Ref, List<Arc>> links;
    private final Map<AssetId, Long> maximum = new HashMap<>();

    GraphProjection(GraphSnapshot before) {
        this.before = before;
        revision = Math.incrementExact(before.revision);
        assets = new HashMap<>(before.assets);
        versions = new HashMap<>(before.versions);
        links = new HashMap<>(before.out);
        versions.forEach((id, version) -> maximum.merge(id.asset(), version.number(), Math::max));
    }

    /** Batch no-op members must retain both their version and their current epoch. */
    static Set<DraftId> reused(Object intent) {
        var reused = new HashSet<DraftId>();
        if (intent instanceof NovelEdit novel) {
            for (var member : novel.chapters()) {
                if (member.base() == null) continue;
                var previous = AssetRepository.detail(member.base()).value();
                if (previous != null && previous.name().equals(member.title().strip())
                        && previous.content() instanceof TextContent text && text.text().equals(member.body())) {
                    reused.add(member.local());
                }
            }
        } else if (intent instanceof ShotOrder order) {
            for (var member : order.members()) {
                var edit = member.edit();
                if (edit == null || member.base() == null) continue;
                var prior = AssetRepository.detail(member.base()).value();
                if (prior != null && prior.name().equals(edit.name().strip()) && prior.content().equals(edit.content())
                        && prior.effective().size() == edit.inputs().size()
                        && AssetRepository.subtract(prior.effective(), edit.inputs()).isEmpty()) {
                    reused.add(member.local());
                }
            }
        }
        return reused;
    }

    GraphSnapshot project(Operation op, Write write, Object intent, Set<DraftId> reused) {
        var local = write.submitted() == null ? null : write.submitted().draft();
        switch (intent) {
            case AssetEdit edit -> append(op, local, edit.kind(), edit.base(), edit.inputs(),
                    edit.content() instanceof ImageContent image ? image.resource() : null);
            case NovelEdit novel -> {
                append(op, local, Kind.NOVEL, novel.base(), List.of(), null);
                for (var member : novel.chapters()) {
                    if (!reused.contains(member.local())) {
                        append(op, member.local(), Kind.CHAPTER, member.base(), List.of(), null);
                    }
                }
            }
            case ShotOrder order -> {
                for (var member : order.members()) {
                    if (member.edit() != null && !reused.contains(member.local())) {
                        append(op, member.local(), Kind.SHOT, member.base(), member.edit().inputs(), null);
                    }
                }
            }
            case Adoption item -> append(op, null, Kind.FRAME, item.expectedFrame(),
                    item.selected().source().inputs(), item.selected().image());
            case PageEdit page -> append(op, local, Kind.PAGE, page.base(), LinkRepository.panels(page.layout()), null);
            case Swap swap -> {
                var panels = new ArrayList<Link>();
                for (var arc : before.edges(swap.page(), Direction.INPUTS)) {
                    var entry = arc.link();
                    for (var change : swap.selected()) {
                        if (entry.position().equals(change.position().name())) {
                            entry = new Link(change.replacement(), Use.PANEL, entry.position(), null, null, null);
                        }
                    }
                    panels.add(entry);
                }
                append(op, local, Kind.PAGE, swap.page(), panels, null);
            }
            case List<?> list -> change(op, list);
            default -> throw new IllegalArgumentException("Unexpected graph action");
        }
        return build();
    }

    @SuppressWarnings("unchecked") // The action and immutable intent list are paired by the command service.
    private void change(Operation op, List<?> intent) {
        Ref ref = (Ref) intent.getFirst();
        var asset = before.assets.get(ref.asset());
        if (asset == null || !before.versions.containsKey(ref)) return; // Validated by the writer.
        switch (op.key().action()) {
            case CORRECT -> {
                var old = versions.get(ref);
                long next = Math.incrementExact(old.linkRevision());
                versions.put(ref, new Version(ref, old.number(), next, old.content(), old.contentRound(),
                        old.resource(), old.image(), old.failureRound()));
                replace(ref, next, (List<Link>) intent.get(2));
            }
            case SWITCH_VERSION -> assets.put(ref.asset(), new Asset(asset.kind(), (Ref) intent.get(1),
                    asset.active(), revision, asset.activeEpoch()));
            case RESTORE_VERSION -> {
                Ref source = (Ref) intent.get(1);
                var stored = before.versions.get(source);
                if (stored != null) append(op, null, asset.kind(), ref,
                        before.edges(source, Direction.INPUTS).stream().map(Arc::link).toList(), stored.resource());
            }
            case SET_ACTIVE -> assets.put(ref.asset(), new Asset(asset.kind(), ref, (boolean) intent.get(2),
                    asset.currentEpoch(), revision));
            default -> throw new IllegalArgumentException("Unexpected graph action");
        }
    }

    private void append(Operation op, DraftId local, Kind kind, Ref base, List<Link> inputs, ResourceId image) {
        var ref = op.allocate(local, base);
        var prior = before.assets.get(ref.asset());
        assets.put(ref.asset(), new Asset(kind, ref, prior == null || prior.active(), revision,
                prior == null ? revision : prior.activeEpoch()));
        versions.put(ref, new Version(ref, maximum.getOrDefault(ref.asset(), 0L) + 1, 0,
                Access.AVAILABLE, 0, image, Access.AVAILABLE, 0));
        replace(ref, 0, inputs);
    }

    private void replace(Ref ref, long revision, List<Link> inputs) {
        var edges = new ArrayList<Arc>();
        for (var input : inputs) edges.add(new Arc(ref, revision, edges.size(), input));
        links.put(ref, edges);
    }

    GraphSnapshot resource(ResourceId resource, Access observed) {
        versions.replaceAll((id, old) -> {
            if (!resource.equals(old.resource())) return old;
            boolean first = !broken(old.image()) && broken(observed);
            return new Version(id, old.number(), old.linkRevision(), old.content(), old.contentRound(),
                    resource, observed, old.failureRound() + (first ? 1 : 0));
        });
        return build();
    }

    GraphSnapshot content(Ref ref, Access observed) {
        var old = versions.get(ref);
        boolean first = !broken(old.content()) && broken(observed);
        versions.put(ref, new Version(ref, old.number(), old.linkRevision(), observed,
                old.contentRound() + (first ? 1 : 0), old.resource(), old.image(), old.failureRound()));
        return build();
    }

    private GraphSnapshot build() {
        return new GraphSnapshot(revision, before.dataRevision + 1, assets, versions, links);
    }
}
