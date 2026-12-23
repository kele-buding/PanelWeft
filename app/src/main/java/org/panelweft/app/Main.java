package org.panelweft.app;

import javafx.application.Application;

/** Classpath entry point for the packaged, non-JPMS application. */
public final class Main {
    private Main() {}

    public static void main(String[] args) {
        Application.launch(PanelWeftApplication.class, args);
    }
}
