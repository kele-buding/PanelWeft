package org.panelweft.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import org.panelweft.api.*;
import org.panelweft.generation.provider.BailianImageProvider;
import org.panelweft.generation.provider.RevisionedCredentialStore;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.panelweft.core.Results.*;
import static org.panelweft.generation.LocalGeneration.MOCK;
import static org.panelweft.generation.workspace.ServicePreferences.DEFAULTS;

/** One profile per application home. No project or UI object is persisted. */
final class ServiceProfiles implements RevisionedCredentialStore, AutoCloseable {
    private static final String CORRUPT = "AI 服务配置损坏，已停用真实服务。请重新填写并绑定，原凭据请在系统中核对。";
    private static final String CLEANUP = "旧凭据已隔离。请检查系统凭据服务，重新保存设置以完成清理。";
    private static final String DAMAGED = "凭据清理记录损坏，已停止按该记录清理。请在系统凭据服务中核对旧凭据。";
    private static final Map<Path, Set<ServiceProfiles>> WINDOWS = new HashMap<>();
    private final NativeCredentialStore nativeStore;
    private final Path home, cleanup;
    private final Set<ServiceProfiles> windows;
    private volatile Consumer<ServiceSetting> listener;
    private volatile ServiceProfile cached;
    private volatile String warning = "";

    ServiceProfiles(Path home, NativeCredentialStore nativeStore) {
        this.home = home.toAbsolutePath().normalize();
        this.cleanup = this.home.resolve("ai-service.cleanup");
        this.nativeStore = nativeStore;
        synchronized (WINDOWS) {
            windows = WINDOWS.computeIfAbsent(this.home, unused -> new CopyOnWriteArraySet<>());
            windows.add(this);
        }
    }

    void onChange(Consumer<ServiceSetting> listener) { this.listener = listener; }
    boolean available() { return nativeStore.available(); }
    String warning() { return warning; }

    Parameters defaults(ServiceSetting setting) {
        var current = cached;
        return current != null && current.setting().equals(setting) ? current.parameters() : DEFAULTS;
    }

    @Override public void close() {
        listener = null;
        nativeStore.close();
        synchronized (WINDOWS) {
            windows.remove(this);
            if (windows.isEmpty()) WINDOWS.remove(home);
        }
    }

    CompletionStage<Result<List<ServiceSetting>>> settings() {
        return nativeStore.submit(null, () -> {
            synchronized (windows) {
                try {
                    var current = load();
                    if (current == null) return ok(List.of(MOCK));
                    return ok(java.util.stream.Stream.of(MOCK, current.setting())
                            .sorted(Comparator.comparing(s -> s.endpoint().id())).toList());
                } catch (IOException | SecurityException unavailable) {
                    cached = null;
                    warning = "无法读取 AI 服务配置，请检查应用数据目录权限。";
                    return ok(List.of(MOCK));
                }
            }
        });
    }

    private ServiceProfile load() throws IOException {
        try {
            cached = ServiceProfile.read(home);
            if (Files.exists(cleanup, NOFOLLOW_LINKS)) {
                try {
                    retiredAccount(cached);
                    warning = CLEANUP;
                } catch (InvalidPropertiesFormatException damaged) {
                    warning = DAMAGED;
                } catch (IOException unreadable) {
                    warning = CLEANUP;
                }
            } else if (!DAMAGED.equals(warning)) warning = "";
        } catch (InvalidPropertiesFormatException corrupt) {
            cached = null;
            warning = CORRUPT;
        }
        return cached;
    }

    private interface Work<T> { Result<T> run(ServiceProfile current) throws IOException; }

    /** Native use is short-lived. No HTTP response is awaited under either lock. */
    private <T> CompletionStage<Result<T>> locked(char[] owned, Work<T> work) {
        return nativeStore.submit(owned, () -> {
            synchronized (windows) {
                try {
                    Files.createDirectories(home);
                    try (var guard = FileChannel.open(home.resolve("ai-service.lock"),
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE, NOFOLLOW_LINKS);
                         var lock = guard.tryLock()) {
                        return lock == null ? fail(Code.RESOURCE_BUSY) : work.run(load());
                    }
                } catch (OverlappingFileLockException busy) {
                    return fail(Code.RESOURCE_BUSY);
                } catch (IOException | SecurityException failed) {
                    return fail(Code.PERSISTENCE_ERROR);
                }
            }
        });
    }

