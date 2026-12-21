package io.github.sweetzonzi.arms_core.common.control.presentation;

import cn.solarmoon.spark_core.animation.IAnimatable;
import cn.solarmoon.spark_core.animation.anim.AnimController;
import cn.solarmoon.spark_core.animation.anim.AnimInstance;
import cn.solarmoon.spark_core.animation.anim.AnimState;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimation;
import cn.solarmoon.spark_core.animation.anim.origin.OAnimationSet;
import cn.solarmoon.spark_core.animation.model.ModelController;
import cn.solarmoon.spark_core.animation.model.ModelIndex;
import cn.solarmoon.spark_core.animation.state.MultiAnimStateMachine;
import cn.solarmoon.spark_core.state_machine.graph.StateVariableContainer;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Posture;
import io.github.sweetzonzi.arms_core.common.control.state.graph.MechaStateActions;
import net.minecraft.world.level.Level;
import org.joml.Matrix4f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static io.github.sweetzonzi.arms_core.common.control.presentation.WalkDirection.*;
import static io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys.*;
import static org.junit.jupiter.api.Assertions.*;

class DirectionalWalkTest {
    private static final Map<String, OAnimation> clips = new HashMap<>();

    @BeforeAll
    static void loadRegularClips() throws IOException {
        for (String file : List.of("walk", "directional", "drive")) {
            String path = "/spark_modules/arms_core.builtin/arms_core/animations/part/regular/" + file + ".animation.json";
            try (var stream = DirectionalWalkTest.class.getResourceAsStream(path)) {
                assertNotNull(stream, path);
                var json = JsonParser.parseReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
                var set = OAnimationSet.getCODEC().parse(JsonOps.INSTANCE, json).getOrThrow();
                clips.putAll(set.getAnimations());
            }
        }
        for (var direction : values()) assertNotNull(clips.get(direction.clip), direction.clip);
        for (String name : List.of("run", "sprint", "drive_walk", "drive_run", "drive_sprint")) {
            assertNotNull(clips.get(name), name);
        }
    }

    /** 无世界时 Spark 同步处理 enter/exit，按默认 60Hz 推进实际动画层。 */
    private static final class Target implements IAnimatable<Target> {
        final AnimController controller = new AnimController(this);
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
    private final MultiAnimStateMachine stand = new MultiAnimStateMachine(MechaPresentationGraphs.STAND,
            List.of(regular, forwardOnly), () -> context, null, null, MechaAnimGroups.LOCOMOTION, Map.of(), vars, null) {
        @Override public OAnimation findAnimation(IAnimatable<?> target, String name) {
            if (target == forwardOnly && (name.startsWith("walk_") || name.endsWith("sprint"))) return null;
            return clips.get(name);
        }
    };

    private void start(Gait gait) {
        MechaStateActions.writePostureFlags(vars, Posture.STAND);
        MechaStateActions.writeGaitPreservingFlags(vars, gait);
        vars.set(LOCOMOTION_MODE, LocomotionMode.WALK);
        stand.reset();
    }

    private void step(float x, float z) {
        context.setWorldVelocity(x, 0, z, 0);
        WalkDirection.advance(stand, context, false);
        stand.progress(1f / 60);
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
}
