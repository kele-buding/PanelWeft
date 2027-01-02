package org.panelweft.generation.workspace;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.panelweft.api.*;
import org.panelweft.generation.provider.BailianImageProvider;
import org.panelweft.generation.provider.BailianModels;

import static org.junit.jupiter.api.Assertions.*;

class OutputSizesTest {
    private static final Parameters LARGE = new Parameters(1, 4096, 4096, null);
    private static final Parameters SMALL = new Parameters(1, 512, 512, null);

    @Test void eachPresetIsApprovedByTheSelectedModelAndSingleImageOnly() {
        for (var id : BailianModels.modelNames()) {
            var choices = OutputSizes.choices(id, null);
            assertEquals(OutputSizes.STANDARD, choices.getFirst());
            assertEquals(choices.size(), choices.stream().distinct().count());
            for (var value : choices) {
                assertEquals(1, value.count());
                assertNotNull(value.width());
                assertNotNull(value.height());
                BailianImageProvider.validateOutput(BailianModels.require(id), value);
            }
        }
        assertEquals(OutputSizes.AUTOMATIC, OutputSizes.choices(null, null).getFirst());
    }

    @Test void modelSwitchDoesNotKeepAnIncompatibleSizeOrLoseValidSavedDimensions() {
        var wide = new Parameters(1, 1280, 1024, null);
        var standard = OutputSizes.choices(BailianModels.DEFAULT_MODEL, wide);
        assertTrue(standard.contains(wide));
        assertFalse(standard.contains(LARGE));
        assertTrue(OutputSizes.choices("wan2.7-image-pro", null).contains(LARGE));
        assertFalse(OutputSizes.choices("qwen-image-3.0-pro", LARGE).contains(LARGE));
        assertTrue(OutputSizes.choices("qwen-image-3.0-pro", null).contains(SMALL));
        assertFalse(OutputSizes.choices(BailianModels.DEFAULT_MODEL, SMALL).contains(SMALL));
    }

    @Test void generatedLinkPositionsAreReadableWithoutHidingAuthoredLocations() {
        String position = "text-" + UUID.randomUUID();
        assertEquals("来源分镜", StudioTab.inputPosition(Use.SOURCE, "shot"));
        assertEquals("来源分镜", StudioTab.inputPosition(Use.SOURCE, "shot-2"));
        assertEquals("角色", StudioTab.inputPosition(Use.CHARACTER, position));
        assertEquals("场景", StudioTab.inputPosition(Use.SCENE, position));
        assertEquals("道具", StudioTab.inputPosition(Use.PROP, position));
        assertEquals("左臂袖章", StudioTab.inputPosition(Use.PROP, "左臂袖章"));
        assertEquals("text-box", StudioTab.inputPosition(Use.SCENE, "text-box"));
    }

    @Test void historicalModelCaptionsRemainReadableWithoutDisclosingEndpointAddresses() {
        for (var id : List.of("wan2.7-image", "wan2.7-image-pro", "qwen-image-3.0-pro", "legacy")) {
            var original = new Endpoint(UUID.randomUUID(), Mode.REAL, "https://history.example", id);
            String label = StudioTab.service(original);
            assertTrue(label.contains(id));
            assertFalse(label.contains("history.example"));
            if (!id.equals("legacy")) assertTrue(label.contains(BailianModels.displayName(id)));
        }
    }
}
