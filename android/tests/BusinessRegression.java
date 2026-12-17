package org.coursecalendar;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.Collections;
import java.util.stream.Stream;

public final class BusinessRegression {
    public static void main(String[] args) throws Exception {
        reminderPolicy();
        explicitRingWindowAndReceipt();
        explicitRingDispatch();
        snapshotAndDelta();
        completionArchive();
        invalidBatchAndRecovery();
        isolatedTransportAndRetry(Paths.get(args[0]));
        System.out.println("Android business regressions: 7/7 passed");
    }

    private static void completionArchive() throws Exception {
        JSONObject initial = local();
        JSONObject localTask = initial.getJSONArray("events").getJSONObject(0).put("state","open").put("title","local");
        check(Archive.complete(initial, localTask, 1000), "local completed");
        JSONObject root = SyncData.apply(initial, snapshot("archive", 1, event("r", 1, "open"),
            event("pending", 1, "open")), null);
        JSONObject remote = root.getJSONArray("events").getJSONObject(1);
        String remoteId = remote.getString("id");
        check(Archive.complete(root, remote, 2000), "remote completed");
        check(!Archive.actionable(root, remote), "remote reminders stopped");
        check(!Archive.complete(root, remote, 2000), "completion idempotent");
        root = new JSONObject(root.toString());
        equal(2, Archive.items(root).size());
        JSONObject next = event("r", 2, "open").put("title", "Moved");
        root = SyncData.apply(root, delta("archive", 2, change(2,next)), 1L);
        equal(2, Archive.items(root).size());
        check(Archive.suppressed(root, remoteId), "source update does not undo completion");
        equal(2, Archive.clear(root));
        equal(0, Archive.items(root).size());
        equal(2, root.getJSONArray("events").length());
        root = SyncData.apply(root, snapshot("archive", 2, next, event("pending",1,"open")), 2L);
        equal(0, Archive.items(root).size());
        check(Archive.suppressed(root, remoteId), "cleared remote cannot revive");
        check(Archive.actionable(root,root.getJSONArray("events").getJSONObject(1)),
            "ordinary pending item survives clear");
    }

    private static void reminderPolicy() throws Exception {
        long due = 1_800_000_000_000L;
        long minute = 60_000L;
        equal(due - 1440 * minute, ReminderStage.DAY.time(due));
        equal(due - 180 * minute, ReminderStage.THREE_HOURS.time(due));
        equal(due - 30 * minute, ReminderStage.HALF_HOUR.time(due));
        equal(due, ReminderStage.RING.time(due));
        JSONObject e = new JSONObject().put("due", due).put("state", "open").put("ring", true).put("revision", 2);
        long day = ReminderStage.DAY.time(due);
        check(!Store.canDeliver(e, 2, ReminderStage.DAY, day - 1), "early broadcast");
        check(Store.canDeliver(e, 2, ReminderStage.DAY, day), "day reminder");
        e.put("delivered", new JSONObject().put("DAY", 2));
        JSONObject restored = new JSONObject(e.toString());
        check(!Store.canDeliver(restored, 2, ReminderStage.DAY, day), "duplicate after process restore");
        check(Store.canDeliver(restored, 2, ReminderStage.HALF_HOUR, due - 30 * minute), "distinct stage");
        check(Store.canDeliver(restored, 2, ReminderStage.RING, due), "independent ring");
        check(!Store.canDeliver(restored, 2, ReminderStage.RING, due + 16 * minute), "expired ring");
        restored.put("ring", false);
        check(!Store.canDeliver(restored, 2, ReminderStage.RING, due), "ordinary task never rings");
        restored.put("ring", true).put("deliveredRevision", 2);
        check(!Store.canDeliver(restored, 2, ReminderStage.RING, due), "legacy ring claim migration");
        restored.put("revision", 3).put("due", due + 60 * minute);
        check(!Store.canDeliver(restored, 2, ReminderStage.RING, due + 60 * minute), "obsolete version");
        restored.put("state", "done");
        check(!Store.canDeliver(restored, 3, ReminderStage.DAY, day + 60 * minute), "completed event");
        restored.put("state", "cancelled");
        check(!Store.canDeliver(restored, 3, ReminderStage.RING, due + 60 * minute), "cancelled event");
        check(!ReminderStage.DAY.eligible(due, false, day + 16 * minute), "old reminder is not recreated");
        check(ReminderStage.THREE_HOURS.eligible(due, true, day), "ring also gets ordinary phases");
    }

