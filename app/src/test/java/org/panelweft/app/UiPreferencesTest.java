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

    @Test void geometryAndIndependentSettingsDoNotReplaceEachOther() throws Exception {
        var file = home.resolve("desktop.properties");
        var settings = new java.util.Properties();
        settings.setProperty("compact", "true");
        LocalState.update(file, settings);
        var geometry = new java.util.Properties();
        new WindowPlacement(30, 24, 980, 766, true).put(geometry);
        LocalState.update(file, geometry);
        settings.clear();
        settings.setProperty("reopen", "true");
        LocalState.update(file, settings);
        var saved = LocalState.read(file);
        assertEquals("true", saved.getProperty("compact"));
        assertEquals("true", saved.getProperty("reopen"));
        assertEquals(new WindowPlacement(30, 24, 980, 766, true), WindowPlacement.read(saved));
    }

    @Test void outOfBoundsAndNonFiniteDimensionsCannotHideTheWorkspace() throws Exception {
        Files.writeString(home.resolve("workspace.properties"),
                "theme=DARK\nleft=-100\nright=8000\nbottom=NaN\ninspector=false\n");
        assertEquals(new UiPreferences(Theme.DARK, 180, 480, 164, true, false, false, true), UiPreferences.read(home));
    }
}
