package org.panelweft.testing;

import org.panelweft.api.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;

import static org.panelweft.testing.FixtureState.*;

final class FixtureAssets implements AssetQueryService, AssetCommandService, DraftService {
    private static final Set<Kind> TEXT_KINDS = Set.of(
            Kind.CHARACTER, Kind.PROP, Kind.SCENE, Kind.SCRIPT, Kind.SHOT);
    private final FixtureState state;
    private final ImageServices images;

    FixtureAssets(FixtureState state, ImageServices images) {
        this.state = state;
        this.images = images;
    }

    @Override
    public CompletionStage<Result<Batch<Summary>>> search(Window window, Filter filter) {
        if (!state.session.equals(window.query().session())) return done(fail(Code.SESSION_INVALID));
        Injection fault = state.take("AssetQueryService.search");
        if (fault == Injection.READ_FAILURE) return done(fail(Code.PERSISTENCE_ERROR));
        String key = filter.fragment() == null ? "" : normal(filter.fragment());
        List<Summary> items = fault == Injection.EMPTY ? List.of() : state.current.values().stream()
                .map(state.versions::get)
                .filter(d -> filter.kind() == null || filter.kind() == d.kind())
                .filter(d -> normal(d.name()).contains(key))
                .map(this::summaryOf)
                .sorted(Comparator.comparing((Summary s) -> normal(s.name()))
                        .thenComparing(s -> s.id().value()))
                .toList();
        Result<Batch<Summary>> snapshot = state.page(window, state.revision, items);
        return fault == Injection.HOLD
                ? state.defer(window.query().request(), () -> snapshot) : done(snapshot);
    }

    private static String normal(String value) {
        return value.strip().toLowerCase(Locale.ROOT);
    }

    private Summary summaryOf(Detail detail) {
        VersionInfo info = versionOf(detail);
        // The fixture only appends; switch/restore and physical deletion are outside its scope.
        return new Summary(info.ref().asset(), detail.kind(), detail.name(), true, info.ref(),
                info.versionNumber(), info.versionNumber(), info.content(), info.ability(), Set.of());
    }

    @Override
    public CompletionStage<Result<Summary>> summary(Query query, AssetId asset) {
        if (!state.session.equals(query.session())) return done(fail(Code.SESSION_INVALID));
        Ref current = state.current.get(asset);
        return done(current == null ? fail(Code.ASSET_MISSING) : ok(summaryOf(state.versions.get(current))));
    }

    private VersionInfo versionOf(Detail detail) {
        VersionInfo old = detail.info();
        Ref current = state.current.get(old.ref().asset());
        boolean missing = detail.content() instanceof ImageContent image && images.missing(image.resource());
        if (current.equals(old.ref()) && !missing) return old;
        boolean used = current.equals(old.ref()) || state.current.values().stream().map(state.versions::get)
                .flatMap(d -> d.effective().stream()).anyMatch(link -> link.input().equals(old.ref()));
        return new VersionInfo(old.ref(), old.versionNumber(), current,
                state.versions.get(current).info().versionNumber(), used, old.origin(), old.saved(),
                old.sourceNote(), old.changeNote(), old.restoredFrom(),
                missing ? Access.MISSING : old.content(), missing ? new Ability(false, true, false) : old.ability());
    }

    @Override
    public CompletionStage<Result<Detail>> detail(Query query, Ref exact) {
        if (!state.session.equals(query.session())) return done(fail(Code.SESSION_INVALID));
        if (!state.current.containsKey(exact.asset())) return done(fail(Code.ASSET_MISSING));
        Detail d = state.versions.get(exact);
        if (d == null) return done(fail(Code.VERSION_MISSING));
        return done(ok(new Detail(versionOf(d), d.kind(), d.name(), d.content(), d.original(),
                d.effective(), d.corrections(), d.generation(), d.linkRevision())));
    }

    @Override
    public CompletionStage<Result<Batch<VersionInfo>>> versions(Window window, AssetId asset, Purpose purpose) {
        if (!state.session.equals(window.query().session())) return done(fail(Code.SESSION_INVALID));
        if (!state.current.containsKey(asset)) return done(fail(Code.ASSET_MISSING));
        var rows = state.versions.values().stream().filter(d -> d.info().ref().asset().equals(asset))
                .map(this::versionOf).sorted(Comparator.comparingLong(VersionInfo::versionNumber).reversed())
                .toList();
        return done(state.page(window, state.revision, rows));
    }

