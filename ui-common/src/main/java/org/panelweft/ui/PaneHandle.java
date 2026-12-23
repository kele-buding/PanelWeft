package org.panelweft.ui;

import javafx.scene.Node;

public interface PaneHandle extends AutoCloseable {
    Node node();
    void close();
}
