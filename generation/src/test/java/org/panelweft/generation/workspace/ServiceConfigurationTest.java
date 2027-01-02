package org.panelweft.generation.workspace;

import java.lang.reflect.Proxy;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.generation.LocalGeneration;
import org.panelweft.generation.provider.*;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.generation.LocalGeneration.MOCK;
import static org.panelweft.generation.workspace.ServiceConfiguration.DEFAULT_ADDRESS;

class ServiceConfigurationTest {
    private static final String DIAGNOSTIC = "untrusted-host-diagnostic";
    private final Host host = new Host();
    private final EndpointCapabilityCache cache = new EndpointCapabilityCache();
    private final CredentialGuard credentials = new CredentialGuard(host, cache);
    private int probes;
    private ProviderProbe provider = setting -> completedFuture(ok(
            BailianModels.require(setting.endpoint().model()).capabilities()));
    private final ConnectionService connections = new ConnectionService(cache, credentials, setting -> {
        probes++;
        return provider.probe(setting);
    }, Clock.systemUTC());
    private final ServiceConfiguration config = new ServiceConfiguration(
            host.platform(), credentials, connections, cache::invalidate);

    @Test void mockNeverReadsRealConfigurationCredentialOrProvider() {
        assertEquals(LocalGeneration.MOCK, value(config.probe(MOCK)).setting());
        assertEquals(0, host.reads + host.writes + host.statuses + host.changes + probes);
        assertTrue(cache.find(MOCK).isPresent());
        rejected(config.save(null, MOCK));
        rejected(config.remove(MOCK));
        assertTrue(cache.find(MOCK).isPresent());
        assertEquals(0, host.statuses + host.changes + host.writes);
    }

    @Test void addressAndModelAllowListCheckedBeforeSavingOrReadingCredentials() {
        for (String model : BailianModels.modelNames()) {
            for (String address : List.of(DEFAULT_ADDRESS, "https://dashscope-intl.aliyuncs.com/api/v1",
                    "https://workspace.cn-beijing.maas.aliyuncs.com" + BailianImageProvider.ENDPOINT_PATH)) {
                var valid = config.draft(null, address, model, true);
                assertEquals(Status.OK, valid.status());
                assertEquals(0, valid.value().revision());
            }
        }
        for (String invalid : List.of("", "http://dashscope.aliyuncs.com", "https://127.0.0.1",
                DEFAULT_ADDRESS + ".example.org", "https://user@dashscope.aliyuncs.com",
                DEFAULT_ADDRESS + "/?" + DIAGNOSTIC, DEFAULT_ADDRESS + "#fragment",
                DEFAULT_ADDRESS + ":8443", DEFAULT_ADDRESS + "/api/v1/unsafe")) {
            var failure = config.draft(null, invalid, BailianModels.DEFAULT_MODEL, true);
            assertEquals(Status.FAILED, failure.status());
            assertFalse(failure.problem().message().contains(DIAGNOSTIC));
        }
        assertEquals(Status.FAILED, config.draft(null, DEFAULT_ADDRESS, "custom", true).status());
        host.saved = new ServiceSetting(new Endpoint(MOCK.endpoint().id(), Mode.REAL, DEFAULT_ADDRESS,
                BailianModels.DEFAULT_MODEL), true, 1);
        rejected(config.load());
        assertEquals(0, host.statuses + host.changes + host.writes);
    }

