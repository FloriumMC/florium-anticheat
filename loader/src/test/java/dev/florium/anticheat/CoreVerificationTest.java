package dev.florium.anticheat;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

class CoreVerificationTest {
    @TempDir Path directory;

    private CoreDownload.DownloadResponse archive(String entry) throws Exception {
        var output = new ByteArrayOutputStream();
        try (var jar = new JarOutputStream(output)) {
            jar.putNextEntry(new JarEntry(entry));
            jar.write(1);
            jar.closeEntry();
        }
        byte[] bytes = output.toByteArray();
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        return new CoreDownload.DownloadResponse(200, Map.of("x-florium-sha256", hash), bytes);
    }

    @Test
    void validatesSizeChecksumAndEntrypoint() throws Exception {
        var path = directory.resolve("core.jar");
        var valid = archive("dev/florium/anticheat/FloriumAC.class");
        assertEquals(valid.header("X-Florium-Sha256"), Loader.verifyDownload(valid, path, 8192));
        assertThrows(IOException.class, () -> Loader.verifyDownload(valid, path, 4));
        var unrelated = archive("unrelated.class");
        assertThrows(IOException.class, () -> Loader.verifyDownload(unrelated, path, 8192));
        valid.body()[10] ^= 1;
        assertThrows(IOException.class, () -> Loader.verifyDownload(valid, path, 8192));
    }
}
