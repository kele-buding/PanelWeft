package org.panelweft.generation.page;

import java.awt.AlphaComposite;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Slot;

/**
 * Shared pure page canvas renderer. Preview and PNG output use the same fitted geometry, background
 * and page-number band; this class never reads or writes files.
 */
public final class PageRenderer {
    private PageRenderer() {}

    public static BufferedImage render(PageRenderProfile profile, PageLayout layout, int pageNumber,
                                       Map<Position, BufferedImage> images) {
        Objects.requireNonNull(profile, "profile");
        Objects.requireNonNull(layout, "layout");
        Objects.requireNonNull(images, "images");
        if (pageNumber <= 0) {
            throw new IllegalArgumentException("page number must be positive");
        }
        PageLayoutModel.requireFormal(layout);
        Map<Position, PagePreviewGeometry.ImageSize> sizes =
                new EnumMap<>(Position.class);
        for (Slot slot : layout.slots()) {
            BufferedImage image = images.get(slot.position());
            if (image == null) {
                throw new IllegalArgumentException("missing image for " + slot.position());
            }
            sizes.put(slot.position(), new PagePreviewGeometry.ImageSize(
                    image.getWidth(), image.getHeight()));
        }
        PagePreviewGeometry.PagePreview geometry =
                PagePreviewGeometry.calculate(profile, layout, sizes);
        int width = checkedPixels(profile.width());
        int height = checkedPixels(profile.height());
        BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = canvas.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING,
                    RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING,
                    RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(parseColor(profile.background()));
            graphics.fillRect(0, 0, width, height);
            graphics.setComposite(AlphaComposite.SrcOver);
            for (PagePreviewGeometry.SlotPreview slot : geometry.slots()) {
                PagePreviewGeometry.Box draw = slot.image();
                if (draw == null) {
                    throw new IllegalArgumentException("missing fitted image box");
                }
                int dx = (int) Math.round(draw.x());
                int dy = (int) Math.round(draw.y());
                int dw = Math.max(1, (int) Math.round(draw.width()));
                int dh = Math.max(1, (int) Math.round(draw.height()));
                graphics.drawImage(images.get(slot.position()), dx, dy, dw, dh, null);
            }
            drawPageNumber(graphics, profile, geometry, pageNumber);
        } finally {
            graphics.dispose();
        }
        return canvas;
    }

    private static void drawPageNumber(Graphics2D graphics, PageRenderProfile profile,
                                       PagePreviewGeometry.PagePreview geometry, int pageNumber) {
        PagePreviewGeometry.Box band = geometry.pageNumberBand();
        if (band.height() <= 0) return;
        String text = Integer.toString(pageNumber);
        Font font = new Font(Font.SANS_SERIF, Font.PLAIN,
                Math.max(1, (int) Math.round(profile.pageNumberFontSize())));
        graphics.setFont(font);
        FontMetrics metrics = graphics.getFontMetrics();
        int x = (int) Math.round(band.x() + (band.width() - metrics.stringWidth(text)) / 2.0);
        int y = (int) Math.round(band.y() + band.height() / 2.0
                + (metrics.getAscent() - metrics.getDescent()) / 2.0);
        graphics.setColor(contrastText(parseColor(profile.background())));
        graphics.drawString(text, x, y);
    }

    private static int checkedPixels(double value) {
        int pixels = (int) Math.round(value);
        if (pixels <= 0) {
            throw new IllegalArgumentException("invalid canvas pixels");
        }
        return pixels;
    }

    private static Color parseColor(String value) {
        String hex = value.startsWith("#") ? value.substring(1) : value;
        try {
            if (hex.length() == 6) return new Color(Integer.parseInt(hex, 16));
            if (hex.length() == 8) return new Color(Integer.parseInt(hex, 16), true);
            throw new NumberFormatException("unsupported color");
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("invalid background color");
        }
    }

    private static Color contrastText(Color background) {
        double luminance = 0.2126 * background.getRed() + 0.7152 * background.getGreen()
                + 0.0722 * background.getBlue();
        return luminance < 128 ? Color.WHITE : Color.BLACK;
    }
}
