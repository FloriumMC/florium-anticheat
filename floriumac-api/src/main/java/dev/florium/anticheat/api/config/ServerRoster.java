package dev.florium.anticheat.api.config;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.util.Base64;
import java.util.UUID;

/** Per-slot roster pseudonyms. The roster is transient and never included in the public report. */
public final class ServerRoster {
    private ServerRoster() {}

    public static String member(UUID player, String serverKey) {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(serverKey.getBytes(java.nio.charset.StandardCharsets.UTF_8), "HmacSHA256"));
            var id = ByteBuffer.allocate(16).putLong(player.getMostSignificantBits()).putLong(player.getLeastSignificantBits());
            return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(id.array()));
        } catch (GeneralSecurityException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
