package org.panelweft.generation.page;

/** A revalidated Swap, awaiting explicit user confirmation on the original draft and sequence. */
public record ReplacementRecovery(PageDraftCoordinator drafts, ReplacementDraft preview) {}
