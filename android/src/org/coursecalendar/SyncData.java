package org.coursecalendar;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

final class SyncData {
    static long integer(JSONObject object, String key, long minimum) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof Integer || value instanceof Long) || ((Number) value).longValue() < minimum)
            throw new JSONException("Invalid " + key);
        return ((Number) value).longValue();
    }

    private static String string(JSONObject object, String key, int limit) throws JSONException {
        String value = text(object, key, limit);
        if (value.trim().isEmpty()) throw new JSONException("Invalid " + key);
        return value;
    }

    private static String text(JSONObject object, String key, int limit) throws JSONException {
        Object value = object.get(key);
        if (!(value instanceof String)) throw new JSONException("Invalid " + key);
        String result = (String) value;
        if (result.isEmpty() || result.codePointCount(0, result.length()) > limit) throw new JSONException("Invalid " + key);
        return result;
    }

    static String instance(JSONObject data) throws JSONException {
        return string(data, "instance_id", 200);
    }

    // Build and validate a candidate in isolation. The caller commits it together with the cursor.
    static JSONObject apply(JSONObject original, JSONObject payload, Long requested) throws Exception {
        return apply(original, payload, requested, "");
    }

    static JSONObject apply(JSONObject original, JSONObject payload, Long requested, String scope) throws Exception {
        JSONObject root = new JSONObject(original.toString());
        String instance = instance(payload);
        String previous = root.optString("instance_id");
        long cursor = integer(payload, "cursor", 0);
        long current = root.optLong("cursor", 0);
        boolean same = instance.equals(previous) && scope.equals(root.optString("syncScope"));
        String namespace = scope.isEmpty() ? instance : scope + ":" + instance;
        String mode = string(payload, "mode", 16);
        if (same && cursor < current) throw new JSONException("Cursor moved backwards");
        JSONObject previousAcks = same ? root.optJSONObject("acks") : null;
        JSONObject tombstones = same ? root.optJSONObject("tombstones") : null;
        if (tombstones == null) tombstones = new JSONObject();

        JSONArray local = new JSONArray();
        Map<String, JSONObject> old = new LinkedHashMap<>();
        JSONArray events = root.getJSONArray("events");
        Archive.captureDone(root, events);
        for (int i = 0; i < events.length(); i++) {
            JSONObject e = events.getJSONObject(i);
            if (!Store.remote(e)) local.put(e);
            else if (same) old.put(e.getString("serverId"), e);
        }

        Map<String, JSONObject> items = new LinkedHashMap<>();
        if ("snapshot".equals(mode)) {
            JSONArray incoming = payload.getJSONArray("events");
            for (int i = 0; i < incoming.length(); i++) {
                JSONObject event = parse(incoming.getJSONObject(i), namespace);
                String id = event.getString("serverId");
                if (items.containsKey(id)) throw new JSONException("Duplicate snapshot event");
                items.put(id, merge(old.get(id), event, tombstones.optLong(id)));
            }
            for (Map.Entry<String, JSONObject> entry : old.entrySet()) {
                if (!items.containsKey(entry.getKey()))
                    tombstones.put(entry.getKey(), entry.getValue().getLong("revision"));
            }
            if (same && cursor == current && !old.equals(items))
                throw new JSONException("Snapshot changed without a cursor advance");
        } else if ("delta".equals(mode)) {
            if (!same || requested == null || requested != current) throw new JSONException("Unexpected delta base");
            items.putAll(old);
            JSONArray changes = payload.getJSONArray("changes");
            long last = current;
            for (int i = 0; i < changes.length(); i++) {
                JSONObject change = changes.getJSONObject(i);
                long at = integer(change, "cursor", 1);
                if (at <= last || at - last != 1 || at > cursor) throw new JSONException("Noncontiguous delta");
                last = at;
                switch (string(change, "kind", 16)) {
                    case "upsert":
                        JSONObject event = parse(change.getJSONObject("event"), namespace);
                        String id = event.getString("serverId");
                        items.put(id, merge(items.get(id), event, tombstones.optLong(id)));
                        break;
                    case "delete":
                        JSONObject tombstone = change.getJSONObject("tombstone");
                        String removed = string(tombstone, "id", 200);
                        long revision = integer(tombstone, "revision", 1);
                        JSONObject existing = items.get(removed);
                        if (existing == null || revision <= existing.getLong("revision"))
                            throw new JSONException("Invalid tombstone revision");
                        items.remove(removed);
                        tombstones.put(removed, revision);
                        break;
                    default: throw new JSONException("Unknown change");
                }
            }
            if (last != cursor) throw new JSONException("Incomplete delta");
        } else {
            throw new JSONException("Unknown sync mode");
        }

        JSONObject acks = new JSONObject();
        for (Map.Entry<String, JSONObject> entry : items.entrySet()) {
            String id = entry.getKey();
            JSONObject event = entry.getValue();
            local.put(event);
            long revision = event.getLong("revision");
            JSONObject pending = previousAcks == null ? null : previousAcks.optJSONObject(id);
            if (pending == null || pending.optLong("revision") != revision)
                pending = new JSONObject().put("revision", revision).put("persistPending", true);
            acks.put(id, pending);
        }
        Archive.captureDone(root, local);
        return root.put("events", local).put("instance_id", instance).put("cursor", cursor)
            .put("acks", acks).put("tombstones", tombstones).put("syncScope", scope);
    }

    private static JSONObject merge(JSONObject old, JSONObject event, long tombstone) throws JSONException {
        long revision = event.getLong("revision");
        if (tombstone > 0) throw new JSONException("Deleted event ID reused");
        if (old == null) return event;
        long current = old.getLong("revision");
        if (revision < current) throw new JSONException("Event revision moved backwards");
        if (revision > current) return event;
        for (String key : new String[]{"title", "due", "ring", "state", "source"}) {
            if (!old.get(key).toString().equals(event.get(key).toString()))
                throw new JSONException("Event changed without revision");
        }
        return old;
    }

    private static JSONObject parse(JSONObject raw, String instance) throws Exception {
        String id = string(raw, "id", 200);
        String title = string(raw, "title", 200);
        long due = OffsetDateTime.parse(string(raw, "due", 100)).toInstant().toEpochMilli();
        String state = string(raw, "state", 16);
        Object ring = raw.get("ring");
        if (!(ring instanceof Boolean) || !(state.equals("open") || state.equals("done") || state.equals("cancelled")))
            throw new JSONException("Invalid ring or state");
        JSONObject source = raw.getJSONObject("source");
        JSONObject origin = new JSONObject().put("type", text(source, "type", 300))
            .put("ref", text(source, "ref", 300));
        // A length-prefixed instance and a namespace disjoint from legacy local UUIDs.
        String key = "service:" + instance.length() + ":" + instance + ":" + id;
        return new JSONObject().put("id", key).put("serverId", id).put("revision", integer(raw, "revision", 1))
            .put("title", title).put("due", due).put("state", state).put("ring", ring).put("source", origin);
    }

    static void outcomes(JSONObject root, Map<String, String> degradation) throws JSONException {
        JSONObject acks = root.getJSONObject("acks");
        JSONArray events = root.getJSONArray("events");
        for (int i = 0; i < events.length(); i++) {
            JSONObject event = events.getJSONObject(i);
            if (!Store.remote(event)) continue;
            String detail = degradation.get(event.getString("id"));
            if (detail == null) continue;
            JSONObject ack = acks.getJSONObject(event.getString("serverId"));
            String status = detail.isEmpty() ? "scheduled" : "degraded";
            if (!status.equals(ack.optString("status")) || !detail.equals(ack.optString("detail")))
                ack.put("status", status).put("detail", detail).put("finalPending", true);
        }
    }

    static JSONArray pending(JSONObject root) throws JSONException {
        JSONArray result = new JSONArray();
        JSONObject acks = root.optJSONObject("acks");
        if (acks == null) return result;
        String device = root.getString("device_id");
        java.util.Iterator<String> ids = acks.keys();
        while (ids.hasNext()) {
            String id = ids.next();
            JSONObject state = acks.getJSONObject(id);
            if (state.optBoolean("persistPending"))
                result.put(receipt(device, id, state, "persisted", ""));
            if (state.optBoolean("finalPending"))
                result.put(receipt(device, id, state, state.getString("status"), state.getString("detail")));
        }
        return result;
    }

    static void ensureDevice(JSONObject root) throws JSONException {
        if (!root.has("device_id")) root.put("device_id", UUID.randomUUID().toString());
    }

    private static JSONObject receipt(String device, String id, JSONObject state, String status, String detail)
            throws JSONException {
        return new JSONObject().put("device_id", device).put("event_id", id)
            .put("revision", state.getLong("revision")).put("status", status).put("detail", detail);
    }

    static void acknowledge(JSONObject root, JSONObject receipt) throws JSONException {
        JSONObject state = root.getJSONObject("acks").optJSONObject(receipt.getString("event_id"));
        if (state == null || state.getLong("revision") != receipt.getLong("revision")) return;
        String status = receipt.getString("status");
        if ("persisted".equals(status)) state.remove("persistPending");
        else if (status.equals(state.optString("status")) && receipt.getString("detail").equals(state.optString("detail")))
            state.remove("finalPending");
    }
}
