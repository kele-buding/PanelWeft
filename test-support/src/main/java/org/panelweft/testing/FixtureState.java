package org.panelweft.testing;

import org.panelweft.api.*;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/** One test project. Operations run deterministically on the test thread. */
final class FixtureState {
    private static final Ability AVAILABLE = new Ability(true, true, true);
    final Map<Ref, Detail> versions = new LinkedHashMap<>();
    final Map<AssetId, Ref> current = new LinkedHashMap<>();
    final Map<DraftId, Draft> drafts = new HashMap<>();
    final Map<DraftId, Long> retired = new HashMap<>();
    final FixtureRuntime runtime = new FixtureRuntime(this);
    private final Map<String, Queue<Injection>> injections = new HashMap<>();
    private final Map<UUID, Runnable> delayed = new HashMap<>();
    private final Map<OpKey, Operation> operations = new LinkedHashMap<>();
    Session session;
    long revision;
    long draftRevision;

    // Request equality deliberately excludes SessionId, so a recovered client can replay.
    private record Intent(Object command, DraftMark draft, Evidence evidence) {}
    private record Operation(Intent intent, Instant time, Result<Receipt> result, boolean delivered) {}

    Session reset() {
        versions.clear();
        current.clear();
        drafts.clear();
        retired.clear();
        operations.clear();
        revision = 0;
        draftRevision = 0;
        ProjectId project = new ProjectId(UUID.randomUUID());
        startSession(project);
        append(null, Kind.CHARACTER, "林遥", new TextContent("佩戴袖章", "", ""),
                List.of(), Origin.MANUAL, null, null, null);
        append(null, Kind.SHOT, "末班车", new TextContent("车门前的林遥", "", ""),
                List.of(), Origin.MANUAL, null, null, null);
        return session;
    }

    void startSession(ProjectId project) {
        session = new Session(project, new SessionId(UUID.randomUUID()));
        injections.clear();
        runtime.clear();
        var old = List.copyOf(delayed.values());
        delayed.clear();
        old.forEach(Runnable::run); // old writes recheck the session, old reads keep their original query
    }

    void reopen() {
        boolean trusted = take("ProjectService.open") != Injection.UNTRUSTED;
        startSession(session.project());
        if (trusted) {
            // Only CRASH_BEFORE_COMMIT leaves an unresolved local intent in this fixture.
            operations.replaceAll((key, op) -> op.result.status() == Status.UNKNOWN
                    ? new Operation(op.intent, op.time, fail(Code.PERSISTENCE_ERROR), false) : op);
        }
    }

    static <T> Result<T> ok(T value) {
        return new Result<>(Status.OK, value, null);
    }

    static <T> Result<T> fail(Code code) {
        Status status = switch (code) {
            case PENDING -> Status.UNKNOWN;
            case VERSION_CONFLICT, STRUCTURE_CONFLICT, DUPLICATE_NAME -> Status.CHECK;
            default -> Status.FAILED;
        };
        return new Result<>(status, null, new Problem(code, code.name(), null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null));
    }

    static <T> CompletionStage<Result<T>> done(Result<T> value) {
        return CompletableFuture.completedFuture(value);
    }

    static UnsupportedOperationException unsupported(String method) {
        return new UnsupportedOperationException("Unsupported test fixture configuration: " + method);
    }

    void next(String method, Injection injection) {
        boolean supported = switch (method) {
            case "AssetQueryService.search" -> switch (injection) {
                case EMPTY, READ_FAILURE, HOLD -> true;
                default -> false;
            };
            case "AssetCommandService.receipt" -> injection == Injection.READ_FAILURE
                    || injection == Injection.NO_RECORD;
            case "AssetCommandService.save", "AssetCommandService.importImage",
                 "CandidateService.retain", "CandidateService.adopt" -> switch (injection) {
                case ROLLBACK, LOST_REPLY, HOLD -> true;
                case CRASH_BEFORE_COMMIT -> !method.equals("CandidateService.adopt");
                case FAIL_B_LINK, FAIL_CORE_COMMIT -> method.equals("CandidateService.adopt");
                default -> false;
            };
            case "ProjectService.open" -> injection == Injection.UNTRUSTED;
            case "DraftService.put" -> injection == Injection.HOLD;
            case "ResourceService.acquire" -> injection == Injection.MISSING_FILE
                    || injection == Injection.RESTORED_FILE;
            default -> false;
        };
        if (!supported) throw unsupported(method + " / " + injection);
        injections.computeIfAbsent(method, ignored -> new ArrayDeque<>()).add(injection);
    }

