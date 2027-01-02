package org.panelweft.app;

import java.io.*;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import org.panelweft.api.*;
import org.panelweft.generation.provider.BailianImageProvider;
import org.panelweft.generation.provider.BailianModels;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static org.panelweft.generation.LocalGeneration.MOCK;

/** Inert, strictly typed application preferences. A slot is random and contains no key material. */
record ServiceProfile(ServiceSetting setting, Parameters parameters, UUID slot) {
    static final String FILE = "ai-service.properties";
    private static final String PROVIDER = "dashscope";
    private static final int LIMIT = 4096;

    ServiceProfile {
        var endpoint = setting.endpoint();
        if (setting.revision() < 1 || endpoint.mode() != Mode.REAL || endpoint.id().equals(MOCK.endpoint().id())
                || !endpoint.address().equals(BailianImageProvider.normalizeBaseUrl(endpoint.address()))
                || !Integer.valueOf(1).equals(parameters.count()) || parameters.aspect() != null)
            throw new IllegalArgumentException("Invalid image service");
        BailianImageProvider.validateOutput(BailianModels.require(endpoint.model()), parameters);
    }

    String account() {
        return account(setting.endpoint(), slot);
    }

    static String account(Endpoint endpoint, UUID slot) {
        return slot == null ? null : NativeCredentialStore.account(endpoint, PROVIDER + "|" + slot + "|");
    }

    static ServiceProfile read(Path home) throws IOException {
        Path file = home.resolve(FILE);
        if (Files.notExists(file, NOFOLLOW_LINKS)) return null;
        var values = readProperties(file);
        try {
            String enabled = values.getProperty("enabled");
            if (!PROVIDER.equals(values.getProperty("provider")) || !Set.of("false", "true").contains(enabled))
                throw new IllegalArgumentException();
            var endpoint = new Endpoint(UUID.fromString(values.getProperty("id")), Mode.REAL,
                    values.getProperty("address"), values.getProperty("model"));
            var setting = new ServiceSetting(endpoint, Boolean.parseBoolean(enabled),
                    Long.parseLong(values.getProperty("revision")));
            var parameters = new Parameters(1, number(values, "width"), number(values, "height"), null);
            var profile = new ServiceProfile(setting, parameters,
                    values.containsKey("slot") ? UUID.fromString(values.getProperty("slot")) : null);
            if (!values.equals(profile.properties())) throw new IllegalArgumentException();
            return profile;
        } catch (RuntimeException malformed) {
            throw new InvalidPropertiesFormatException("Invalid image service configuration");
        }
    }

    private static Integer number(Properties values, String name) {
        return values.containsKey(name) ? Integer.valueOf(values.getProperty(name)) : null;
    }

    private Properties properties() {
        var values = new Properties();
        Endpoint endpoint = setting.endpoint();
        values.setProperty("provider", PROVIDER);
        values.setProperty("address", endpoint.address());
        values.setProperty("id", endpoint.id().toString());
        values.setProperty("model", endpoint.model());
        values.setProperty("enabled", Boolean.toString(setting.enabled()));
        values.setProperty("revision", Long.toString(setting.revision()));
        values.setProperty("count", "1");
        if (parameters.width() != null) {
            values.setProperty("width", parameters.width().toString());
            values.setProperty("height", parameters.height().toString());
        }
        if (slot != null) values.setProperty("slot", slot.toString());
        return values;
    }

    void publish(Path home) throws IOException {
        writeProperties(home.resolve(FILE), properties());
    }

    static Properties readProperties(Path path) throws IOException {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw new IOException("Inaccessible image service file");
        try (var in = Files.newInputStream(path, NOFOLLOW_LINKS)) {
            var bytes = in.readNBytes(LIMIT + 1);
            if (bytes.length > LIMIT) throw new InvalidPropertiesFormatException("Image service file too large");
            var values = new Properties() {
                @Override public synchronized Object put(Object key, Object value) {
                    if (containsKey(key)) throw new IllegalArgumentException("Duplicate image service field");
                    return super.put(key, value);
                }
            };
            values.load(new ByteArrayInputStream(bytes));
            return values;
        } catch (IllegalArgumentException malformed) {
            throw new InvalidPropertiesFormatException("Malformed image service file");
        }
    }

    static void writeProperties(Path destination, Properties properties) throws IOException {
        Path temp = Files.createTempFile(destination.getParent(), ".ai-service-", ".tmp");
        try {
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, NOFOLLOW_LINKS)) {
                properties.store(Channels.newOutputStream(channel), null);
                channel.force(true);
            }
            Files.move(temp, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
