package org.panelweft.generation.page;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.panelweft.api.AssetId;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.VersionId;

import static org.junit.jupiter.api.Assertions.*;

class PageRendererTest {
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(400, 300, 20, 10, 40, "#ffffff", 20, 150);

    @Test
    void singlePageFitsWithoutStretchingAndDrawsTheNumberInItsBand() {
        BufferedImage source = solid(100, 50, Color.RED);
        PageLayout layout = PageLayoutModel.single(frameRef());

        BufferedImage page = PageRenderer.render(PROFILE, layout, 7,
                Map.of(Position.FULL, source));

        assertEquals(400, page.getWidth());
        assertEquals(300, page.getHeight());
        assertColour(Color.WHITE, page, 5, 5);
        PagePreviewGeometry.PagePreview geometry = PagePreviewGeometry.calculate(PROFILE, layout,
                Map.of(Position.FULL, new PagePreviewGeometry.ImageSize(100, 50)));
        PagePreviewGeometry.Box draw = geometry.slots().getFirst().image();
        assertColour(Color.RED, page, (int) Math.round(draw.x() + draw.width() / 2),
                (int) Math.round(draw.y() + draw.height() / 2));
        assertEquals(360, Math.round(draw.width()));
        assertEquals(180, Math.round(draw.height()));
        assertColour(Color.WHITE, page, 200, 235);
        assertTrue(countNonWhite(page, 240, 280) > 0, "page number band is empty");
    }

    @Test
    void stackedPageFitsEachImageInsideItsOwnBoxAndUsesTheExplicitPageNumber() {
        PageRenderProfile profile = new PageRenderProfile(300, 400, 10, 20, 30,
                "#ffffff", 20, 150);
        PageLayout layout = PageLayoutModel.stacked(frameRef(), frameRef());
        BufferedImage top = solid(400, 100, Color.RED);
        BufferedImage bottom = solid(50, 200, Color.BLUE);

        BufferedImage page = PageRenderer.render(profile, layout, 12,
                Map.of(Position.TOP, top, Position.BOTTOM, bottom));

        PagePreviewGeometry.PagePreview geometry = PagePreviewGeometry.calculate(profile, layout,
                Map.of(Position.TOP, new PagePreviewGeometry.ImageSize(400, 100),
                        Position.BOTTOM, new PagePreviewGeometry.ImageSize(50, 200)));
        PagePreviewGeometry.Box topDraw = geometry.slots().get(0).image();
        PagePreviewGeometry.Box bottomDraw = geometry.slots().get(1).image();
        assertEquals(280, Math.round(topDraw.width()));
        assertEquals(70, Math.round(topDraw.height()));
        assertEquals(41, Math.round(bottomDraw.width()));
        assertEquals(165, Math.round(bottomDraw.height()));
        assertColour(Color.RED, page, (int) Math.round(topDraw.x() + topDraw.width() / 2),
                (int) Math.round(topDraw.y() + topDraw.height() / 2));
        assertColour(Color.BLUE, page, (int) Math.round(bottomDraw.x() + bottomDraw.width() / 2),
                (int) Math.round(bottomDraw.y() + bottomDraw.height() / 2));
        assertArrayEquals(bytes(PageRenderer.render(profile, layout, 12,
                        Map.of(Position.TOP, top, Position.BOTTOM, bottom))),
                bytes(page));
        assertFalse(java.util.Arrays.equals(bytes(page),
                bytes(PageRenderer.render(profile, layout, 13,
                        Map.of(Position.TOP, top, Position.BOTTOM, bottom)))));
    }

    @Test
    void rejectsAnIncompletePageInsteadOfFillingAMissingSlot() {
        PageLayout layout = PageLayoutModel.stacked(frameRef(), null);
        assertThrows(IllegalArgumentException.class, () -> PageRenderer.render(PROFILE, layout,
                1, Map.of(Position.TOP, solid(10, 10, Color.RED))));
        assertThrows(IllegalArgumentException.class, () -> PageRenderer.render(PROFILE,
                PageLayoutModel.single(frameRef()), 0,
                Map.of(Position.FULL, solid(10, 10, Color.RED))));
    }

    private static Ref frameRef() {
        return new Ref(new AssetId(java.util.UUID.randomUUID()),
                new VersionId(java.util.UUID.randomUUID()));
    }

    private static BufferedImage solid(int width, int height, Color color) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try {
            graphics.setColor(color);
            graphics.fillRect(0, 0, width, height);
        } finally {
            graphics.dispose();
        }
        return image;
    }

    private static void assertColour(Color expected, BufferedImage image, int x, int y) {
        Color actual = new Color(image.getRGB(x, y), true);
        assertEquals(expected.getRed(), actual.getRed(), 2);
        assertEquals(expected.getGreen(), actual.getGreen(), 2);
        assertEquals(expected.getBlue(), actual.getBlue(), 2);
    }

    private static int countNonWhite(BufferedImage image, int fromY, int toY) {
        int count = 0;
        for (int y = fromY; y < toY; y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                Color color = new Color(image.getRGB(x, y), true);
                if (color.getRed() < 250 || color.getGreen() < 250 || color.getBlue() < 250) {
                    count++;
                }
            }
        }
        return count;
    }

    private static byte[] bytes(BufferedImage image) {
        var output = new java.io.ByteArrayOutputStream();
        try {
            assertTrue(javax.imageio.ImageIO.write(image, "png", output));
        } catch (java.io.IOException failure) {
            throw new AssertionError(failure);
        }
        return output.toByteArray();
    }
}
