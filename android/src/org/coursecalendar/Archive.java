package org.coursecalendar;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

// Phone-owned completion records stay separate from server revisions.
final class Archive {
    private static final String ENTRIES = "completionArchive";
    private static final String DISMISSED = "completionCleared";

    private static JSONObject map(JSONObject root, String key) {
        JSONObject value = root.optJSONObject(key);
        return value == null ? new JSONObject() : value;
    }

    static boolean suppressed(JSONObject root, String id) {
        return map(root, ENTRIES).has(id) || map(root, DISMISSED).has(id);
    }

    static boolean actionable(JSONObject root, JSONObject event) {
        return Store.open(event) && !suppressed(root, event.optString("id"));
    }

    static boolean complete(JSONObject root, JSONObject event, long now) throws Exception {
        if (!actionable(root, event)) return false;
        put(root, event, now);
        return true;
    }

    private static void put(JSONObject root, JSONObject event, long now) throws Exception {
        JSONObject copy = new JSONObject(event.toString());
        copy.remove("delivered");
        copy.remove("deliveredRevision");
        copy.put("state", "done").put("completedAt", now);
        JSONObject archive = map(root, ENTRIES);
        archive.put(event.getString("id"), copy);
        root.put(ENTRIES, archive);
    }

    static void captureDone(JSONObject root, JSONArray events) throws Exception {
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event != null && "done".equals(event.optString("state"))
                    && !suppressed(root, event.optString("id"))) {
                put(root, event, event.optLong("completedAt", 0));
            }
        }
    }

    static List<JSONObject> items(JSONObject root) {
        Map<String,JSONObject> out = new LinkedHashMap<>();
        JSONObject archive = map(root, ENTRIES);
        Iterator<String> keys = archive.keys();
        while (keys.hasNext()) {
            String id = keys.next();
            JSONObject item = archive.optJSONObject(id);
            if (item != null) out.put(id, item);
        }
        JSONArray events = root.optJSONArray("events");
        if (events != null) for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.optJSONObject(i);
            if (event != null && "done".equals(event.optString("state"))) {
                String id = event.optString("id");
                if (!out.containsKey(id) && !map(root, DISMISSED).has(id))
                    out.put(id, event);
            }
        }
        return new ArrayList<>(out.values());
    }

    static int clear(JSONObject root) throws Exception {
        List<JSONObject> completed = items(root);
        if (completed.isEmpty()) return 0;
        JSONObject dismissed = map(root, DISMISSED);
        java.util.HashSet<String> ids = new java.util.HashSet<>();
        for (JSONObject e : completed) {
            String id = e.getString("id");
            ids.add(id);
            // Keep only an ID marker for synced tasks, so old snapshots cannot reopen them.
            if (Store.remote(e)) dismissed.put(id, true);
        }
        JSONArray keep = new JSONArray();
        JSONArray events = root.getJSONArray("events");
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            if (Store.remote(e) || !ids.contains(e.getString("id"))) keep.put(e);
        }
        root.remove(ENTRIES);
        root.put(DISMISSED, dismissed).put("events", keep);
        return completed.size();
    }
}
