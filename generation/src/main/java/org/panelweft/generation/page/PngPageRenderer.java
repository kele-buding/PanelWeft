package org.panelweft.generation.page;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;

import org.panelweft.api.Access;
import org.panelweft.api.Code;
import org.panelweft.api.ExportPage;
import org.panelweft.api.ExportSnapshot;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Problem;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Slot;
import org.panelweft.api.Status;

/**
 * Renders one frozen ExportPage to PNG bytes in memory. It uses only the snapshot's layout and
 * originals, reads with the snapshot's export lease, closes every handle, and never writes files.
 */
public final class PngPageRenderer {
    private final ResourceService resources;

    public PngPageRenderer(ResourceService resources) {
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    public record RenderedPng(int number, int width, int height,
                              PagePreviewGeometry.PagePreview geometry, byte[] bytes) {
        public RenderedPng {
            if (number <= 0 || width <= 0 || height <= 0) {
                throw new IllegalArgumentException("invalid rendered png");
            }
            Objects.requireNonNull(geometry, "geometry");
            Objects.requireNonNull(bytes, "bytes");
            if (bytes.length == 0) {
                throw new IllegalArgumentException("empty png");
            }
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public CompletionStage<Result<RenderedPng>> render(Session session, ExportSnapshot snapshot,
                                                        ExportPage page,
                                                        PageRenderProfile profile) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(snapshot, "snapshot");
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(profile, "profile");
        if (!session.equals(snapshot.session())) {
            return completed(PageResults.failed(Code.SESSION_INVALID, "导出快照不属于当前会话"));
        }
        if (!snapshot.pages().contains(page)) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "页面不属于该导出快照"));
        }
        PageLayout layout = page.layout();
        try {
            PageLayoutModel.requireFormal(layout);
        } catch (IllegalArgumentException invalid) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "导出页面布局不完整"));
        }
        if (layout.slots().size() != page.originals().size()) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT,
                    "导出页面原件数与槽位数不一致"));
        }
        // A cancelled consumer must not suppress the continuation that closes a late ImageHandle.
        return loadSlot(session, snapshot, page, layout, profile, 0,
                new EnumMap<>(Position.class)).thenApply(result -> result);
    }

    public CompletionStage<Result<RenderedPng>> render(Session session, ExportSnapshot snapshot,
                                                        int pageNumber,
                                                        PageRenderProfile profile) {
        for (ExportPage page : snapshot.pages()) {
            if (page.number() == pageNumber) {
                return render(session, snapshot, page, profile);
            }
        }
        return completed(PageResults.failed(Code.INVALID_ARGUMENT, "导出快照中没有该页码"));
    }

    private CompletionStage<Result<RenderedPng>> loadSlot(Session session, ExportSnapshot snapshot,
                                                           ExportPage page, PageLayout layout,
                                                           PageRenderProfile profile, int index,
                                                           Map<Position, BufferedImage> images) {
        if (index >= layout.slots().size()) {
            return compose(snapshot, page, profile, images);
        }
        Slot slot = layout.slots().get(index);
        ResourceId resource = page.originals().get(index);
        CompletionStage<Result<ImageHandle>> opened;
        try {
            opened = resources.acquire(new Query(session, UUID.randomUUID()),
                    new ReadImage(resource, ReadUse.EXPORT, null, null, snapshot.lease()));
            if (opened == null) {
                return completed(PageResults.failed(Code.PERSISTENCE_ERROR,
                        location(page, slot.position()) + "读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                    location(page, slot.position()) + "读取失败"));
        }
        return opened.exceptionally(failure -> PageResults.failed(Code.RESOURCE_UNREADABLE,
                        location(page, slot.position()) + "读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(locatedFailure(result, location(page, slot.position())));
                    }
                    ImageHandle handle = result.value();
                    if (handle == null) {
                        return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                                location(page, slot.position()) + "没有返回图像"));
                    }
                    Result<BufferedImage> decoded = decode(handle, page, slot.position());
                    if (decoded.status() != Status.OK) {
                        // The stream can be readable while the decoded pixels are invalid. Ask Core
                        // to recheck the resource without substituting its reply for the render error.
                        return ExportCleanup.call(() -> resources.inspect(
                                        new Query(session, UUID.randomUUID()), resource),
                                PageResults.failed(Code.RESOURCE_UNREADABLE, "原件复验失败"))
                                .thenApply(ignored -> PageResults.copyFailure(decoded));
                    }
                    images.put(slot.position(), decoded.value());
                    return loadSlot(session, snapshot, page, layout, profile, index + 1, images);
                });
    }

    private CompletionStage<Result<RenderedPng>> compose(ExportSnapshot snapshot, ExportPage page,
                                                         PageRenderProfile profile,
                                                         Map<Position, BufferedImage> images) {
        try {
            BufferedImage canvas = PageRenderer.render(profile, page.layout(), page.number(), images);
            byte[] png = encodePng(canvas, profile.dpi());
            PagePreviewGeometry.ImageSize sizes = new PagePreviewGeometry.ImageSize(
                    canvas.getWidth(), canvas.getHeight());
            PagePreviewGeometry.PagePreview geometry = PagePreviewGeometry.calculate(profile,
                    page.layout(), imageSizes(images));
            return completed(PageResults.ok(new RenderedPng(page.number(), sizes.width(),
                    sizes.height(), geometry, png)));
        } catch (IOException | RuntimeException failure) {
            return completed(PageResults.failed(Code.PERSISTENCE_ERROR, "PNG 页面渲染失败"));
        }
    }

    private static Map<Position, PagePreviewGeometry.ImageSize> imageSizes(
            Map<Position, BufferedImage> images) {
        Map<Position, PagePreviewGeometry.ImageSize> sizes =
                new EnumMap<>(Position.class);
        images.forEach((position, image) -> sizes.put(position,
                new PagePreviewGeometry.ImageSize(image.getWidth(), image.getHeight())));
        return sizes;
    }

    private static byte[] encodePng(BufferedImage canvas, int dpi) throws IOException {
        var writers = ImageIO.getImageWritersByFormatName("png");
        if (!writers.hasNext()) throw new IOException("no PNG writer");
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ImageOutputStream imageOutput = ImageIO.createImageOutputStream(output)) {
            if (imageOutput == null) throw new IOException("no PNG output");
            ImageWriteParam parameters = writer.getDefaultWriteParam();
            IIOMetadata metadata = writer.getDefaultImageMetadata(
                    new ImageTypeSpecifier(canvas), parameters);
            var root = (IIOMetadataNode) metadata.getAsTree("javax_imageio_png_1.0");
            var physical = (IIOMetadataNode) root.getElementsByTagName("pHYs").item(0);
            if (physical == null) {
                physical = new IIOMetadataNode("pHYs");
                root.appendChild(physical);
            }
            int pixelsPerMeter = (int) Math.round(dpi / 0.0254);
            physical.setAttribute("pixelsPerUnitXAxis", Integer.toString(pixelsPerMeter));
            physical.setAttribute("pixelsPerUnitYAxis", Integer.toString(pixelsPerMeter));
            physical.setAttribute("unitSpecifier", "meter");
            metadata.mergeTree("javax_imageio_png_1.0", root);
            writer.setOutput(imageOutput);
            writer.write(null, new IIOImage(canvas, null, metadata), parameters);
            return output.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private static Result<BufferedImage> decode(ImageHandle handle, ExportPage page,
                                                Position position) {
        try (handle) {
            ImageInfo info = handle.info();
            if (info == null || info.access() != Access.AVAILABLE) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE,
                        location(page, position) + "原件不可读");
            }
            byte[] bytes;
            try (InputStream stream = handle.stream()) {
                if (stream == null) {
                    return PageResults.failed(Code.RESOURCE_UNREADABLE,
                            location(page, position) + "没有可读内容");
                }
                bytes = stream.readAllBytes();
            }
            if (bytes.length == 0) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE,
                        location(page, position) + "内容为空");
            }
            BufferedImage decoded;
            try (ByteArrayInputStream input = new ByteArrayInputStream(bytes)) {
                decoded = ImageIO.read(input);
            }
            if (decoded == null || decoded.getWidth() <= 0 || decoded.getHeight() <= 0) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE,
                        location(page, position) + "不是可解码图像");
            }
            if (decoded.getWidth() != info.width() || decoded.getHeight() != info.height()) {
                return PageResults.failed(Code.RESOURCE_UNREADABLE,
                        location(page, position) + "解码尺寸与 ImageInfo 不一致");
            }
            return PageResults.ok(decoded);
        } catch (IOException | RuntimeException failure) {
            return PageResults.failed(Code.RESOURCE_UNREADABLE,
                    location(page, position) + "解码失败");
        }
    }

    private static String location(ExportPage page, Position position) {
        return "第" + page.number() + "页" + switch (position) {
            case FULL -> "整页";
            case TOP -> "上格";
            case BOTTOM -> "下格";
        };
    }

    private static <T> Result<T> locatedFailure(Result<?> source, String where) {
        if (source.problem() == null) {
            return PageResults.failed(Code.RESOURCE_UNREADABLE, where + "原件读取失败");
        }
        Problem problem = source.problem();
        return new Result<>(source.status(), null, new Problem(problem.code(),
                where + (problem.message() == null ? "原件读取失败" : "：" + problem.message()),
                null, UUID.randomUUID(), List.of(), List.of(), List.of(), List.of(), null));
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