    CompletionStage<Result<ServiceSetting>> configure(ServiceSetting requested, Parameters defaults) {
        return locked(null, previous -> {
            if (requested == null) return fail(Code.INVALID_ARGUMENT);
            var old = previous == null ? null : previous.setting();
            var endpoint = requested.endpoint();
            if (requested.revision() != (old == null ? 0 : old.revision())
                    || old != null && !endpoint.id().equals(old.endpoint().id())) return fail(Code.STATE_CONFLICT);
            ServiceProfile next;
            try {
                if (endpoint.mode() != Mode.REAL) return fail(Code.INVALID_ARGUMENT);
                var normalized = new Endpoint(endpoint.id(), Mode.REAL,
                        BailianImageProvider.normalizeBaseUrl(endpoint.address()), endpoint.model());
                var setting = new ServiceSetting(normalized, requested.enabled(), Math.incrementExact(requested.revision()));
                var params = defaults != null ? defaults : previous != null ? previous.parameters() : DEFAULTS;
                boolean same = old != null && old.endpoint().address().equals(normalized.address());
                next = new ServiceProfile(setting, params, same ? previous.slot() : null);
            } catch (RuntimeException invalid) {
                return fail(Code.INVALID_ARGUMENT);
            }
            commit(previous, next, null);
            return ok(next.setting());
        });
    }

    private static boolean matches(ServiceProfile profile, Endpoint endpoint, ServiceSetting expected) {
        return profile != null && profile.setting().endpoint().equals(endpoint)
                && (expected == null || profile.setting().equals(expected));
    }

    @Override public CompletionStage<Result<CredentialState>> status(Endpoint endpoint) {
        if (endpoint.mode() == Mode.MOCK) return CompletableFuture.completedFuture(ok(CredentialState.ABSENT));
        return locked(null, profile -> {
            if (!matches(profile, endpoint, null)) return ok(CredentialState.ABSENT);
            if (profile.slot() == null) return ok(available() ? CredentialState.ABSENT : CredentialState.UNREADABLE);
            return nativeStore.statusOf(profile.account());
        });
    }

    @Override public CompletionStage<Result<Unit>> use(Endpoint endpoint, Consumer<char[]> authorized) {
        return borrow(endpoint, null, authorized);
    }

    @Override public CompletionStage<Result<Unit>> use(ServiceSetting expected, Consumer<char[]> authorized) {
        return borrow(expected.endpoint(), expected, authorized);
    }

    private CompletionStage<Result<Unit>> borrow(Endpoint endpoint, ServiceSetting expected, Consumer<char[]> authorized) {
        return locked(null, profile -> {
            if (!matches(profile, endpoint, expected) || !profile.setting().enabled() || profile.slot() == null)
                return fail(Code.CREDENTIAL_UNAVAILABLE);
            return nativeStore.borrow(profile.account(), authorized);
        });
    }

