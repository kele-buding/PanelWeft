package org.panelweft.testing;

import org.panelweft.api.*;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletionStage;

import static java.util.UUID.randomUUID;
import static org.panelweft.testing.FixtureState.*;

/** A test project owns image bytes. Preparations and open readers belong to a single session. */
final class ImageServices implements ResourceService, CandidateService {
    private record Original(ImageInfo info, byte[] bytes) {}
    private record Output(TaskId task, int ordinal) {}

    private final FixtureState state;
    private final Map<ResourceId, Original> originals = new HashMap<>();
    private final Map<String, ResourceId> byHash = new HashMap<>();
    private final Set<ResourceId> missing = new HashSet<>();
    private final Map<PreparationId, PreparedImage> prepared = new HashMap<>();
    private final Set<PreparationId> finished = new HashSet<>();
    private final Set<Reader> readers = new HashSet<>();
    private final Map<UUID, Kind> batches = new HashMap<>();
    private final Set<Output> outputs = new HashSet<>();
    private final Map<TaskId, Ref> taskShots = new HashMap<>();
    private final Map<CandidateId, CandidateView> retained = new HashMap<>();
    private final Set<CandidateId> adopted = new HashSet<>();

    ImageServices(FixtureState state) {
        this.state = state;
    }

    void reset() {
        reopen();
        prepared.clear();
        originals.clear();
        byHash.clear();
        missing.clear();
        batches.clear();
        outputs.clear();
        taskShots.clear();
        retained.clear();
        adopted.clear();
    }

    void reopen() {
        prepared.keySet().removeIf(id -> !state.busy(id));
        finished.clear();
        readers.clear();
    }

    int candidates() {
        return retained.size();
    }

    int adopted() {
        return adopted.size();
    }

    boolean missing(ResourceId id) {
        return missing.contains(id);
    }

    int holds() {
        int versions = (int) state.versions.values().stream()
                .filter(d -> d.content() instanceof ImageContent).count();
        return versions + prepared.size() + readers.size() + retained.size() - adopted.size();
    }

    CandidateView candidateView(CandidateId id) {
        CandidateView view = retained.get(id);
        if (view == null) throw new IllegalArgumentException("Unknown test candidate");
        return view;
    }

    @Override
    public CompletionStage<Result<PreparedImage>> prepare(Session session, Path file) {
        if (!session.equals(state.session)) return done(fail(Code.SESSION_INVALID));
        try {
            byte[] bytes = Files.readAllBytes(file);
            String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
            Original original = originals.get(byHash.get(digest));
            if (original == null) {
                original = decode(bytes);
                originals.put(original.info().id(), original);
                byHash.put(digest, original.info().id());
            } else if (missing.contains(original.info().id()) || !Arrays.equals(bytes, original.bytes())) {
                return done(fail(Code.RESOURCE_UNREADABLE));
            }
            String name = file.getFileName().toString().toLowerCase(Locale.ROOT);
            boolean matches = original.info().format() == Media.PNG
                    ? name.endsWith(".png") : name.endsWith(".jpg") || name.endsWith(".jpeg");
            var result = new PreparedImage(new PreparationId(randomUUID()), original.info(), !matches);
            prepared.put(result.preparation(), result);
            return done(ok(result));
        } catch (IOException | SecurityException e) {
            return done(fail(Code.RESOURCE_UNREADABLE));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Original decode(byte[] bytes) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var decoders = ImageIO.getImageReaders(input);
            if (!decoders.hasNext()) throw new IOException("Not an image");
            var decoder = decoders.next();
            try {
                Media media = switch (decoder.getFormatName().toUpperCase(Locale.ROOT)) {
                    case "PNG" -> Media.PNG;
                    case "JPEG" -> Media.JPEG;
                    default -> throw new IOException("Unsupported image format");
                };
                decoder.setInput(input);
                var image = decoder.read(0);
                return new Original(new ImageInfo(new ResourceId(randomUUID()), media,
                        image.getWidth(), image.getHeight(), Access.AVAILABLE), bytes);
            } finally {
                decoder.dispose();
            }
        }
    }

    @Override
    public CompletionStage<Result<Unit>> release(Session session, PreparationId id) {
        if (!session.equals(state.session)) return done(fail(Code.SESSION_INVALID));
        if (state.busy(id)) return done(fail(Code.RESOURCE_BUSY));
        if (!prepared.containsKey(id) && !finished.contains(id)) return done(fail(Code.STATE_CONFLICT));
        finish(id);
        return done(ok(Unit.DONE));
    }

    private void finish(PreparationId id) {
        prepared.remove(id);
        finished.add(id);
    }

    @Override
    public CompletionStage<Result<ImageInfo>> inspect(Query query, ResourceId id) {
        if (!query.session().equals(state.session)) return done(fail(Code.SESSION_INVALID));
        Original original = originals.get(id);
        if (original == null) return done(fail(Code.RESOURCE_UNREADABLE));
        var info = original.info();
        return done(ok(missing.contains(id)
                ? new ImageInfo(id, info.format(), info.width(), info.height(), Access.MISSING) : info));
    }

    @Override
    public CompletionStage<Result<ImageHandle>> acquire(Query query, ReadImage request) {
        if (!query.session().equals(state.session)) return done(fail(Code.SESSION_INVALID));
        if (request.use() != ReadUse.ORIGINAL && request.use() != ReadUse.PREVIEW) {
            throw unsupported("ResourceService.acquire " + request.use());
        }
        Original original = originals.get(request.id());
        if (original == null) return done(fail(Code.RESOURCE_UNREADABLE));
        var injection = state.take("ResourceService.acquire");
        if (injection == Injection.MISSING_FILE && missing.add(request.id())) state.revision++;
        if (injection == Injection.RESTORED_FILE && missing.remove(request.id())) state.revision++;
        if (missing.contains(request.id())) return done(fail(Code.RESOURCE_UNREADABLE));
        var reader = new Reader(original);
        readers.add(reader);
        return done(ok(reader));
    }

