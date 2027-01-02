package org.panelweft.generation.candidate;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.panelweft.api.Code;
import org.panelweft.api.Media;
import org.panelweft.api.Status;
import org.panelweft.generation.provider.BailianImages;
import org.panelweft.generation.provider.RawImage;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class BailianDownloadTest {
    private static final String HOST = "dashscope-result-bj.oss-cn-beijing.aliyuncs.com";
    private static final String MARKER = "test-only-signed-url";

    @Test void onlyHttpsDashScopeResultBucketsAreSupported() {
        for (String host : List.of(HOST, "dashscope-result-sz.oss-cn-shenzhen.aliyuncs.com",
                "dashscope-result-singapore.oss-ap-southeast-1.aliyuncs.com:443")) {
            assertTrue(BailianImages.trusted(URI.create("https://" + host + "/task-token/file.png?Signature=xxx")));
        }
        for (String url : List.of("https://other.oss-cn-beijing.aliyuncs.com/file.png",
                "https://dashscope-result-bj.oss-cn-beijing-internal.aliyuncs.com/file.png",
                "https://ecs.aliyuncs.com/file.png", "https://" + HOST + ".evil.invalid/file.png",
                "https://127.0.0.1/file.png", "https://[::1]/file.png", "https://u@" + HOST + "/file.png",
                "http://" + HOST + "/file.png", "https://" + HOST + ":9443/file.png",
                "https://" + HOST + "/file.png#private", "https://" + HOST + "/file.png?token=sk-test-key")) {
            assertFalse(BailianImages.trusted(URI.create(url)));
        }
    }

    @Test void expiredReferenceFailsBeforeAnyGetOrDisclosure() {
        try (var client = HttpClient.newHttpClient()) {
            var fetch = new JdkRemoteImageFetcher(client, Duration.ofSeconds(5), 4096, uri -> true);
            var reply = fetch.fetch("http://127.0.0.1:1/test?Expires=1&Signature=" + MARKER, Media.PNG)
                    .toCompletableFuture().join();
            assertEquals(Code.FORBIDDEN, reply.problem().code());
            assertTrue(reply.problem().message().contains("已过期"));
            assertFalse(reply.problem().message().contains(MARKER));
        }
    }

    @ParameterizedTest @ValueSource(ints = {2048, 4096})
    void retrievesOneEncodedPngWithoutAuthenticationAndPublishesWithoutFragments(
            int size, @TempDir Path directory) throws Exception {
        byte[] png = png(size);
        var count = new AtomicInteger();
        var authorization = new AtomicReference<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/result", exchange -> {
            count.incrementAndGet();
            authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.getResponseHeaders().add("Content-Type", "image/png");
            exchange.sendResponseHeaders(200, png.length);
            try (exchange) { exchange.getResponseBody().write(png); }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var fetch = new JdkRemoteImageFetcher(client, Duration.ofSeconds(5), ResponseStore.DEFAULT_MAX_BYTES,
                    uri -> "127.0.0.1".equals(uri.getHost()));
            String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/result?Signature=" + MARKER;
            var reply = fetch.fetch(url, Media.PNG).toCompletableFuture().join();
            assertEquals(Status.OK, reply.status());
            assertEquals(1, count.get());
            assertNull(authorization.get());
            assertArrayEquals(png, reply.value().bytes());
            var store = new ResponseStore(directory);
            var staged = store.stage(reply.value(), "test.part");
            store.publish(staged);
            assertFalse(Files.exists(staged.part()));
            assertArrayEquals(png, Files.readAllBytes(staged.finalPath()));
        } finally {
            server.stop(0);
        }
    }

    @Test void nonImagesTruncationAndRedirectsNeverReachLanding() throws Exception {
        var reached = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] png = png(32);
        server.createContext("/next", exchange -> {
            reached.incrementAndGet();
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.createContext("/expired", exchange -> {
            exchange.sendResponseHeaders(403, -1);
            exchange.close();
        });
        server.createContext("/redirect", exchange -> {
            exchange.getResponseHeaders().add("Location", "/next");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/data", exchange -> {
            String path = exchange.getRequestURI().getPath();
            byte[] body = path.endsWith("short") ? Arrays.copyOf(png, png.length - 3) : "<html>error</html>".getBytes();
            exchange.getResponseHeaders().add("Content-Type", path.endsWith("page") ? "text/html" : "image/png");
            exchange.sendResponseHeaders(200, body.length);
            try (exchange) { exchange.getResponseBody().write(body); }
        });
        server.start();
        try (var client = HttpClient.newHttpClient()) {
            var fetch = new JdkRemoteImageFetcher(client, Duration.ofSeconds(5), 4096, uri -> true);
            String root = "http://127.0.0.1:" + server.getAddress().getPort();
            for (String path : List.of("/redirect", "/expired", "/data/page", "/data/fake", "/data/short")) {
                var result = fetch.fetch(root + path + "?Signature=" + MARKER, Media.PNG).toCompletableFuture().join();
                assertEquals(Status.FAILED, result.status());
                assertFalse(result.problem().message().contains(MARKER));
                if (path.startsWith("/data/")) assertEquals(Code.RESOURCE_UNREADABLE, result.problem().code());
                if (path.equals("/expired")) assertEquals(Code.FORBIDDEN, result.problem().code());
            }
            assertEquals(0, reached.get());
        } finally {
            server.stop(0);
        }
    }

    @Test void interruptedWriterRemovesOnlyItsOwnUnpublishedPart(@TempDir Path directory) throws Exception {
        var store = new ResponseStore(directory);
        var existing = Files.write(store.path("earlier.part"), new byte[]{8});
        var image = new RawImage(Media.PNG, png(4));
        assertThrows(IOException.class, () -> store.stage(image, "earlier.part"));
        try {
            Thread.currentThread().interrupt();
            assertThrows(IOException.class, () -> store.stage(image, "new.part"));
        } finally {
            Thread.interrupted();
        }
        assertFalse(Files.exists(store.path("new.part")));
        assertArrayEquals(new byte[]{8}, Files.readAllBytes(existing));
    }

    @Test void publicationRechecksStagedBytesAndProtectsANewerFile(@TempDir Path directory) throws Exception {
        var store = new ResponseStore(directory);
        var image = new RawImage(Media.PNG, png(8));
        var staged = store.stage(image, "check.part");
        Files.writeString(staged.finalPath(), "other");
        assertThrows(IOException.class, () -> store.publish(staged));
        assertEquals("other", Files.readString(staged.finalPath()));
        assertArrayEquals(image.bytes(), Files.readAllBytes(staged.part()));
        Files.delete(staged.finalPath());
        Files.writeString(staged.part(), "truncated");
        assertThrows(IOException.class, () -> store.publish(staged));
        assertFalse(Files.exists(staged.finalPath()));
        assertEquals("truncated", Files.readString(staged.part()));
    }

    @Test void onlyTheAncestorsOfTheResponseFolderMayBeAliases(@TempDir Path directory) throws Exception {
        Path project = Files.createDirectory(directory.resolve("project"));
        Path outside = Files.createDirectory(directory.resolve("outside"));
        var image = new RawImage(Media.PNG, png(8));
        if (Files.getFileStore(directory).supportsFileAttributeView("posix")) {
            var alias = Files.createSymbolicLink(directory.resolve("alias"), project);
            var store = new ResponseStore(alias.resolve("responses"));
            var staged = store.stage(image, "valid.part");
            assertTrue(staged.part().startsWith(project.toRealPath()));
            var link = Files.createSymbolicLink(project.resolve("untrusted"), outside);
            assertThrows(IllegalArgumentException.class, () -> new ResponseStore(link));
            Files.move(project.resolve("responses"), project.resolve("retired"));
            Files.createSymbolicLink(project.resolve("responses"), outside);
            assertThrows(IOException.class, () -> store.stage(image, "blocked.part"));
            assertThrows(IOException.class, () -> store.publish(staged));
            assertFalse(Files.exists(outside.resolve("blocked.part")));
        }
        Path file = Files.createFile(project.resolve("not-a-directory"));
        assertThrows(IllegalArgumentException.class, () -> new ResponseStore(file));
    }

    private static byte[] png(int size) throws IOException {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_BYTE_GRAY);
        var output = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", output));
        return output.toByteArray();
    }
}
