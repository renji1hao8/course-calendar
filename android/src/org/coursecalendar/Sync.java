package org.coursecalendar;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

final class Sync {
    interface Callback { void finished(String message); }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService IO = Executors.newSingleThreadExecutor();
    private static final ArrayList<Callback> callbacks = new ArrayList<>();

    static boolean busy() { return !callbacks.isEmpty(); }

    // Called by the main thread. Opening the app or pressing refresh coalesces into one pull.
    static void refresh(Context context, Callback callback) { refresh(context, null, callback); }

    static void refresh(Context context, android.net.Network network, Callback callback) {
        Context app = context.getApplicationContext();
        File directory = new File(app.getFilesDir(), "isolated-sync");
        callbacks.add(callback);
        if (callbacks.size() > 1) return;
        try {
            boolean fixture = (app.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
                && new File(directory, "enabled").isFile();
            SyncSettings.Config config = fixture ? null : new SyncSettings(app).load();
            if (!fixture && config == null) {
                finish("同步未启用");
                return;
            }
            SyncTransport transport = fixture ? new FileSyncTransport(directory)
                : new HttpsSyncTransport(config.origin, config.token, network);
            String scope = fixture ? "" : Base64.getUrlEncoder().withoutPadding().encodeToString(
                MessageDigest.getInstance("SHA-256").digest(config.origin.getBytes(StandardCharsets.UTF_8)));
            Store store = new Store(app);
            String instance = scope.equals(store.root.optString("syncScope"))
                ? store.root.optString("instance_id") : "";
            Long cursor = instance.isEmpty() ? null : store.root.getLong("cursor");
            IO.execute(() -> pull(app, transport, scope, instance, cursor));
        } catch (Exception ex) {
            finish("同步配置不可用，请检查设置");
        }
    }

    private static void pull(Context app, SyncTransport transport, String scope, String instance, Long cursor) {
        try {
            JSONObject payload = transport.pull(cursor);
            if ("delta".equals(payload.optString("mode")) && !instance.equals(SyncData.instance(payload))) {
                JSONObject snapshot = transport.pull(null);
                MAIN.post(() -> apply(app, transport, scope, snapshot, null));
            } else {
                MAIN.post(() -> apply(app, transport, scope, payload, cursor));
            }
        } catch (Exception ex) {
            MAIN.post(() -> failedPull(app, transport, scope, "拉取失败"));
        }
    }

    private static void failedPull(Context app, SyncTransport transport, String scope, String message) {
        // A failed HTTPS pull has not established the current service instance.
        if (scope.isEmpty()) sendPending(app, transport, scope, message);
        else finish(message);
    }

    private static void apply(Context app, SyncTransport transport, String scope, JSONObject payload, Long cursor) {
        try {
            Store store = new Store(app);
            JSONObject candidate = SyncData.apply(store.root, payload, cursor, scope);
            SyncData.ensureDevice(candidate);
            store.commit(candidate);
        } catch (Exception ex) {
            failedPull(app, transport, scope, "同步数据未应用");
            return;
        }
        try {
            java.util.Map<String, String> result = Schedule.reconcile(app);
            Store stored = new Store(app);
            SyncData.outcomes(stored.root, result);
            stored.save();
            sendPending(app, transport, scope, "已刷新");
        } catch (Exception ex) {
            android.util.Log.e("CourseCalendar", "同步后的提醒协调失败");
            sendPending(app, transport, scope, "数据已保存，提醒待恢复");
        }
    }

    private static void sendPending(Context app, SyncTransport transport, String scope, String message) {
        try {
            Store store = new Store(app);
            if (!scope.equals(store.root.optString("syncScope"))) { finish(message); return; }
            JSONArray pending = SyncData.pending(store.root);
            if (pending.length() == 0) { finish(message); return; }
            String instance = store.root.getString("instance_id");
            IO.execute(() -> {
                int sent = 0;
                try {
                    for (; sent < pending.length(); sent++)
                        transport.acknowledge(instance, pending.getJSONObject(sent));
                } catch (Exception ex) {
                    android.util.Log.w("CourseCalendar", "回执待重试");
                }
                int count = sent;
                MAIN.post(() -> clearSent(app, instance, pending, count, message));
            });
        } catch (Exception ex) {
            android.util.Log.e("CourseCalendar", "回执读取失败");
            finish(message + "，回执待重试");
        }
    }

    private static void clearSent(Context app, String instance, JSONArray pending, int count, String message) {
        try {
            if (count > 0) {
                Store store = new Store(app);
                if (instance.equals(store.root.optString("instance_id"))) {
                    for (int i = 0; i < count; i++) SyncData.acknowledge(store.root, pending.getJSONObject(i));
                    store.save();
                }
            }
            finish(count == pending.length() ? message : message + "，回执待重试");
        } catch (Exception ex) {
            android.util.Log.w("CourseCalendar", "回执状态待恢复");
            finish(message + "，回执待重试");
        }
    }

    private static void finish(String message) {
        ArrayList<Callback> completed = new ArrayList<>(callbacks);
        callbacks.clear();
        for (Callback callback : completed) callback.finished(message);
    }
}
