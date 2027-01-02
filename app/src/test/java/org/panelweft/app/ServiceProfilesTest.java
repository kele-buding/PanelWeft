package org.panelweft.app;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.api.*;
import org.panelweft.generation.provider.*;
import org.panelweft.generation.workspace.ServicePreferences;

import static java.util.concurrent.CompletableFuture.completedFuture;
import static org.junit.jupiter.api.Assertions.*;
import static org.panelweft.core.Results.ok;
import static org.panelweft.generation.LocalGeneration.MOCK;

/** No Keychain, Credential Manager, environment key or network is used in this suite. */
class ServiceProfilesTest {
    private static final String SERVER = "https://dashscope.aliyuncs.com";
    private static final String ABROAD = "https://dashscope-intl.aliyuncs.com";
    private static final String NO_LOG = "test-vault-diagnostic";
    private static final Parameters WIDE = new Parameters(1, 1280, 960, null);
    @TempDir Path home;
    private final UUID owner = UUID.randomUUID();
    private final Vault vault = new Vault();

    private static final class Vault implements NativeCredentialStore.Vault {
        final Map<String, char[]> slots = new ConcurrentHashMap<>();
        int reads, writes;
        boolean denyRead, putThenFail, denyRemove;

        @Override public char[] read(String account) {
            reads++;
            if (denyRead) throw new SecurityException(NO_LOG);
            var old = slots.get(account);
            return old == null ? null : old.clone();
        }

        @Override public void put(String account, char[] value) {
            writes++;
            slots.put(account, value.clone());
            if (putThenFail) throw new IllegalStateException(NO_LOG);
        }

        @Override public void remove(String account) {
            if (denyRemove) throw new SecurityException(NO_LOG);
            var detached = slots.remove(account);
            if (detached != null) Arrays.fill(detached, '\0');
        }
    }

    private OutputPlatform window() { return new OutputPlatform(home, Optional::empty, () -> vault); }

    private ServiceSetting requested(long revision, String address) {
        return new ServiceSetting(new Endpoint(owner, Mode.REAL, address, BailianModels.DEFAULT_MODEL), true, revision);
    }

    private static <T> Result<T> waitFor(CompletionStage<Result<T>> promise) {
        return promise.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
    }

    private static <T> T value(CompletionStage<Result<T>> promise) {
        var result = waitFor(promise);
        assertEquals(Status.OK, result.status());
        return result.value();
    }

    private static void rejected(CompletionStage<? extends Result<?>> promise) {
        var result = promise.toCompletableFuture().orTimeout(10, TimeUnit.SECONDS).join();
        assertNotEquals(Status.OK, result.status());
        assertFalse(result.problem().message().contains(NO_LOG));
    }

    private static ServiceSetting real(OutputPlatform host) {
        var list = value(host.settings());
        assertEquals(2, list.size());
        assertTrue(list.contains(MOCK));
        assertTrue(list.getFirst().endpoint().id().compareTo(list.getLast().endpoint().id()) < 0);
        return list.stream().filter(s -> s.endpoint().mode() == Mode.REAL).findFirst().orElseThrow();
    }

    private static String sample() { return UUID.randomUUID().toString(); }

