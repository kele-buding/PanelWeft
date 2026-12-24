package org.panelweft.api;

import java.util.Objects;

public record ImageContent(ResourceId resource) implements Content {
    public ImageContent {
        Objects.requireNonNull(resource, "resource");
    }
}
