package org.coursecalendar;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.util.Log;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

final class RingTrace {
    static boolean enabled(Context c) {
        return (c.getApplicationInfo().flags & ApplicationInfo.FLAG_DEBUGGABLE) != 0;
    }

    static void log(Context c, String id, long revision, String phase, String fields) {
        if (!enabled(c)) return;
        String key = id == null ? "-" : UUID.nameUUIDFromBytes(id.getBytes(StandardCharsets.UTF_8)).toString();
        Log.d("CourseCalendarRing", phase + " key=" + key + " rev=" + revision + " " + fields);
    }
}
