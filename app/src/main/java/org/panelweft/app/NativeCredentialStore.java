package org.panelweft.app;

import org.panelweft.api.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.concurrent.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.panelweft.core.Results.*;

/** App-only port. The configuration owner supplies the authorized receiver, never an arbitrary account. */
final class NativeCredentialStore implements CredentialStore, AutoCloseable {
    interface Vault {
        char[] read(String account);
        void put(String account, char[] value);
        void remove(String account);
    }

    private final ExecutorService serial = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().daemon().name("platform-credentials").factory());
    private final Supplier<Vault> factory;
    private Vault backend;

    NativeCredentialStore() { this(NativeVault::load); }
    NativeCredentialStore(Supplier<Vault> factory) { this.factory = factory; }

    private synchronized Vault backend() {
        if (backend == null) backend = factory.get();
        if (backend == null) throw new IllegalStateException("No system credential service");
        return backend;
    }

    /** Checks symbol availability only. Never enumerate or read the user's keys as a probe. */
    boolean available() {
        try {
            return !serial.isShutdown() && backend() != null;
        } catch (RuntimeException | LinkageError unsupported) {
            return false;
        }
    }

    static String account(Endpoint endpoint, String slot) {
        URI address = URI.create(endpoint.address()).normalize();
        if (!"https".equalsIgnoreCase(address.getScheme()) || address.getHost() == null
                || address.getUserInfo() != null || address.getRawQuery() != null || address.getRawFragment() != null
                || address.getPort() > 65535 || address.getPort() == 0) {
            throw new IllegalArgumentException("Unsupported service address");
        }
        String key = slot + endpoint.id() + "|" + address.getHost().toLowerCase(Locale.ROOT)
                + "|" + (address.getPort() < 0 ? 443 : address.getPort())
                + "|" + (address.getRawPath().isEmpty() ? "/" : address.getRawPath());
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void wipe(char[] value) {
        if (value != null) Arrays.fill(value, '\0');
    }

    private <T> CompletionStage<Result<T>> run(Endpoint endpoint, char[] owned, Function<String, Result<T>> work) {
        return submit(owned, () -> endpoint.mode() == Mode.REAL
                ? work.apply(account(endpoint, "")) : fail(Code.INVALID_ARGUMENT));
    }

    /** Run a profile transaction without adding another credential thread per project. */
    <T> CompletionStage<Result<T>> submit(char[] owned, Supplier<Result<T>> work) {
        var answer = new CompletableFuture<Result<T>>();
        try {
            serial.execute(() -> {
                Result<T> outcome;
                try {
                    outcome = work.get();
                } catch (RuntimeException | LinkageError error) {
                    outcome = fail(Code.CREDENTIAL_UNAVAILABLE);
                } finally {
                    wipe(owned);
                }
                answer.complete(outcome);
            });
        } catch (RejectedExecutionException closed) {
            wipe(owned);
            answer.complete(fail(Code.CREDENTIAL_UNAVAILABLE));
        }
        return answer.minimalCompletionStage();
    }

    @Override public CompletionStage<Result<CredentialState>> status(Endpoint endpoint) {
        if (endpoint.mode() == Mode.MOCK) return CompletableFuture.completedFuture(ok(CredentialState.ABSENT));
        return run(endpoint, null, this::statusOf);
    }

    Result<CredentialState> statusOf(String key) {
        char[] current = null;
        try {
            current = backend().read(key);
            return ok(current == null ? CredentialState.ABSENT : CredentialState.PRESENT);
        } catch (RuntimeException | LinkageError denied) {
            return ok(CredentialState.UNREADABLE);
        } finally {
            wipe(current);
        }
    }

    void stage(String key, char[] secret) {
        backend().put(key, secret);
        char[] stored = backend().read(key);
        try {
            if (!Arrays.equals(secret, stored)) throw new IllegalStateException("Credential not confirmed");
        } finally {
            wipe(stored);
        }
    }

    void erase(String key) {
        backend().remove(key);
        if (statusOf(key).value() != CredentialState.ABSENT)
            throw new IllegalStateException("Credential removal not confirmed");
    }

    @Override public CompletionStage<Result<Unit>> set(Endpoint endpoint, char[] secret) {
        return run(endpoint, secret, key -> {
            if (secret == null || secret.length == 0 || secret.length > 1280) return fail(Code.INVALID_ARGUMENT);
            backend().put(key, secret);
            return ok(Unit.DONE);
        });
    }

    @Override public CompletionStage<Result<Unit>> use(Endpoint endpoint, Consumer<char[]> authorized) {
        return run(endpoint, null, key -> borrow(key, authorized));
    }

    Result<Unit> borrow(String key, Consumer<char[]> authorized) {
        char[] borrowed = backend().read(key);
        if (borrowed == null) return fail(Code.CREDENTIAL_UNAVAILABLE);
        try {
            authorized.accept(borrowed);
            return ok(Unit.DONE);
        } finally {
            wipe(borrowed);
        }
    }

    @Override public CompletionStage<Result<Unit>> remove(Endpoint endpoint) {
        return run(endpoint, null, key -> {
            backend().remove(key);
            return ok(Unit.DONE);
        });
    }

    @Override public void close() { serial.close(); }
}
