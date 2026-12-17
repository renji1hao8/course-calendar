package org.coursecalendar;

import android.app.*;
import android.content.*;
import android.net.Uri;
import android.os.Build;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.LinkedHashMap;
import java.util.Map;

final class Schedule {
    static final String REMIND = "reminders", RING = "alarms", FALLBACK = "alarm_fallback";
    private static final int ALARM_REQUEST_CODE = 0;
    private static final int ALARM_IDENTITY_FLAGS = PendingIntent.FLAG_IMMUTABLE;

    static void channels(Context c) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(REMIND, "作业提醒", NotificationManager.IMPORTANCE_DEFAULT));
        NotificationChannel ring = new NotificationChannel(RING, "响铃闹钟", NotificationManager.IMPORTANCE_HIGH);
        ring.setSound(null, null);
        nm.createNotificationChannel(ring);
        NotificationChannel fallback = new NotificationChannel(FALLBACK, "闹钟降级提醒", NotificationManager.IMPORTANCE_HIGH);
        fallback.setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM),
            new android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ALARM).build());
        nm.createNotificationChannel(fallback);
    }

    static boolean notificationsAllowed(Context c, String channel) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        NotificationChannel ch = nm.getNotificationChannel(channel);
        return nm.areNotificationsEnabled() && ch != null && ch.getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    static boolean exactAllowed(Context c) {
        return Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager.class).canScheduleExactAlarms();
    }

    private static Intent alarm(Context c, String id, long revision, ReminderStage stage) {
        Uri uri = new Uri.Builder().scheme("coursealarm").authority("event").appendPath(id)
            .appendPath(Long.toString(revision)).appendPath(stage.name()).build();
        return new Intent(c, AlarmReceiver.class).setData(uri).putExtra("id", id)
            .putExtra("revision", revision).putExtra("stage", stage.name());
    }

    private static void cancel(Context c, Intent intent) {
        PendingIntent pending = broadcast(c, intent, PendingIntent.FLAG_NO_CREATE);
        if (pending != null) {
            c.getSystemService(AlarmManager.class).cancel(pending);
            pending.cancel();
            if (ReminderStage.RING.name().equals(intent.getStringExtra("stage")))
                RingTrace.log(c, intent.getStringExtra("id"), intent.getLongExtra("revision", -1),
                    "cancel_return", "");
        }
    }

    private static PendingIntent broadcast(Context c, Intent intent, int operation) {
        return PendingIntent.getBroadcast(c, ALARM_REQUEST_CODE, intent, operation | ALARM_IDENTITY_FLAGS);
    }

    private static void clear(Context c, String id, long revision) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        for (ReminderStage stage : ReminderStage.values()) {
            cancel(c, alarm(c, id, revision, stage));
            nm.cancel(id, stage.notificationId);
        }
        RingingService.cancelFor(c, id, revision);
    }

    static Map<String, String> reconcile(Context c) throws Exception {
        channels(c);
        Store store = new Store(c);
        JSONObject registered = store.root.optJSONObject("alarmVersions");
        if (registered == null) registered = new JSONObject();
        JSONObject next = new JSONObject();
        JSONArray events = store.events();
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            String id = e.getString("id");
            if (!store.root.optBoolean("phaseAlarms")) {
                cancel(c, new Intent(c, AlarmReceiver.class).setData(Uri.parse("coursealarm://event/" + id)));
                c.getSystemService(NotificationManager.class).cancel(id, 1);
            }
            if (Archive.actionable(store.root, e)) next.put(id, e.getLong("revision"));
        }
        java.util.Iterator<String> ids = registered.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            long previous = registered.getLong(id);
            if (next.optLong(id, -1) != previous) clear(c, id, previous);
        }
        if (!store.root.optBoolean("phaseAlarms") || !registered.toString().equals(next.toString())) {
            // Register all new identities before scheduling so a crash cannot orphan a PendingIntent.
            store.root.put("phaseAlarms", true).put("alarmVersions", next);
            store.save();
        }
        RingingService.cancelStale(c, store);
        Map<String, String> degradation = new LinkedHashMap<>();
        long now = System.currentTimeMillis();
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            String id = event.getString("id");
            degradation.put(id, Archive.suppressed(store.root, id) ? "" : arm(c, event, now));
        }
        return degradation;
    }

    private static String arm(Context c, JSONObject event, long now) {
        String id = event.optString("id");
        long revision = event.optLong("revision");
        long due = event.optLong("due");
        boolean ring = event.optBoolean("ring"), open = Store.open(event);
        if (!open) {
            if (ring) RingTrace.log(c, id, revision, "skip", "state=CLOSED");
            return "";
        }
        AlarmManager manager = c.getSystemService(AlarmManager.class);
        StringBuilder detail = new StringBuilder();
        for (ReminderStage stage : ReminderStage.values()) {
            Intent intent = alarm(c, id, revision, stage);
            if (stage == ReminderStage.RING) {
                armRing(c, manager, intent, ring, Store.delivered(event, stage), due, detail);
                continue;
            }
            if (!stage.eligible(due, ring, now) || Store.delivered(event, stage)) {
                // An inexact ordinary alarm can be queued by Android until the deadline.
                if (due <= now || stage.time(due) > now || Store.delivered(event, stage))
                    cancel(c, intent);
                continue;
            }
            if (!notificationsAllowed(c, REMIND)) {
                cancel(c, intent);
                reason(detail, "reminder_notifications_blocked");
                continue;
            }
            long when = Math.max(now + 100, stage.time(due));
            PendingIntent pending = broadcast(c, intent, PendingIntent.FLAG_UPDATE_CURRENT);
            try {
                boolean precise = exactAllowed(c);
                if (precise) {
                    try { manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pending); }
                    catch (SecurityException revoked) { precise = false; }
                }
                if (!precise) {
                    manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pending);
                    reason(detail, "reminders_inexact");
                }
            } catch (RuntimeException failed) {
                cancel(c, intent);
                reason(detail, "alarm_scheduling_failed");
                android.util.Log.e("CourseCalendar", "提醒调度失败", failed);
            }
        }
        return detail.toString();
    }

    private static void armRing(Context c, AlarmManager manager, Intent intent, boolean ring, boolean delivered,
            long due, StringBuilder detail) {
        String id = intent.getStringExtra("id");
        long revision = intent.getLongExtra("revision", -1);
        long now = System.currentTimeMillis();
        RingAlarm.State state = RingAlarm.state(ring, delivered, due, now);
        if (state != RingAlarm.State.READY) {
            if (ring) RingTrace.log(c, id, revision, "skip", "state=" + state + " due_ms=" + due + " now_ms=" + now);
            cancel(c, intent);
            if (!state.detail.isEmpty()) reason(detail, state.detail);
            return;
        }
        long when = Math.max(now + 100, due);
        RingTrace.log(c, id, revision, "eligible", "sdk=" + Build.VERSION.SDK_INT + " due_ms=" + due
            + " now_ms=" + now + " trigger_ms=" + when);
        try {
            if (!notificationsAllowed(c, RING)) reason(detail, "ring_notification_controls_blocked");
            boolean exact = exactAllowed(c);
            RingTrace.log(c, id, revision, "exact_check", "allowed=" + exact);
            PendingIntent pending = broadcast(c, intent, PendingIntent.FLAG_UPDATE_CURRENT);
            if (pending == null) throw new IllegalStateException("Missing alarm PendingIntent");
            RingTrace.log(c, id, revision, "token_created_or_reused", "kind=broadcast request_code=" + ALARM_REQUEST_CODE);
            RingAlarm.Request request = RingAlarm.submit(exact, () -> {
                PendingIntent show = open(c);
                RingTrace.log(c, id, revision, "call", "api=setAlarmClock");
                manager.setAlarmClock(new AlarmManager.AlarmClockInfo(when, show), pending);
                RingTrace.log(c, id, revision, "call_return", "api=setAlarmClock");
                traceRingRegistration(c, manager, intent, pending, show, when);
            }, () -> {
                RingTrace.log(c, id, revision, "call", "api=setAndAllowWhileIdle type=RTC_WAKEUP");
                manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, when, pending);
                RingTrace.log(c, id, revision, "call_return", "api=setAndAllowWhileIdle");
                traceRingRegistration(c, manager, intent, pending, null, when);
            }, () -> RingTrace.log(c, id, revision, "call_rejected", "api=setAlarmClock error=SecurityException"));
            if (request == RingAlarm.Request.INEXACT) {
                reason(detail, "ring_inexact");
                if (!notificationsAllowed(c, FALLBACK)) reason(detail, "ring_fallback_notifications_blocked");
            }
        } catch (RuntimeException failed) {
            reason(detail, "alarm_scheduling_failed");
            RingTrace.log(c, id, revision, "arm_failed", "error=" + failed.getClass().getSimpleName());
            // Clear any earlier request for this revision if the new scheduling attempt failed.
            try { cancel(c, intent); }
            catch (RuntimeException cleanup) {
                RingTrace.log(c, id, revision, "cancel_failed", "error=" + cleanup.getClass().getSimpleName());
            }
        }
    }

    private static void traceRingRegistration(Context c, AlarmManager manager, Intent intent, PendingIntent pending,
            PendingIntent show, long when) {
        if (!RingTrace.enabled(c)) return;
        String id = intent.getStringExtra("id");
        long revision = intent.getLongExtra("revision", -1);
        try {
            boolean tokenMatches = pending.equals(broadcast(c, intent, PendingIntent.FLAG_NO_CREATE));
            RingTrace.log(c, id, revision, "token_lookup", "matches=" + tokenMatches);
            if (show != null) {
                // This query returns the user's earliest alarm clock, potentially from another app.
                AlarmManager.AlarmClockInfo next = manager.getNextAlarmClock();
                RingTrace.log(c, id, revision, "next_alarm_clock", next == null ? "present=false"
                    : "present=true same_time=" + (next.getTriggerTime() == when)
                        + " earlier=" + (next.getTriggerTime() < when)
                        + " same_show_token=" + show.equals(next.getShowIntent()));
            }
        } catch (RuntimeException failed) {
            RingTrace.log(c, id, revision, "probe_failed", "error=" + failed.getClass().getSimpleName());
        }
    }

    private static void reason(StringBuilder detail, String value) {
        if (detail.indexOf(value) >= 0) return;
        if (detail.length() > 0) detail.append(',');
        detail.append(value);
    }

    static String schedule(Context c, JSONObject e) throws Exception {
        String detail = reconcile(c).get(e.optString("id"));
        if (!Store.open(e) || Archive.suppressed(new Store(c).root, e.optString("id"))) return "已撤销提醒";
        if (detail.contains("alarm_scheduling_failed") || detail.contains("ring_deadline_outside_window"))
            return "有提醒未能安排";
        boolean notificationsBlocked = detail.contains("reminder_notifications_blocked");
        if (!e.optBoolean("ring")) return notificationsBlocked ? "普通提醒通知未授权或频道已关闭"
            : detail.contains("reminders_inexact") ? "已保存普通提醒，未授权精确提醒时可能延后" : "已保存普通提醒";
        String ring = detail.contains("ring_inexact") ? "响铃使用非精确调度" : "已保存显式闹钟";
        if (notificationsBlocked) ring += "，普通提醒通知不可用";
        if (detail.contains("ring_notification_controls_blocked")) ring += "，停止响铃通知不可用";
        return ring;
    }

    static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    static Notification.Builder notification(Context c, String channel) {
        return new Notification.Builder(c, channel);
    }
}
