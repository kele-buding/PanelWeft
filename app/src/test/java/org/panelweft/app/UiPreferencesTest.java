package org.panelweft.app;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.panelweft.ui.Theme;

import static org.junit.jupiter.api.Assertions.*;

final class UiPreferencesTest {
    @TempDir Path home;

    @Test void firstStartAndInvalidSettingsAreSafe() throws Exception {
        assertEquals(UiPreferences.DEFAULT, UiPreferences.read(home));
        assertSame(Theme.LIGHT, UiPreferences.DEFAULT.theme());
        for (var invalid : new String[]{"theme=unknown", "left=corrupt", "right=\\u--00"}) {
            Files.writeString(home.resolve("workspace.properties"), invalid);
            assertEquals(UiPreferences.DEFAULT, UiPreferences.read(home));
        }
    }

    @Test void restoresCollapsedAndResizedDocksIndependentlyOfTheme() throws Exception {
        var changed = new UiPreferences(Theme.DARK, 244, 295, 152, false, true, false, false);
        changed.save(home);
        assertEquals(changed, UiPreferences.read(home));
        UiPreferences.DEFAULT.save(home);
        assertEquals(UiPreferences.DEFAULT, UiPreferences.read(home));
        try (var files = Files.list(home)) { assertEquals(1, files.count()); }
    }

    @Test void outOfBoundsAndNonFiniteDimensionsCannotHideTheWorkspace() throws Exception {
        Files.writeString(home.resolve("workspace.properties"),
                "theme=DARK\nleft=-100\nright=8000\nbottom=NaN\ninspector=false\n");
        assertEquals(new UiPreferences(Theme.DARK, 180, 480, 144, true, false, true, true), UiPreferences.read(home));
    }
}
