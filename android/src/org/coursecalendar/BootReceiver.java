package org.coursecalendar;

import android.content.*;

public final class BootReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context c, Intent i) {
        String a=i.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a)
            || "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED".equals(a)) {
            try { Schedule.reconcile(c); BackgroundSync.reconcile(c); }
            catch (Exception ex) { android.util.Log.e("CourseCalendar", "恢复提醒失败", ex); }
        }
    }
}