    private void assertNoSecrets(String... values) throws IOException {
        try (var files = Files.list(home)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String content = Files.readString(file);
                for (String secret : values) assertFalse(content.contains(secret));
                assertFalse(file.toString().endsWith(".tmp"));
            }
        }
    }

    @Test void firstSaveRestoresSettingsAndDefaultsWithoutTouchingCredentials() {
        try (var window = window()) {
            assertEquals(List.of(MOCK), value(window.settings()));
            rejected(window.configure(MOCK));
            rejected(window.configure(requested(1, SERVER)));
            var saved = value(window.configure(requested(0, "  HTTPS://DASHSCOPE.ALIYUNCS.COM:443/api/v1/  "), WIDE));
            assertEquals(requested(1, SERVER), saved);
            rejected(window.configure(requested(0, SERVER)));
            assertEquals(saved, real(window));
        }
        try (var reopened = window()) {
            var saved = real(reopened);
            assertEquals(requested(1, SERVER), saved);
            assertEquals(WIDE, reopened.defaults(saved));
            assertEquals(requested(2, SERVER), value(reopened.configure(saved)));
            assertEquals(WIDE, reopened.defaults(real(reopened)));
            assertEquals(0, vault.reads + vault.writes);
            assertTrue(reopened.settingsWarning().isEmpty());
        }
    }

    @Test void staleModelAddressOrInvalidDefaultsNeverReplaceTheLastSettings() {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            for (String bad : List.of("http://dashscope.aliyuncs.com", SERVER + "?key=" + NO_LOG,
                    "https://private@example.invalid", SERVER + "/api/v1/api/v1", "https://localhost"))
                rejected(host.configure(requested(1, bad)));
            rejected(host.configure(new ServiceSetting(new Endpoint(UUID.randomUUID(), Mode.REAL, SERVER,
                    BailianModels.DEFAULT_MODEL), true, 1)));
            rejected(host.configure(new ServiceSetting(new Endpoint(owner, Mode.REAL, SERVER, "unknown"), true, 1)));
            rejected(host.configure(saved, new Parameters(1, 10, 10, null)));
            rejected(host.configure(saved, new Parameters(3, 1024, 1024, null)));
            assertEquals(saved, real(host));
            assertEquals(ServicePreferences.DEFAULTS, host.defaults(saved));
        }
    }

    @Test void rotationRemovalAndReopenPreserveOnlyAnOpaqueBinding() throws IOException {
        var first = sample();
        var second = sample();
        var saved = requested(1, SERVER);
        try (var host = window()) {
            assertEquals(saved, value(host.configure(requested(0, SERVER))));
            var chars = first.toCharArray();
            value(host.credentials().set(saved.endpoint(), chars));
            assertArrayEquals(new char[chars.length], chars);
            assertEquals(requested(2, SERVER), real(host));
            assertNoSecrets(first);
        }
        try (var host = window()) {
            var store = host.credentials();
            assertEquals(CredentialState.PRESENT, value(store.status(saved.endpoint())));
            var borrowed = new AtomicReference<char[]>();
            value(store.use(saved.endpoint(), chars -> {
                borrowed.set(chars);
                assertTrue(Arrays.equals(first.toCharArray(), chars));
            }));
            assertArrayEquals(new char[first.length()], borrowed.get());
            value(store.set(saved.endpoint(), second.toCharArray()));
            assertEquals(requested(3, SERVER), real(host));
            assertEquals(1, vault.slots.size());
            value(store.use(saved.endpoint(), chars -> assertTrue(Arrays.equals(second.toCharArray(), chars))));
            assertNoSecrets(first, second);
            value(store.remove(saved.endpoint()));
            assertEquals(requested(4, SERVER), real(host));
            assertEquals(CredentialState.ABSENT, value(store.status(saved.endpoint())));
            assertTrue(vault.slots.isEmpty());
            rejected(store.use(saved.endpoint(), chars -> fail()));
        }
    }

    @Test void movingToAnotherReceiverAndBackCannotResurrectOldCredentials() {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            var store = host.credentials();
            value(store.set(saved.endpoint(), sample().toCharArray()));
            var moved = value(host.configure(requested(2, ABROAD)));
            rejected(store.use(saved.endpoint(), chars -> fail()));
            rejected(store.use(moved.endpoint(), chars -> fail()));
            assertEquals(CredentialState.ABSENT, value(store.status(moved.endpoint())));
            var oldChars = sample().toCharArray();
            rejected(store.set(saved.endpoint(), oldChars));
            assertArrayEquals(new char[oldChars.length], oldChars);
            var back = value(host.configure(requested(3, SERVER)));
            rejected(store.use(back.endpoint(), chars -> fail()));
            assertTrue(vault.slots.isEmpty());
        }
    }

    @Test void revisionCheckedAtBorrowEvenBeforeDelayedWindowInvalidation() {
        try (var first = window(); var next = window()) {
            var saved = value(first.configure(requested(0, SERVER)));
            var creds = first.credentials();
            value(creds.set(saved.endpoint(), sample().toCharArray()));
            var seen = real(first);
            var cache = new EndpointCapabilityCache();
            var guard = new CredentialGuard(creds, cache);
            var connection = new ConnectionService(cache, guard,
                    setting -> completedFuture(ok(BailianModels.require(setting.endpoint().model()).capabilities())),
                    Clock.systemUTC());
            var tested = value(connection.probe(seen));
            value(next.credentials().set(saved.endpoint(), sample().toCharArray()));
            assertSame(tested, cache.find(seen).orElseThrow());
            rejected(guard.boundTo(tested).use(saved.endpoint(), chars -> fail()));
            rejected(guard.use(seen, chars -> fail()));
            rejected(guard.remove(seen));
            assertEquals(requested(3, SERVER), real(next));
            value(guard.use(real(next), chars -> assertTrue(chars.length > 0)));
        }
    }

    @Test void concurrentEditsShareOneRevisionAndEventsStayWithinTheApplicationHome() {
        var events = new CopyOnWriteArrayList<ServiceSetting>();
        var unrelated = new AtomicInteger();
        try (var one = window(); var another = new OutputPlatform(home.resolve("other"), Optional::empty, () -> vault)) {
            another.onSettingsChanged(ignored -> unrelated.incrementAndGet());
            try (var two = window()) {
                two.onSettingsChanged(events::add);
                var base = value(one.configure(requested(0, SERVER), WIDE));
                assertEquals(WIDE, two.defaults(base));
                var first = new CredentialGuard(one.credentials(), new EndpointCapabilityCache());
                var second = new CredentialGuard(two.credentials(), new EndpointCapabilityCache());
                var left = first.set(base, sample().toCharArray());
                var right = second.set(base, sample().toCharArray());
                assertEquals(1, List.of(waitFor(left), waitFor(right)).stream().filter(r -> r.status() == Status.OK).count());
                assertEquals(1, vault.writes);
                assertEquals(List.of(base, requested(2, SERVER)), events);
                assertEquals(WIDE, two.defaults(real(two)));
                rejected(two.configure(base));
            }
            value(one.configure(real(one)));
            assertEquals(2, events.size());
            assertEquals(0, unrelated.get());
        }
    }

    @Test void deniedVaultAndInvalidSecretsNeverFallBackToTheFileSystem() throws IOException {
        var fake = sample();
        try (var host = new OutputPlatform(home, Optional::empty, () -> null)) {
            assertFalse(value(host.capabilities()).credentialAvailable());
            var saved = value(host.configure(requested(0, SERVER)));
            var secret = fake.toCharArray();
            rejected(host.credentials().set(saved.endpoint(), secret));
            assertArrayEquals(new char[secret.length], secret);
            assertEquals(CredentialState.UNREADABLE, value(host.credentials().status(saved.endpoint())));
            assertEquals(saved, real(host));
            assertNoSecrets(fake);
        }
        try (var host = window()) {
            var saved = real(host);
            var input = (fake + "\n").toCharArray();
            rejected(host.credentials().set(saved.endpoint(), input));
            assertArrayEquals(new char[input.length], input);
            assertEquals(0, vault.writes);
        }
    }

    @Test void lostNativeWriteCannotSwitchTheActiveSlotOrItsRevision() throws IOException {
        var first = sample();
        var second = sample();
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), first.toCharArray()));
            vault.putThenFail = true;
            rejected(host.credentials().set(saved.endpoint(), second.toCharArray()));
            assertEquals(requested(2, SERVER), real(host));
            assertEquals(1, vault.slots.size());
            value(host.credentials().use(saved.endpoint(), chars -> assertTrue(Arrays.equals(first.toCharArray(), chars))));
            assertNoSecrets(first, second, NO_LOG);
        }
    }

    @Test void failedNativeCleanupStaysDetachedAndCanBeRetriedWithoutRecoveringTheSecret() throws IOException {
        var first = sample();
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), first.toCharArray()));
            vault.denyRemove = true;
            rejected(host.credentials().remove(saved.endpoint()));
            assertEquals(requested(3, SERVER), real(host));
            assertFalse(host.settingsWarning().isEmpty());
            rejected(host.credentials().use(saved.endpoint(), chars -> fail()));
            assertNoSecrets(first, NO_LOG);
        }
        try (var host = window()) {
            var saved = real(host);
            assertFalse(host.settingsWarning().isEmpty());
            vault.denyRemove = false;
            value(host.configure(saved));
            assertTrue(vault.slots.isEmpty());
            assertTrue(host.settingsWarning().isEmpty());
            assertNoSecrets(first);
        }
    }

    @Test void damagedConfigurationDefaultsToMockAndRequiresExplicitRebinding() throws IOException {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), sample().toCharArray()));
            Files.writeString(home.resolve(ServiceProfile.FILE), "provider=unexpected\nenabled=true\n");
            assertEquals(List.of(MOCK), value(host.settings()));
            assertTrue(host.settingsWarning().contains("损坏"));
            rejected(host.credentials().use(saved.endpoint(), chars -> fail()));
            rejected(host.configure(saved));
            value(host.configure(requested(0, SERVER)));
            assertTrue(host.settingsWarning().isEmpty());
            assertEquals(CredentialState.ABSENT, value(host.credentials().status(saved.endpoint())));
        }
    }

    @Test void blockedCommitPreservesThePreviouslyPublishedProfileAndCredential() throws IOException {
        String original = sample();
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER), WIDE));
            value(host.credentials().set(saved.endpoint(), original.toCharArray()));
            var before = Files.readAllBytes(home.resolve(ServiceProfile.FILE));
            // A failed write to the recovery journal cannot authorize a different receiver.
            Files.createDirectory(home.resolve("ai-service.cleanup"));
            rejected(host.configure(requested(2, ABROAD)));
            assertArrayEquals(before, Files.readAllBytes(home.resolve(ServiceProfile.FILE)));
            assertEquals(requested(2, SERVER), real(host));
            assertEquals(WIDE, host.defaults(real(host)));
            value(host.credentials().use(saved.endpoint(), chars -> assertTrue(Arrays.equals(original.toCharArray(), chars))));
        }
    }

    @Test void aCrashBeforePublicationRetiresOnlyTheUnpublishedSlotOnExplicitSave() throws IOException {
        String original = sample();
        String replacement = sample();
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), original.toCharArray()));
        }
        var active = ServiceProfile.read(home);
        var staged = new ServiceProfile(requested(3, SERVER), ServicePreferences.DEFAULTS, UUID.randomUUID());
        ServiceProfile.writeProperties(home.resolve("ai-service.cleanup"), ServiceProfiles.rotation(active, staged));
        vault.put(staged.account(), replacement.toCharArray());
        int reads = vault.reads;
        try (var host = window()) {
            var saved = real(host);
            assertEquals(2, saved.revision());
            assertFalse(host.settingsWarning().isEmpty());
            assertEquals(reads, vault.reads);
            assertEquals(2, vault.slots.size());
            assertNoSecrets(original, replacement);
            value(host.configure(saved));
            assertEquals(Set.of(active.account()), vault.slots.keySet());
            value(host.credentials().use(saved.endpoint(), chars -> assertTrue(Arrays.equals(original.toCharArray(), chars))));
            assertTrue(host.settingsWarning().isEmpty());
        }
    }

    @Test void heldProfileLockReturnsBusyWithoutMutatingSettingsOrCredentials() throws IOException {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            try (var channel = FileChannel.open(home.resolve("ai-service.lock"), StandardOpenOption.WRITE);
                 var lock = channel.lock()) {
                var input = sample().toCharArray();
                assertEquals(Code.RESOURCE_BUSY, waitFor(host.configure(saved)).problem().code());
                assertEquals(Code.RESOURCE_BUSY, waitFor(host.credentials().set(saved.endpoint(), input)).problem().code());
                assertArrayEquals(new char[input.length], input);
                assertEquals(0, vault.writes);
                assertEquals(saved, real(host));
            }
            assertEquals(requested(2, SERVER), value(host.configure(saved)));
        }
    }

    @Test void corruptCleanupCannotDeleteAnySlotOrBlockARepairingSave() throws IOException {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), sample().toCharArray()));
            var active = ServiceProfile.read(home);
            var other = new ServiceProfile(requested(3, SERVER), ServicePreferences.DEFAULTS, UUID.randomUUID());
            vault.put(other.account(), sample().toCharArray());
            var journal = home.resolve("ai-service.cleanup");
            for (String invalid : List.of("extra=" + other.account(), "revision=3", "prior=broken", "field=\\uZZZZ")) {
                var before = ServiceProfile.read(home);
                var next = new ServiceProfile(requested(before.setting().revision() + 1, SERVER),
                        ServicePreferences.DEFAULTS, other.slot());
                ServiceProfile.writeProperties(journal, ServiceProfiles.rotation(before, next));
                Files.writeString(journal, invalid + "\n", StandardOpenOption.APPEND);
                assertEquals(before.setting(), real(host));
                assertTrue(host.settingsWarning().contains("损坏"));
                value(host.configure(before.setting()));
                assertFalse(Files.exists(journal));
                assertTrue(host.settingsWarning().contains("损坏"));
                assertEquals(Set.of(active.account(), other.account()), vault.slots.keySet());
            }
            try (var files = Files.list(home)) {
                assertEquals(4, files.filter(f -> f.getFileName().toString().startsWith("ai-service.cleanup.invalid-")).count());
            }
            value(host.credentials().remove(saved.endpoint()));
            assertEquals(Set.of(other.account()), vault.slots.keySet());
            assertTrue(host.settingsWarning().isEmpty());
        }
    }

    @Test void probeAndGenerationCannotBorrowCredentialsForDisabledOrUnavailableServices() {
        try (var host = window()) {
            var saved = value(host.configure(requested(0, SERVER)));
            value(host.credentials().set(saved.endpoint(), sample().toCharArray()));
            vault.denyRead = true;
            assertEquals(CredentialState.UNREADABLE, value(host.credentials().status(saved.endpoint())));
            rejected(host.credentials().use(saved.endpoint(), ignored -> fail()));
            vault.denyRead = false;
            var disabled = value(host.configure(new ServiceSetting(saved.endpoint(), false, 2)));
            rejected(host.credentials().use(saved.endpoint(), ignored -> fail()));
            var credentials = new CredentialGuard(host.credentials(), new EndpointCapabilityCache());
            rejected(credentials.use(disabled, ignored -> fail()));
            assertTrue(value(host.settings()).contains(MOCK));
            value(credentials.remove(disabled));
            assertTrue(vault.slots.isEmpty());
        }
    }
}
