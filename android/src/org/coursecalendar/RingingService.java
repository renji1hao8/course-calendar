package org.coursecalendar;

import android.app.*;
import android.content.*;
import android.media.*;
import android.net.Uri;
import android.os.*;

public final class RingingService extends Service {
    private Ringtone ringtone;
    private ToneGenerator backupTone;
    private final Runnable pulse = new Runnable() {
        @Override public void run() {
            if (backupTone == null) return;
            try {
                if (backupTone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800))
                    handler.postDelayed(this, 1400);
                else stopSelf();
            } catch (RuntimeException unavailable) { stopSelf(); }
        }
    };
    private static String activeId;
    private static long activeRevision;
    static void cancelFor(Context c, String id, long revision) {
        if (id.equals(activeId) && revision == activeRevision)
            c.stopService(new Intent(c, RingingService.class));
    }
    static void cancelStale(Context c, Store store) {
        if (activeId == null) return;
        org.json.JSONObject event = store.find(activeId);
        if (!Archive.actionable(store.root, event) || event.optLong("revision") != activeRevision)
            cancelFor(c, activeId, activeRevision);
    }
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Runnable timeout=() -> stopSelf();
    @Override public IBinder onBind(Intent i) { return null; }
    @Override public int onStartCommand(Intent i,int flags,int startId) {
        if (i == null || "STOP".equals(i.getAction())) { stopSelf(); return START_NOT_STICKY; }
        String id = i.getStringExtra("id");
        long revision = i.getLongExtra("revision", -1);
        RingTrace.log(this, id, revision, "service_enter", "");
        org.json.JSONObject event;
        Store store;
        try { store = new Store(this); event = store.find(id); }
        catch (RuntimeException ex) {
            RingTrace.log(this, id, revision, "service_store_failed", "error=" + ex.getClass().getSimpleName());
            android.util.Log.e("CourseCalendar", "读取响铃版本失败");
            if (activeId == null) stopSelf();
            return START_NOT_STICKY;
        }
        if (!Archive.actionable(store.root, event) || !event.optBoolean("ring") || event.optLong("revision") != revision) {
            RingTrace.log(this, id, revision, "service_rejected", "");
            if (activeId == null) stopSelf();
            return START_NOT_STICKY;
        }
        Schedule.channels(this);
        PendingIntent stop=PendingIntent.getService(this,1,new Intent(this,RingingService.class).setAction("STOP"),
            PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification n=Schedule.notification(this,Schedule.RING).setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("课程闹钟").setContentText(event.optString("title"))
            .setContentIntent(Schedule.open(this)).setOngoing(true)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel,"停止响铃",stop).build();
        try {
            startForeground(42,n);
            RingTrace.log(this, id, revision, "foreground_return", "");
        } catch (RuntimeException blocked) {
            RingTrace.log(this, id, revision, "foreground_failed", "error=" + blocked.getClass().getSimpleName());
            try { AlarmReceiver.fallback(this, id, event); }
            finally { if (activeId == null) stopSelf(); }
            return START_NOT_STICKY;
        }
        activeId=id;
        activeRevision=revision;
        stopAudio();
        try {
            Uri uri=RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM);
            ringtone=RingtoneManager.getRingtone(this,uri);
            if (ringtone == null) throw new IllegalStateException("系统铃声不可用");
            ringtone.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build());
            if (Build.VERSION.SDK_INT >= 28) ringtone.setLooping(true);
            ringtone.play();
            RingTrace.log(this, id, revision, "play_return", "");
        } catch (Exception ex) {
            RingTrace.log(this, id, revision, "play_failed", "error=" + ex.getClass().getSimpleName());
            android.util.Log.e("CourseCalendar","响铃失败");
            stopAudio();
            try {
                // This requires no ringtone files and still follows the system alarm volume.
                backupTone = new ToneGenerator(AudioManager.STREAM_ALARM, 75);
                if (!backupTone.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 800))
                    throw new IllegalStateException("Local alarm tone failed");
                handler.postDelayed(pulse, 1400);
                RingTrace.log(this, id, revision, "backup_tone_started", "");
            } catch (RuntimeException unavailable) {
                RingTrace.log(this, id, revision, "backup_tone_failed", "error=" + unavailable.getClass().getSimpleName());
                try { AlarmReceiver.fallback(this, id, event); }
                finally { stopSelf(); }
                return START_NOT_STICKY;
            }
        }
        handler.removeCallbacks(timeout); handler.postDelayed(timeout,60000);
        return START_NOT_STICKY;
    }
    private void stopAudio() {
        handler.removeCallbacks(pulse);
        Ringtone oldRingtone = ringtone;
        ringtone = null;
        if (oldRingtone != null) {
            try { oldRingtone.stop(); } catch (RuntimeException ignored) {}
        }
        ToneGenerator oldTone = backupTone;
        backupTone = null;
        if (oldTone != null) {
            try { oldTone.stopTone(); } catch (RuntimeException ignored) {}
            finally { oldTone.release(); }
        }
    }

    @Override public void onDestroy() {
        activeId=null;
        handler.removeCallbacks(timeout);
        stopAudio();
        stopForeground(true); super.onDestroy();
    }
}
