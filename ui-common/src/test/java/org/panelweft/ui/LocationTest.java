package org.panelweft.ui;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocationTest {
    @Test
    void startupRoutesDoNotRequireAProject() {
        for (var view : View.values()) {
            if (view == View.PROJECTS || view == View.SETTINGS) {
                assertNull(withoutProject(view).session());
            } else {
                assertThrows(IllegalArgumentException.class, () -> withoutProject(view));
            }
        }
    }

    private static Location withoutProject(View view) {
        return new Location(view, null, null, null, null, null, null, null, null, null, null, null);
    }
}
