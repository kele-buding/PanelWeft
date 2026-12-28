package org.panelweft.generation.candidate;

import java.nio.file.Path;

/** The verified encoded bytes on disk; publication is a separate atomic rename. */
record StagedResponse(Path part, Path finalPath, String tempRef, String sha256, long byteSize) {}
