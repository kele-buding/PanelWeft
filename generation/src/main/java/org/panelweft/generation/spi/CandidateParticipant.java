package org.panelweft.generation.spi;

import org.panelweft.api.CandidateCommand;
import org.panelweft.api.CandidateId;
import org.panelweft.api.Cleanup;
import org.panelweft.api.Incoming;
import org.panelweft.api.Ref;
import org.panelweft.api.Result;
import org.panelweft.api.Unit;
import org.panelweft.api.Write;

public interface CandidateParticipant {
    Result<Unit> attach(Write write, Incoming item);
    Result<Unit> lock(Write write, CandidateCommand expected);
    Result<Unit> link(Write write, CandidateId candidate, Ref frame);
    Result<Unit> markCleaned(Write write, Cleanup item);
}
