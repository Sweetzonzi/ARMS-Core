package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.google.gson.JsonParser;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Vertical;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 表现层的映射表与客户端下行通道的往返测试。
 *
 * @author Sweetzonzi
 */
class MechaPresentationPresetTest {

    private static final String MAIN_ANIMATIONS =
            "spark_modules/arms_core.builtin/arms_core/animations/frame/bmpt/bmpt_main.animation.json";
    private static final String REGULAR_DRIVE_ANIMATIONS =
            "spark_modules/arms_core.builtin/arms_core/animations/part/regular/drive.animation.json";
    private static final String REGULAR_DIRECTIONAL_ANIMATIONS =
            "spark_modules/arms_core.builtin/arms_core/animations/part/regular/directional.animation.json";

    // ==========================================
    // 枚举 ↔ MoLang 名
    // ==========================================

    @Test
    void molangNameRoundTripsForEveryEnumValueAndRejectsUnknown() {
        for (Posture posture : Posture.values()) {
            assertEquals(posture, Posture.fromMolangName(posture.molangName()));
        }
        for (Gait gait : Gait.values()) {
            assertEquals(gait, Gait.fromMolangName(gait.molangName()));
        }
        for (Vertical vertical : Vertical.values()) {
            assertEquals(vertical, Vertical.fromMolangName(vertical.molangName()));
        }
        for (OperatorMode mode : OperatorMode.values()) {
            assertEquals(mode, OperatorMode.fromMolangName(mode.molangName()));
        }
        assertNull(Posture.fromMolangName(null));
        assertNull(Posture.fromMolangName(""));
        assertNull(Posture.fromMolangName("STAND"));
        assertNull(Gait.fromMolangName("walk"));
        assertNull(Vertical.fromMolangName("grounded"));
        assertNull(OperatorMode.fromMolangName("unknown"));
        assertNull(OperatorMode.fromMolangName(null));
    }

    // ==========================================
    // 下行通道写入 → 读回
    // ==========================================

    @Test
    void downlinkWritersFillEnumsAndMutuallyExclusiveOneHotFlags() {
        var postureFlags = Map.of(
                Posture.STAND, IS_STANDING, Posture.AIR, IS_AIRBORNE, Posture.WATER, IN_WATER_POSTURE,
                Posture.CROUCH, IS_CROUCHING, Posture.PRONE, IS_PRONE, Posture.RIDING, IS_RIDING,
                Posture.RAGDOLL, IS_RAGDOLLED);
        for (Posture posture : Posture.values()) {
            var vars = new StateVariableContainer();
            MechaStateActions.writePostureFlags(vars, posture);
            assertEquals(posture, vars.get(POSTURE));
            postureFlags.forEach((candidate, key) -> assertEquals(candidate == posture, vars.get(key)));
        }

        var gaitFlags = Map.of(
                Gait.IDLE, IS_IDLE, Gait.CREEP, IS_CREEPING, Gait.JOG, IS_JOGGING,
                Gait.SPRINT, IS_SPRINTING_G, Gait.DRIFT, IS_DRIFTING, Gait.DODGE, IS_DODGING,
                Gait.STUN, IS_STUNNED, Gait.HARD_LAND, IS_HARD_LANDING);
        for (Gait gait : Gait.values()) {
            var vars = new StateVariableContainer();
            MechaStateActions.writeGaitPreservingFlags(vars, gait);
            assertEquals(gait, vars.get(GAIT));
            gaitFlags.forEach((candidate, key) -> assertEquals(candidate == gait, vars.get(key)));
            assertFalse(vars.contains(MOVE_SPEED_MODIFIER), "下行步态写入不得触碰速度倍率");
        }

        var verticalFlags = Map.of(
                Vertical.GROUND, IS_GROUNDED, Vertical.JUMP_BOOST, IS_JUMP_BOOSTING,
                Vertical.AIR_BOOST, IS_AIR_BOOSTING, Vertical.DESCENT_ASSIST, IS_DESCENT_ASSISTING,
                Vertical.FALL, IS_FALLING, Vertical.GLIDE, IS_GLIDING,
                Vertical.HOVER, IS_HOVERING, Vertical.FLY, IS_FLYING);
        for (Vertical vertical : Vertical.values()) {
            var vars = new StateVariableContainer();
            MechaStateActions.writeVerticalFlags(vars, vertical);
            assertEquals(vertical, vars.get(VERTICAL));
            verticalFlags.forEach((candidate, key) -> assertEquals(candidate == vertical, vars.get(key)));
        }
    }

    // ==========================================
    // 映射表 ↔ 内容包
    // ==========================================

    @Test
    void mappedAnimationNamesExistInContentPackAnimationKeys() throws IOException {
        Set<String> mainKeys = readAnimationKeys(MAIN_ANIMATIONS);
        List<String> mainNames = new ArrayList<>(List.of(
                MechaAnimPreset.IDLE, MechaAnimPreset.WALK, MechaAnimPreset.RUN,
                MechaAnimPreset.JUMP, MechaAnimPreset.FLY, MechaAnimPreset.ELYTRA_FLY,
                MechaAnimPreset.SWIM, MechaAnimPreset.SWIM_STAND,
                MechaAnimPreset.SNEAK, MechaAnimPreset.SNEAKING));
        mainNames.addAll(MechaAnimPreset.PERSISTENT_SLOT_ANIMATIONS.values());
        for (Posture posture : Posture.values()) {
            for (String state : List.of("idle", "creep", "move", "fall", "glide", "fly", "float", "swim")) {
                String animation = MechaAnimPreset.animationOf(posture, state);
                if (animation != null) mainNames.add(animation);
            }
        }
        for (String name : mainNames) {
            assertTrue(mainKeys.contains(name), "内容包的主动画文件里没有动画名 " + name);
        }

        Set<String> driveKeys = readAnimationKeys(REGULAR_DRIVE_ANIMATIONS);
        for (String name : List.of(MechaAnimPreset.DRIVE_JUMP_START,
                MechaAnimPreset.DRIVE_JUMP_LOOP, MechaAnimPreset.DRIVE_JUMP_END)) {
            assertTrue(driveKeys.contains(name), "Regular 的 DRIVE 动画集中没有片段 " + name);
        }

        Set<String> directionalKeys = readAnimationKeys(REGULAR_DIRECTIONAL_ANIMATIONS);
        for (String name : List.of(MechaAnimPreset.WALK_BACK, MechaAnimPreset.WALK_LEFT, MechaAnimPreset.WALK_RIGHT,
                MechaAnimPreset.TURN_LEFT, MechaAnimPreset.TURN_RIGHT)) {
            assertTrue(directionalKeys.contains(name), "Regular 的方向动画集中没有片段 " + name);
        }
    }

    private static Set<String> readAnimationKeys(String resource) throws IOException {
        ClassLoader loader = MechaPresentationPresetTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("测试类路径上找不到资源 " + resource);
            }
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            return JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("animations").keySet();
        }
    }
}
