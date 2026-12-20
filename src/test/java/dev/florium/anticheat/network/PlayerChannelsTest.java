package dev.florium.anticheat.network;

import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlayerChannelsTest {
    @Test void rejectsMissingAndNonChannelObjects() {
        assertNull(PlayerChannels.active(null));
        assertNull(PlayerChannels.active(new Object()));
    }

    @Test void acceptsOnlyLiveConnections() {
        var channel = new EmbeddedChannel();
        try {
            assertSame(channel, PlayerChannels.active(channel));
            channel.close().syncUninterruptibly();
            assertNull(PlayerChannels.active(channel));
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