    @Override public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) {
        return change(endpoint, null, Objects.requireNonNull(secret));
    }

    @Override public CompletionStage<Result<Unit>> set(ServiceSetting expected, char[] secret) {
        return change(expected.endpoint(), expected, Objects.requireNonNull(secret));
    }

    @Override public CompletionStage<Result<Unit>> remove(Endpoint endpoint) {
        return change(endpoint, null, null);
    }

    @Override public CompletionStage<Result<Unit>> remove(ServiceSetting expected) {
        return change(expected.endpoint(), expected, null);
    }

    private CompletionStage<Result<Unit>> change(Endpoint endpoint, ServiceSetting expected, char[] secret) {
        return locked(secret, current -> {
            if (!matches(current, endpoint, expected)) return fail(Code.STATE_CONFLICT);
            if (!available()) return fail(Code.CREDENTIAL_UNAVAILABLE);
            if (secret != null) {
                if (secret.length == 0 || secret.length > 1280) return fail(Code.INVALID_ARGUMENT);
                for (char c : secret) if (c < 33 || c > 126) return fail(Code.INVALID_ARGUMENT);
            }
            var old = current.setting();
            var setting = new ServiceSetting(endpoint, old.enabled(), Math.incrementExact(old.revision()));
            var next = new ServiceProfile(setting, current.parameters(), secret == null ? null : UUID.randomUUID());
            commit(current, next, secret);
            return CLEANUP.equals(warning) ? fail(Code.PENDING) : ok(Unit.DONE);
        });
    }

    /**
     * Rotate into a fresh OS account. Only the atomic profile swap can authorize that slot.
     * Before any native write, journal both opaque slot identifiers. A later explicit save
     * can identify the one retired slot on either side of an interrupted publication.
     */
    private void commit(ServiceProfile old, ServiceProfile next, char[] secret) throws IOException {
        String previous = old == null ? null : old.account();
        String active = next.account();
        boolean rotate = !Objects.equals(previous, active);
        boolean damaged = clean(old);
        if (rotate) ServiceProfile.writeProperties(cleanup, rotation(old, next));
        try {
            if (secret != null) nativeStore.stage(active, secret);
            next.publish(home);
        } finally {
            // Re-read the commit point. An I/O error need not prove the rename did not occur.
            if (next.equals(ServiceProfile.read(home))) {
                warning = damaged ? DAMAGED : "";
                try {
                    if (rotate && clean(next)) warning = DAMAGED;
                } catch (IOException | RuntimeException | LinkageError denied) {
                    warning = CLEANUP;
                }
                for (var window : windows) {
                    window.cached = next;
                    window.warning = warning;
                    var notify = window.listener;
                    if (notify != null) {
                        try { notify.accept(next.setting()); }
                        catch (RuntimeException closed) { /* a disposed window cannot roll back a commit */ }
                    }
                }
            } else if (rotate) clean(old);
        }
    }

    static Properties rotation(ServiceProfile old, ServiceProfile next) {
        var values = new Properties();
        values.setProperty("id", old.setting().endpoint().id().toString());
        values.setProperty("address", old.setting().endpoint().address());
        values.setProperty("revision", Long.toString(next.setting().revision()));
        values.setProperty("prior", Objects.toString(old.slot(), ""));
        values.setProperty("staged", Objects.toString(next.slot(), ""));
        return values;
    }

    private static UUID slot(String text) {
        if (text.isEmpty()) return null;
        var id = UUID.fromString(text);
        if (!id.toString().equals(text)) throw new IllegalArgumentException();
        return id;
    }

    /** Never hand a file-supplied account name to the OS. Validate the whole transition first. */
    private String retiredAccount(ServiceProfile current) throws IOException {
        var values = ServiceProfile.readProperties(cleanup);
        try {
            var endpoint = current.setting().endpoint();
            String address = values.getProperty("address");
            UUID prior = slot(values.getProperty("prior")), staged = slot(values.getProperty("staged"));
            long revision = Long.parseLong(values.getProperty("revision"));
            boolean published = revision == current.setting().revision();
            if (!values.stringPropertyNames().equals(Set.of("id", "address", "revision", "prior", "staged"))
                    || !endpoint.id().toString().equals(values.getProperty("id"))
                    || !address.equals(BailianImageProvider.normalizeBaseUrl(address))
                    || revision < 2 || (!published && revision - 1 != current.setting().revision())
                    || ((!published || staged != null) && !address.equals(endpoint.address()))
                    || Objects.equals(prior, staged) || !Objects.equals(current.slot(), published ? staged : prior))
                throw new IllegalArgumentException();
            var receiver = new Endpoint(endpoint.id(), Mode.REAL, address, endpoint.model());
            return ServiceProfile.account(receiver, published ? prior : staged);
        } catch (RuntimeException damaged) {
            throw new InvalidPropertiesFormatException("Invalid credential cleanup record");
        }
    }

    private boolean clean(ServiceProfile current) throws IOException {
        if (Files.notExists(cleanup, NOFOLLOW_LINKS)) return false;
        String retired;
        try {
            retired = retiredAccount(current);
        } catch (InvalidPropertiesFormatException damaged) {
            Files.move(cleanup, home.resolve("ai-service.cleanup.invalid-" + UUID.randomUUID()),
                    StandardCopyOption.ATOMIC_MOVE);
            return true;
        }
        if (retired != null) nativeStore.erase(retired);
        Files.delete(cleanup);
        return false;
    }
}
