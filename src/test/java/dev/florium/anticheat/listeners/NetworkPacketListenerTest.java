package dev.florium.anticheat.listeners;

import com.github.retrooper.packetevents.manager.server.ServerVersion;
import com.github.retrooper.packetevents.protocol.player.ClientVersion;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NetworkPacketListenerTest {
    @Test void clientTickEndRequiresBothSidesOn1212OrNewer() {
        assertTrue(NetworkPacketListener.usesClientTickEnd(
                ClientVersion.V_1_21_11, ServerVersion.V_1_21_11));
        assertTrue(NetworkPacketListener.usesClientTickEnd(
                ClientVersion.V_1_21_2, ServerVersion.V_1_21_2));
        assertFalse(NetworkPacketListener.usesClientTickEnd(
                ClientVersion.V_1_21, ServerVersion.V_1_21_11));
        assertFalse(NetworkPacketListener.usesClientTickEnd(
                ClientVersion.V_1_21_11, ServerVersion.V_1_21));
        assertFalse(NetworkPacketListener.usesClientTickEnd(
                ClientVersion.UNKNOWN, ServerVersion.V_1_21_11));
        assertFalse(NetworkPacketListener.usesClientTickEnd(
                null, ServerVersion.V_1_21_11));
    }
}
