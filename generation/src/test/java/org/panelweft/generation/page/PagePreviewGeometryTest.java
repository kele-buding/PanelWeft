package org.panelweft.generation.page;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.panelweft.api.Layout;
import org.panelweft.api.PageLayout;
import org.panelweft.api.Position;
import org.panelweft.api.Ref;
import org.panelweft.api.AssetId;
import org.panelweft.api.VersionId;

import static org.junit.jupiter.api.Assertions.*;

class PagePreviewGeometryTest {
    private static final PageRenderProfile PROFILE =
            new PageRenderProfile(1200, 1700, 60, 20, 70, "#fafbfc", 32, 150);

    private static Ref frame() {
        return new Ref(new AssetId(java.util.UUID.randomUUID()),
                new VersionId(java.util.UUID.randomUUID()));
    }

    @Test
    void singlePreviewUsesTheWholeContentBoxAndKeepsAspectRatio() {
        PageLayout layout = PageLayoutModel.single(frame());

        var preview = PagePreviewGeometry.calculate(PROFILE, layout,
                Map.of(Position.FULL, new PagePreviewGeometry.ImageSize(800, 600)));

        assertEquals(new PagePreviewGeometry.Box(60, 60, 1080, 1510), preview.content());
        assertEquals(new PagePreviewGeometry.Box(60, 1570, 1080, 70),
                preview.pageNumberBand());
        var slot = preview.slots().getFirst();
        assertEquals(Position.FULL, slot.position());
        assertEquals(preview.content(), slot.box());
        assertEquals(new PagePreviewGeometry.Box(60, 410, 1080, 810), slot.image());
    }

    @Test
    void stackedPreviewSplitsContentWithGapAndCentersEachImage() {
        PageLayout layout = PageLayoutModel.stacked(frame(), frame());

        var preview = PagePreviewGeometry.calculate(PROFILE, layout, Map.of(
                Position.TOP, new PagePreviewGeometry.ImageSize(1000, 400),
                Position.BOTTOM, new PagePreviewGeometry.ImageSize(300, 1200)));

        var top = preview.slots().get(0);
        var bottom = preview.slots().get(1);
        assertEquals(Position.TOP, top.position());
        assertEquals(new PagePreviewGeometry.Box(60, 60, 1080, 745), top.box());
        assertEquals(new PagePreviewGeometry.Box(60, 216.5, 1080, 432), top.image());
        assertEquals(Position.BOTTOM, bottom.position());
        assertEquals(new PagePreviewGeometry.Box(60, 825, 1080, 745), bottom.box());
        assertEquals(new PagePreviewGeometry.Box(507, 825, 186, 745), bottom.image());
    }

    @Test
    void aMissingDraftSlotKeepsItsBoxButHasNoImageRectangle() {
        PageLayout layout = PageLayoutModel.stacked(frame(), null);

        var preview = PagePreviewGeometry.calculate(PROFILE, layout, Map.of());

        assertNull(preview.slots().get(0).image());
        assertNull(preview.slots().get(1).image());
        assertNotNull(preview.slots().get(0).box());
        assertNotNull(preview.slots().get(1).box());
    }

    @Test
    void invalidProfilesAndTooSmallStackedContentAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> new PageRenderProfile(1200, 100, 60, 20, 70, "#fff", 32, 150));
        assertThrows(IllegalArgumentException.class,
                () -> new PageRenderProfile(1200, 1700, 60, 20, 70, "", 32, 150));
        assertThrows(IllegalArgumentException.class, () -> PagePreviewGeometry.calculate(
                new PageRenderProfile(200, 400, 60, 500, 70, "#fff", 32, 150),
                PageLayoutModel.stacked(frame(), frame()), Map.of()));
    }
}
