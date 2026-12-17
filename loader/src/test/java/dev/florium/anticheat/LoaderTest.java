package dev.florium.anticheat;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

class LoaderTest {

    @Test
    void downloadsBeyondTheSocketBuffer() throws Exception {
        byte[] payload = new byte[7 * 1024 * 1024];
        new java.util.Random(42).nextBytes(payload);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/plugin", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, payload.length);
                exchange.getResponseBody().write(payload);
            }
        });
        server.start();
        try {
            var response = CoreDownload.httpDownload(URI.create("http://127.0.0.1:"
                    + server.getAddress().getPort() + "/v1/plugin"), "test", null,
                    1000, 5000, payload.length, ignored -> {});
            assertEquals(200, response.statusCode());
            assertArrayEquals(payload, response.body());
        } finally {
            server.stop(0);
        }
    }

    @Test
    void timesOutWhenTheBodyStalls() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/plugin", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, 100);
                exchange.getResponseBody().write(1);
                exchange.getResponseBody().flush();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        server.start();
        try {
            assertThrows(SocketTimeoutException.class, () -> CoreDownload.httpDownload(
                    URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/plugin"),
                    "test", null, 1000, 300, 1024, ignored -> {}));
        } finally {
            release.countDown();
            server.stop(0);
        }
    }

    @Test
    void pointsToTheSaasPluginEndpoint() {
        assertEquals(
                URI.create("http://localhost:3367/v1/plugin"),
                CoreDownload.updateUri("http://localhost:3367/")
        );
        assertEquals(
                URI.create("http://localhost:3367/v1/plugin"),
                CoreDownload.updateUri("http://localhost:3367")
        );
    }

    @Test
    void preservesTheReverseProxyPrefix() {
        assertEquals(URI.create("http://ac.example.org/cloud/v1/plugin"),
                CoreDownload.updateUri("http://ac.example.org/cloud"));
        assertEquals(URI.create("http://ac.example.org/cloud/v1/plugin"),
                CoreDownload.updateUri("http://ac.example.org/cloud/"));
    }
}