    @Test void splitHostRotatesAndDeletesWithVerifiedRevisionAndInvalidatesEachProbe() {
        assertNull(value(config.load()).setting());
        var saved = save();
        assertEquals(1, saved.revision());
        rejected(config.probe(saved));
        assertEquals(0, probes);
        char[] input = sample();
        var first = value(config.set(saved, input));
        assertWiped(input);
        assertWiped(host.received);
        assertEquals(CredentialState.PRESENT, first.credential());
        assertEquals(2, first.setting().revision());
        assertEquals(0, probes);
        assertTrue(cache.find(first.setting()).isEmpty());
        value(config.probe(first.setting()));
        assertTrue(cache.find(first.setting()).isPresent());
        var replaced = value(config.set(first.setting(), sample()));
        assertWiped(host.received);
        assertEquals(3, replaced.setting().revision());
        assertTrue(cache.find(first.setting()).isEmpty());
        rejected(connections.readyForDispatch(replaced.setting()));
        value(config.probe(replaced.setting()));
        var removed = value(config.remove(replaced.setting()));
        assertEquals(CredentialState.ABSENT, removed.credential());
        assertEquals(4, removed.setting().revision());
        assertTrue(cache.find(replaced.setting()).isEmpty());
        rejected(config.probe(removed.setting()));
        assertEquals(2, probes);
        assertEquals(4, host.writes);
    }

    @Test void integratedHostVersionIsUsedWithoutAnExtraConfigurationWrite() {
        host.integrated = true;
        var saved = save();
        var first = value(config.set(saved, sample())).setting();
        var second = value(config.remove(first)).setting();
        assertEquals(3, second.revision());
        assertEquals(1, host.writes);
    }

    @Test void staleFormsCannotWriteSecretsOrReplaceCurrentConfiguration() {
        var previous = save();
        host.saved = advanced(previous);
        var edit = config.draft(previous, DEFAULT_ADDRESS, "wan2.7-image-pro", false).value();
        rejected(config.save(previous, edit));
        var stale = sample();
        rejected(config.set(previous, stale));
        assertWiped(stale);
        rejected(config.remove(previous));
        rejected(config.probe(previous));
        assertEquals(1, host.writes);
        assertEquals(0, host.changes + probes);
    }

    @Test void unsavedOrInvalidSecretIsClearedImmediatelyEvenWhenCallerStopsWaiting() {
        var saved = save();
        var invalid = new char[] { 'a', ' ', 'b' };
        rejected(config.set(saved, invalid));
        assertWiped(invalid);
        assertEquals(0, host.changes);
        host.pending = new CompletableFuture<>();
        char[] input = sample();
        var result = config.set(saved, input);
        assertWiped(input);
        assertTrue(result.toCompletableFuture().cancel(false));
        host.pending.complete(ok(Unit.DONE));
        assertEquals(2, value(result).setting().revision());
        assertWiped(host.received);
    }

    @Test void lostCredentialResponseIsSanitizedAndRequiresExplicitCorrection() {
        var saved = value(config.set(save(), sample())).setting();
        value(config.probe(saved));
        host.failChange = true;
        int before = host.statuses;
        rejected(config.set(saved, sample()));
        assertEquals(before + 1, host.statuses);
        assertEquals(2, host.changes);
        assertWiped(host.received);
        assertTrue(config.uncertain());
        assertTrue(cache.find(saved).isEmpty());
        assertEquals(CredentialState.PRESENT, value(config.load()).credential());
        rejected(config.probe(saved));
        assertEquals(1, probes);
        host.failChange = false;
        var corrected = value(config.set(saved, sample())).setting();
        assertFalse(config.uncertain());
        value(config.probe(corrected));
    }

    @Test void unverifiedCredentialRevisionPreventsProbeEvenWhenCredentialIsPresent() {
        var saved = save();
        host.rejectWrites = true;
        rejected(config.set(saved, sample()));
        assertTrue(config.uncertain());
        assertEquals(CredentialState.PRESENT, value(config.load()).credential());
        rejected(config.probe(saved));
        assertEquals(0, probes);
    }

    @Test void disabledConfigurationAndChangedModelDoNotReusePreviousCapabilities() {
        var saved = value(config.set(save(), sample())).setting();
        value(config.probe(saved));
        var request = config.draft(saved, DEFAULT_ADDRESS, "qwen-image-3.0-pro", false).value();
        var disabled = value(config.save(saved, request)).setting();
        assertEquals(saved.endpoint().id(), disabled.endpoint().id());
        assertTrue(cache.find(saved).isEmpty());
        rejected(config.probe(disabled));
        assertEquals(1, probes);
    }