    Injection take(String method) {
        Queue<Injection> queue = injections.get(method);
        return queue == null ? null : queue.poll();
    }

    private void hold(UUID id, Runnable task) {
        if (delayed.putIfAbsent(id, task) != null) throw unsupported("Already held: " + id);
    }

    <T> CompletionStage<Result<T>> defer(UUID id, Supplier<Result<T>> task) {
        var result = new CompletableFuture<Result<T>>();
        hold(id, () -> {
            try {
                result.complete(task.get());
            } catch (RuntimeException failure) {
                result.completeExceptionally(failure);
            }
        });
        return result;
    }

    void deliver(UUID id) {
        Runnable task = delayed.remove(id);
        if (task == null) throw unsupported("Not held: " + id);
        task.run();
    }

    <T> Result<Batch<T>> page(Window window, long stamp, List<T> items) {
        if (!session.equals(window.query().session())) return fail(Code.SESSION_INVALID);
        if (window.revision() != null && window.revision() != stamp) return fail(Code.STALE_QUERY);
        int start = Math.min(window.offset(), items.size());
        int end = start + Math.min(window.limit(), items.size() - start);
        return ok(new Batch<>(window.query(), items.subList(start, end),
                end == items.size() ? null : end, stamp));
    }

    CompletionStage<Result<Receipt>> write(Write write, Action action, Object command,
                                            Supplier<Result<Receipt>> operation) {
        if (!session.equals(write.session())) return done(fail(Code.SESSION_INVALID));
        if (write.step() != null) throw unsupported("Write.step");
        String method = switch (action) {
            case SAVE_ASSET -> "AssetCommandService.save";
            case IMPORT_IMAGE -> "AssetCommandService.importImage";
            case RETAIN -> "CandidateService.retain";
            case ADOPT -> "CandidateService.adopt";
            default -> throw unsupported(action.name());
        };
        OpKey key = new OpKey(session.project(), action, write.id());
        Intent intent = new Intent(command, write.submitted(), write.confirmed());
        Operation existing = operations.get(key);
        if (existing != null) {
            return done(existing.intent.equals(intent) ? existing.result : fail(Code.OPERATION_MISMATCH));
        }
        for (Operation old : operations.values()) {
            if (old.result.status() != Status.UNKNOWN) continue;
            boolean sameDraft = old.intent.draft != null && intent.draft != null
                    && old.intent.draft.draft().equals(intent.draft.draft());
            if (sameDraft || old.intent.equals(intent)) {
                // A different key cannot be used to bypass an unresolved operation.
                return done(fail(Code.STATE_CONFLICT));
            }
        }
        Injection fault = take(method);
        Instant time = Instant.now();
        Result<Receipt> result;
        if (fault == Injection.CRASH_BEFORE_COMMIT) {
            result = fail(Code.PENDING);
        } else if (fault == Injection.ROLLBACK || fault == Injection.FAIL_CORE_COMMIT
                || fault == Injection.FAIL_B_LINK) {
            // Simulate the externally observable rollback; no production transaction is involved.
            result = fail(Code.PERSISTENCE_ERROR);
        } else {
            result = operation.get();
        }
        operations.put(key, new Operation(intent, time, result, false));
        if (result.status() == Status.OK && result.value().changed()) {
            List<Event> facts = facts(result.value(), command);
            if (fault == Injection.HOLD) {
                hold(write.id().value(), () -> facts.forEach(runtime::publish));
            } else {
                facts.forEach(runtime::publish);
            }
        }
        return done(fault == Injection.LOST_REPLY ? fail(Code.PENDING) : result);
    }