    @Override
    public CompletionStage<Result<ExportSnapshot>> freezeExport(Query query, PageRange range) {
        throw unsupported("AssetQueryService.freezeExport");
    }

    @Override
    public CompletionStage<Result<Receipt>> save(Write write, AssetEdit edit) {
        return state.write(write, Action.SAVE_ASSET, edit, () -> saveText(write, edit));
    }

    private Result<Receipt> saveText(Write write, AssetEdit edit) {
        if (!(edit.content() instanceof TextContent text) || !TEXT_KINDS.contains(edit.kind())) {
            throw unsupported("AssetCommandService.save supports text assets only");
        }
        if (edit.name().isBlank() || edit.kind() == Kind.SHOT && edit.base() == null
                || edit.kind() == Kind.SCRIPT && text.text().isBlank() && text.action().isBlank()
                && text.dialogue().isBlank()) return fail(Code.INVALID_ARGUMENT);
        Ref base = edit.base();
        DraftMark submitted = write.submitted();
        if (submitted == null) return fail(Code.INVALID_ARGUMENT);
        if (submitted.sequence() <= state.retired.getOrDefault(submitted.draft(), -1L)) {
            return fail(Code.STATE_CONFLICT);
        }
        Draft pending = state.drafts.get(submitted.draft());
        // A later autosave may already exist. Only the same sequence freezes the same content.
        if (pending != null && (pending.head().kind() != edit.kind()
                || !Objects.equals(pending.head().base(), base)
                || pending.head().sequence() == submitted.sequence() && !pending.edit().equals(edit))) {
            return fail(Code.STATE_CONFLICT);
        }
        AssetId asset = base == null ? null : base.asset();
        Detail original = state.versions.get(base);
        if (base != null) {
            if (!state.current.containsKey(asset)) return fail(Code.ASSET_MISSING);
            if (original == null) return fail(Code.VERSION_MISSING);
            if (original.kind() != edit.kind()) return fail(Code.INVALID_ARGUMENT);
            Ref current = state.current.get(asset);
            if (!base.equals(current) || original.linkRevision() != edit.baseLinkRevision()) {
                return new Result<>(Status.CHECK, null, new Problem(Code.VERSION_CONFLICT,
                        "请核对当前版本", "base", UUID.randomUUID(), List.of(),
                        List.of(new Change(base, current)), List.of(), List.of(), null));
            }
        }
        boolean hasScript = false;
        for (Link link : edit.inputs()) {
            Detail input = state.versions.get(link.input());
            if (input == null || link.input().asset().equals(asset)
                    || !accepts(edit.kind(), link, input.kind())) {
                return fail(Code.ILLEGAL_REFERENCE);
            }
            if (link.use() == Use.SCRIPT) {
                if (hasScript) return fail(Code.ILLEGAL_REFERENCE);
                hasScript = true;
            }
            if (input.content() instanceof ImageContent image && images.missing(image.resource())) {
                return fail(Code.RESOURCE_UNREADABLE);
            }
        }
        var conflict = state.checkName(write, Action.SAVE_ASSET, edit, edit.kind(), asset, edit.name());
        if (conflict.isPresent()) return conflict.get();
        if (original != null && original.name().equals(edit.name().strip())
                && original.content().equals(text) && original.effective().equals(edit.inputs())) {
            return ok(state.binding(write, Action.SAVE_ASSET, base, List.of(), false));
        }
        return ok(state.register(write, Action.SAVE_ASSET, asset, edit.kind(), edit.name(), text,
                edit.inputs(), Origin.MANUAL, edit.sourceNote(), edit.changeNote(), null, List.of()));
    }

