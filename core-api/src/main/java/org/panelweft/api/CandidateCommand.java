package org.panelweft.api;

public sealed interface CandidateCommand permits Incoming, Adoption, Cleanup {}
