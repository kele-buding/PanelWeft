package org.panelweft.generation.page;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.panelweft.api.Access;
import org.panelweft.api.AssetQueryService;
import org.panelweft.api.Code;
import org.panelweft.api.Detail;
import org.panelweft.api.ImageContent;
import org.panelweft.api.ImageHandle;
import org.panelweft.api.ImageInfo;
import org.panelweft.api.Kind;
import org.panelweft.api.Media;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Query;
import org.panelweft.api.ReadImage;
import org.panelweft.api.ReadUse;
import org.panelweft.api.Ref;
import org.panelweft.api.ResourceId;
import org.panelweft.api.ResourceService;
import org.panelweft.api.Result;
import org.panelweft.api.Session;
import org.panelweft.api.Slot;
import org.panelweft.api.Status;

/**
 * Loads the actual images for a page preview through Core's read-only image API. It never reads
 * a project file directly, never writes a page and always closes every handle before returning.
 */
public final class PagePreviewLoader {
    private final AssetQueryService queries;
    private final ResourceService resources;

    public PagePreviewLoader(AssetQueryService queries, ResourceService resources) {
        this.queries = Objects.requireNonNull(queries, "queries");
        this.resources = Objects.requireNonNull(resources, "resources");
    }

    public record LoadedImage(ResourceId resource, Media media, int width, int height,
                              byte[] bytes) {
        public LoadedImage {
            Objects.requireNonNull(resource, "resource");
            Objects.requireNonNull(media, "media");
            if (width <= 0 || height <= 0 || bytes.length == 0) {
                throw new IllegalArgumentException("invalid loaded preview image");
            }
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    public record LoadedPage(PageRenderProfile profile, PageLayout layout,
                             PagePreviewGeometry.PagePreview geometry,
                             Map<Position, LoadedImage> images) {
        public LoadedPage {
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(layout, "layout");
            Objects.requireNonNull(geometry, "geometry");
            images = Collections.unmodifiableMap(new EnumMap<>(images));
        }
    }

    public CompletionStage<Result<LoadedPage>> load(Session session, PageLayout layout,
                                                    PageRenderProfile profile) {
        Objects.requireNonNull(session, "session");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(profile, "profile");
        try {
            PageLayoutModel.requireDraft(layout);
        } catch (IllegalArgumentException invalid) {
            return completed(PageResults.failed(Code.INVALID_ARGUMENT, "页面布局无效"));
        }
        Query query = new Query(session, UUID.randomUUID());
        return loadSlot(profile, layout, query, 0, new EnumMap<>(Position.class));
    }

    private CompletionStage<Result<LoadedPage>> loadSlot(PageRenderProfile profile,
                                                         PageLayout layout, Query query, int index,
                                                         Map<Position, LoadedImage> loaded) {
        if (index >= layout.slots().size()) {
            Map<Position, PagePreviewGeometry.ImageSize> sizes =
                    new EnumMap<>(Position.class);
            loaded.forEach((position, image) -> sizes.put(position,
                    new PagePreviewGeometry.ImageSize(image.width(), image.height())));
            return completed(PageResults.ok(new LoadedPage(profile, layout,
                    PagePreviewGeometry.calculate(profile, layout, sizes), loaded)));
        }
        Slot slot = layout.slots().get(index);
        if (slot.frame() == null) {
            return loadSlot(profile, layout, query, index + 1, loaded);
        }
        CompletionStage<Result<Detail>> detail;
        try {
            detail = queries.detail(query, slot.frame());
            if (detail == null) {
                detail = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格详情没有返回结果"));
            }
        } catch (RuntimeException failure) {
            detail = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "画格详情读取失败"));
        }
        return detail.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格详情读取失败"))
                .thenCompose(result -> {
                    if (result.status() != Status.OK) {
                        return completed(PageResults.<LoadedPage>copyFailure(result));
                    }
                    Detail value = result.value();
                    if (value == null || !slot.frame().equals(value.info().ref()) || value.kind() != Kind.FRAME
                            || !(value.content() instanceof ImageContent content)
                            || value.info().content() != Access.AVAILABLE
                            || !value.info().ability().readable()) {
                        return completed(PageResults.failed(Code.RESOURCE_UNREADABLE,
                                "页稿画格不可读"));
                    }
                    return acquire(slot.position(), content.resource(), query)
                            .thenCompose(acquired -> {
                                if (acquired.status() != Status.OK) {
                                    return completed(PageResults.<LoadedPage>copyFailure(acquired));
                                }
                                loaded.put(slot.position(), acquired.value());
                                return loadSlot(profile, layout, query, index + 1, loaded);
                            });
                });
    }

    private CompletionStage<Result<LoadedImage>> acquire(Position position, ResourceId resource,
                                                          Query query) {
        CompletionStage<Result<ImageHandle>> opened;
        try {
            opened = resources.acquire(query, new ReadImage(resource, ReadUse.PREVIEW,
                    null, null, null));
            if (opened == null) {
                opened = CompletableFuture.completedFuture(PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格读取没有返回结果"));
            }
        } catch (RuntimeException failure) {
            opened = CompletableFuture.completedFuture(PageResults.failed(
                    Code.PERSISTENCE_ERROR, "画格读取失败"));
        }
        return opened.exceptionally(failure -> PageResults.failed(
                        Code.PERSISTENCE_ERROR, "画格读取失败"))
                .thenApply(result -> {
                    if (result.status() != Status.OK) {
                        return PageResults.<LoadedImage>copyFailure(result);
                    }
                    ImageHandle handle = result.value();
                    if (handle == null) {
                        return PageResults.failed(Code.PERSISTENCE_ERROR, "画格读取没有返回图像");
                    }
                    try (handle) {
                        ImageInfo info = handle.info();
                        if (info == null || !resource.equals(info.id()) || info.access() != Access.AVAILABLE) {
                            return PageResults.failed(Code.RESOURCE_UNREADABLE,
                                    "画格原件不可读");
                        }
                        byte[] bytes;
                        try (InputStream stream = handle.stream()) {
                            bytes = stream.readAllBytes();
                        }
                        if (bytes.length == 0) {
                            return PageResults.failed(Code.RESOURCE_UNREADABLE, "画格内容为空");
                        }
                        return PageResults.ok(new LoadedImage(info.id(), info.format(),
                                info.width(), info.height(), bytes));
                    } catch (IOException | RuntimeException failure) {
                        return PageResults.failed(Code.RESOURCE_UNREADABLE,
                                "画格读取失败");
                    }
                });
    }

    private static <T> CompletionStage<Result<T>> completed(Result<T> result) {
        return CompletableFuture.completedFuture(result);
    }
}