    private List<Event> facts(Receipt receipt, Object command) {
        List<Event> facts = new ArrayList<>();
        Ref ref = receipt.versions().isEmpty() ? null : receipt.versions().getFirst().saved();
        if (ref != null) {
            for (Topic topic : List.of(Topic.VERSION_CREATED, Topic.CURRENT_CHANGED)) {
                facts.add(new Event(UUID.randomUUID(), session, topic, receipt.recorded(),
                        receipt.key(), ref, null, null, null));
            }
        }
        if (command instanceof Incoming image) {
            facts.add(new Event(UUID.randomUUID(), session, Topic.CANDIDATE_CHANGED,
                    receipt.recorded(), receipt.key(), null, null, image.task(), image.candidate()));
        } else if (command instanceof Adoption adoption) {
            GenerationSource source = adoption.selected().source();
            facts.add(new Event(UUID.randomUUID(), session, Topic.CANDIDATE_CHANGED,
                    receipt.recorded(), receipt.key(), ref, null, source.task(), source.candidate()));
        }
        return facts;
    }

    boolean busy(PreparationId id) {
        return operations.values().stream().filter(op -> op.result.status() == Status.UNKNOWN)
                .anyMatch(op -> switch (op.intent.command) {
                    case ImportImage image -> id.equals(image.preparation());
                    case Incoming incoming -> id.equals(incoming.preparation());
                    default -> false;
                });
    }

    Optional<Result<Receipt>> checkName(Write write, Action action, Object command, Kind kind,
                                        AssetId excluded, String name) {
        List<Ref> matches = current.values().stream().filter(ref -> !ref.asset().equals(excluded))
                .filter(ref -> versions.get(ref).kind() == kind)
                .filter(ref -> versions.get(ref).name().equalsIgnoreCase(name.strip())).toList();
        Evidence confirmation = write.confirmed();
        if (confirmation == null && matches.isEmpty()) return Optional.empty();
        if (confirmation != null) {
            Operation prior = operations.get(new OpKey(session.project(), action, confirmation.prior()));
            if (prior == null || prior.result.status() != Status.CHECK
                    || !confirmation.equals(prior.result.problem().evidence())
                    || !prior.intent.command.equals(command)
                    || !Objects.equals(prior.intent.draft, write.submitted())) {
                return Optional.of(fail(Code.OPERATION_MISMATCH));
            }
            if (matches.equals(prior.result.problem().matches())) return Optional.empty();
        }
        var problem = new Problem(Code.DUPLICATE_NAME, "同类型资产重名", "name", UUID.randomUUID(),
                matches, List.of(), List.of(), List.of(), new Evidence(write.id(), UUID.randomUUID()));
        return Optional.of(new Result<>(Status.CHECK, null, problem));
    }

    int successes() {
        return (int) operations.values().stream().filter(op -> op.result.status() == Status.OK).count();
    }

    Result<Lookup> lookup(Query query, OpKey key) {
        if (!session.equals(query.session()) || !session.project().equals(key.project())) {
            return fail(Code.SESSION_INVALID);
        }
        Injection fault = take("AssetCommandService.receipt");
        if (fault == Injection.READ_FAILURE) return fail(Code.PERSISTENCE_ERROR);
        Operation op = operations.get(key);
        Result<Receipt> outcome = op == null || fault == Injection.NO_RECORD
                ? fail(Code.PENDING) : op.result;
        return ok(new Lookup(key, outcome));
    }

