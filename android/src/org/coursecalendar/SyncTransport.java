package org.coursecalendar;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;

interface SyncTransport {
    JSONObject pull(Long cursor) throws Exception;
    void acknowledge(String instance, JSONObject receipt) throws Exception;
}

// Explicit app-private opt-in. No socket, URL, token, service discovery or background polling.
final class FileSyncTransport implements SyncTransport {
    private static final int MAX_JSON = 4 * 1024 * 1024;
    private final File directory;

    FileSyncTransport(File directory) { this.directory = directory; }

    @Override public JSONObject pull(Long cursor) throws Exception {
        File snapshot = new File(directory, "snapshot.json");
        File delta = cursor == null ? null : new File(directory, "delta-" + cursor + ".json");
        File selected = delta != null && delta.exists() ? delta : snapshot;
        try (InputStream input = new FileInputStream(selected)) {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_JSON) throw new IOException("Sync JSON too large");
                bytes.write(buffer, 0, count);
            }
            JSONTokener parser = new JSONTokener(bytes.toString(StandardCharsets.UTF_8.name()));
            Object value = parser.nextValue();
            if (!(value instanceof JSONObject) || parser.nextClean() != 0)
                throw new IOException("Expected one sync JSON object");
            return (JSONObject) value;
        }
    }

    @Override public void acknowledge(String instance, JSONObject receipt) throws Exception {
        File outbox = new File(directory, "receipts");
        if (!outbox.isDirectory() && !outbox.mkdir()) throw new IOException("Receipt directory unavailable");
        JSONObject envelope = new JSONObject().put("instance_id", instance).put("receipt", receipt);
        byte[] bytes = envelope.toString().getBytes(StandardCharsets.UTF_8);
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
        StringBuilder name = new StringBuilder();
        for (byte value : digest) name.append(Character.forDigit((value & 255) >>> 4, 16))
            .append(Character.forDigit(value & 15, 16));
        Path destination = new File(outbox, name + ".json").toPath();
        if (Files.exists(destination) && java.util.Arrays.equals(bytes, Files.readAllBytes(destination))) return;
        Path staged = Files.createTempFile(outbox.toPath(), ".receipt-", ".tmp");
        try {
            try (FileOutputStream stream = new FileOutputStream(staged.toFile())) {
                stream.write(bytes);
                stream.getFD().sync();
            }
            Files.move(staged, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(staged);
        }
    }
}
