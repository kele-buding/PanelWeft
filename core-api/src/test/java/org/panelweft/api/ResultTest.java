package org.panelweft.api;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ResultTest {
    private static final Set<Code> REVIEW_CODES = Set.of(
            Code.DUPLICATE_NAME, Code.VERSION_CONFLICT, Code.STRUCTURE_CONFLICT);

    private static Problem problem(Code code) {
        return new Problem(code, "test", null, UUID.randomUUID(),
                List.of(), List.of(), List.of(), List.of(), null);
    }

    @Test
    void eachProblemHasExactlyOnePermittedStatus() {
        for (Code code : Code.values()) {
            Problem problem = problem(code);
            Status expected = code == Code.PENDING ? Status.UNKNOWN
                    : REVIEW_CODES.contains(code) ? Status.CHECK : Status.FAILED;
            for (Status status : Status.values()) {
                String pair = status + " / " + code;
                if (status == expected) {
                    assertDoesNotThrow(() -> new Result<>(status, null, problem), pair);
                } else {
                    Unit value = status == Status.OK ? Unit.DONE : null;
                    assertThrows(IllegalArgumentException.class,
                            () -> new Result<>(status, value, problem), pair);
                }
            }
        }
    }

    @Test
    void successRequiresAValueEvenWhenThereIsNothingToReturn() {
        assertEquals(Unit.DONE, new Result<>(Status.OK, Unit.DONE, null).value());
        assertTrue(new Result<>(Status.OK, List.of(), null).value().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new Result<>(Status.OK, null, null));
    }

    @Test
    void nonSuccessRequiresAProblemAndForbidsAValue() {
        for (Status status : List.of(Status.CHECK, Status.FAILED, Status.UNKNOWN)) {
            assertThrows(IllegalArgumentException.class, () -> new Result<>(status, null, null));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new Result<>(Status.CHECK, Unit.DONE, problem(Code.DUPLICATE_NAME)));
        assertThrows(IllegalArgumentException.class,
                () -> new Result<>(Status.FAILED, Unit.DONE, problem(Code.INVALID_ARGUMENT)));
        assertThrows(IllegalArgumentException.class,
                () -> new Result<>(Status.UNKNOWN, Unit.DONE, problem(Code.PENDING)));
    }
}
