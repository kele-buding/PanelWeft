package org.panelweft.editor.service;

import org.panelweft.api.Code;
import org.panelweft.api.Problem;

/**
 * Signals that a committed receipt could not be applied to the editor yet (missing binding,
 * failed detail read, unresolved draft rebase). The coordinator keeps the original key and
 * retries only the receipt read/application; it never submits a new formal save.
 */
public final class EditorApplyException extends RuntimeException {
    private final Problem problem;

    public EditorApplyException(Problem problem) {
        super(problem == null ? "apply failed" : problem.code().name());
        this.problem = problem == null
                ? EditorResults.problem(Code.PENDING, "保存结果应用待核对，请重试核对原操作", null)
                : problem;
    }

    public Problem problem() {
        return problem;
    }
}