    private static void explicitRingWindowAndReceipt() throws Exception {
        long fixtureEpochSeconds = 1_800_000_000L;
        long due = (fixtureEpochSeconds + 40) * 1000;
        JSONObject fixture = event("ring", 1, "open").put("due", Instant.ofEpochMilli(due).toString());
        JSONObject root = SyncData.apply(local(), snapshot("server", 1, fixture), null);
        SyncData.ensureDevice(root);
        JSONObject restored = new JSONObject(root.toString()).getJSONArray("events").getJSONObject(1);
        equal(due, restored.getLong("due"));
        check(restored.get("ring") instanceof Boolean, "ring survives persistence as a boolean");
        equal(RingAlarm.State.READY, RingAlarm.state(restored.getBoolean("ring"), false,
            restored.getLong("due"), fixtureEpochSeconds * 1000));
        equal(RingAlarm.State.READY, RingAlarm.state(true, false, due, due + 15 * 60_000L));
        equal(RingAlarm.State.DISABLED, RingAlarm.state(false, false, due, due));
        equal(RingAlarm.State.DELIVERED, RingAlarm.state(true, true, due, due));
        RingAlarm.State expired = RingAlarm.state(true, false, due, due + 15 * 60_000L + 1);
        equal(RingAlarm.State.EXPIRED, expired);
        String key = restored.getString("id");
        SyncData.outcomes(root, Collections.singletonMap(key, expired.detail));
        JSONObject receipt = SyncData.pending(root).getJSONObject(1);
        equal("degraded", receipt.getString("status"));
        equal("ring_deadline_outside_window", receipt.getString("detail"));
    }

    private static void explicitRingDispatch() {
        StringBuilder calls = new StringBuilder();
        Runnable exact = () -> calls.append("exact ");
        Runnable inexact = () -> calls.append("inexact ");
        Runnable rejection = () -> calls.append("rejected ");
        equal(RingAlarm.Request.EXACT, RingAlarm.submit(true, exact, inexact, rejection));
        equal("exact ", calls.toString());
        calls.setLength(0);
        equal(RingAlarm.Request.INEXACT, RingAlarm.submit(false, exact, inexact, rejection));
        equal("inexact ", calls.toString());
        calls.setLength(0);
        equal(RingAlarm.Request.INEXACT, RingAlarm.submit(true, () -> {
            exact.run();
            throw new SecurityException();
        }, inexact, rejection));
        equal("exact rejected inexact ", calls.toString());
        calls.setLength(0);
        expectSchedulingFailure(() -> RingAlarm.submit(true, () -> {
            exact.run();
            throw new IllegalStateException();
        }, inexact, rejection));
        equal("exact ", calls.toString());
        calls.setLength(0);
        expectSchedulingFailure(() -> RingAlarm.submit(false, exact, () -> {
            inexact.run();
            throw new IllegalStateException();
        }, rejection));
        equal("inexact ", calls.toString());
    }

    private static void expectSchedulingFailure(Runnable submit) {
        try { submit.run(); }
        catch (IllegalStateException expected) { return; }
        throw new AssertionError("failed submission must not produce a success result");
    }

    private static void snapshotAndDelta() throws Exception {
        JSONObject root = SyncData.apply(local(), snapshot("service-a", 1, event("same", 1, "open")), null);
        SyncData.ensureDevice(root);
        JSONObject item = root.getJSONArray("events").getJSONObject(1);
        String key = item.getString("id");
        check(!key.equals("same") && Store.remote(item), "local and service IDs are distinct");
        equal("90001:fixture", item.getJSONObject("source").getString("ref"));
        item.put("delivered", new JSONObject().put("DAY", 1));
        root = SyncData.apply(root, snapshot("service-a", 1, event("same", 1, "open")), 1L);
        check(Store.delivered(root.getJSONArray("events").getJSONObject(1), ReminderStage.DAY), "replay preserves claim");
        JSONObject moved = event("same", 2, "open").put("due", "2027-02-01T14:00:00+02:00");
        root = SyncData.apply(root, delta("service-a", 2, change(2, moved)), 1L);
        item = root.getJSONArray("events").getJSONObject(1);
        equal(key, item.getString("id"));
        equal(Instant.parse("2027-02-01T12:00:00Z").toEpochMilli(), item.getLong("due"));
        check(!Store.delivered(item, ReminderStage.DAY), "new revision requires a new claim");
        root = SyncData.apply(root, delta("service-a", 3, change(3, event("same", 3, "cancelled"))), 2L);
        check(!Store.open(root.getJSONArray("events").getJSONObject(1)), "explicit cancellation is retained");
        JSONObject deleted = new JSONObject().put("cursor", 4).put("kind", "delete")
            .put("tombstone", new JSONObject().put("id", "same").put("revision", 4));
        root = SyncData.apply(root, delta("service-a", 4, deleted), 3L);
        equal(1, root.getJSONArray("events").length());
        equal("same", root.getJSONArray("events").getJSONObject(0).getString("id"));
        equal(0, SyncData.pending(root).length());
    }

