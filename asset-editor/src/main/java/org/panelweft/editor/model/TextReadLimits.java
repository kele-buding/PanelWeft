package org.panelweft.editor.model;

/**
 * Explicit hard limits for reading one novel source file. Exceeding either limit is a
 * definite failure; the reader never truncates the text silently.
 */
public record TextReadLimits(long maxSourceBytes, long maxSourceChars) {
    /** Starting values from verification plan V-A01 (to be calibrated by measurement). */
    public static final TextReadLimits DEFAULT = new TextReadLimits(16L * 1024 * 1024, 8_000_000L);

    public TextReadLimits {
        if (maxSourceBytes <= 0) throw new IllegalArgumentException("maxSourceBytes must be positive");
        if (maxSourceChars <= 0) throw new IllegalArgumentException("maxSourceChars must be positive");
    }
}
