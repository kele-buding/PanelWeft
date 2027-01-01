package org.panelweft.generation.provider;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.imageio.ImageIO;

import org.panelweft.api.Media;
import org.panelweft.api.Mode;
import org.panelweft.generation.store.AttemptRecord;
import org.panelweft.generation.store.SendIntentRecord;
import org.panelweft.generation.store.CallRecord;

/** Deterministic local single-image simulator. It never touches network or credentials. */
public final class MockImageProvider implements ImageProviderAdapter {
    private final AtomicInteger calls = new AtomicInteger();
    private final byte[] png;
    private final long delayMillis;

    public MockImageProvider() {
        this(0);
    }

    /** Optional controlled delay for local tests; no real time is part of the task state. */
    public MockImageProvider(long delayMillis) {
        if (delayMillis < 0) {
            throw new IllegalArgumentException("negative delay");
        }
        this.png = tinyPng();
        this.delayMillis = delayMillis;
    }

    @Override
    public Mode mode() {
        return Mode.MOCK;
    }

    public int calls() {
        return calls.get();
    }

    @Override
    public CompletionStage<ProviderResult> submit(ProviderRequest request, CredentialGuard credentials) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(credentials, "credentials");
        if (request.endpoint().mode() != Mode.MOCK) {
            return CompletableFuture.failedFuture(new ProviderCallException(false,
                    org.panelweft.api.Code.INVALID_ARGUMENT, null, "MODE_MISMATCH",
                    "模拟适配器只接受模拟端点"));
        }
        int call = calls.incrementAndGet();
        RawImage image = new RawImage(Media.PNG, png);
        ProviderResult result = new ProviderResult(
                SendIntentRecord.SendEvidence.PROVIDER_RESPONSE,
                AttemptRecord.RemoteOutcome.SUCCEEDED,
                List.of(image), "mock-" + request.intentId() + "-" + call, null,
                200, null, null, null, null, null, 1, null, null, "MOCK");
        return delayMillis == 0
                ? CompletableFuture.completedFuture(result)
                : CompletableFuture.supplyAsync(() -> result,
                CompletableFuture.delayedExecutor(delayMillis, TimeUnit.MILLISECONDS));
    }

    /** The simulator has one immutable fixture, referenced by its successful request receipt. */
    public Optional<RawImage> lookup(CallRecord call) {
        if (call == null || call.mode() != Mode.MOCK || !"MOCK".equals(call.usageSource())
                || call.remoteOutcome() != AttemptRecord.RemoteOutcome.SUCCEEDED
                || !Integer.valueOf(1).equals(call.reportedImageCount())
                || call.providerRequestId() == null
                || !call.providerRequestId().matches("mock-" + call.intentId() + "-[1-9][0-9]*")) {
            return Optional.empty();
        }
        return Optional.of(new RawImage(Media.PNG, png));
    }

    private static byte[] tinyPng() {
        try {
            var image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    image.setRGB(x, y, ((x + y) & 1) == 0 ? 0x336699 : 0xDDEEFF);
                }
            }
            var out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            return out.toByteArray();
        } catch (IOException failure) {
            throw new IllegalStateException("mock image generation failed", failure);
        }
    }
}
