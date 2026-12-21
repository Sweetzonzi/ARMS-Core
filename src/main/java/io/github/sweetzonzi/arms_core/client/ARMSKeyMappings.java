package io.github.sweetzonzi.arms_core.client;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.sweetzonzi.arms_core.ARMS;
import net.minecraft.client.KeyMapping;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import org.lwjgl.glfw.GLFW;

/** 注册机体操作按键，边沿由输入采样统一消费。 */
@EventBusSubscriber(modid = ARMS.MOD_ID, value = Dist.CLIENT)
public final class ARMSKeyMappings {

    private ARMSKeyMappings() {
    }

    /** 按键绑定分类的翻译键 */
    private static final String CATEGORY = "key.categories." + ARMS.MOD_ID + ".gameplay";

    /** 闪避 */
    public static final KeyMapping DODGE = new KeyMapping(
            "key." + ARMS.MOD_ID + ".dodge",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_LEFT_ALT,
            CATEGORY);

    /** 卧倒切换 */
    public static final KeyMapping TOGGLE_PRONE = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_prone",
            KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_B,
            CATEGORY);

    /** 切换地面慢走，步行与轮足共用。 */
    public static final KeyMapping TOGGLE_WALK = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_walk", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_CAPS_LOCK, CATEGORY);

    public static final KeyMapping CYCLE_LOCOMOTION = new KeyMapping(
            "key." + ARMS.MOD_ID + ".cycle_locomotion", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_G, CATEGORY);

    /** 后置第三人称换肩，默认 H。 */
    public static final KeyMapping SWAP_SHOULDER = new KeyMapping(
            "key." + ARMS.MOD_ID + ".swap_shoulder", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, CATEGORY);

    /** 一般模式 ⇄ 战斗模式，默认 Tab。 */
    public static final KeyMapping TOGGLE_OPERATOR_MODE = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_operator_mode", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_TAB, CATEGORY);

    /** @param event 客户端按键注册事件 */
    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(SWAP_SHOULDER);
        event.register(DODGE);
        event.register(TOGGLE_PRONE);
        event.register(TOGGLE_WALK);
        event.register(CYCLE_LOCOMOTION);
        event.register(TOGGLE_OPERATOR_MODE);
    }
}