    private final class Reader implements ImageHandle {
        private final Original original;
        private boolean opened;

        Reader(Original original) {
            this.original = original;
        }

        @Override public ImageInfo info() { return original.info(); }
        @Override public void close() { readers.remove(this); }

        @Override
        public InputStream stream() throws IOException {
            if (opened || !readers.contains(this)) throw new IOException("Image handle no longer valid");
            opened = true;
            return new InputStream() {
                private final ByteArrayInputStream bytes = new ByteArrayInputStream(original.bytes());

                @Override public int read() throws IOException {
                    if (!readers.contains(Reader.this)) throw new IOException("Closed image handle");
                    return bytes.read();
                }

                @Override public void close() { Reader.this.close(); }
            };
        }
    }

    @Override
    public CompletionStage<Result<Unit>> releaseExport(Session session, UUID lease) {
        throw unsupported("ResourceService.releaseExport");
    }

    private boolean owns(PreparationId id, ResourceId resource) {
        var item = prepared.get(id);
        return item != null && item.image().id().equals(resource);
    }

    CompletionStage<Result<Receipt>> importImage(Write write, ImportImage image) {
        return state.write(write, Action.IMPORT_IMAGE, image, () -> {
            if (state.busy(image.preparation())) return fail(Code.RESOURCE_BUSY);
            if (!owns(image.preparation(), image.ready())) return fail(Code.STATE_CONFLICT);
            if (missing.contains(image.ready())) return fail(Code.RESOURCE_UNREADABLE);
            if (prepared.get(image.preparation()).extensionMismatch() && !image.formatSeen()) {
                return fail(Code.INVALID_ARGUMENT);
            }
            if (batches.getOrDefault(image.batch(), image.kind()) != image.kind()) {
                return fail(Code.INVALID_ARGUMENT);
            }
            var conflict = state.checkName(write, Action.IMPORT_IMAGE, image, image.kind(), null, image.name());
            if (conflict.isPresent()) return conflict.get();
            Receipt receipt = state.register(write, Action.IMPORT_IMAGE, null, image.kind(),
                    image.name(), new ImageContent(image.ready()), List.of(), Origin.IMPORTED,
                    image.sourceNote(), image.changeNote(), null, List.of());
            finish(image.preparation());
            batches.put(image.batch(), image.kind());
            return ok(receipt);
        });
    }

    @Override
    public CompletionStage<Result<Receipt>> retain(Write write, Incoming item) {
        return state.write(write, Action.RETAIN, item, () -> {
            if (item.attempt() != 1 || item.ordinal() > 2) throw unsupported("Only two first-attempt outputs");
            var output = new Output(item.task(), item.ordinal());
            if (state.busy(item.preparation())) return fail(Code.RESOURCE_BUSY);
            if (!owns(item.preparation(), item.image()) || outputs.contains(output)
                    || retained.containsKey(item.candidate())) return fail(Code.STATE_CONFLICT);
            if (missing.contains(item.image())) return fail(Code.RESOURCE_UNREADABLE);
            Ref shot = taskShots.computeIfAbsent(item.task(), task -> state.current.values().stream()
                    .filter(r -> state.versions.get(r).kind() == Kind.SHOT)
                    .findFirst().orElseThrow(() -> unsupported("Missing standard shot")));
            // One offline two-image attempt. The fixture holds the source independently of the caller.
            var source = new GenerationSource(item.task(), 1, item.candidate(),
                    new Endpoint(item.task().value(), Mode.MOCK, null, "fixture"), shot,
                    List.of(new Link(shot, Use.SOURCE, "shot", null, null, null)), null,
                    "Fixture shot", new Parameters(2, null, null, null), Instant.EPOCH);
            retained.put(item.candidate(), new CandidateView(source, item.image(), 0));
            outputs.add(output);
            finish(item.preparation());
            return ok(state.receipt(write, Action.RETAIN, List.of(item.candidate().value())));
        });
    }

    @Override
    public CompletionStage<Result<Receipt>> adopt(Write write, Adoption adoption) {
        return state.write(write, Action.ADOPT, adoption, () -> {
            CandidateView view = adoption.selected();
            GenerationSource source = view.source();
            CandidateId id = source.candidate();
            if (!view.equals(retained.get(id)) || adopted.contains(id)) return fail(Code.STATE_CONFLICT);
            if (missing.contains(view.image())) return fail(Code.RESOURCE_UNREADABLE);
            if (adoption.expectedFrame() != null || !adoption.observedInputs().equals(List.of(source.shot()))
                    || !source.shot().equals(state.current.get(source.shot().asset()))) {
                throw unsupported("Only new frames with the unchanged standard shot");
            }
            var conflict = state.checkName(write, Action.ADOPT, adoption, Kind.FRAME, null, adoption.name());
            if (conflict.isPresent()) return conflict.get();
            Receipt receipt = state.register(write, Action.ADOPT, null, Kind.FRAME,
                    adoption.name(), new ImageContent(view.image()), source.inputs(), Origin.GENERATED,
                    adoption.sourceNote(), adoption.changeNote(), source, List.of(id.value()));
            adopted.add(id);
            return ok(receipt);
        });
    }

    @Override
    public CompletionStage<Result<Receipt>> clean(Write write, Cleanup confirmed) {
        throw unsupported("CandidateService.clean");
    }
}
