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
    void validatesTransportBeforeSendingAnyKey() {
        for (String invalid : java.util.List.of("http://ac.example.org/cloud", "file:///tmp/test",
                "https://example.invalid:0", "https://example.invalid:65536",
                "https://user@example.invalid", "https://example.invalid?query", "https://example.invalid/#hash")) {
            assertThrows(IllegalArgumentException.class, () -> CoreDownload.updateUri(invalid));
        }
        assertEquals(URI.create("http://[::1]:4000/cloud/v1/plugin"),
                CoreDownload.updateUri("http://[::1]:4000/cloud/"));
    }

    @Test
    void preservesTheReverseProxyPrefix() {
        assertEquals(URI.create("https://ac.example.org/cloud/v1/plugin"),
                CoreDownload.updateUri("https://ac.example.org/cloud"));
        assertEquals(URI.create("https://ac.example.org/cloud/v1/plugin"),
                CoreDownload.updateUri("https://ac.example.org/cloud/"));
    }
    @org.junit.jupiter.api.Test
    void onlyMainUsesGithubManifest() throws Exception {
        String base = "https://example.org/cloud";
        for (String value : new String[]{null, "", "  ", "main"}) {
            var branch = new dev.florium.anticheat.api.config.CoreBranch(value);
            assertEquals(CoreDownload.updateUri(base), CoreDownload.updateUri(base, branch));
            assertEquals(true, CoreManifest.source(branch).getPath().endsWith("/floriumac-core.sha256"));
        }
        var branch = new dev.florium.anticheat.api.config.CoreBranch("beta-1");
        assertEquals(base + "/v1/plugin/beta-1", CoreDownload.updateUri(base, branch).toString());
        org.junit.jupiter.api.Assertions.assertNull(CoreManifest.fetch(branch));
        assertThrows(IllegalArgumentException.class, () -> new dev.florium.anticheat.api.config.CoreBranch("../beta"));
    }
}
