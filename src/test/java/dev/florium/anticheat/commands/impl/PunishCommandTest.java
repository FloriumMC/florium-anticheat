package dev.florium.anticheat.commands.impl;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PunishCommandTest {
    @Test void acceptsOnlyIndividualNames() {
        assertTrue(PunishCommand.validTarget("Offline_123"));
        assertTrue(PunishCommand.validTarget(".Bedrock"));
        for (String invalid : new String[]{"", "@a", "*", "--animonly", "a b", "a\nb", "%info%", "a;op"}) {
            assertFalse(PunishCommand.validTarget(invalid));
        }
    }
}
