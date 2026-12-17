package org.coursecalendar;

final class RingAlarm {
    enum State {
        DISABLED(""), DELIVERED(""), EXPIRED("ring_deadline_outside_window"), READY("");

        final String detail;

        State(String detail) { this.detail = detail; }
    }
    enum Request { EXACT, INEXACT }

    static State state(boolean ring, boolean delivered, long due, long now) {
        if (!ring) return State.DISABLED;
        if (delivered) return State.DELIVERED;
        return due > 0 && ReminderStage.RING.eligible(due, true, now) ? State.READY : State.EXPIRED;
    }

    static Request submit(boolean exactAllowed, Runnable exact, Runnable inexact,
            Runnable exactRejected) {
        if (exactAllowed) {
            try {
                exact.run();
                return Request.EXACT;
            } catch (SecurityException revoked) {
                // Permission may change between the check and the Binder call.
                exactRejected.run();
            }
        }
        inexact.run();
        return Request.INEXACT;
    }
}