    List<PendingOperation> pending() {
        List<PendingOperation> pending = new ArrayList<>();
        operations.forEach((key, op) -> {
            if (op.delivered) return;
            Object command = op.intent.command;
            Ref base = command instanceof AssetEdit edit ? edit.base() : null;
            ImportImage image = command instanceof ImportImage item ? item : null;
            CandidateId candidate = null;
            UUID task = null;
            if (command instanceof Incoming item) {
                candidate = item.candidate();
            } else if (command instanceof Adoption adoption) {
                candidate = adoption.selected().source().candidate();
                task = adoption.selected().source().task().value();
                base = adoption.expectedFrame();
            }
            pending.add(new PendingOperation(key, op.intent.draft, base == null ? null : base.asset(),
                    image == null ? null : image.batch(), image == null ? null : image.ready(),
                    candidate, task, null, op.result.status(), op.time));
        });
        return List.copyOf(pending);
    }

    Result<Unit> acknowledge(OpKey key, Status seen) {
        Operation op = operations.get(key);
        if (op == null || seen == Status.UNKNOWN || op.result.status() != seen) {
            return fail(Code.STATE_CONFLICT);
        }
        operations.put(key, new Operation(op.intent, op.time, op.result, true));
        return ok(Unit.DONE);
    }

    Receipt receipt(Write write, Action action, List<UUID> objects) {
        return new Receipt(new OpKey(session.project(), action, write.id()), Instant.now(),
                List.of(), null, objects, 0, true, UUID.randomUUID());
    }

    Receipt register(Write write, Action action, AssetId asset, Kind kind, String name,
                     Content content, List<Link> inputs, Origin origin, String sourceNote,
                     String changeNote, GenerationSource generation, List<UUID> objects) {
        Ref ref = append(asset, kind, name, content, inputs, origin, sourceNote, changeNote, generation);
        return binding(write, action, ref, objects, true);
    }

    Receipt binding(Write write, Action action, Ref saved, List<UUID> objects, boolean changed) {
        DraftMark mark = write.submitted();
        if (mark != null) {
            retire(mark);
            Draft newer = drafts.get(mark.draft());
            if (newer != null && newer.edit() instanceof AssetEdit edit) {
                var updated = new AssetEdit(edit.kind(), saved, versions.get(saved).linkRevision(),
                        edit.name(), edit.content(), edit.inputs(), edit.preparation(),
                        edit.sourceNote(), edit.changeNote());
                DraftHead head = newer.head();
                drafts.put(mark.draft(), new Draft(new DraftHead(head.id(), head.sequence(),
                        head.kind(), saved, head.savedAt()), updated));
            }
        }
        Binding binding = new Binding(mark == null ? null : mark.draft(), saved,
                versions.get(saved).info().versionNumber());
        return new Receipt(new OpKey(session.project(), action, write.id()), Instant.now(),
                List.of(binding), null, objects, 0, changed, UUID.randomUUID());
    }

    void retire(DraftMark mark) {
        retired.merge(mark.draft(), mark.sequence(), Math::max);
        if (drafts.containsKey(mark.draft())) draftRevision++;
        drafts.computeIfPresent(mark.draft(), (id, draft) ->
                draft.head().sequence() <= mark.sequence() ? null : draft);
    }

    private Ref append(AssetId asset, Kind kind, String name, Content content,
                       List<Link> inputs, Origin origin, String sourceNote, String changeNote,
                       GenerationSource generation) {
        AssetId id = asset == null ? new AssetId(UUID.randomUUID()) : asset;
        Ref ref = new Ref(id, new VersionId(UUID.randomUUID()));
        Ref previous = current.get(id);
        long number = previous == null ? 1 : versions.get(previous).info().versionNumber() + 1;
        VersionInfo info = new VersionInfo(ref, number, ref, number, true, origin, Instant.now(),
                sourceNote == null || sourceNote.isBlank() ? null : sourceNote,
                changeNote == null || changeNote.isBlank() ? null : changeNote,
                null, Access.AVAILABLE, AVAILABLE);
        versions.put(ref, new Detail(info, kind, name, content, inputs, inputs, List.of(), generation, 0));
        current.put(id, ref);
        revision++;
        return ref;
    }
}
