package org.coursecalendar;

import android.app.*;
import android.content.*;
import org.json.JSONObject;

public final class AlarmReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent intent) {
        String id = intent.getStringExtra("id");
        String phase = intent.getStringExtra("stage");
        boolean ring = ReminderStage.RING.name().equals(phase);
        long revision = intent.getLongExtra("revision", -1);
        if (ring) RingTrace.log(c, id, revision, "receive", "now_ms=" + System.currentTimeMillis());
        if (id == null || phase == null) return;
        try {
            ReminderStage stage = ReminderStage.valueOf(phase);
            Store store = new Store(c);
            JSONObject event = store.find(id);
            long now = System.currentTimeMillis();
            if (!Archive.actionable(store.root, event) || !Store.canDeliver(event, revision, stage, now)) {
                if (ring && RingTrace.enabled(c)) {
                    long due = event == null ? 0 : event.optLong("due");
                    RingTrace.log(c, id, revision, "receive_rejected", "found=" + (event != null)
                        + " open=" + Store.open(event) + " same_revision="
                        + (event != null && event.optLong("revision") == revision)
                        + " claimed=" + (event != null && Store.delivered(event, stage))
                        + " ring_enabled=" + (event != null && event.optBoolean("ring"))
                        + " due_ms=" + due + " now_ms=" + now);
                }
                return;
            }
            Schedule.channels(c);
            if (stage != ReminderStage.RING && !Schedule.notificationsAllowed(c, Schedule.REMIND)) return;
            store.claim(event, stage);
            if (ring) {
                RingTrace.log(c, id, revision, "claimed", "");
                try {
                    c.startForegroundService(new Intent(c, RingingService.class).putExtra("id", id)
                        .putExtra("revision", revision));
                    RingTrace.log(c, id, revision, "service_start_return", "");
                } catch (RuntimeException blocked) {
                    RingTrace.log(c, id, revision, "service_start_failed", "error=" + blocked.getClass().getSimpleName());
                    fallback(c, id, event);
                }
            } else {
                notify(c, id, stage, event, Schedule.REMIND, "作业提醒");
            }
        } catch (Exception ex) {
            if (ring) RingTrace.log(c, id, revision, "receive_failed", "error=" + ex.getClass().getSimpleName());
            android.util.Log.e("CourseCalendar", "提醒失败", ring ? null : ex);
        }
    }

    static void fallback(Context c, String id, JSONObject event) {
        boolean posted = notify(c, id, ReminderStage.RING, event, Schedule.FALLBACK, "闹钟提醒（降级）");
        RingTrace.log(c, id, event.optLong("revision"), "fallback", "notification_requested=" + posted);
    }

    private static boolean notify(Context c, String id, ReminderStage stage, JSONObject event, String channel, String title) {
        if (!Schedule.notificationsAllowed(c, channel)) return false;
        Notification n = Schedule.notification(c, channel).setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(event.optString("title")).setContentIntent(Schedule.open(c))
            .setAutoCancel(true).build();
        c.getSystemService(NotificationManager.class).notify(id, stage.notificationId, n);
        return true;
    }
}