    @Test void changedHostConsultsTheNewBindingAndCannotReuseProofOrCredential() {
        var original = value(config.set(save(), sample())).setting();
        value(config.probe(original));
        var update = config.draft(original, "https://dashscope-intl.aliyuncs.com", original.endpoint().model(), true);
        var moved = value(config.save(original, update.value()));
        assertEquals(CredentialState.ABSENT, moved.credential());
        assertTrue(cache.find(original).isEmpty());
        rejected(config.probe(moved.setting()));
        assertEquals(1, probes);
    }

    @Test void discoveringUnreadableCredentialsRevokesPreviousProof() {
        var saved = value(config.set(save(), sample())).setting();
        value(config.probe(saved));
        host.statusFailure = true;
        assertEquals(CredentialState.UNREADABLE, value(config.load()).credential());
        assertTrue(cache.find(saved).isEmpty());
        host.statusFailure = false;
        rejected(connections.readyForDispatch(saved));
    }

    @Test void unknownCapabilityAndServiceFailuresDoNotExposeDiagnostics() {
        var saved = value(config.set(save(), sample())).setting();
        provider = ignored -> completedFuture(ok(ProviderCapabilities.unknown()));
        rejected(config.probe(saved));
        assertTrue(cache.find(saved).isEmpty());
        provider = ignored -> { throw new IllegalStateException(DIAGNOSTIC); };
        rejected(config.probe(saved));
        host.statusFailure = true;
        assertEquals(CredentialState.UNREADABLE, value(config.load()).credential());
        rejected(config.probe(saved));
        host.failReading = true;
        rejected(config.load());
    }

    @Test void staleProbeCannotAuthorizeChangedConfigurationOrRevokeNewerProbe() {
        var saved = value(config.set(save(), sample())).setting();
        var capabilities = BailianModels.require(saved.endpoint().model()).capabilities();
        var first = new CompletableFuture<Result<ProviderCapabilities>>();
        var started = new CompletableFuture<Boolean>();
        provider = ignored -> {
            started.complete(true);
            return first;
        };
        var stale = config.probe(saved);
        await(started);
        provider = ignored -> completedFuture(ok(capabilities));
        var verified = value(config.probe(saved));
        first.complete(ok(capabilities));
        rejected(stale);
        assertSame(verified, cache.find(saved).orElseThrow());
        provider = ignored -> {
            host.saved = advanced(saved);
            return completedFuture(ok(capabilities));
        };
        rejected(config.probe(saved));
        assertTrue(cache.find(saved).isEmpty());
    }

    @Test void failedProbeOnlyDisplaysLocalMessagesAndNeverUsesExternalDiagnostics() {
        var saved = value(config.set(save(), sample())).setting();
        provider = ignored -> completedFuture(problem("凭据无效，请核对密钥与地域"));
        var known = await(config.probe(saved));
        assertEquals(Code.CREDENTIAL_UNAVAILABLE, known.problem().code());
        assertEquals("凭据无效，请核对密钥与地域", known.problem().message());
        provider = ignored -> completedFuture(problem(DIAGNOSTIC));
        rejected(config.probe(saved));
        assertTrue(cache.find(saved).isEmpty());
    }

    @Test void delayedSettingsLookupCannotStartAnOlderProbeAfterANewerOneFinished() {
        var saved = value(config.set(save(), sample())).setting();
        var slow = new CompletableFuture<Result<List<ServiceSetting>>>();
        host.delayedRead = slow;
        var old = config.probe(saved);
        await(host.readStarted);
        var latest = value(config.probe(saved));
        slow.complete(ok(List.of(MOCK, saved)));
        rejected(old);
        assertSame(latest, cache.find(saved).orElseThrow());
        assertEquals(1, probes);
    }

