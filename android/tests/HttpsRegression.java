package org.coursecalendar;

import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsExchange;
import com.sun.net.httpserver.HttpsServer;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.KeyStore;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import org.json.JSONArray;
import org.json.JSONObject;

public final class HttpsRegression {
    private static final String TOKEN = "synthetic-only";
    private static final String SNAPSHOT = "{\"mode\":\"snapshot\",\"cursor\":0,\"instance_id\":\"test\",\"events\":[]}";
    private static final AtomicInteger redirected = new AtomicInteger();

    public static void main(String[] args) throws Exception {
        char[] password = "test-only".toCharArray();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (InputStream input = Files.newInputStream(Paths.get(args[0]))) { keys.load(input, password); }
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password);
        SSLContext serverTLS = SSLContext.getInstance("TLS");
        serverTLS.init(managers.getKeyManagers(), null, null);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("loopback", keys.getCertificate("loopback"));
        TrustManagerFactory validation = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        validation.init(trust);
        SSLContext clientTLS = SSLContext.getInstance("TLS");
        clientTLS.init(null, validation.getTrustManagers(), null);

        HttpsServer host = HttpsServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        host.setHttpsConfigurator(new HttpsConfigurator(serverTLS));
        host.createContext("/", exchange -> handle((HttpsExchange) exchange));
        host.start();
        String origin = "https://127.0.0.1:" + host.getAddress().getPort();
        try {
            HttpsSyncTransport client = new HttpsSyncTransport(origin, TOKEN, clientTLS.getSocketFactory(), 5000);
            JSONObject snapshot = client.pull(null);
            check("snapshot".equals(snapshot.getString("mode")), "snapshot");
            check("delta".equals(client.pull(0L).getString("mode")), "cursor delta");
            JSONObject receipt = new JSONObject().put("device_id", "test-device").put("event_id", "test-event")
                .put("revision", 1).put("status", "scheduled").put("detail", "");
            client.acknowledge("test", receipt);
            fails(() -> client.acknowledge("other", receipt));
            fails(() -> client.acknowledge("test", new JSONObject(receipt.toString()).put("revision", 2)));
            fails(() -> client.acknowledge("test", new JSONObject(receipt.toString()).put("revision", 3)));
            System.out.println("PASS snapshot, cursor and instance-bound receipt");

            fails(() -> client.pull(1L));
            check(redirected.get() == 0, "redirect must never be followed");
            fails(() -> client.pull(2L));
            fails(() -> new HttpsSyncTransport(origin, "wrong", clientTLS.getSocketFactory(), 5000).pull(null));
            fails(() -> new HttpsSyncTransport(origin, TOKEN).pull(null));
            fails(() -> new HttpsSyncTransport(origin.replace("127.0.0.1", "localhost"), TOKEN,
                clientTLS.getSocketFactory(), 5000).pull(null));
            for (String address : new String[]{"http://127.0.0.1", origin + "/v1", origin + "?x=1",
                    origin + "#fragment", "https://user@127.0.0.1"})
                fails(() -> HttpsSyncTransport.validateOrigin(address));
            fails(() -> HttpsSyncTransport.validateToken("secret\r\nInjected"));
            fails(() -> new HttpsSyncTransport(origin, TOKEN, clientTLS.getSocketFactory(), 500).pull(3L));
            System.out.println("PASS redirects, TLS/hostname, authentication, validation and read timeout");

            JSONObject root = new JSONObject().put("events", new JSONArray());
            JSONObject event = new JSONObject().put("id", "same-event").put("revision", 1)
                .put("due", "2030-05-01T10:00:00+08:00").put("title", "fixture")
                .put("ring", false).put("state", "open")
                .put("source", new JSONObject().put("type", "fixture").put("ref", "synthetic"));
            snapshot.put("events", new JSONArray().put(event));
            JSONObject one = SyncData.apply(root, snapshot, null, "origin-a");
            String oldKey = one.getJSONArray("events").getJSONObject(0).getString("id");
            one.getJSONObject("acks").getJSONObject("same-event").remove("persistPending");
            JSONObject later = new JSONObject(snapshot.toString()).put("cursor", 20);
            one = SyncData.apply(one, later, null, "origin-a");
            JSONObject switched = SyncData.apply(one, snapshot, null, "origin-b");
            check(switched.getLong("cursor") == 0 && "origin-b".equals(switched.getString("syncScope")),
                "a different origin must accept its own initial cursor");
            check(!oldKey.equals(switched.getJSONArray("events").getJSONObject(0).getString("id")),
                "same service IDs on different origins must not share notification identity");
            check(switched.getJSONObject("acks").getJSONObject("same-event").getBoolean("persistPending"),
                "a prior acknowledgement on a different origin must not carry over");
            System.out.println("PASS stored cursor, event and receipt isolation by configured origin");
        } finally {
            host.stop(0);
        }
        System.out.println("HTTPS regressions: 3/3 passed");
    }

    private static void handle(HttpsExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            if ("/redirect-target".equals(path)) redirected.incrementAndGet();
            if (!("Bearer " + TOKEN).equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                reply(exchange, 401, "{}");
            } else if ("/v1/acks".equals(path) && "POST".equals(exchange.getRequestMethod())) {
                String instance = exchange.getRequestHeaders().getFirst("X-Calendar-Instance");
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if ("dGVzdA".equals(instance) && !body.contains("\"revision\":3"))
                    exchange.getResponseHeaders().set("X-Calendar-Instance", instance);
                reply(exchange, "dGVzdA".equals(instance) ? 200 : 409, body.replace("\"revision\":2", "\"revision\":99"));
            } else if ("/v1/sync".equals(path) && "GET".equals(exchange.getRequestMethod())) {
                String query = exchange.getRequestURI().getRawQuery();
                if ("cursor=1".equals(query)) {
                    exchange.getResponseHeaders().set("Location", "/redirect-target");
                    reply(exchange, 307, "{}");
                } else if ("cursor=2".equals(query)) {
                    reply(exchange, 200, SNAPSHOT + "{}");
                } else if ("cursor=3".equals(query)) {
                    try { Thread.sleep(1500); }
                    catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
                } else {
                    reply(exchange, 200, query == null ? SNAPSHOT
                        : SNAPSHOT.replace("snapshot", "delta").replace("events", "changes"));
                }
            } else reply(exchange, 404, "{}");
        } finally {
            exchange.close();
        }
    }

    private static void reply(HttpsExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
    }

    private interface Operation { void run() throws Exception; }
    private static void fails(Operation operation) throws Exception {
        try { operation.run(); }
        catch (IOException expected) {
            check(!expected.toString().contains(TOKEN), "token leaked in error");
            return;
        }
        throw new AssertionError("expected rejection");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