    private static void invalidBatchAndRecovery() throws Exception {
        JSONObject root = SyncData.apply(local(), snapshot("service-a", 1, event("old", 1, "open")), null);
        String original = root.toString();
        reject(() -> SyncData.apply(root, delta("service-a", 4,
            change(2, event("old", 2, "done")), change(4, event("new", 1, "open"))), 1L));
        reject(() -> SyncData.apply(root, delta("service-b", 1), 1L));
        reject(() -> SyncData.apply(root, snapshot("service-a", 0), 1L));
        reject(() -> SyncData.apply(root, snapshot("service-a", 1), 1L));
        reject(() -> SyncData.apply(root, snapshot("service-a", 2, event("bad", 1, "open").put("revision", "1")), 1L));
        equal(original, root.toString());
        JSONObject compacted = SyncData.apply(root, snapshot("service-a", 20, event("new", 1, "open")), 1L);
        equal(20L, compacted.getLong("cursor"));
        equal("new", compacted.getJSONArray("events").getJSONObject(1).getString("serverId"));
        JSONObject replaced = SyncData.apply(compacted, snapshot("service-b", 0), null);
        equal(1, replaced.getJSONArray("events").length());
        equal("service-b", replaced.getString("instance_id"));
    }

    private static void isolatedTransportAndRetry(Path directory) throws Exception {
        Files.write(directory.resolve("snapshot.json"), snapshot("server", 1, event("task", 1, "open"))
            .toString().getBytes(StandardCharsets.UTF_8));
        FileSyncTransport transport = new FileSyncTransport(directory.toFile());
        JSONObject root = SyncData.apply(local(), transport.pull(null), null);
        SyncData.ensureDevice(root);
        String key = root.getJSONArray("events").getJSONObject(1).getString("id");
        SyncData.outcomes(root, Collections.singletonMap(key, "ring_inexact"));
        JSONArray pending = SyncData.pending(new JSONObject(root.toString()));
        equal(2, pending.length());
        equal("persisted", pending.getJSONObject(0).getString("status"));
        equal("degraded", pending.getJSONObject(1).getString("status"));

        Path receipts = directory.resolve("receipts");
        Files.createFile(receipts);
        try {
            transport.acknowledge("server", pending.getJSONObject(0));
            throw new AssertionError("expected simulated receipt failure");
        } catch (IOException expected) {
            equal(2, SyncData.pending(root).length());
        }
        Files.delete(receipts);
        for (int i = 0; i < pending.length(); i++) {
            JSONObject receipt = pending.getJSONObject(i);
            transport.acknowledge("server", receipt);
            transport.acknowledge("server", receipt);
            SyncData.acknowledge(root, receipt);
        }
        equal(0, SyncData.pending(root).length());
        try (Stream<Path> files = Files.list(receipts)) { equal(2L, files.count()); }
        SyncData.outcomes(root, Collections.singletonMap(key, ""));
        equal("scheduled", SyncData.pending(root).getJSONObject(0).getString("status"));
        Files.write(directory.resolve("delta-1.json"), delta("server", 1).toString().getBytes(StandardCharsets.UTF_8));
        equal("delta", transport.pull(1L).getString("mode"));
        equal("snapshot", transport.pull(0L).getString("mode"));
    }

    private static JSONObject local() throws JSONException {
        return new JSONObject().put("events", new JSONArray().put(new JSONObject().put("id", "same")));
    }

    private static JSONObject event(String id, long revision, String state) throws JSONException {
        return new JSONObject().put("id", id).put("revision", revision).put("state", state)
            .put("due", "2027-01-15T08:00:00+00:00").put("ring", true).put("title", "合成作业")
            .put("source", new JSONObject().put("type", "qq_group").put("ref", "90001:fixture"));
    }

    private static JSONObject snapshot(String instance, long cursor, JSONObject... events) throws JSONException {
        return payload(instance, cursor, "snapshot").put("events", array(events));
    }

    private static JSONObject delta(String instance, long cursor, JSONObject... changes) throws JSONException {
        return payload(instance, cursor, "delta").put("changes", array(changes));
    }

    private static JSONObject change(long cursor, JSONObject event) throws JSONException {
        return new JSONObject().put("cursor", cursor).put("kind", "upsert").put("event", event);
    }

    private static JSONObject payload(String instance, long cursor, String mode) throws JSONException {
        return new JSONObject().put("cursor", cursor).put("instance_id", instance).put("mode", mode);
    }

    private static JSONArray array(JSONObject[] values) {
        JSONArray result = new JSONArray();
        for (JSONObject value : values) result.put(value);
        return result;
    }

    private interface Checked { void run() throws Exception; }

    private static void reject(Checked action) throws Exception {
        try { action.run(); }
        catch (JSONException expected) { return; }
        throw new AssertionError("expected rejected payload");
    }

    private static void equal(Object expected, Object actual) {
        check(expected.equals(actual), "expected " + expected + ", got " + actual);
    }

    private static void check(boolean condition, String description) {
        if (!condition) throw new AssertionError(description);
    }
}
