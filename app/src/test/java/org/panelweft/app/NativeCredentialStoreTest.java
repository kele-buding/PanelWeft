package org.panelweft.app;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;

import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class NativeCredentialStoreTest {
    private final Endpoint service = new Endpoint(UUID.randomUUID(), Mode.REAL, "https://example.invalid/v1", "t");

    private static <T> Result<T> result(CompletionStage<Result<T>> step) {
        return step.toCompletableFuture().join();
    }

    @Test void platformProbeResolvesSymbolsOnlyAndNeverReadsUserCredentials() {
        String os = System.getProperty("os.name");
        try (var store = new NativeCredentialStore()) {
            assertEquals(os.startsWith("Mac") || os.startsWith("Windows"), store.available());
        }
    }

    @Test void receiverBindingBorrowAndDeletionAreIsolatedAndScrubbed() {
        var entries = new HashMap<String, char[]>();
        var vault = new NativeCredentialStore.Vault() {
            @Override public char[] read(String key) {
                var entry = entries.get(key);
                return entry == null ? null : entry.clone();
            }
            @Override public void put(String key, char[] value) { entries.put(key, value.clone()); }
            @Override public void remove(String key) { entries.remove(key); }
        };
        try (var store = new NativeCredentialStore(() -> vault)) {
            var same = new Endpoint(service.id(), Mode.REAL, "https://EXAMPLE.INVALID:443/v1", "other");
            var other = new Endpoint(service.id(), Mode.REAL, "https://example.invalid/v2", "t");
            var otherId = new Endpoint(UUID.randomUUID(), Mode.REAL, service.address(), "t");
            assertEquals(CredentialState.ABSENT, result(store.status(service)).value());
            var source = new char[]{'测', '试'};
            assertEquals(Unit.DONE, result(store.set(service, source)).value());
            assertArrayEquals(new char[2], source);
            assertEquals(CredentialState.PRESENT, result(store.status(same)).value());
            assertEquals(CredentialState.ABSENT, result(store.status(other)).value());
            assertEquals(CredentialState.ABSENT, result(store.status(otherId)).value());
            var borrowed = new AtomicReference<char[]>();
            assertEquals(Unit.DONE, result(store.use(same, borrowed::set)).value());
            assertArrayEquals(new char[2], borrowed.get());
            result(store.set(service, new char[]{'X'}));
            var failed = result(store.use(service, secret -> {
                borrowed.set(secret);
                if (secret[0] == 'X') throw new IllegalStateException("sensitive marker");
            }));
            assertEquals(Code.CREDENTIAL_UNAVAILABLE, failed.problem().code());
            assertFalse(failed.problem().message().contains("marker"));
            assertArrayEquals(new char[1], borrowed.get());
            assertEquals(Unit.DONE, result(store.remove(service)).value());
            assertEquals(CredentialState.ABSENT, result(store.status(service)).value());
            assertTrue(entries.isEmpty());
        }
    }

    @Test void unsupportedDeniedMockAndInvalidEndpointsFailClosedAndAlwaysClearInput() {
        var store = new NativeCredentialStore(() -> null);
        var offline = new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "offline");
        var invalid = new Endpoint(service.id(), Mode.REAL, "https://user@example.invalid/v1", "t");
        try (store) {
            assertFalse(store.available());
            assertEquals(CredentialState.UNREADABLE, result(store.status(service)).value());
            assertEquals(CredentialState.ABSENT, result(store.status(offline)).value());
            for (var endpoint : List.of(offline, invalid, service)) {
                char[] input = {'x'};
                assertEquals(Status.FAILED, result(store.set(endpoint, input)).status());
                assertArrayEquals(new char[1], input);
                assertEquals(Status.FAILED, result(store.use(endpoint, secret -> fail())).status());
            }
        }
        char[] input = {'x'};
        assertEquals(Status.FAILED, result(store.set(service, input)).status());
        assertArrayEquals(new char[1], input);
    }
}
