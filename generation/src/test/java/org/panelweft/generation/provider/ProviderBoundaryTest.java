package org.panelweft.generation.provider;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Code;
import org.panelweft.api.CredentialState;
import org.panelweft.api.CredentialStore;
import org.panelweft.api.Endpoint;
import org.panelweft.api.Mode;
import org.panelweft.api.Result;
import org.panelweft.api.ServiceSetting;
import org.panelweft.api.Status;
import org.panelweft.api.Support;
import org.panelweft.api.Unit;

import static org.junit.jupiter.api.Assertions.*;

class ProviderBoundaryTest {
    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void mockModeNeedsNoCredentialOrRealProbeAndReportsUnknownExtras() {
        var credentials = new FakeCredentials(CredentialState.ABSENT);
        var probe = new CountingProbe(ProviderCapabilities.mock());
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe, CLOCK);
        var setting = new ServiceSetting(new Endpoint(UUID.randomUUID(), Mode.MOCK, null, "mock-image"),
                true, 3);

        var result = await(service.probe(setting));

        assertEquals(Status.OK, result.status());
        assertEquals(NOW, result.value().testedAt());
        assertEquals(Support.YES, result.value().capabilities().textToImage());
        assertEquals(Support.YES, result.value().capabilities().singleImageDirect());
        assertEquals(Support.UNKNOWN, result.value().capabilities().progress());
        assertEquals(Support.UNKNOWN, result.value().capabilities().costReporting());
        assertEquals(0, credentials.statusCalls);
        assertEquals(0, probe.calls.get());
        assertTrue(service.cached(setting).isPresent());
        assertEquals(Status.OK, await(service.readyForDispatch(setting)).status());
    }

    @Test
    void realProbeWithoutReadableCredentialNeverCallsProvider() {
        for (CredentialState state : new CredentialState[]{
                CredentialState.ABSENT, CredentialState.UNREADABLE}) {
            var credentials = new FakeCredentials(state);
            var probe = new CountingProbe(ProviderCapabilities.unknown());
            var cache = new EndpointCapabilityCache();
            var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe, CLOCK);
            var setting = new ServiceSetting(realEndpoint(), true, 1);

            var result = await(service.probe(setting));

            assertEquals(Status.FAILED, result.status());
            assertEquals(Code.CREDENTIAL_UNAVAILABLE, result.problem().code());
            assertEquals(0, probe.calls.get());
            assertTrue(service.cached(setting).isEmpty());
        }
    }

    @Test
    void credentialStatusFailureIsUnavailableAndNeverCallsProvider() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        credentials.failStatus = true;
        var probe = new CountingProbe(ProviderCapabilities.unknown());
        var cache = new EndpointCapabilityCache();
        var guard = new CredentialGuard(credentials, cache);
        var service = new ConnectionService(cache, guard, probe, CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 1);

        assertThrows(CompletionException.class, () -> await(guard.status(setting.endpoint())));
        var result = await(service.probe(setting));

        assertEquals(Status.FAILED, result.status());
        assertEquals(Code.CREDENTIAL_UNAVAILABLE, result.problem().code());
        assertEquals(0, probe.calls.get());
        assertTrue(service.cached(setting).isEmpty());
    }

    @Test
    void probeSuccessIsRevisionBoundAndKeyChangesInvalidateIt() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new CountingProbe(new ProviderCapabilities(Support.YES, Support.YES,
                Support.YES, Support.YES, Support.YES, Support.UNKNOWN, Support.NO,
                Support.NO, Support.YES, Support.UNKNOWN));
        var cache = new EndpointCapabilityCache();
        var guard = new CredentialGuard(credentials, cache);
        var service = new ConnectionService(cache, guard, probe, CLOCK);
        Endpoint endpoint = realEndpoint();
        var first = new ServiceSetting(endpoint, true, 1);
        var second = new ServiceSetting(endpoint, true, 2);

        assertEquals(Status.OK, await(service.probe(first)).status());
        assertEquals(NOW, service.cached(first).orElseThrow().testedAt());
        assertEquals(1, probe.calls.get());
        assertTrue(service.cached(second).isEmpty());
        assertEquals(Status.FAILED, await(service.readyForDispatch(second)).status());
        assertEquals(Status.OK, await(service.probe(second)).status());
        assertEquals(2, probe.calls.get());

        char[] callerSecret = "new-key".toCharArray();
        assertEquals(Status.OK, await(guard.set(endpoint, callerSecret)).status());
        assertEquals("new-key", new String(callerSecret));
        assertTrue(credentials.lastSetCopy != null);
        assertTrue(allZero(credentials.lastSetCopy));
        assertTrue(service.cached(second).isEmpty());
        assertEquals(Status.FAILED, await(service.readyForDispatch(second)).status());

        assertEquals(Status.OK, await(service.probe(second)).status());
        assertEquals(Status.OK, await(guard.remove(endpoint)).status());
        assertTrue(service.cached(second).isEmpty());
        var afterDelete = await(service.probe(second));
        assertEquals(Status.FAILED, afterDelete.status());
        assertEquals(Code.CREDENTIAL_UNAVAILABLE, afterDelete.problem().code());
    }

    @Test
    void unknownNecessaryCapabilityIsReportedButNeverAuthorizesDispatch() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var capabilities = new ProviderCapabilities(Support.YES, Support.UNKNOWN,
                Support.NO, Support.NO, Support.NO, Support.UNKNOWN, Support.UNKNOWN,
                Support.UNKNOWN, Support.UNKNOWN, Support.UNKNOWN);
        var probe = new CountingProbe(capabilities);
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe, CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 4);

        var tested = await(service.probe(setting));
        assertEquals(Status.OK, tested.status());
        assertEquals(Support.UNKNOWN, tested.value().capabilities().singleImageDirect());
        var dispatch = await(service.readyForDispatch(setting));
        assertEquals(Status.FAILED, dispatch.status());
        assertEquals(Code.PROVIDER_UNAVAILABLE, dispatch.problem().code());
        assertEquals(1, probe.calls.get());
    }

    @Test
    void failedProbeChangesNoSettingAndLeavesNoFalseCapabilityEvidence() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new CountingProbe(ProviderCapabilities.unknown());
        probe.fail = true;
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe, CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 9);

        var failed = await(service.probe(setting));

        assertEquals(Status.FAILED, failed.status());
        assertEquals(Code.PROVIDER_UNAVAILABLE, failed.problem().code());
        assertEquals(1, probe.calls.get());
        assertTrue(service.cached(setting).isEmpty());
        assertTrue(setting.enabled());
        assertEquals(9, setting.revision());
    }

    @Test
    void failedReprobeRevokesEarlierSuccessAndBlocksDispatch() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new CountingProbe(ProviderCapabilities.mock());
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe,
                CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 1);

        assertEquals(Status.OK, await(service.probe(setting)).status());
        assertEquals(Status.OK, await(service.readyForDispatch(setting)).status());
        probe.fail = true;

        var failed = await(service.probe(setting));

        assertEquals(Status.FAILED, failed.status());
        assertTrue(service.cached(setting).isEmpty());
        assertEquals(Status.FAILED, await(service.readyForDispatch(setting)).status());
    }

    @Test
    void exceptionalProbeRevokesEarlierSuccessAndLateOlderResultsDoNotWin() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new ManualProbe();
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe,
                CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 2);
        var first = service.probe(setting);
        assertEquals(1, probe.calls.size());
        probe.calls.getFirst().completeExceptionally(new IllegalStateException("probe down"));

        assertEquals(Status.FAILED, await(first).status());
        assertTrue(service.cached(setting).isEmpty());

        var older = service.probe(setting);
        var newer = service.probe(setting);
        assertEquals(3, probe.calls.size());
        var high = new ProviderCapabilities(Support.YES, Support.YES, Support.YES,
                Support.YES, Support.YES, Support.YES, Support.NO, Support.NO, Support.YES,
                Support.UNKNOWN);
        var low = new ProviderCapabilities(Support.YES, Support.YES, Support.YES,
                Support.YES, Support.YES, Support.NO, Support.NO, Support.NO, Support.YES,
                Support.UNKNOWN);
        probe.calls.get(2).complete(new Result<>(Status.OK, high, null));
        assertEquals(Status.OK, await(newer).status());
        probe.calls.get(1).complete(new Result<>(Status.OK, low, null));

        assertEquals(Status.FAILED, await(older).status());
        assertEquals(high, service.cached(setting).orElseThrow().capabilities());
    }

    @Test
    void newerFailedProbePreventsLateOlderSuccessFromPublishing() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new ManualProbe();
        var cache = new EndpointCapabilityCache();
        var service = new ConnectionService(cache, new CredentialGuard(credentials, cache), probe,
                CLOCK);
        var setting = new ServiceSetting(realEndpoint(), true, 3);
        var older = service.probe(setting);
        var newer = service.probe(setting);
        probe.calls.get(1).complete(ProviderResults.failed(Code.PROVIDER_UNAVAILABLE,
                "newer probe failed"));

        assertEquals(Status.FAILED, await(newer).status());
        assertTrue(service.cached(setting).isEmpty());
        probe.calls.getFirst().complete(new Result<>(Status.OK,
                ProviderCapabilities.mock(), null));

        assertEquals(Status.FAILED, await(older).status());
        assertTrue(service.cached(setting).isEmpty());
        assertEquals(Status.FAILED, await(service.readyForDispatch(setting)).status());
    }

    @Test
    void keyDeletionOrCacheClearDiscardsEveryInFlightProbe() {
        for (String action : List.of("set", "remove", "clear")) {
            var credentials = new FakeCredentials(CredentialState.PRESENT);
            var probe = new ManualProbe();
            var cache = new EndpointCapabilityCache();
            var guard = new CredentialGuard(credentials, cache);
            var service = new ConnectionService(cache, guard, probe, CLOCK);
            var endpoint = realEndpoint();
            var setting = new ServiceSetting(endpoint, true, 4);
            var inFlight = service.probe(setting);
            assertEquals(1, probe.calls.size());

            switch (action) {
                case "set" -> await(guard.set(endpoint, "new-secret".toCharArray()));
                case "remove" -> await(guard.remove(endpoint));
                case "clear" -> cache.clear();
                default -> throw new AssertionError(action);
            }
            probe.calls.getFirst().complete(new Result<>(Status.OK,
                    ProviderCapabilities.mock(), null));

            assertEquals(Status.FAILED, await(inFlight).status(), action);
            assertTrue(service.cached(setting).isEmpty(), action);
            assertEquals(Status.FAILED, await(service.readyForDispatch(setting)).status(),
                    action);
        }
    }

    @Test
    void dispatchRechecksTheCacheAfterAwaitingCredentialState() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var probe = new CountingProbe(ProviderCapabilities.mock());
        var cache = new EndpointCapabilityCache();
        var guard = new CredentialGuard(credentials, cache);
        var service = new ConnectionService(cache, guard, probe, CLOCK);
        var endpoint = realEndpoint();
        var setting = new ServiceSetting(endpoint, true, 5);
        assertEquals(Status.OK, await(service.probe(setting)).status());
        credentials.delayedStatus = new CompletableFuture<>();

        var ready = service.readyForDispatch(setting);
        cache.invalidate(endpoint);
        credentials.delayedStatus.complete(new Result<>(Status.OK, CredentialState.PRESENT,
                null));

        var result = await(ready);
        assertEquals(Status.FAILED, result.status());
        assertTrue(service.cached(setting).isEmpty());
    }

    @Test
    void borrowedSecretIsWipedAfterUseAndStatusNeverNeedsPlaintext() {
        var credentials = new FakeCredentials(CredentialState.PRESENT);
        var cache = new EndpointCapabilityCache();
        var guard = new CredentialGuard(credentials, cache);
        Endpoint endpoint = realEndpoint();
        var observed = new char[1][];

        assertEquals(Status.OK, await(guard.use(endpoint, secret -> {
            assertEquals("borrowed-test-secret", new String(secret));
            observed[0] = secret;
        })).status());

        assertNotNull(credentials.lastBorrowed);
        assertArrayEquals(observed[0], credentials.lastBorrowed);
        assertTrue(allZero(credentials.lastBorrowed));
        var status = await(guard.status(endpoint));
        assertEquals(CredentialState.PRESENT, status.value());
        assertEquals(Status.OK, await(guard.requirePresent(endpoint)).status());
    }

    private static boolean allZero(char[] chars) {
        for (char value : chars) {
            if (value != '\0') {
                return false;
            }
        }
        return true;
    }

    private static Endpoint realEndpoint() {
        return new Endpoint(UUID.randomUUID(), Mode.REAL, "https://provider.invalid/v1", "test-image");
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().join();
    }

    private static final class CountingProbe implements ProviderProbe {
        private final ProviderCapabilities capabilities;
        private final AtomicInteger calls = new AtomicInteger();
        private boolean fail;

        private CountingProbe(ProviderCapabilities capabilities) {
            this.capabilities = capabilities;
        }

        @Override
        public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
            calls.incrementAndGet();
            if (fail) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        ProviderResults.failed(Code.PROVIDER_UNAVAILABLE, "controlled failure"));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, capabilities, null));
        }
    }

    private static final class ManualProbe implements ProviderProbe {
        final List<CompletableFuture<Result<ProviderCapabilities>>> calls = new ArrayList<>();

        @Override
        public CompletionStage<Result<ProviderCapabilities>> probe(ServiceSetting setting) {
            var future = new CompletableFuture<Result<ProviderCapabilities>>();
            calls.add(future);
            return future;
        }
    }

    private static final class FakeCredentials implements CredentialStore {
        private CredentialState state;
        private char[] lastSetCopy;
        private char[] lastBorrowed;
        private int statusCalls;
        private boolean failStatus;
        private CompletableFuture<Result<CredentialState>> delayedStatus;

        private FakeCredentials(CredentialState state) {
            this.state = state;
        }

        @Override
        public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            statusCalls++;
            if (delayedStatus != null) {
                return delayedStatus;
            }
            if (failStatus) {
                return java.util.concurrent.CompletableFuture.failedFuture(
                        new IllegalStateException("controlled status failure"));
            }
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, state, null));
        }

        @Override
        public CompletionStage<Result<Unit>> set(Endpoint service, char[] secret) {
            lastSetCopy = secret;
            state = CredentialState.PRESENT;
            return ok();
        }

        @Override
        public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            if (state != CredentialState.PRESENT) {
                return java.util.concurrent.CompletableFuture.completedFuture(
                        ProviderResults.failed(Code.CREDENTIAL_UNAVAILABLE, "no credential"));
            }
            char[] borrowed = "borrowed-test-secret".toCharArray();
            lastBorrowed = borrowed;
            authorized.accept(borrowed);
            return ok();
        }

        @Override
        public CompletionStage<Result<Unit>> remove(Endpoint service) {
            state = CredentialState.ABSENT;
            return ok();
        }

        private static CompletionStage<Result<Unit>> ok() {
            return java.util.concurrent.CompletableFuture.completedFuture(
                    new Result<>(Status.OK, Unit.DONE, null));
        }
    }
}