    private static boolean accepts(Kind owner, Link link, Kind input) {
        if ((link.sourceNovel() != null) != (input == Kind.CHAPTER)) return false;
        return switch (link.use()) {
            case REFERENCE_IMAGE -> input == Kind.IMAGE
                    && (owner == Kind.CHARACTER || owner == Kind.SCENE || owner == Kind.PROP);
            case SCRIPT -> owner == Kind.SHOT && input == Kind.SCRIPT;
            case CHARACTER -> owner == Kind.SHOT && input == Kind.CHARACTER;
            case SCENE -> owner == Kind.SHOT && input == Kind.SCENE;
            case PROP -> owner == Kind.SHOT && input == Kind.PROP;
            case MATERIAL -> owner == Kind.SHOT && input == Kind.IMAGE;
            case PANEL -> false;
            case SOURCE -> {
                if (owner != Kind.SCRIPT || input != Kind.NOVEL && input != Kind.CHAPTER) yield false;
                throw unsupported("AssetCommandService.save novel and chapter sources");
            }
        };
    }

    @Override
    public CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return images.importImage(write, image);
    }

    @Override
    public CompletionStage<Result<Receipt>> savePage(Write write, PageEdit page) {
        throw unsupported("AssetCommandService.savePage");
    }

    @Override
    public CompletionStage<Result<Receipt>> replaceSlots(Write write, Swap change) {
        throw unsupported("AssetCommandService.replaceSlots");
    }

    @Override
    public CompletionStage<Result<Lookup>> receipt(Query query, OpKey original) {
        return done(state.lookup(query, original));
    }

    @Override
    public CompletionStage<Result<Batch<DraftHead>>> list(Window window, AssetId asset) {
        var items = state.drafts.values().stream().map(Draft::head)
                .filter(head -> asset == null || head.base() != null && asset.equals(head.base().asset()))
                .sorted(Comparator.comparing(DraftHead::savedAt).reversed().thenComparing(h -> h.id().value()))
                .toList();
        return done(state.page(window, state.draftRevision, items));
    }

    @Override
    public CompletionStage<Result<Optional<Draft>>> read(Query query, DraftId id) {
        if (!state.session.equals(query.session())) return done(fail(Code.SESSION_INVALID));
        return done(ok(Optional.ofNullable(state.drafts.get(id))));
    }

    @Override
    public CompletionStage<Result<DraftHead>> put(Session session, DraftMark mark, Edit edit) {
        if (!(edit instanceof AssetEdit asset) || !(asset.content() instanceof TextContent)
                || !TEXT_KINDS.contains(asset.kind())) {
            throw unsupported("DraftService.put supports text assets only");
        }
        if (state.take("DraftService.put") == Injection.HOLD) {
            // An intervening save may rebind this draft. Do not persist an unverified old base.
            Long before = state.retired.get(mark.draft());
            return state.defer(mark.draft().value(), () ->
                    Objects.equals(before, state.retired.get(mark.draft()))
                            ? putDraft(session, mark, asset) : fail(Code.STATE_CONFLICT));
        }
        return done(putDraft(session, mark, asset));
    }

    private Result<DraftHead> putDraft(Session session, DraftMark mark, AssetEdit asset) {
        if (!state.session.equals(session)) return fail(Code.SESSION_INVALID);
        if (mark.sequence() <= state.retired.getOrDefault(mark.draft(), -1L)) return fail(Code.STATE_CONFLICT);
        Draft old = state.drafts.get(mark.draft());
        if (old != null) {
            if (old.head().sequence() == mark.sequence() && old.edit().equals(asset)) return ok(old.head());
            if (old.head().sequence() >= mark.sequence() || old.head().kind() != asset.kind()
                    || !Objects.equals(old.head().base(), asset.base())) return fail(Code.STATE_CONFLICT);
        }
        if (asset.base() != null && !state.versions.containsKey(asset.base())) return fail(Code.VERSION_MISSING);
        var head = new DraftHead(mark.draft(), mark.sequence(), asset.kind(), asset.base(), Instant.now());
        state.drafts.put(mark.draft(), new Draft(head, asset));
        state.draftRevision++;
        return ok(head);
    }

    @Override
    public CompletionStage<Result<Unit>> discard(Session session, DraftMark through) {
        if (!state.session.equals(session)) return done(fail(Code.SESSION_INVALID));
        state.retire(through);
        return done(ok(Unit.DONE));
    }
}