    private static Result<ProviderCapabilities> problem(String message) {
        return new Result<>(Status.FAILED, null, new Problem(Code.CREDENTIAL_UNAVAILABLE, message, null,
                UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private ServiceSetting save() {
        var draft = config.draft(null, DEFAULT_ADDRESS, BailianModels.DEFAULT_MODEL, true).value();
        return value(config.save(null, draft)).setting();
    }

    private static char[] sample() { return UUID.randomUUID().toString().toCharArray(); }

    private static void assertWiped(char[] input) {
        for (char c : input) assertTrue(c == '\0', "temporary array retained data");
    }

    private static <T> T await(CompletionStage<T> stage) {
        return stage.toCompletableFuture().orTimeout(5, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> stage) {
        Result<T> result = await(stage);
        assertEquals(Status.OK, result.status());
        return result.value();
    }

    private static void rejected(CompletionStage<? extends Result<?>> stage) {
        var result = await(stage);
        assertEquals(Status.FAILED, result.status());
        assertFalse(result.problem().message().contains(DIAGNOSTIC));
    }

    private static ServiceSetting advanced(ServiceSetting setting) {
        return new ServiceSetting(setting.endpoint(), setting.enabled(), setting.revision() + 1);
    }

    private static <T> Result<T> ok(T value) { return new Result<>(Status.OK, value, null); }

    private static final class Host implements CredentialStore {
        private ServiceSetting saved;
        private Endpoint bound;
        private char[] received;
        private CompletableFuture<Result<Unit>> pending;
        private CompletableFuture<Result<List<ServiceSetting>>> delayedRead;
        private final CompletableFuture<Void> readStarted = new CompletableFuture<>();
        private int reads, writes, statuses, changes;
        private boolean integrated, statusFailure, failChange, rejectWrites, failReading;

        PlatformService platform() {
            return (PlatformService) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class<?>[] { PlatformService.class }, (proxy, method, args) -> switch (method.getName()) {
                        case "settings" -> {
                            reads++;
                            if (failReading) throw new IllegalStateException(DIAGNOSTIC);
                            if (delayedRead != null) {
                                var pendingRead = delayedRead;
                                delayedRead = null;
                                readStarted.complete(null);
                                yield pendingRead;
                            }
                            yield completedFuture(ok(saved == null ? List.of(MOCK) : List.of(MOCK, saved)));
                        }
                        case "configure" -> {
                            writes++;
                            var requested = (ServiceSetting) args[0];
                            if (rejectWrites || requested.revision() != (saved == null ? 0 : saved.revision())) {
                                throw new IllegalStateException(DIAGNOSTIC);
                            }
                            saved = advanced(requested);
                            yield completedFuture(ok(saved));
                        }
                        default -> throw new AssertionError("unexpected platform operation");
                    });
        }

        @Override public CompletionStage<Result<CredentialState>> status(Endpoint service) {
            statuses++;
            if (statusFailure) throw new IllegalStateException(DIAGNOSTIC);
            boolean present = bound != null && bound.id().equals(service.id()) && bound.address().equals(service.address());
            return completedFuture(ok(present ? CredentialState.PRESENT : CredentialState.ABSENT));
        }

        @Override public CompletionStage<Result<Unit>> set(Endpoint service, char[] secret) {
            received = secret;
            bound = service;
            return changed();
        }

        @Override public CompletionStage<Result<Unit>> remove(Endpoint service) {
            bound = null;
            return changed();
        }

        private CompletionStage<Result<Unit>> changed() {
            changes++;
            if (integrated) saved = advanced(saved);
            if (failChange) throw new IllegalStateException(DIAGNOSTIC);
            return pending == null ? completedFuture(ok(Unit.DONE)) : pending;
        }

        @Override public CompletionStage<Result<Unit>> use(Endpoint service, Consumer<char[]> authorized) {
            throw new AssertionError("settings cannot access stored secrets");
        }
    }
}
