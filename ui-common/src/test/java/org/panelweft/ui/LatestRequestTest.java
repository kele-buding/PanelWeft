package org.panelweft.ui;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.panelweft.api.ProjectId;
import org.panelweft.api.Session;
import org.panelweft.api.SessionId;

import static java.util.UUID.randomUUID;
import static org.junit.jupiter.api.Assertions.*;

class LatestRequestTest {
    @Test void checksBeforeDispatchAndAgainOnTheUiThread() {
        var session = new Session(new ProjectId(randomUUID()), new SessionId(randomUUID()));
        var current = new AtomicReference<>(session);
        var ui = new ArrayDeque<Runnable>();
        var requests = new LatestRequest(() -> Optional.of(current.get()), ui::add);
        var applied = new ArrayList<String>();
        var released = new ArrayList<String>();
        var first = requests.start(session);
        requests.deliver(first, "superseded", applied::add, released::add);
        var next = requests.start(session);
        requests.deliver(first, "late", applied::add, released::add);
        assertEquals(1, ui.size());
        ui.remove().run();
        requests.deliver(next, "valid", applied::add, released::add);
        ui.remove().run();
        requests.deliver(next, "reopened", applied::add, released::add);
        current.set(new Session(session.project(), new SessionId(randomUUID())));
        ui.remove().run();
        var last = requests.start(current.get());
        requests.deliver(last, "disposed", applied::add, released::add);
        requests.invalidate();
        ui.remove().run();
        assertEquals(List.of("late", "superseded", "reopened", "disposed"), released);
        assertEquals(List.of("valid"), applied);
    }
}
