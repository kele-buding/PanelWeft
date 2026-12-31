package org.panelweft.generation.candidate;

import java.util.concurrent.CompletionStage;

import org.panelweft.api.Media;
import org.panelweft.api.Result;
import org.panelweft.generation.provider.RawImage;

/** Fetches exactly one previously persisted provider reference; it never generates an image. */
public interface RemoteImageFetcher {
    CompletionStage<Result<RawImage>> fetch(String sourceUrl, Media media);
}
