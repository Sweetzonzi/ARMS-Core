package io.github.sweetzonzi.arms_core.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArmsTerrainTest {

    @Test
    void entryTimeoutRequiresBothHandoffTicksAndWallClockBudget() {
        assertFalse(ArmsTerrain.isEntryTimedOut(ArmsTerrain.MAX_WAIT_TICKS - 1, ArmsTerrain.MIN_WAIT_NANOS),
                "交接轮次不足时，即使墙钟超过 5 秒也不应提前放弃");
        assertFalse(ArmsTerrain.isEntryTimedOut(ArmsTerrain.MAX_WAIT_TICKS, ArmsTerrain.MIN_WAIT_NANOS - 1L),
                "无上限 tick 速率下交接轮次已满但墙钟不足 5 秒时，不应提前放弃异步地形构建");
        assertFalse(ArmsTerrain.isEntryTimedOut(ArmsTerrain.MAX_WAIT_TICKS * 5, 500_000_000L),
                "高倍速测试服在 0.5 秒内跑完数百轮交接仍不应提前放弃");
        assertTrue(ArmsTerrain.isEntryTimedOut(ArmsTerrain.MAX_WAIT_TICKS, ArmsTerrain.MIN_WAIT_NANOS),
                "交接轮次与墙钟双双到线时应判定超时");
    }
}
