package org.coursecalendar;

import android.content.Context;
import android.util.AtomicFile;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

// All calendar reads and mutations run on the app main thread. Transport threads only handle JSON copies.
final class Store {
    private final AtomicFile file;
    final JSONObject root;
    Store(Context context) {
        file = new AtomicFile(new File(context.getFilesDir(), "calendar.json"));
        root = readRoot();
    }

    private JSONObject readRoot() {
        try (InputStream in = file.openRead()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
            JSONObject data = new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            data.getJSONArray("events");
            return data;
        } catch (FileNotFoundException e) {
            if (file.getBaseFile().exists() || new File(file.getBaseFile() + ".bak").exists())
                throw new IllegalStateException("无法读取日历，请保留原始数据", e);
            try { return new JSONObject().put("events", new JSONArray()); }
            catch (Exception ex) { throw new IllegalStateException(ex); }
        } catch (Exception e) { throw new IllegalStateException("无法读取日历，请保留原始数据", e); }
    }

    JSONArray events() { return root.optJSONArray("events"); }
    JSONObject find(String id) {
        for (int i = 0; i < events().length(); i++) {
            JSONObject e = events().optJSONObject(i);
            if (e != null && e.optString("id").equals(id)) return e;
        }
        return null;
    }

    static boolean remote(JSONObject event) { return event.has("serverId"); }

    JSONObject create(String title, long due, boolean ring) throws Exception {
        String id = UUID.randomUUID().toString();
        JSONObject e = new JSONObject().put("id", id).put("revision", 1)
            .put("title", title).put("due", due).put("ring", ring).put("state", "open")
            .put("source", new JSONObject().put("type", "local").put("ref", id));
        events().put(e);
        save();
        return e;
    }

    void revise(JSONObject e, String title, long due, boolean ring, String state) throws Exception {
        if (e == null || remote(e)) throw new IllegalArgumentException("此作业无法在本机修改");
        e.put("revision", Math.addExact(e.getLong("revision"), 1));
        e.put("title", title).put("due", due).put("ring", ring).put("state", state);
        e.remove("delivered");
        e.remove("deliveredRevision");
        save();
    }

    static boolean delivered(JSONObject e, ReminderStage stage) {
        long revision = e.optLong("revision");
        JSONObject stages = e.optJSONObject("delivered");
        return stages != null && stages.optLong(stage.name(), -1) == revision
            || stage == ReminderStage.RING && e.optLong("deliveredRevision", -1) == revision;
    }

    static boolean open(JSONObject e) { return e != null && "open".equals(e.optString("state")); }

    static boolean canDeliver(JSONObject event, long revision, ReminderStage stage, long now) {
        return open(event) && event.optLong("revision") == revision && !delivered(event, stage)
            && stage.ready(event.optLong("due"), event.optBoolean("ring"), now);
    }

    void claim(JSONObject e, ReminderStage stage) throws Exception {
        JSONObject stages = e.optJSONObject("delivered");
        if (stages == null) {
            stages = new JSONObject();
            e.put("delivered", stages);
        }
        stages.put(stage.name(), e.getLong("revision"));
        save();
    }

    void save() throws IOException {
        commit(root);
    }

    void commit(JSONObject data) throws IOException {
        byte[] payload = data.toString().getBytes(StandardCharsets.UTF_8);
        FileOutputStream out = file.startWrite();
        try {
            out.write(payload);
            out.getFD().sync();
            file.finishWrite(out);
            // AtomicFile logs rename failures internally. Verify the committed payload before side effects.
            byte[] written = file.readFully();
            if (!java.util.Arrays.equals(payload, written))
                throw new IOException("日历写入未提交");
        } catch (IOException e) {
            file.failWrite(out);
            throw e;
        }
    }
}
