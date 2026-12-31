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

    public static final KeyMapping SPRINT = new KeyMapping(
            "key." + ARMS.MOD_ID + ".sprint", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_SHIFT, CATEGORY);

    public static final KeyMapping CROUCH = new KeyMapping(
            "key." + ARMS.MOD_ID + ".crouch", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_LEFT_CONTROL, CATEGORY);

    public static final KeyMapping JUMP = new KeyMapping(
            "key." + ARMS.MOD_ID + ".jump", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_SPACE, CATEGORY);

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

    /** 开启或退出自由悬浮，默认 H。 */
    public static final KeyMapping TOGGLE_HOVER = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_hover", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_H, CATEGORY);

    /** 空中切换航迹跟随飞行，默认 U。 */
    public static final KeyMapping TOGGLE_FLIGHT = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_flight", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_U, CATEGORY);

    /** 后置第三人称换肩，默认 Y。 */
    public static final KeyMapping SWAP_SHOULDER = new KeyMapping(
            "key." + ARMS.MOD_ID + ".swap_shoulder", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Y, CATEGORY);

    /** 探索模式和战斗模式之间切换，默认 Tab。 */
    public static final KeyMapping TOGGLE_OPERATOR_MODE = new KeyMapping(
            "key." + ARMS.MOD_ID + ".toggle_operator_mode", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_TAB, CATEGORY);

    /** 战斗模式 1 号武器槽（主手）持续扳机，默认鼠标左键。 */
    public static final KeyMapping FIRE_MAIN = new KeyMapping(
            "key." + ARMS.MOD_ID + ".fire_main", KeyConflictContext.IN_GAME,
            InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_LEFT, CATEGORY);

    /** 战斗模式 2 号武器槽（副手）持续扳机，默认鼠标右键。副手槽空闲时按右键切换精瞄。 */
    public static final KeyMapping FIRE_OFFHAND = new KeyMapping(
            "key." + ARMS.MOD_ID + ".fire_offhand", KeyConflictContext.IN_GAME,
            InputConstants.Type.MOUSE, GLFW.GLFW_MOUSE_BUTTON_RIGHT, CATEGORY);

    /** 战斗模式 3 号武器槽（左肩）持续扳机，默认 Q。 */
    public static final KeyMapping FIRE_SECONDARY_LEFT = new KeyMapping(
            "key." + ARMS.MOD_ID + ".fire_secondary_left", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_Q, CATEGORY);

    /** 战斗模式 4 号武器槽（右肩）持续扳机，默认 E。 */
    public static final KeyMapping FIRE_SECONDARY_RIGHT = new KeyMapping(
            "key." + ARMS.MOD_ID + ".fire_secondary_right", KeyConflictContext.IN_GAME,
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_E, CATEGORY);

    /** @param event 客户端主线程的按键注册事件 */
    @SubscribeEvent
    public static void register(RegisterKeyMappingsEvent event) {
        event.register(SPRINT);
        event.register(CROUCH);
        event.register(JUMP);
        event.register(SWAP_SHOULDER);
        event.register(DODGE);
        event.register(TOGGLE_PRONE);
        event.register(TOGGLE_WALK);
        event.register(CYCLE_LOCOMOTION);
        event.register(TOGGLE_HOVER);
        event.register(TOGGLE_FLIGHT);
        event.register(TOGGLE_OPERATOR_MODE);
        event.register(FIRE_MAIN);
        event.register(FIRE_OFFHAND);
        event.register(FIRE_SECONDARY_LEFT);
        event.register(FIRE_SECONDARY_RIGHT);
    }
}
