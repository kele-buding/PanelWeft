package org.panelweft.api;

import java.io.IOException;
import java.io.InputStream;

public interface ImageHandle extends AutoCloseable {
    ImageInfo info();
    InputStream stream() throws IOException;
    void close();
}
