package org.panelweft.api;

import java.nio.file.Path;
import java.util.Objects;
import java.util.UUID;

public record OutputTarget(Path path, boolean exists, UUID stamp, Path temporary) {
    public OutputTarget {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(stamp, "stamp");
        Objects.requireNonNull(temporary, "temporary");
    }

    @Override
    public String toString() {
        return "OutputTarget[redacted]";
    }
}
