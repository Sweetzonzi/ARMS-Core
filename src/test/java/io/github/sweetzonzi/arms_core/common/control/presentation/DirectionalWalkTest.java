package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimNotify;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.anim.BlendMode;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.CombatPose;
import io.github.sweetzonzi.arms_core.common.control.state.domain.DodgeDirection;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.OperatorMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.presentation.WalkDirection.*;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectionalWalkTest {
    private static final Map<String, OAnimation> clips = new HashMap<>();

    @BeforeAll
    static void loadRegularClips() throws IOException {
        for (String file : List.of("walk", "directional", "drive", "combat", "combat_movement")) {
            clips.putAll(readClips("regular", file));
        }
        for (var direction : values()) assertNotNull(clips.get(direction.clip), direction.clip);
        for (String name : List.of("run", "sprint", "turn_left", "turn_right",
                "drive_walk", "drive_run", "drive_sprint")) {
            assertNotNull(clips.get(name), name);
        }
    }

    private static Map<String, OAnimation> readClips(String model, String file) throws IOException {
        String path = "/spark_modules/arms_core.builtin/arms_core/animations/part/" + model + "/" + file + ".animation.json";
        try (var stream = DirectionalWalkTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, path);
            var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return OAnimationSet.getCODEC().parse(JsonOps.INSTANCE, json).getOrThrow().getAnimations();
        }
    }

    /** 无世界时 Spark 同步处理 enter/exit，按默认 60Hz 推进实际动画层。 */
    private static final class Target implements IAnimatable<Target> {
        final AnimController controller = new AnimController(this);
        final MechaMolangContext context = new MechaMolangContext();
        @Override public MechaMolangContext getMolangContext() { return context; }
        final Map<String, Object> variables = new HashMap<>();
        @Override public Target getAnimatable() { return this; }
        @Override public Level getAnimLevel() { return null; }
        @Override public ModelIndex getDefaultModelIndex() { throw new AssertionError(); }
        @Override public AnimController getAnimController() { return controller; }
        @Override public ModelController getModelController() { throw new AssertionError(); }
        @Override public Map<String, Object> getVariables() { return variables; }
        @Override public Matrix4f getWorldPositionMatrix(Number partialTicks) { return new Matrix4f(); }
    }

    private final MechaMolangContext context = new MechaMolangContext();
    private final StateVariableContainer vars = new StateVariableContainer();
    private final Target regular = new Target();
    private final Target forwardOnly = new Target();
    private final Map<String, OAnimation> holds = new HashMap<>(clips);
    private final Map<String, OAnimation> partialHolds = new HashMap<>();
    private final MultiAnimStateMachine hold = new MultiAnimStateMachine(MechaPresentationGraphs.HOLD_GUN,
            List.of(regular, forwardOnly), () -> context, null, null, MechaAnimGroups.HOLD_GUN, Map.of(), vars, null) {
        @Override public OAnimation findAnimation(IAnimatable<?> target, String name) {
            return (target == regular ? holds : partialHolds).get(name);
        }
    };
    private final Map<String, OAnimation> otherDodges = new HashMap<>();
    private final MultiAnimStateMachine dodge = new MultiAnimStateMachine(MechaPresentationGraphs.DODGE,
            List.of(regular, forwardOnly), () -> context, null, null, MechaAnimGroups.DODGE, Map.of(), vars, null) {
        @Override public OAnimation findAnimation(IAnimatable<?> target, String name) {
            return (target == regular ? clips : otherDodges).get(name);
        }
    };
    private final MultiAnimStateMachine stand = new MultiAnimStateMachine(MechaPresentationGraphs.STAND,
            List.of(regular, forwardOnly), () -> context, null, null, MechaAnimGroups.LOCOMOTION, Map.of(), vars, null) {
        @Override public OAnimation findAnimation(IAnimatable<?> target, String name) {
            if (target == forwardOnly && (name.startsWith("walk_") || name.startsWith("turn_")
                    || name.contains("combat_") || name.endsWith("sprint"))) return null;
            return clips.get(name);
        }
    };

    private void start(Gait gait) {
        MechaStateActions.writePostureFlags(vars, Posture.STAND);
        MechaStateActions.writeGaitPreservingFlags(vars, gait);
        vars.set(LOCOMOTION_MODE, LocomotionMode.WALK);
        stand.reset();
        hold.reset();
        dodge.reset();
    }

    private final WeaponAnimations weapons = new WeaponAnimations();
    private OperatorMode mode = OperatorMode.EXPLORE;

    private void step(float x, float z, MotionEvent... events) {
        step(x, z, 0f, false, events);
    }

    private float requestedYaw;

    private void stepTurn(float yawSpeed, boolean reset) {
        step(0, 0, yawSpeed, reset);
    }

    private void step(float x, float z, float yawSpeed, boolean reset, MotionEvent... events) {
        var previous = stand.getCurrentNode();
        context.setWorldVelocity(x, 0, z, 0);
        context.setMotion((float) Math.hypot(x, z), 0f);
        context.setFacing(requestedYaw, yawSpeed);
        TurnInPlace previousTurn = TurnInPlace.current(stand);
        TurnInPlace nextTurn = TurnInPlace.update(stand, context, 1f / 60, reset);
        WalkDirection.advance(stand, context, reset);
        stand.progress(1f / 60);
        boolean stayed = previous == stand.getCurrentNode();
        OperatorMode currentMode = vars.get(OPERATOR_MODE);
        if (stayed && TurnInPlace.supportsNode(previous.getName())
                && (nextTurn != previousTurn
                || (currentMode != mode && (previous.getName().equals("idle") || nextTurn != TurnInPlace.NONE)))) {
            MechaPlayAnimAction.changeTurn(stand, previousTurn, nextTurn);
        } else if (stayed && mode != currentMode) {
            MechaPlayAnimAction.refreshGround(stand);
        }
        if (TurnInPlace.supportsNode(stand.getCurrentNode().getName()) && nextTurn != TurnInPlace.NONE) {
            float rate = TurnInPlace.playbackRate(yawSpeed);
            for (var anim : stand.getActiveAnimInstances()) {
                if (TurnInPlace.isTurnClip(stand, anim, nextTurn)) anim.setSpeed(rate);
            }
        }
        mode = currentMode;
        regular.context.copyCoreValuesFrom(context);
        forwardOnly.context.copyCoreValuesFrom(context);
        hold.progress(1f / 60);
        weapons.advance(hold, List.of(events), false, 1f / 60);
        dodge.progress(1f / 60);
        for (var target : List.of(regular, forwardOnly)) {
            target.controller.getLayers().values().forEach(layer -> layer.physicsTick(1f));
        }
    }

    private AnimInstance active(String name) {
        assertEquals(vars.get(IS_CREEPING) ? "creep" : "move", stand.getCurrentNode().getName());
        assertEquals(2, stand.getActiveAnimInstances().size());
        var instance = stand.getActiveAnimInstances().getFirst();
        assertSame(clips.get(name), instance.getOrigin());
        return instance;
    }

    @Test
    void stationaryStartUsesAcceptedDirectionWithoutWritingVelocity() {
        start(Gait.JOG);
        context.setWorldVelocity(0, 0, 0, 90, new WorldDirection(0, 1));
        WalkDirection.advance(stand, context, false);
        stand.progress(.01f);
        var first = active("walk_left");
        assertEquals(0, context.localVelocity().x());
        assertEquals(0, context.localVelocity().z());
        step(.01f, 0);
        assertSame(first, active("walk_left"));
        step(1, 0);
        assertSame(first, active("walk_left"));
    }

    @Test
    void measurableSpeedDeterminesDirectionWhenIntentOpposesMotion() {
        start(Gait.CREEP);
        context.setWorldVelocity(-1, 0, 0, 0, new WorldDirection(1, 0));
        WalkDirection.advance(stand, context, false);
        stand.progress(.01f);
        active("walk_right");
    }

    @Test
    void changesDirectionInsideMoveAndKeepsFallbackPlaying() {
        start(Gait.JOG);
        step(0, 2);
        var first = active("run");
        var fallback = stand.getActiveAnimInstances().getLast();
        for (int i = 0; i < 26; i++) step(0, 2);
        float phase = first.getTypedTime() / first.getOrigin().getAnimationLength();
        step(2, 0);
        var left = active("walk_left");
        assertEquals(AnimState.EXIT, first.getState());
        assertEquals((phase + .5f) % 1f, left.getTypedTime() / left.getOrigin().getAnimationLength(), 1e-5);
        step(1, 1.1f);
        assertTrue(first.getCurrentWeight() > 0 && left.getCurrentWeight() > 0);
        assertEquals(1f, first.getCurrentWeight() + left.getCurrentWeight(), 1e-5f);
        for (int i = 0; i < 11; i++) step(1, 1.1f);
        assertSame(left, active("walk_left"));
        assertEquals(AnimState.IDLE, first.getState());
        assertEquals(1f, left.getCurrentWeight());
        step(0, 0);
        assertSame(left, active("walk_left"));
        step(0, -2);
        active("walk_back");
        step(-2, 0);
        active("walk_right");
        step(0, 2);
        active("run");
        assertSame(fallback, stand.getActiveAnimInstances().getLast());
        assertTrue(stand.getStateTime() > .5f);
        for (int i = 0; i < 12; i++) step(0, 2);
        assertEquals(1, regular.controller.getLayers().get(MechaAnimGroups.LOCOMOTION).snapshotAnimations().size());
    }

    @Test
    void directCreepEntryAndLostSupportDoNotRestartTheClip() {
        start(Gait.CREEP);
        step(-1.1f, 1);
        var right = active("walk_right");
        MechaStateActions.writePostureFlags(vars, Posture.AIR);
        vars.set(AIR_CONFIRMED, false);
        step(1, 0);
        assertSame(right, active("walk_right"));
        vars.set(AIR_CONFIRMED, true);
        step(1, 0);
        assertEquals("inactive", stand.getCurrentNode().getName());
        assertTrue(stand.getActiveAnimInstances().isEmpty());
    }

    @Test
    void eachSkeletonExhaustsItsOwnGaitsBeforeBorrowingAnotherSet() {
        var local = new OAnimationSet(new LinkedHashMap<>(Map.of("walk", clips.get("walk"))));
        var central = new OAnimationSet(new LinkedHashMap<>(Map.of("walk", clips.get("walk_left"),
                "run", clips.get("run"))));
        var builtin = new OAnimationSet(new LinkedHashMap<>(Map.of("sprint", clips.get("sprint"))));
        for (boolean top : List.of(false, true)) {
            assertSame(clips.get("walk"), MechaPlayAnimAction.walkGait(local, central, builtin, top, Gait.ALL_GEARS));
        }
        assertSame(clips.get("walk_left"), MechaPlayAnimAction.walkGait(null, central, builtin, false, Gait.ALL_GEARS));
        assertSame(clips.get("run"), MechaPlayAnimAction.walkGait(null, central, builtin, true, Gait.ALL_GEARS));
        assertSame(clips.get("sprint"), MechaPlayAnimAction.walkGait(null, null, builtin, true, Gait.ALL_GEARS));
        assertNull(MechaPlayAnimAction.walkGait(null, null, null, false, Gait.ALL_GEARS));
        int noSprint = Gait.CREEP.bit() | Gait.JOG.bit();
        assertSame(clips.get("run"), MechaPlayAnimAction.walkGait(null, central, builtin, false, noSprint));
        assertSame(clips.get("walk"), MechaPlayAnimAction.walkGait(local, central, builtin, false, noSprint));
    }

    /** 测试线程模拟物理步，检查无步行冲刺档时的常速、换向和轮足切换。 */
    @Test
    void jogUsesRunWithoutWalkSprintAndKeepsDirectionChangesLocal() {
        vars.set(WALK_ANIMATION_GEARS, Gait.CREEP.bit() | Gait.JOG.bit());
        start(Gait.JOG);
        step(0, 2);
        active("run");
        var forward = stand.getActiveAnimInstances().getLast();
        assertSame(clips.get("run"), forward.getOrigin());
        step(2, 0);
        active("walk_left");
        assertSame(forward, stand.getActiveAnimInstances().getLast());
        step(0, 2);
        active("run");
        assertSame(forward, stand.getActiveAnimInstances().getLast());
        vars.set(LOCOMOTION_MODE, LocomotionMode.DRIVE);
        step(0, 2);
        assertSame(clips.get("drive_walk"), stand.getActiveAnimInstances().getLast().getOrigin());
    }

    @Test
    void switchesAllThreeSpeedsWithTwoSpeedFallbackPerTarget() {
        start(Gait.CREEP);
        for (var mode : List.of(LocomotionMode.WALK, LocomotionMode.DRIVE)) {
            vars.set(LOCOMOTION_MODE, mode);
            String prefix = MechaAnimPreset.groundPrefix(mode);
            for (var gait : List.of(Gait.CREEP, Gait.JOG, Gait.SPRINT, Gait.JOG, Gait.CREEP)) {
                MechaStateActions.writeGaitPreservingFlags(vars, gait);
                step(0, 2);
                String clip = gait == Gait.CREEP ? "walk" : gait == Gait.JOG ? "run" : "sprint";
                String legacy = gait == Gait.SPRINT ? "run" : "walk";
                assertEquals(2, stand.getActiveAnimInstances().size());
                assertSame(clips.get(prefix + clip), stand.getActiveAnimInstances().getFirst().getOrigin());
                assertSame(clips.get(prefix + legacy), stand.getActiveAnimInstances().getLast().getOrigin());
            }
        }
    }

    @Test
    void combatStanceLeavesAllThreeGaitsFreeAndPreservesPhase() {
        start(Gait.CREEP);
        for (int i = 0; i < 15; i++) step(0, 1);
        var walk = active("walk");
        var fallback = stand.getActiveAnimInstances().getLast();
        float phase = walk.getTypedTime() / walk.getMaxLength();
        assertTrue(hold.getActiveAnimInstances().isEmpty());
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        step(0, 1);
        var combatWalk = active("combat_walk");
        assertEquals(phase, combatWalk.getTypedTime() / combatWalk.getMaxLength(), 1e-5);
        assertSame(fallback, stand.getActiveAnimInstances().getLast());
        for (int i = 0; i < 5; i++) step(0, 1);
        assertEquals(1, hold.getActiveAnimInstances().size(), "缺片的部件保留自身步态");
        var overlay = hold.getActiveAnimInstances().getFirst();
        assertSame(clips.get("combat_ready"), overlay.getOrigin());
        var overlayBones = overlay.getOrigin().getBones().keySet();
        assertTrue(overlayBones.contains("UpperBody") && overlayBones.contains("RightForeArm")
                && !overlayBones.contains("LeftLeg") && !overlayBones.contains("RightLeg"),
                "持枪叠加层应仅覆盖上肢而不覆盖下肢");
        assertTrue(overlay.getCurrentWeight() > 0 && overlay.getCurrentWeight() < 1);
        assertTrue(walk.getGroup() < overlay.getGroup() && overlay.getGroup() < MechaAnimGroups.DODGE);
        for (int i = 0; i < 15; i++) step(0, 1);
        assertSame(combatWalk, active("combat_walk"));
        var layers = regular.controller.getLayers();
        var upper = layers.get(MechaAnimGroups.HOLD_GUN);
        var lower = layers.get(MechaAnimGroups.LOCOMOTION);
        for (var mode : List.of(LocomotionMode.WALK, LocomotionMode.DRIVE)) {
            vars.set(LOCOMOTION_MODE, mode);
            for (var gait : List.of(Gait.CREEP, Gait.JOG, Gait.SPRINT)) {
                float before = overlay.getTime();
                MechaStateActions.writeGaitPreservingFlags(vars, gait);
                for (int i = 0; i < 18; i++) step(0, 2);
                String action = gait == Gait.CREEP ? "walk" : gait == Gait.JOG ? "run" : "sprint";
                assertSame(clips.get(MechaAnimPreset.groundPrefix(mode) + "combat_" + action),
                        stand.getActiveAnimInstances().getFirst().getOrigin());
                assertSame(overlay, hold.getActiveAnimInstances().getFirst());
                assertTrue(overlay.getTime() > before);
                assertEquals(1f, upper.getBoneWeight("RightForeArm"));
                assertEquals(0f, upper.getBoneWeight("LeftLeg"));
                assertEquals(1f, lower.getBoneWeight("LeftLeg"));
                assertEquals(upper.blendBone("RightForeArm").getRotation().x,
                        regular.controller.blendBone("RightForeArm").getRotation().x, 1e-5);
                assertEquals(lower.blendBone("LeftLeg").getRotation().x,
                        regular.controller.blendBone("LeftLeg").getRotation().x, 1e-5);
            }
        }
        var sprint = stand.getActiveAnimInstances().getFirst();
        assertSame(clips.get("drive_combat_sprint"), sprint.getOrigin());
        vars.set(OPERATOR_MODE, OperatorMode.EXPLORE);
        for (int i = 0; i < 6; i++) step(0, 2);
        assertTrue(overlay.getCurrentWeight() > 0 && overlay.getCurrentWeight() < 1);
        for (int i = 0; i < 15; i++) step(0, 2);
        assertTrue(upper.snapshotAnimations().isEmpty());
        assertSame(clips.get("drive_sprint"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertEquals(lower.blendBone("RightForeArm").getRotation().x,
                regular.controller.blendBone("RightForeArm").getRotation().x, 1e-5);
    }

    @Test
    void driveCombatGearsUseTheRetimedExplorationSpeeds() {
        // 美术原 walk/run 现对应常速/冲刺，慢速由探索待机另制。
        var sources = Map.of("idle", "drive_idle_gun", "walk", "drive_walk",
                "run", "drive_walk_gun", "sprint", "drive_run_gun");
        sources.forEach((gait, source) -> {
            var combat = clips.get("drive_combat_" + gait);
            var original = clips.get(source);
            assertEquals(original.getAnimationLength(), combat.getAnimationLength(), gait);
            if (!gait.equals("idle")) {
                assertEquals(clips.get("drive_" + gait).getAnimationLength(), combat.getAnimationLength(), gait);
            }
            var actual = new AnimInstance(regular, combat);
            var expected = new AnimInstance(regular, original);
            for (int i = 0; i < 32; i++) {
                float t = i * combat.getAnimationLength() / 32;
                assertEquals(original.getBoneAnimation("AllBody").getAnimRotAt(t, expected),
                        combat.getBoneAnimation("AllBody").getAnimRotAt(t, actual), gait);
            }
        });
    }

    @Test
    void deployReversesInPlaceAndTrackingStartsFullyExtended() {
        start(Gait.IDLE);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        for (int i = 0; i < 13; i++) step(0, 0);
        double midY = regular.controller.blendBone("AllGun").getPosition().y;
        assertTrue(midY < 0, "展开途中枪械应离开收起零位");
        vars.set(OPERATOR_MODE, OperatorMode.EXPLORE);
        step(0, 0);
        assertEquals(midY, regular.controller.blendBone("AllGun").getPosition().y, 1e-4, "反转当刻不得跳变");
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        step(0, 0);
        assertEquals(midY, regular.controller.blendBone("AllGun").getPosition().y, 1e-4, "再次反转不得跳变");
        weapons.advance(hold, List.of(), true, 1f / 60);
        step(0, 0);
        double extendedY = regular.controller.blendBone("AllGun").getPosition().y;
        assertTrue(extendedY < midY, "tracking 首帧应直接到达完全展开位");
    }

    @Test
    void regularForearmPointsForwardAcrossUnbankedCombatGaits() {
        start(Gait.IDLE);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.HIP);
        for (var drive : List.of(LocomotionMode.WALK, LocomotionMode.DRIVE)) {
            vars.set(LOCOMOTION_MODE, drive);
            for (var gait : List.of(Gait.IDLE, Gait.CREEP, Gait.JOG, Gait.SPRINT)) {
                MechaStateActions.writeGaitPreservingFlags(vars, gait);
                for (int i = 0; i < 16; i++) step(0, 2);
                var clip = stand.getActiveAnimInstances().getFirst();
                for (int i = 0; i < Math.ceil(60 * clip.getMaxLength()); i++) {
                    var orientation = new Quaternionf();
                    for (String bone : List.of("Root", "MAllBody", "AllBody", "MUpBody", "UpBody",
                            "MUpperBody", "UpperBody", "RightArm", "RightForeArm")) {
                        var angles = regular.controller.blendBone(bone).getRotation();
                        // regular 的上臂静态外展 18°，肘到手指向小臂局部 -Y。
                        double bind = bone.equals("RightArm") ? Math.toRadians(18) : 0;
                        orientation.rotateZYX((float) (angles.z + bind), (float) angles.y, (float) angles.x);
                    }
                    var axis = orientation.transform(new Vector3f(0, -1, 0));
                    assertTrue(-axis.z > Math.cos(Math.toRadians(.5)),
                            () -> drive + " " + gait + " 小臂轴偏离正前方 " + axis);
                    step(0, 2);
                }
            }
        }
    }

    @Test
    void onlyShotEventsPlayFireAndTheWeaponStaysExtendedBetweenShots() {
        // 缺少专用精瞄时维持低持枪，两种开火事件都能独立叠加后坐。
        holds.remove(MechaAnimPreset.AIM);
        start(Gait.IDLE);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        for (int i = 0; i < 40; i++) step(0, 0);
        var layers = regular.controller.getLayers();
        double extendedY = regular.controller.blendBone("AllGun").getPosition().y;
        assertTrue(extendedY < -0.1, "进入战斗模式后枪械应展开到负向工作位");
        for (var pose : List.of(CombatPose.HIP, CombatPose.AIM)) {
            vars.set(COMBAT_POSE, pose);
            for (int i = 0; i < 12; i++) step(0, 0);
            String expected = pose == CombatPose.AIM ? MechaAnimPreset.READY : MechaAnimPreset.HIP;
            assertSame(clips.get(expected), hold.getActiveAnimInstances().getFirst().getOrigin());
            assertFalse(layers.containsKey(MechaAnimGroups.FIRE)
                    && !layers.get(MechaAnimGroups.FIRE).snapshotAnimations().isEmpty());
            step(0, 0, pose == CombatPose.HIP ? MotionEvent.HIP_FIRE : MotionEvent.AIM_FIRE);
            var shots = layers.get(MechaAnimGroups.FIRE);
            assertEquals(BlendMode.ADDITIVE, shots.getBlendMode());
            assertEquals(1, shots.snapshotAnimations().size());
            assertSame(clips.get("combat_fire"), shots.snapshotAnimations().getFirst().getOrigin());
            for (int i = 0; i < 4; i++) step(0, 0);
            assertTrue(regular.controller.blendBone("AllGun").getPosition().y > extendedY * 0.5,
                    "射击后坐期间枪械应相对展开位发生明显回缩");
            for (int i = 0; i < 25; i++) step(0, 0);
            assertTrue(shots.snapshotAnimations().isEmpty());
            assertEquals(extendedY, regular.controller.blendBone("AllGun").getPosition().y, 1e-5,
                    "单发结束后应回到展开工作位");
        }
        vars.set(OPERATOR_MODE, OperatorMode.EXPLORE);
        step(0, 0);
        var weapon = layers.get(MechaAnimGroups.WEAPON);
        assertSame(clips.get("weapon_retract"), weapon.snapshotAnimations().getFirst().getOrigin());
        for (int i = 0; i < 35; i++) step(0, 0);
        assertTrue(weapon.snapshotAnimations().isEmpty());
        assertEquals(0, regular.controller.blendBone("AllGun").getPosition().y, 1e-5);
    }

    /** 测试线程沿胸口到右前臂累积姿态，计入上臂绑定角，返回肘指向枪口的单位向量。 */
    private Vector3f gunDirection() {
        var gun = new Quaternionf();
        for (String bone : List.of("UpperBody", "RightArm", "RightForeArm")) {
            var r = regular.controller.blendBone(bone).getRotation();
            double bind = bone.equals("RightArm") ? Math.toRadians(18) : 0;
            gun.rotateZYX((float) (r.z + bind), (float) r.y, (float) r.x);
        }
        return gun.transform(new Vector3f(0, -1, 0));
    }

    @Test
    void aimTurnsTorsoAndGunTogetherWhileTheHeadOnlyAddsResidualYaw() {
        start(Gait.IDLE);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.AIM);
        for (int i = 0; i < 15; i++) step(0, 0);
        var clip = hold.getActiveAnimInstances().getFirst();
        for (float pitch : new float[]{0, 45, 22.5f, -45, 0}) {
            for (float yaw : new float[]{-55, -45, -30, -10, 0, 15, 30, 45, 55}) {
                context.setAimRotation(pitch, yaw);
                step(0, 0);
                assertSame(clip, hold.getActiveAnimInstances().getFirst());
                var forward = gunDirection();
                var expected = new Vector3f(0, 0, -1).rotateX((float) Math.toRadians(pitch))
                        .rotateY((float) Math.toRadians(yaw));
                assertTrue(forward.dot(expected) > Math.cos(Math.toRadians(4)),
                        "精瞄偏离 " + pitch + " / " + yaw + "，实际 " + forward);
            }
        }
        for (float yaw : new float[]{90, 60, 45, 15, 0, -15, -45, -60, -90}) {
            context.setAimRotation(0, yaw);
            step(0, 0);
            double chest = Math.toDegrees(regular.controller.blendBone("UpperBody").getRotation().y);
            double neck = Math.toDegrees(regular.controller.blendBone("Head").getRotation().y);
            assertEquals(Math.clamp(yaw, -55, 55), chest, .01);
            assertEquals(yaw, chest + neck, .01);
        }
    }

    @Test
    void driveAimUsesOnlyTheAimClipEvenForPacksWithSideAndRearPoses() {
        partialHolds.put(MechaAnimPreset.AIM, clips.get(MechaAnimPreset.AIM));
        start(Gait.IDLE);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.AIM);
        for (int i = 0; i < 15; i++) step(0, 0);
        var aim = hold.getActiveAnimInstances().getFirst();
        vars.set(LOCOMOTION_MODE, LocomotionMode.DRIVE);
        for (float yaw : new float[]{30, 60, 90, 135, 179, -179, -120, -90, -55}) {
            context.setAimRotation(0, yaw);
            step(0, 0);
            assertEquals(2, hold.getActiveAnimInstances().size());
            for (var target : List.of(regular, forwardOnly)) {
                assertEquals(1f, hipWeight(target, MechaAnimPreset.AIM));
                assertEquals(1, target.controller.getLayers().get(MechaAnimGroups.HOLD_GUN).snapshotAnimations().size());
                assertEquals(Math.clamp(yaw, -55, 55),
                        Math.toDegrees(target.controller.blendBone("UpperBody").getRotation().y), .01);
            }
        }
        context.setAimRotation(15, -175);
        step(0, 0, MotionEvent.AIM_FIRE);
        assertSame(aim, hold.getActiveAnimInstances().getFirst());
        assertEquals(1, hipWeight(regular, MechaAnimPreset.AIM));
        assertEquals(1 + 15f / 45, aim.getTime(), 1e-5);
        assertEquals(1, regular.controller.getLayers().get(MechaAnimGroups.FIRE).snapshotAnimations().size());
        vars.set(LOCOMOTION_MODE, LocomotionMode.WALK);
        context.setAimRotation(0, 0);
        for (int i = 0; i < 14; i++) step(0, 0);
        assertSame(aim, hold.getActiveAnimInstances().getFirst());
        assertEquals(1f, aim.getCurrentWeight());
        assertEquals(1, regular.controller.getLayers().get(MechaAnimGroups.HOLD_GUN).snapshotAnimations().size());
    }

    @Test
    void hipSharesPitchBlendsAdjacentDirectionsAndKeepsInstancesAcrossTheRearSeam() {
        holds.remove(MechaAnimPreset.HIP_BACK_LEFT);
        partialHolds.put(MechaAnimPreset.HIP, clips.get(MechaAnimPreset.HIP));
        partialHolds.put(MechaAnimPreset.HIP_LEFT, clips.get(MechaAnimPreset.HIP_LEFT));
        start(Gait.JOG);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.HIP);
        context.setAimRotation(22.5f, -135f);
        for (int i = 0; i < 15; i++) step(0, 2);
        var active = List.copyOf(hold.getActiveAnimInstances());
        assertEquals(6, active.size());
        assertEquals(.5f, hipWeight(regular, MechaAnimPreset.HIP_RIGHT), 1e-6);
        assertEquals(.5f, hipWeight(regular, MechaAnimPreset.HIP_BACK), 1e-6);
        assertEquals(1f, hipWeight(forwardOnly, MechaAnimPreset.HIP), 1e-6);
        for (var anim : active) assertEquals(1.5f, anim.getTime(), 1e-5);
        for (float pitch : new float[]{-90, -45, 0, 45, 90, 45, 0, -45}) {
            for (float yaw : new float[]{179, -179, 180, -180}) {
                context.setAimRotation(pitch, yaw);
                step(0, 2);
                assertEquals(active, hold.getActiveAnimInstances());
                assertEquals(Math.abs(yaw) / 90f - 1f, hipWeight(regular, MechaAnimPreset.HIP_BACK), 1e-6);
                for (var anim : active) assertEquals(Math.clamp(1f + pitch / 45f, 0f, 2f), anim.getTime(), 1e-5);
                for (var target : List.of(regular, forwardOnly)) {
                    assertEquals(1, active.stream().filter(a -> a.getHolder() == target)
                            .mapToDouble(AnimInstance::getCurrentWeight).sum(), 1e-6);
                }
            }
        }
        context.setAimRotation(0, 90);
        step(0, 2);
        assertEquals(1f, hipWeight(regular, MechaAnimPreset.HIP_LEFT));
        assertEquals(1f, hipWeight(forwardOnly, MechaAnimPreset.HIP_LEFT));
        vars.set(COMBAT_POSE, CombatPose.AIM);
        for (int i = 0; i < 14; i++) step(0, 2);
        assertEquals(1f, hipWeight(regular, MechaAnimPreset.AIM));
        assertTrue(hold.getActiveAnimInstances().stream().noneMatch(a -> a.getHolder() == forwardOnly),
                "仅提供腰射的部件不能把腰射动作带入精瞄");
        assertTrue(forwardOnly.controller.getLayers().get(MechaAnimGroups.HOLD_GUN).snapshotAnimations().isEmpty());
        assertEquals(1, regular.controller.getLayers().get(MechaAnimGroups.HOLD_GUN).snapshotAnimations().size());
    }

    private float hipWeight(Target target, String clip) {
        return hold.getActiveAnimInstances().stream()
                .filter(a -> a.getHolder() == target && a.getOrigin() == clips.get(clip))
                .findFirst().orElseThrow().getCurrentWeight();
    }

    @Test
    void leftRearPassesUnderTheArmAndStaysOnTheSameSideThroughTheSeam() {
        start(Gait.JOG);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.HIP);
        context.setAimRotation(0, 90);
        for (int i = 0; i < 15; i++) step(0, 2);
        var active = List.copyOf(hold.getActiveAnimInstances());
        context.setAimRotation(0, -179);
        step(0, 2);
        assertEquals(1, hipWeight(regular, MechaAnimPreset.HIP_BACK_LEFT), "从左侧单步跨过正后方应保留来向");
        for (int pitch = -45; pitch <= 45; pitch += 15) {
            for (int yaw = 90; yaw <= 180; yaw += 5) {
                context.setAimRotation(pitch, yaw);
                step(0, 2);
                assertEquals(active, hold.getActiveAnimInstances());
                assertEquals((yaw - 90) / 90f, hipWeight(regular, MechaAnimPreset.HIP_BACK_LEFT), 1e-6);
                var forward = gunDirection();
                var target = new Vector3f(0, 0, -1).rotateX((float) Math.toRadians(pitch))
                        .rotateY((float) Math.toRadians(yaw));
                assertTrue(forward.dot(target) > Math.cos(Math.toRadians(12)),
                        "左后射偏离 " + pitch + " / " + yaw + "，实际 " + forward);
            }
        }
        for (float yaw : new float[]{-179, 180, -169, -165}) {
            context.setAimRotation(0, yaw);
            step(0, 2);
            assertEquals(1, hipWeight(regular, MechaAnimPreset.HIP_BACK_LEFT));
        }
        context.setAimRotation(0, -160);
        step(0, 2);
        var w = hipWeight(regular, MechaAnimPreset.HIP_BACK_LEFT);
        assertTrue(w > 0 && w < 1, "超过滞回角才逐渐换侧");
        for (int i = 0; i < 12; i++) step(0, 2);
        assertEquals(0, hipWeight(regular, MechaAnimPreset.HIP_BACK_LEFT));
        assertEquals(70f / 90, hipWeight(regular, MechaAnimPreset.HIP_BACK), 1e-6);
        context.setAimRotation(0, 170);
        step(0, 2);
        assertEquals(1, hipWeight(regular, MechaAnimPreset.HIP_BACK));
    }

    @Test
    void rearShotAndRetriggerKeepRearPoseAndRunningPhase() {
        start(Gait.JOG);
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        vars.set(COMBAT_POSE, CombatPose.HIP);
        context.setAimRotation(0, 180);
        for (int i = 0; i < 36; i++) step(0, 2);
        var gait = stand.getActiveAnimInstances().getFirst();
        double start = regular.controller.blendBone("UpperBody").getRotation().y;
        assertTrue(start < Math.toRadians(-45));
        for (int i = 0; i < 2; i++) {
            step(0, 2, MotionEvent.HIP_FIRE);
            for (int j = 0; j < 6; j++) {
                step(0, 2);
                assertEquals(start, regular.controller.blendBone("UpperBody").getRotation().y, Math.toRadians(10));
                assertEquals(1f, hipWeight(regular, MechaAnimPreset.HIP_BACK));
                assertSame(gait, stand.getActiveAnimInstances().getFirst());
                assertEquals(1, regular.controller.getLayers().get(MechaAnimGroups.FIRE).snapshotAnimations().size());
            }
        }
        for (int i = 0; i < 25; i++) step(0, 2);
        assertEquals(start, regular.controller.blendBone("UpperBody").getRotation().y, 1e-5);
        assertTrue(regular.controller.getLayers().get(MechaAnimGroups.FIRE).snapshotAnimations().isEmpty());
    }

    @Test
    void holdStartsFromCombatSnapshotAndResumesAfterRagdoll() {
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        start(Gait.IDLE);
        step(0, 0);
        var instance = hold.getActiveAnimInstances().getFirst();
        for (int i = 0; i < 270; i++) step(0, 0);
        assertSame(instance, hold.getActiveAnimInstances().getFirst());
        assertEquals(AnimState.WORK, instance.getState());
        assertTrue(instance.getTime() > 4f && instance.getTypedTime() < 1f);
        MechaStateActions.writePostureFlags(vars, Posture.RAGDOLL);
        step(0, 0);
        assertEquals(AnimState.EXIT, instance.getState());
        MechaStateActions.writePostureFlags(vars, Posture.STAND);
        step(0, 0);
        assertNotSame(instance, hold.getActiveAnimInstances().getFirst());
        assertEquals("idle", stand.getCurrentNode().getName());
    }

    @Test
    void dodgeOverlaysBothModesWithoutRestartingLocomotion() {
        start(Gait.JOG);
        var directions = Map.of(DodgeDirection.FORWARD, "F", DodgeDirection.BACK, "B",
                DodgeDirection.LEFT, "L", DodgeDirection.RIGHT, "R");
        for (var mode : List.of(LocomotionMode.WALK, LocomotionMode.DRIVE)) {
            vars.set(LOCOMOTION_MODE, mode);
            for (var entry : directions.entrySet()) {
                for (int i = 0; i < 12; i++) step(0, 2);
                var base = stand.getActiveAnimInstances().getFirst();
                float time = base.getTime();
                MechaStateActions.writeGaitPreservingFlags(vars, Gait.DODGE);
                vars.set(DODGE_DIRECTION, entry.getKey());
                step(0, 2);
                assertEquals(1, dodge.getActiveAnimInstances().size(), "缺片的部件保持底层动作");
                var overlay = dodge.getActiveAnimInstances().getFirst();
                String prefix = mode == LocomotionMode.WALK ? "dash_" : "drive_dash_";
                assertSame(clips.get(prefix + entry.getValue()), overlay.getOrigin());
                assertEquals(MechaAnimGroups.DODGE, overlay.getGroup());
                assertTrue(overlay.getGroup() > base.getGroup());
                for (int i = 0; i < 23; i++) step(-2, 1);
                assertSame(overlay, dodge.getActiveAnimInstances().getFirst());
                assertSame(base, stand.getActiveAnimInstances().getFirst());
                assertTrue(base.getTime() > time);
                var layer = regular.controller.getLayers().get(MechaAnimGroups.DODGE);
                for (var bone : List.of("Root", "DownBody", "LeftLowerLeg", "RightFoot")) {
                    assertEquals(1f, layer.getBoneWeight(bone), 1e-5, bone);
                }
                MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
                vars.set(DODGE_DIRECTION, DodgeDirection.NONE);
                step(0, 2);
                assertEquals(AnimState.EXIT, overlay.getState());
                assertEquals("inactive", dodge.getCurrentNode().getName());
                var tail = new java.util.ArrayList<>(List.of(overlay));
                float atExit = overlay.getTime();
                for (int i = 0; i < 12; i++) {
                    MechaAnimPresenter.advanceRecovery(tail, 1f / 60);
                    step(0, 2);
                    if (i == 2) assertTrue(overlay.getTime() > atExit && overlay.getCurrentWeight() < 1f);
                }
                assertTrue(tail.isEmpty());
                assertTrue(layer.snapshotAnimations().isEmpty());
                assertSame(base, stand.getActiveAnimInstances().getFirst());
            }
        }
    }

    @Test
    void m18DodgeOnlyPlaysInWalkAndReselectsOnModeChange() throws IOException {
        otherDodges.putAll(readClips("m18_exosuit", "walk"));
        start(Gait.DODGE);
        var directions = Map.of(DodgeDirection.FORWARD, "F", DodgeDirection.BACK, "B",
                DodgeDirection.LEFT, "L", DodgeDirection.RIGHT, "R");
        for (var entry : directions.entrySet()) {
            vars.set(DODGE_DIRECTION, entry.getKey());
            vars.set(LOCOMOTION_MODE, LocomotionMode.WALK);
            step(0, 0);
            var clip = otherDodges.get("dash_" + entry.getValue());
            assertNotNull(clip);
            assertEquals(0.4f, clip.getAnimationLength(), 1e-5);
            assertTrue(dodge.getActiveAnimInstances().stream().anyMatch(a -> a.getOrigin() == clip));
            for (int i = 0; i < 8; i++) step(0, 0);
            var rot = forwardOnly.controller.blendBone("AllArms").getRotation();
            double lean = switch (entry.getKey()) {
                case LEFT -> rot.z;
                case RIGHT -> -rot.z;
                case FORWARD -> -rot.x;
                case BACK -> rot.x;
                default -> throw new AssertionError();
            };
            assertTrue(lean > Math.toRadians(8), entry.getValue());
            vars.set(LOCOMOTION_MODE, LocomotionMode.DRIVE);
            step(0, 0);
            assertEquals(1, dodge.getActiveAnimInstances().size());
            assertSame(clips.get("drive_dash_" + entry.getValue()),
                    dodge.getActiveAnimInstances().getFirst().getOrigin());
            for (int i = 0; i < 12; i++) step(0, 0);
            assertTrue(forwardOnly.controller.getLayers().get(MechaAnimGroups.DODGE).snapshotAnimations().isEmpty());
        }
    }

    @Test
    void trackingDuringDodgeUsesCurrentDirectionAndStunInterruptsIt() {
        start(Gait.DODGE);
        step(0, 0);
        assertTrue(dodge.getActiveAnimInstances().isEmpty());
        vars.set(DODGE_DIRECTION, DodgeDirection.LEFT);
        step(0, 0);
        assertSame(clips.get("dash_L"), dodge.getActiveAnimInstances().getFirst().getOrigin());
        vars.set(DODGE_DIRECTION, DodgeDirection.BACK);
        step(0, 0);
        assertSame(clips.get("dash_B"), dodge.getActiveAnimInstances().getFirst().getOrigin());
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.STUN);
        step(0, 0);
        assertTrue(dodge.getActiveAnimInstances().isEmpty());
    }

    @Test
    void sprintAndDriveKeepTheirOwnClipsAndNoDirectionLeaksOnReturn() {
        start(Gait.JOG);
        step(1, 0);
        active("walk_left");
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.SPRINT);
        step(1, 0);
        assertSame(clips.get("sprint"), stand.getActiveAnimInstances().getFirst().getOrigin());
        vars.set(LOCOMOTION_MODE, LocomotionMode.DRIVE);
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
        step(-1, 0);
        assertEquals("drive_move", stand.getCurrentNode().getName());
        vars.set(LOCOMOTION_MODE, LocomotionMode.WALK);
        step(0, 0);
        active("run");
    }

    @Test
    void idleTurnInPlaceUsesHysteresisPhaseAlignmentRateAndFallback() {
        start(Gait.IDLE);
        stepTurn(0f, false);
        assertEquals("idle", stand.getCurrentNode().getName());
        var initialIdle = stand.getActiveAnimInstances().getFirst();
        var fallbackIdle = stand.getActiveAnimInstances().getLast();
        assertSame(clips.get("idle"), initialIdle.getOrigin());
        assertSame(clips.get("idle"), fallbackIdle.getOrigin());

        // 低于进入阈值不触发转向。
        stepTurn(-30f, false);
        assertSame(initialIdle, stand.getActiveAnimInstances().getFirst());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));

        requestedYaw = -12f;
        stepTurn(-90f, false);
        assertSame(initialIdle, stand.getActiveAnimInstances().getFirst());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        requestedYaw = -90f;
        // 左转（负角速度）切入 turn_left，缺片目标保留原 idle 实例且不改速度。
        stepTurn(-90f, false);
        var left = stand.getActiveAnimInstances().getFirst();
        assertSame(clips.get("turn_left"), left.getOrigin());
        assertSame(fallbackIdle, stand.getActiveAnimInstances().getLast());
        assertEquals(TurnInPlace.playbackRate(-90f), left.getSpeed(), 1e-5f);
        assertEquals(1f, fallbackIdle.getSpeed(), 1e-5f);
        assertTrue(TurnInPlace.isTurnClip(stand, left, TurnInPlace.LEFT));
        assertFalse(TurnInPlace.isTurnClip(stand, fallbackIdle, TurnInPlace.LEFT));

        // 保持时间过后，角速度仍在迟滞区 [-35, -12] 内继续保持左转。
        for (int i = 0; i < 15; i++) stepTurn(-20f, false);
        assertSame(left, stand.getActiveAnimInstances().getFirst());
        assertEquals(TurnInPlace.MIN_PLAYBACK_RATE, left.getSpeed(), 1e-5f);

        // 直接反打右转：对齐另一侧支撑脚（偏移 0.5 周期），速度按上限钳位。
        float phase = left.getTypedTime() / left.getOrigin().getAnimationLength();
        stepTurn(360f, false);
        var right = stand.getActiveAnimInstances().getFirst();
        assertSame(clips.get("turn_right"), right.getOrigin());
        assertEquals(AnimState.EXIT, left.getState());
        assertEquals((phase + 0.5f) % 1f, right.getTypedTime() / right.getOrigin().getAnimationLength(), 1e-5f);
        assertEquals(TurnInPlace.MAX_PLAYBACK_RATE, right.getSpeed(), 1e-5f);

        // 刚换向后角速度立即归零：在最小保持期内继续维持，结束后切回 idle。
        stepTurn(0f, false);
        assertSame(right, stand.getActiveAnimInstances().getFirst());
        for (int i = 0; i < 12; i++) stepTurn(0f, false);
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        assertSame(clips.get("idle"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertSame(fallbackIdle, stand.getActiveAnimInstances().getLast());
    }

    @Test
    void turnInPlaceRespectsEntryExitUnconfirmedAirDriveStunAndCombat() {
        // 移动停下进入 idle 时若已在转向，首帧直接播 turn_left 而不闪 idle。
        start(Gait.JOG);
        step(0, 2);
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.IDLE);
        stepTurn(-120f, false);
        assertEquals("idle", stand.getCurrentNode().getName());
        var left = stand.getActiveAnimInstances().getFirst();
        assertSame(clips.get("turn_left"), left.getOrigin());

        // 战斗模式叠加持枪层，下肢保持 turn_left 不重启。
        vars.set(OPERATOR_MODE, OperatorMode.COMBAT);
        stepTurn(-120f, false);
        assertSame(left, stand.getActiveAnimInstances().getFirst());
        assertSame(clips.get("combat_ready"), hold.getActiveAnimInstances().getFirst().getOrigin());
        vars.set(OPERATOR_MODE, OperatorMode.EXPLORE);

        // 失地确认窗口内保持 turn_left，不跳回 idle。
        MechaStateActions.writePostureFlags(vars, Posture.AIR);
        vars.set(AIR_CONFIRMED, false);
        stepTurn(0f, false);
        assertSame(left, stand.getActiveAnimInstances().getFirst());

        // 确认腾空后立即退出并清零转向状态。
        vars.set(AIR_CONFIRMED, true);
        stepTurn(-120f, false);
        assertEquals("inactive", stand.getCurrentNode().getName());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));

        // 回到地面转向中，一旦进入移动步态应立刻退出 TurnInPlace，按局部水平速度切到侧移/正走。
        MechaStateActions.writePostureFlags(vars, Posture.STAND);
        vars.set(AIR_CONFIRMED, false);
        stepTurn(-120f, false);
        assertSame(clips.get("turn_left"), stand.getActiveAnimInstances().getFirst().getOrigin());
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
        step(1.0f, 0f, -120f, false);
        assertEquals("move", stand.getCurrentNode().getName());
        assertSame(clips.get("walk_left"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        step(0, 3.0f, -120f, false);
        assertEquals("move", stand.getCurrentNode().getName());
        assertSame(clips.get("run"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));

        // 硬直期间 STAND 留在 idle 节点，但原地转向应退回 idle。
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.IDLE);
        stepTurn(120f, false);
        assertSame(clips.get("turn_right"), stand.getActiveAnimInstances().getFirst().getOrigin());
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.STUN);
        stepTurn(120f, false);
        assertEquals("idle", stand.getCurrentNode().getName());
        assertSame(clips.get("idle"), stand.getActiveAnimInstances().getFirst().getOrigin());

        // DRIVE 轮履原地差速转向不播放步行转向动画。
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.IDLE);
        vars.set(LOCOMOTION_MODE, LocomotionMode.DRIVE);
        stepTurn(-180f, false);
        assertEquals("drive_idle", stand.getCurrentNode().getName());
        assertSame(clips.get("drive_idle"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
    }

    @Test
    void movingStartWhileTurningStepsSidewaysImmediatelyWithoutTurnHijack() {
        // 面朝前方按 A/D 起步（身体仍在慢转、水平速度已偏向侧面）：不劫持到 turn_*，直接按局部速度切侧移。
        start(Gait.IDLE);
        stepTurn(0f, false);
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.JOG);
        step(0.6f, 0f, -120f, false);
        assertEquals("move", stand.getCurrentNode().getName());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        assertSame(clips.get("walk_left"), stand.getActiveAnimInstances().getFirst().getOrigin());
        assertSame(clips.get("walk"), stand.getActiveAnimInstances().getLast().getOrigin());

        // 慢走按 D 侧向起步同样立即进入 walk_right。
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.CREEP);
        step(-0.6f, 0f, 120f, false);
        assertEquals("creep", stand.getCurrentNode().getName());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        assertSame(clips.get("walk_right"), stand.getActiveAnimInstances().getFirst().getOrigin());

        // 大偏航输入下，冲刺起步直接进入 sprint。
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.SPRINT);
        step(0f, 0.6f, -200f, false);
        assertEquals("sprint", stand.getCurrentNode().getName());
        assertEquals(TurnInPlace.NONE, TurnInPlace.current(stand));
        assertSame(clips.get("sprint"), stand.getActiveAnimInstances().getFirst().getOrigin());
    }

    @Test
    void scheduledTrackTimeDoesNotAdvanceAgainWhenSparkStepsTheLayer() {
        start(Gait.IDLE);
        step(0, 0);
        MechaStateActions.writeGaitPreservingFlags(vars, Gait.CREEP);
        step(0, 1.0f);
        var walk = active("walk");
        float length = walk.getOrigin().getAnimationLength();
        MechaAnimPresenter.bindWalk(walk, java.util.Map.of("hip", 0), new float[]{0.19f * length}, 0.54f * length);
        walk.physTick(1f);
        assertEquals(0.19f, walk.trackTime("hip") / length, 1e-4f);
        assertEquals(0.54f, walk.trackTime("root") / length, 1e-4f);
        assertEquals(0.54f, walk.getTypedTime() / walk.getOrigin().getAnimationLength(), 1e-4f);
    }

    @Test
    void oneOwnerPerBroadcastAndLocalEventsUseUnwrappedIntervals() throws IOException {
        var clip = clips.get("walk");
        float length = clip.getAnimationLength();
        var root = new AnimInstance(regular, clip);
        var borrowed = new AnimInstance(forwardOnly, clip);
        var shared = new AnimInstance(new Target(), clip);
        var local = new AnimInstance(new Target(), readClips("regular", "walk").get("walk"));
        assertNotSame(root.getOrigin(), local.getOrigin());
        var instances = List.of(borrowed, local, root, shared);
        int[] zero = new int[4], mid = new int[4];
        for (int i = 0; i < instances.size(); i++) {
            int index = i;
            var anim = instances.get(i);
            anim.registerNotify(new AnimNotify.Point("start", 0f)).onEnter((event, owner) -> {
                zero[index]++;
                return kotlin.Unit.INSTANCE;
            });
            anim.registerNotify(new AnimNotify.Point("middle", 0.5f * length)).onEnter((event, owner) -> {
                mid[index]++;
                return kotlin.Unit.INSTANCE;
            });
        }
        float[] seconds = {0.9f * length};
        var playback = new WalkPlayback(instances, root, length, seconds, 0, 1,
                anim -> Map.of("LeftLeg", 0), anim -> anim == local || anim == shared);
        instances.forEach(AnimInstance::tick);
        instances.forEach(AnimInstance::tick);
        assertArrayEquals(new int[]{0, 1, 1, 0}, zero);
        assertArrayEquals(new int[4], mid);
        seconds[0] = 0.1f * length;
        playback.sample(2.55, 1, 0.01f);
        instances.forEach(AnimInstance::tick);
        instances.forEach(AnimInstance::tick);
        assertArrayEquals(new int[]{0, 3, 3, 0}, zero);
        assertArrayEquals(new int[]{0, 3, 3, 0}, mid);
        playback.release(false);
        assertEquals(root.getTypedTime(), root.trackTime("LeftLeg"));
    }

    @Test
    void exitingInstanceKeepsItsOwnMotionAcrossZeroAndCannotReplayNotifications() {
        start(Gait.CREEP);
        for (int i = 0; i < 16; i++) step(0, 1f);
        var walk = active("walk");
        float length = walk.getOrigin().getAnimationLength();
        float[] seconds = {0.99f * length};
        int[] events = {0};
        walk.registerNotify(new AnimNotify.Point("exit", 0.55f * length)).onEnter((event, owner) -> {
            events[0]++;
            return kotlin.Unit.INSTANCE;
        });
        var playback = new WalkPlayback(List.of(walk), walk, length, seconds, 0.48, 1,
                anim -> Map.of("LeftLeg", 0), anim -> false);
        seconds[0] = 0.01f * length;
        playback.sample(0.49, 1, 0.01f * length);
        walk.tick();
        walk.exit();
        seconds[0] = 0.6f * length;
        assertTrue(playback.fade(0.07f * length));
        walk.physTick(1f);
        walk.tick();
        assertEquals(0.15f * length, walk.trackTime("LeftLeg"), 1e-5);
        assertEquals(0.56f * length, walk.trackTime("Root"), 1e-5);
        assertEquals(0, events[0]);
        for (int i = 0; i < 30; i++) walk.physTick(1f);
        assertFalse(playback.fade(0.01f));
    }

    @Test
    void missingFootAndDifferentLengthUseSharedPhaseWithoutLeakingIntoOtherLayers() {
        var root = new AnimInstance(regular, clips.get("walk"));
        var fallback = new AnimInstance(forwardOnly, clips.get("run"));
        var weapon = new AnimInstance(regular, clips.get("combat_ready"));
        weapon.setTime(0.13f);
        float[] seconds = {Float.NaN};
        var playback = new WalkPlayback(List.of(root, fallback), root, root.getOrigin().getAnimationLength(),
                seconds, 0.2, 1, anim -> Map.of("LeftLeg", 0), anim -> false);
        assertEquals(root.getTypedTime(), root.trackTime("LeftLeg"));
        seconds[0] = 0.45f;
        playback.sample(0.25, 1, 0.01f);
        assertEquals(0.45f, root.trackTime("LeftLeg"));
        assertEquals(0.25f * fallback.getOrigin().getAnimationLength(), fallback.trackTime("LeftLeg"), 1e-5);
        assertEquals(0.13f, weapon.getTime());
        assertFalse(weapon.getSelfDriving());
        assertFalse(playback.fade(0.01f));
        assertFalse(root.getSelfDriving());
        assertEquals(root.getTypedTime(), root.trackTime("LeftLeg"));
    }

    @Test
    void naturalTimingReproducesEveryAuthoredTransformOnTheSparkLayer() {
        for (var name : List.of("walk", "run", "sprint")) {
            var clip = clips.get(name);
            var a = new Target();
            var b = new Target();
            var pure = new AnimInstance(a, clip);
            var sampled = new AnimInstance(b, clip);
            pure.enter();
            sampled.enter();
            float length = clip.getAnimationLength();
            float[] seconds = {0, 0};
            var groups = Map.of("LeftLeg", 0, "LeftFoot", 0, "RightLeg", 1, "RightFoot", 1);
            var playback = new WalkPlayback(List.of(sampled), sampled, length, seconds, 0, 1,
                    anim -> groups, anim -> false);
            var original = a.controller.getLayers().get(pure.getGroup());
            var mapped = b.controller.getLayers().get(sampled.getGroup());
            for (int i = 0; i < 18; i++) {
                original.physicsTick(1f);
                mapped.physicsTick(1f);
            }
            assertTrue(pure.getCurrentWeight() > 0f && sampled.getCurrentWeight() > 0f);
            for (int i = 0; i < 64; i++) {
                double phase = i / 64.0;
                seconds[0] = seconds[1] = (float) (phase * length);
                pure.setTime(seconds[0]);
                playback.sample(phase, 1, length / 64);
                for (String bone : clip.getBones().keySet()) {
                    assertEquals(original.blendBone(bone), mapped.blendBone(bone), name + "/" + bone + "/" + i);
                }
            }
        }
    }
}
