package org.coursecalendar;

import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Proxy;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLSocketFactory;

final class HttpsSyncTransport implements SyncTransport {
    private final String origin;
    private final String token;
    private final SSLSocketFactory testSockets;
    private final int timeout;
    private final android.net.Network network;

    HttpsSyncTransport(String origin, String token) throws Exception {
        this(origin, token, null, 8000, null);
    }

    HttpsSyncTransport(String origin, String token, android.net.Network network) throws Exception {
        this(origin, token, null, 8000, network);
    }

    HttpsSyncTransport(String origin, String token, SSLSocketFactory testSockets, int timeout) throws Exception {
        this(origin, token, testSockets, timeout, null);
    }

    private HttpsSyncTransport(String origin, String token, SSLSocketFactory testSockets, int timeout,
                               android.net.Network network) throws Exception {
        this.origin = validateOrigin(origin);
        validateToken(token);
        this.token = token;
        this.testSockets = testSockets;
        this.timeout = timeout;
        this.network = network;
    }

    static String validateOrigin(String value) throws Exception {
        URI uri = new URI(value);
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null
                || !("".equals(uri.getRawPath()) || "/".equals(uri.getRawPath()))
                || uri.getPort() == 0 || uri.getPort() > 65535)
            throw new IOException("Expected HTTPS origin");
        return new URI("https", null, uri.getHost().toLowerCase(Locale.ROOT),
            uri.getPort() == 443 ? -1 : uri.getPort(), null, null, null).toASCIIString();
    }

    static void validateToken(String token) throws IOException {
        if (!token.matches("[A-Za-z0-9._~+/-]{1,4096}={0,8}"))
            throw new IOException("Invalid bearer token");
    }

    @Override public JSONObject pull(Long cursor) throws IOException {
        return request("/v1/sync" + (cursor == null ? "" : "?cursor=" + cursor), null, null);
    }

    @Override public void acknowledge(String instance, JSONObject receipt) throws IOException {
        // Encode the opaque instance as UTF-8 so it cannot add or split HTTP headers.
        String header = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(instance.getBytes(StandardCharsets.UTF_8));
        JSONObject answer = request("/v1/acks", header, receipt);
        try {
            for (String key : new String[]{"device_id", "event_id", "status", "detail"}) {
                if (!receipt.get(key).equals(answer.get(key))) throw new IOException();
            }
            if (SyncData.integer(answer, "revision", 1) != SyncData.integer(receipt, "revision", 1))
                throw new IOException();
        } catch (Exception ignored) {
            throw new IOException("Invalid acknowledgement response");
        }
    }

    private JSONObject request(String path, String instanceHeader, JSONObject body) throws IOException {
        HttpsURLConnection connection = null;
        try {
            java.net.URL url = URI.create(origin + path).toURL();
            connection = (HttpsURLConnection) (network == null
                ? url.openConnection(Proxy.NO_PROXY) : network.openConnection(url, Proxy.NO_PROXY));
            if (testSockets != null) connection.setSSLSocketFactory(testSockets);
            connection.setInstanceFollowRedirects(false);
            connection.setUseCaches(false);
            connection.setConnectTimeout(timeout);
            connection.setReadTimeout(timeout);
            connection.setRequestProperty("Authorization", "Bearer " + token);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("Cache-Control", "no-store");
            if (body != null) {
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                connection.setRequestProperty("X-Calendar-Instance", instanceHeader);
                connection.setFixedLengthStreamingMode(bytes.length);
                connection.setDoOutput(true);
                try (OutputStream output = connection.getOutputStream()) { output.write(bytes); }
            }
            if (connection.getResponseCode() != 200) throw new IOException();
            if (instanceHeader != null && !instanceHeader.equals(connection.getHeaderField("X-Calendar-Instance")))
                throw new IOException();
            try (InputStream input = connection.getInputStream()) {
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (bytes.size() + read > 4 * 1024 * 1024) throw new IOException();
                    bytes.write(buffer, 0, read);
                }
                String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
                JSONTokener parser = new JSONTokener(json);
                Object value = parser.nextValue();
                if (!(value instanceof JSONObject) || parser.nextClean() != 0) throw new IOException();
                return (JSONObject) value;
            }
        } catch (Exception ignored) {
            // HTTP, TLS and parser exceptions may contain endpoint or server-supplied text.
            throw new IOException("HTTPS sync request failed");
        } finally {
            if (connection != null) connection.disconnect();
        }
    }
}
