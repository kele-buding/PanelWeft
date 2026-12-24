package org.panelweft.api;

public interface JobControl {
    boolean cancellationRequested();
    void report(Progress progress);
}
