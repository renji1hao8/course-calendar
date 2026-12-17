package org.coursecalendar;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONObject;

final class SyncSettings {
    private static final String ALIAS = "course-calendar-https-v1";
    private final SharedPreferences preferences;
    private final Context context;

    static final class Config {
        final String origin;
        final String token;

        Config(String origin, String token) {
            this.origin = origin;
            this.token = token;
        }
    }

    SyncSettings(Context context) {
        this.context = context.getApplicationContext();
        preferences = context.getSharedPreferences("https-sync", Context.MODE_PRIVATE);
    }

    boolean configured() { return preferences.contains("encrypted"); }

    Config load() throws Exception {
        String record = preferences.getString("encrypted", null);
        if (record == null) return null;
        String[] pieces = record.split("\\.", -1);
        if (pieces.length != 2) throw new IOException("Invalid encrypted settings");
        Base64.Decoder decoder = Base64.getDecoder();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, key(false), new GCMParameterSpec(128, decoder.decode(pieces[0])));
        JSONObject fields = new JSONObject(new String(cipher.doFinal(decoder.decode(pieces[1])),
            StandardCharsets.UTF_8));
        String origin = HttpsSyncTransport.validateOrigin(fields.getString("origin"));
        String token = fields.getString("token");
        HttpsSyncTransport.validateToken(token);
        return new Config(origin, token);
    }

    void save(String origin, String token) throws Exception {
        origin = HttpsSyncTransport.validateOrigin(origin);
        HttpsSyncTransport.validateToken(token);
        byte[] clear = new JSONObject().put("origin", origin).put("token", token).toString()
            .getBytes(StandardCharsets.UTF_8);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key(true));
        Base64.Encoder encoder = Base64.getEncoder();
        String record = encoder.encodeToString(cipher.getIV()) + "." + encoder.encodeToString(cipher.doFinal(clear));
        if (!preferences.edit().putString("encrypted", record).commit()) throw new IOException("Settings write failed");
        if (!BackgroundSync.reconcile(context)) android.util.Log.w("CourseCalendar", "后台同步待注册");
    }

    void disable() throws IOException {
        if (!preferences.edit().remove("encrypted").commit()) throw new IOException("Settings write failed");
        BackgroundSync.reconcile(context);
    }

    private static SecretKey key(boolean create) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing = (SecretKey) store.getKey(ALIAS, null);
        if (existing != null) return existing;
        if (!create) throw new IOException("Sync key unavailable");
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(ALIAS,
            KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return generator.generateKey();
    }
}
