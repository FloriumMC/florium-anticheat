package dev.florium.anticheat.checks.neural.xray;

import java.util.List;

public interface XrayInputAdapter {
    List<XrayMiningHistory.Window> collectData(XrayMiningHistory.BlockSample sample);
    default List<XrayMiningHistory.Window> expire(long now) { return List.of(); }
    default List<XrayMiningHistory.Window> finishPending() { return List.of(); }
    void reset();
}
