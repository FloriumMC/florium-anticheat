package dev.florium.anticheat;

import static org.junit.jupiter.api.Assertions.*;

import com.sun.net.httpserver.HttpServer;
import dev.florium.anticheat.api.UpdateController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

class LoaderUpdateMetadataTest {
    @TempDir Path directory;
    private static final String HASH = "ab".repeat(32);

    @Test void checksHeadersWithoutDownloadingOrInstallingTheBody() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/plugin", exchange -> {
            try (exchange) {
                assertEquals("HEAD", exchange.getRequestMethod());
                assertEquals("Bearer test", exchange.getRequestHeaders().getFirst("Authorization"));
                assertEquals("\"old\"", exchange.getRequestHeaders().getFirst("If-None-Match"));
                exchange.getResponseHeaders().set("X-Florium-Sha256", HASH);
                exchange.getResponseHeaders().set("Content-Length", "10000000");
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var response = CoreDownload.httpCheck(uri(server), "test", "old", 1000, 1000);
            assertTrue(CoreDownload.updateAvailable(response, "old"));
            assertArrayEquals(new byte[0], response.body());
            try (var files = Files.list(directory)) { assertEquals(0, files.count()); }
        } finally { server.stop(0); }
    }

    @Test void fallsBackForOlderSaasAndAcceptsNotModified() throws Exception {
        var methods = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/plugin", exchange -> {
            try (exchange) {
                methods.add(exchange.getRequestMethod());
                exchange.sendResponseHeaders(exchange.getRequestMethod().equals("HEAD") ? 405 : 304, -1);
            }
        });
        server.start();
        try {
            var response = CoreDownload.httpCheck(uri(server), "test", HASH, 1000, 1000);
            assertFalse(CoreDownload.updateAvailable(response, HASH));
            assertEquals(java.util.List.of("HEAD", "GET"), methods);
        } finally { server.stop(0); }
    }

    @Test void distinguishesEqualHashesAndRejectsInvalidMetadataOrHttpErrors() throws Exception {
        assertFalse(CoreDownload.updateAvailable(new CoreDownload.DownloadResponse(200,
                Map.of("x-florium-sha256", HASH.toUpperCase()), new byte[0]), HASH));
        assertThrows(IOException.class, () -> CoreDownload.updateAvailable(
                new CoreDownload.DownloadResponse(200, Map.of(), new byte[0]), HASH));
        for (int status : new int[]{401, 403, 503}) {
            assertThrows(IOException.class, () -> CoreDownload.updateAvailable(
                    new CoreDownload.DownloadResponse(status, Map.of(), new byte[0]), HASH));
        }
    }

    @Test void updaterContractRemainsParentOwnedAcrossCoreReloads() throws Exception {
        Path jar = directory.resolve("core.jar");
        String entry = UpdateController.class.getName().replace('.', '/') + ".class";
        try (var output = new JarOutputStream(Files.newOutputStream(jar));
             var input = UpdateController.class.getClassLoader().getResourceAsStream(entry)) {
            output.putNextEntry(new JarEntry(entry));
            input.transferTo(output);
            output.closeEntry();
        }
        try (var core = new CoreClassLoader(new java.net.URL[]{jar.toUri().toURL()},
                UpdateController.class.getClassLoader())) {
            assertSame(UpdateController.class, core.loadClass(UpdateController.class.getName()));
        }
    }

    private static URI uri(HttpServer server) {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/plugin");
    }
}
