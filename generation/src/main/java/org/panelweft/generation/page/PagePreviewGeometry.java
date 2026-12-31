package org.panelweft.generation.page;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.panelweft.api.Layout;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Slot;

/**
 * Shared fit-to-box calculation for page preview and PNG output. The image is never cropped or
 * stretched; each slot is centered inside its layout box. The page number band uses the same
 * profile for both preview and output.
 */
public final class PagePreviewGeometry {
    private PagePreviewGeometry() {}

    public record Box(double x, double y, double width, double height) {
        public Box {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(width)
                    || !Double.isFinite(height) || width < 0 || height < 0) {
                throw new IllegalArgumentException("invalid preview box");
            }
        }
    }

    public record ImageSize(int width, int height) {
        public ImageSize {
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("invalid image size");
            }
        }
    }

    public record SlotPreview(Position position, Box box, Box image) {
        public SlotPreview {
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(box, "box");
        }
    }

    public record PagePreview(PageRenderProfile profile, PageLayout layout, Box content,
                              Box pageNumberBand, List<SlotPreview> slots) {
        public PagePreview {
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(layout, "layout");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(pageNumberBand, "pageNumberBand");
            slots = List.copyOf(slots);
        }
    }

    public static PagePreview calculate(PageRenderProfile profile, PageLayout layout,
                                        Map<Position, ImageSize> sizes) {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(sizes, "sizes");
        PageLayoutModel.requireDraft(layout);
        Box content = new Box(profile.contentX(), profile.contentY(),
                profile.contentWidth(), profile.contentHeight());
        Box pageNumberBand = new Box(profile.margin(), profile.pageNumberY(),
                profile.contentWidth(), profile.pageNumberBand());
        List<SlotPreview> result = new ArrayList<>();
        for (Slot slot : layout.slots()) {
            Box box = switch (layout.layout()) {
                case SINGLE -> content;
                case STACKED -> {
                    double height = (profile.contentHeight() - profile.gap()) / 2;
                    if (height <= 0) {
                        throw new IllegalArgumentException("stacked content height must be positive");
                    }
                    yield slot.position() == Position.TOP
                            ? new Box(content.x(), content.y(), content.width(), height)
                            : new Box(content.x(),
                            content.y() + height + profile.gap(), content.width(), height);
                }
            };
            ImageSize size = sizes.get(slot.position());
            Box image = size == null ? null : fit(box, size);
            result.add(new SlotPreview(slot.position(), box, image));
        }
        return new PagePreview(profile, layout, content, pageNumberBand, result);
    }

    private static Box fit(Box box, ImageSize size) {
        double scale = Math.min(box.width() / size.width(), box.height() / size.height());
        int drawWidth = Math.max(1, (int) Math.round(size.width() * scale));
        int drawHeight = Math.max(1, (int) Math.round(size.height() * scale));
        double x = box.x() + (box.width() - drawWidth) / 2;
        double y = box.y() + (box.height() - drawHeight) / 2;
        return new Box(x, y, drawWidth, drawHeight);
    }
}
