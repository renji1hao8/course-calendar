package org.coursecalendar;

enum ReminderStage {
    DAY(1, 24 * 60), THREE_HOURS(2, 3 * 60), HALF_HOUR(3, 30), RING(4, 0);

    private static final long GRACE = 15 * 60_000L;
    final int notificationId;
    private final long offset;

    ReminderStage(int notificationId, int minutes) {
        this.notificationId = notificationId;
        this.offset = minutes * 60_000L;
    }

    long time(long due) { return due - offset; }

    boolean eligible(long due, boolean ring, long now) {
        if (this == RING) return ring && time(due) >= now - GRACE;
        return due > now && time(due) >= now - GRACE;
    }

    boolean ready(long due, boolean ring, long now) {
        // Android may deliver inexact alarms after the original scheduling grace window.
        return time(due) <= now && (this == RING ? ring && due >= now - GRACE : due > now);
    }
}
