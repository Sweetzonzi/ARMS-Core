package io.github.sweetzonzi.arms_core.common;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameRules;

/** ARMS-Core 的服务端游戏规则。 */
public final class ArmsGameRules {
    /**
     * 创造玩家在机娘形态下是否获得创造虚拟悬浮辅助（默认开启）。
     * 关闭后创造玩家不再叠加创造虚拟悬浮源，完全按机娘自身装配的真实物理悬浮参数飞行，
     * 便于在创造模式下实测推重比、实用升限、推力偏转与战损退化手感。
     */
    public static final GameRules.Key<GameRules.BooleanValue> CREATIVE_FLIGHT_ASSIST = GameRules.register(
            "armsCreativeFlightAssist",
            GameRules.Category.PLAYER,
            GameRules.BooleanValue.create(true)
    );

    private ArmsGameRules() {}

    /** 在通用初始化阶段触发静态注册，确保世界加载前规则已进入原版规则表。 */
    public static void register() {}

    /** 玩家在当前世界是否享有创造模式虚拟悬浮辅助。 */
    public static boolean grantsCreativeFlightAssist(Player player) {
        return player.isCreative() && player.level().getGameRules().getBoolean(CREATIVE_FLIGHT_ASSIST);
    }
}
